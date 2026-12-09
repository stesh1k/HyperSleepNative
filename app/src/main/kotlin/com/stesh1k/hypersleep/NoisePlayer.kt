package com.stesh1k.hypersleep

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.random.Random

object NoisePlayer {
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
    private var noiseThread: Thread? = null

    fun toggleOrStart(targetMode: String, timerMinutes: Int) {
        if (targetMode == "off" || mode == targetMode) {
            stop()
            return
        }
        stopAtMs = if (timerMinutes > 0) {
            System.currentTimeMillis() + timerMinutes * 60_000L
        } else {
            0L
        }
        startStream(targetMode)
        onStateChanged?.invoke()
    }

    fun updateTimer(timerMinutes: Int) {
        stopAtMs = if (timerMinutes > 0 && mode != "off") {
            System.currentTimeMillis() + timerMinutes * 60_000L
        } else {
            0L
        }
        onStateChanged?.invoke()
    }

    fun updateVolume(percent: Int) {
        volumePercent = percent.coerceIn(5, 100)
        onStateChanged?.invoke()
    }

    fun stop() {
        mode = "off"
        stopAtMs = 0L
        noiseThread = null
        onStateChanged?.invoke()
    }

    private fun startStream(activeMode: String) {
        if (mode == activeMode && noiseThread?.isAlive == true) return
        mode = "off"
        noiseThread = null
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
                    mode = "off"
                    stopAtMs = 0L
                    onStateChanged?.invoke()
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
