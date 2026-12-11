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
    private const val ACTION_PREV = "com.stesh1k.hypersleep.ACTION_PREV_NOISE"
    private const val ACTION_NEXT = "com.stesh1k.hypersleep.ACTION_NEXT_NOISE"

    @Volatile
    var mode: String = "off"
        private set

    @Volatile
    var volumePercent: Int = 50
        private set

    @Volatile
    var stopAtMs: Long = 0L
        private set

    @Volatile
    var currentPositionMs: Int = 0
        private set

    @Volatile
    var durationMs: Int = 0
        private set

    @Volatile
    var isPaused: Boolean = false
        private set

    var onStateChanged: (() -> Unit)? = null
    var onProgressChanged: (() -> Unit)? = null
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

    private val controlActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_STOP -> stop()
                ACTION_PREV -> skipPrevious()
                ACTION_NEXT -> skipNext()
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

    fun seekTo(positionMs: Int) {
        val mp = mediaPlayer ?: return
        if (!mode.startsWith("custom:")) return
        try {
            val dur = durationMs.takeIf { it > 0 } ?: mp.duration.coerceAtLeast(0)
            val target = positionMs.coerceIn(0, dur)
            mp.seekTo(target)
            currentPositionMs = target
            onProgressChanged?.invoke()
        } catch (_: Exception) {
        }
    }

    fun seekBy(deltaMs: Int) {
        seekTo(currentPositionMs + deltaMs)
    }

    fun togglePause() {
        val mp = mediaPlayer ?: return
        if (!mode.startsWith("custom:")) return
        try {
            if (mp.isPlaying) {
                mp.pause()
                isPaused = true
            } else {
                mp.start()
                isPaused = false
            }
            appContext?.let { showNotification(it) }
            onStateChanged?.invoke()
        } catch (_: Exception) {
        }
    }

    fun skipNext() {
        val ctx = appContext ?: return
        if (!mode.startsWith("custom:")) return
        val tracks = SleepStorage.loadCustomTracks(ctx)
        if (tracks.isEmpty()) return
        val currentUri = mode.removePrefix("custom:")
        val idx = tracks.indexOfFirst { it.uri == currentUri }
        val nextIdx = if (idx == -1) 0 else (idx + 1) % tracks.size
        playCustomKeepingTimer(ctx, tracks[nextIdx].uri)
    }

    fun skipPrevious() {
        val ctx = appContext ?: return
        if (!mode.startsWith("custom:")) return
        if (currentPositionMs > 3000) {
            seekTo(0)
            return
        }
        val tracks = SleepStorage.loadCustomTracks(ctx)
        if (tracks.isEmpty()) return
        val currentUri = mode.removePrefix("custom:")
        val idx = tracks.indexOfFirst { it.uri == currentUri }
        val prevIdx = if (idx <= 0) tracks.lastIndex else idx - 1
        playCustomKeepingTimer(ctx, tracks[prevIdx].uri)
    }

    private fun playCustomKeepingTimer(ctx: Context, uriStr: String) {
        val savedStopAt = stopAtMs
        stopInternal(notify = false)
        stopAtMs = savedStopAt
        registerReceivers(ctx)
        val targetMode = "custom:$uriStr"
        startCustomAudio(ctx, targetMode, uriStr)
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
        currentPositionMs = 0
        durationMs = 0
        isPaused = false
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
            val filter = IntentFilter().apply {
                addAction(ACTION_STOP)
                addAction(ACTION_PREV)
                addAction(ACTION_NEXT)
            }
            ContextCompat.registerReceiver(
                ctx,
                controlActionReceiver,
                filter,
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
            ctx.unregisterReceiver(controlActionReceiver)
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

        val isCustom = mode.startsWith("custom:")
        val title = when {
            mode == "white" -> "Белый шум"
            mode == "pink" -> "Розовый шум"
            isCustom -> {
                val uriStr = mode.removePrefix("custom:")
                SleepStorage.loadCustomTracks(ctx).find { it.uri == uriStr }?.name ?: "Моя музыка"
            }
            else -> "Restly"
        }
        val subtitle = when {
            isPaused -> "На паузе"
            stopAtMs > System.currentTimeMillis() -> {
                val mins = ((stopAtMs - System.currentTimeMillis() + 59_999L) / 60_000L).toInt()
                "Автовыключение через $mins мин"
            }
            else -> "Играет • нажми «Выключить» для остановки"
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

        val stopPi = PendingIntent.getBroadcast(
            ctx,
            7073,
            Intent(ACTION_STOP).setPackage(ctx.packageName),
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

        builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (isCustom) {
            val prevPi = PendingIntent.getBroadcast(
                ctx,
                7074,
                Intent(ACTION_PREV).setPackage(ctx.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val nextPi = PendingIntent.getBroadcast(
                ctx,
                7075,
                Intent(ACTION_NEXT).setPackage(ctx.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, android.R.drawable.ic_media_previous),
                    "Назад",
                    prevPi
                ).build()
            )
            builder.addAction(stopAction)
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, android.R.drawable.ic_media_next),
                    "Далее",
                    nextPi
                ).build()
            )
        } else {
            builder.addAction(stopAction)
        }

        nm.notify(NOTIF_ID, builder.build())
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
                isLooping = false
                val vol = (volumePercent / 100f).coerceIn(0f, 1f)
                setVolume(vol, vol)
                prepare()
                start()
            }
            mp.setOnCompletionListener {
                if (mode != activeMode) return@setOnCompletionListener
                val tracks = SleepStorage.loadCustomTracks(context)
                if (tracks.size > 1) {
                    skipNext()
                } else {
                    try {
                        it.seekTo(0)
                        currentPositionMs = 0
                        it.start()
                        onProgressChanged?.invoke()
                    } catch (_: Exception) {
                    }
                }
            }
            mediaPlayer = mp
            mode = activeMode
            isPaused = false
            currentPositionMs = 0
            durationMs = mp.duration.coerceAtLeast(0)

            noiseThread = thread(isDaemon = true) {
                while (mode == activeMode) {
                    val stopAt = stopAtMs
                    if (stopAt > 0L && System.currentTimeMillis() >= stopAt) {
                        stopInternal(notify = true)
                        break
                    }
                    try {
                        val player = mediaPlayer
                        if (player != null && !isPaused) {
                            currentPositionMs = player.currentPosition.coerceAtLeast(0)
                            val d = player.duration
                            if (d > 0) durationMs = d
                            onProgressChanged?.invoke()
                        }
                    } catch (_: Exception) {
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
        isPaused = false
        currentPositionMs = 0
        durationMs = 0
        val sampleRate = 16000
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
            .setBufferSizeInBytes(minBuf.coerceAtLeast(8192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        track.play()
        noiseThread = thread(isDaemon = true) {
            val buffer = ShortArray(2048)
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
