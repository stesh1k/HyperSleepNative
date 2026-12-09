package com.stesh1k.hypersleep

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread
import kotlin.random.Random

object NoisePlayer {
    private const val CHANNEL_ID = "hypersleep_playback"
    private const val NOTIF_ID = 7071
    private const val ACTION_STOP = "com.stesh1k.hypersleep.ACTION_STOP_NOISE"

    @Volatile
    var mode: String = "off"
        private set

    @Volatile
    var volumePercent: Int = 50
        private set

    @Volatile
    var stopAtMs: Long = 0L
        private set

    var onStateChanged: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    private var appContext: Context? = null
    private var receiversRegistered = false
    private var noiseThread: Thread? = null
    private var mediaPlayer: MediaPlayer? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && mode != "off") {
                stop()
                onError?.invoke("Наушники отключены — звук остановлен")
            }
        }
    }

    private val stopActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_STOP) {
                stop()
            }
        }
    }

    fun toggleOrStart(context: Context, targetMode: String, timerMinutes: Int) {
        val ctx = context.applicationContext
        appContext = ctx
        if (targetMode == "off" || mode == targetMode) {
            stop()
            return
        }
        stopInternal(notify = false)
        stopAtMs = if (timerMinutes > 0) {
            System.currentTimeMillis() + timerMinutes * 60_000L
        } else {
            0L
        }
        registerReceivers(ctx)
        if (targetMode.startsWith("custom:")) {
            val uriStr = targetMode.removePrefix("custom:")
            startCustomAudio(ctx, targetMode, uriStr)
        } else {
            startNoiseStream(targetMode)
        }
        if (mode != "off") {
            showNotification(ctx)
        }
        onStateChanged?.invoke()
    }

    fun refreshNotification(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (mode != "off") showNotification(ctx)
    }

    fun updateTimer(timerMinutes: Int) {
        stopAtMs = if (timerMinutes > 0 && mode != "off") {
            System.currentTimeMillis() + timerMinutes * 60_000L
        } else {
            0L
        }
        appContext?.let { if (mode != "off") showNotification(it) }
        onStateChanged?.invoke()
    }

    fun updateVolume(percent: Int) {
        volumePercent = percent.coerceIn(5, 100)
        val vol = volumePercent / 100f
        try {
            mediaPlayer?.setVolume(vol, vol)
        } catch (_: Exception) {
        }
        onStateChanged?.invoke()
    }

    fun stop() {
        stopInternal(notify = true)
    }
    private fun stopInternal(notify: Boolean) {
        mode = "off"
        stopAtMs = 0L
        noiseThread = null
        val mp = mediaPlayer
        mediaPlayer = null
        try {
            mp?.stop()
        } catch (_: Exception) {
        }
        try {
            mp?.release()
        } catch (_: Exception) {
        }
        appContext?.let { ctx ->
            unregisterReceivers(ctx)
            cancelNotification(ctx)
        }
        if (notify) onStateChanged?.invoke()
    }

    private fun registerReceivers(ctx: Context) {
        if (receiversRegistered) return
        try {
            ContextCompat.registerReceiver(
                ctx,
                noisyReceiver,
                IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_EXPORTED
            )
            ContextCompat.registerReceiver(
                ctx,
                stopActionReceiver,
                IntentFilter(ACTION_STOP),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiversRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterReceivers(ctx: Context) {
        if (!receiversRegistered) return
        try {
            ctx.unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {
        }
        try {
            ctx.unregisterReceiver(stopActionReceiver)
        } catch (_: Exception) {
        }
        receiversRegistered = false
    }

    private fun showNotification(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Воспроизведение сна",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)
        }

        val title = when {
            mode == "white" -> "Белый шум"
            mode == "pink" -> "Розовый шум"
            mode.startsWith("custom:") -> {
                val uriStr = mode.removePrefix("custom:")
                SleepStorage.loadCustomTracks(ctx).find { it.uri == uriStr }?.name ?: "Моя музыка"
            }
            else -> "HyperSleep"
        }
        val subtitle = if (stopAtMs > System.currentTimeMillis()) {
            val mins = ((stopAtMs - System.currentTimeMillis() + 59_999L) / 60_000L).toInt()
            "Автовыключение через $mins мин"
        } else {
            "Играет • нажми «Выключить» для остановки"
        }

        val openIntent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            ctx,
            7072,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(ACTION_STOP).setPackage(ctx.packageName)
        val stopPi = PendingIntent.getBroadcast(
            ctx,
            7073,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(ctx, android.R.drawable.ic_media_pause),
            "Выключить",
            stopPi
        ).build()

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(ctx, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx)
        }

        val notification = builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openPi)
            .addAction(stopAction)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        nm.notify(NOTIF_ID, notification)
    }

    private fun cancelNotification(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.cancel(NOTIF_ID)
    }

    private fun startCustomAudio(context: Context, activeMode: String, uriStr: String) {
        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(context, Uri.parse(uriStr))
                isLooping = true
                val vol = (volumePercent / 100f).coerceIn(0f, 1f)
                setVolume(vol, vol)
                prepare()
                start()
            }
            mediaPlayer = mp
            mode = activeMode
            noiseThread = thread(isDaemon = true) {
                while (mode == activeMode) {
                    val stopAt = stopAtMs
                    if (stopAt > 0L && System.currentTimeMillis() >= stopAt) {
                        stopInternal(notify = true)
                        break
                    }
                    try {
                        Thread.sleep(1000L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        } catch (_: Exception) {
            stopInternal(notify = true)
            onError?.invoke("Не удалось открыть аудиофайл")
        }
    }

    private fun startNoiseStream(activeMode: String) {
        mode = activeMode
        val sampleRate = 22050
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf.coerceAtLeast(4096))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        track.play()
        noiseThread = thread(isDaemon = true) {
            val buffer = ShortArray(1024)
            var b0 = 0f; var b1 = 0f; var b2 = 0f
            var b3 = 0f; var b4 = 0f; var b5 = 0f; var b6 = 0f

            while (mode == activeMode) {
                val stopAt = stopAtMs
                if (stopAt > 0L && System.currentTimeMillis() >= stopAt) {
                    stopInternal(notify = true)
                    break
                }
                val gain = (volumePercent / 100f).coerceIn(0f, 1f) * 0.45f
                for (i in buffer.indices) {
                    val white = Random.nextFloat() * 2f - 1f
                    val rawSample = if (activeMode == "pink") {
                        b0 = 0.99886f * b0 + white * 0.0555179f
                        b1 = 0.99332f * b1 + white * 0.0750759f
                        b2 = 0.96900f * b2 + white * 0.1538520f
                        b3 = 0.86650f * b3 + white * 0.3104856f
                        b4 = 0.55000f * b4 + white * 0.5329522f
                        b5 = -0.7616f * b5 - white * 0.0168980f
                        val pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362f) * 0.14f
                        b6 = white * 0.115926f
                        pink
                    } else {
                        white * 0.65f
                    }
                    val clamped = (rawSample * gain).coerceIn(-1f, 1f)
                    buffer[i] = (clamped * Short.MAX_VALUE).toInt().toShort()
                }
                track.write(buffer, 0, buffer.size)
            }
            try {
                track.stop()
                track.release()
            } catch (_: Exception) {
            }
        }
    }
}
