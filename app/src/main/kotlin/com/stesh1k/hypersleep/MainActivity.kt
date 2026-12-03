package com.stesh1k.hypersleep

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.random.Random

object SleepStorage {
    private const val PREFS_NAME = "hypersleep_prefs"
    private const val KEY_HISTORY = "sleep_history"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun addSession(context: Context, startMs: Long, endMs: Long, source: String) {
        addSessionWithQuality(context, startMs, endMs, source, "")
    }

    fun addSessionWithQuality(
        context: Context,
        startMs: Long,
        endMs: Long,
        source: String,
        quality: String
    ) {
        if (endMs <= startMs) return
        val p = prefs(context)
        val arr = JSONArray(p.getString(KEY_HISTORY, "[]"))
        val durationMs = endMs - startMs
        val goalHours = p.getFloat("sleep_goal_hours", 8.0f)
        val resolvedQuality = quality.ifBlank {
            val ratio = durationMs.toFloat() / (goalHours * 3_600_000f)
            when {
                ratio >= 0.90f -> "Отлично"
                ratio >= 0.70f -> "Нормально"
                else -> "Слабо"
            }
        }
        val item = JSONObject().apply {
            put("id", System.currentTimeMillis() + Random.nextInt(1000))
            put("start", startMs)
            put("end", endMs)
            put("durationMs", durationMs)
            put("source", source)
            put("quality", resolvedQuality)
        }
        val updated = JSONArray().put(item)
        for (i in 0 until minOf(arr.length(), 59)) {
            updated.put(arr.get(i))
        }
        p.edit().putString(KEY_HISTORY, updated.toString()).apply()
    }

    fun deleteSession(context: Context, index: Int) {
        val p = prefs(context)
        val arr = JSONArray(p.getString(KEY_HISTORY, "[]"))
        val updated = JSONArray()
        for (i in 0 until arr.length()) {
            if (i != index) updated.put(arr.get(i))
        }
        p.edit().putString(KEY_HISTORY, updated.toString()).apply()
    }

    fun getHistory(context: Context): List<JSONObject> {
        val raw = prefs(context).getString(KEY_HISTORY, "[]") ?: "[]"
        val arr = JSONArray(raw)
        return List(arr.length()) { idx -> arr.getJSONObject(idx) }
    }

    fun formatDuration(ms: Long): String {
        val totalMin = (ms / 60_000L).coerceAtLeast(0L)
        val h = totalMin / 60
        val m = totalMin % 60
        return "${h}ч ${m}м"
    }

    fun formatTime(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    fun formatDateTime(ms: Long): String =
        SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(ms))
}

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    @Volatile
    private var noiseMode: String = "off" // "off", "white", "pink"

    @Volatile
    private var noiseVolume: Float = 0.5f

    @Volatile
    private var noiseStopAtMs: Long = 0L

    private var noiseThread: Thread? = null

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.parseColor("#0A0A0D")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(SleepAppBridge(), "Android")
        }

        setContentView(webView)
        webView.loadUrl("file:///android_asset/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(window.syncFromAndroid){window.syncFromAndroid();}", null)
        }
    }

    override fun onDestroy() {
        stopNoise()
        super.onDestroy()
    }

    private fun startNoise(mode: String) {
        if (noiseMode == mode && noiseThread?.isAlive == true) return
        stopNoise()
        noiseMode = mode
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
            var b0 = 0f
            var b1 = 0f
            var b2 = 0f
            var b3 = 0f
            var b4 = 0f
            var b5 = 0f
            var b6 = 0f

            while (noiseMode == mode) {
                val stopAt = noiseStopAtMs
                if (stopAt > 0L && System.currentTimeMillis() >= stopAt) {
                    noiseMode = "off"
                    noiseStopAtMs = 0L
                    runOnUiThread {
                        if (::webView.isInitialized) {
                            webView.evaluateJavascript("if(window.syncFromAndroid){window.syncFromAndroid();}", null)
                        }
                    }
                    break
                }

                val gain = (noiseVolume.coerceIn(0f, 1f)) * 0.45f
                for (i in buffer.indices) {
                    val white = Random.nextFloat() * 2f - 1f
                    val rawSample = if (mode == "pink") {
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

    private fun stopNoise() {
        noiseMode = "off"
        noiseStopAtMs = 0L
        noiseThread = null
    }

    inner class SleepAppBridge {
        @JavascriptInterface
        fun getStateJson(): String {
            val prefs = SleepStorage.prefs(this@MainActivity)
            val historyArr = JSONArray(prefs.getString("sleep_history", "[]"))
            val obj = JSONObject().apply {
                put("autoEnabled", prefs.getBoolean("auto_enabled", false))
                put("manualStart", prefs.getLong("manual_sleep_start", 0L))
                put("lastScreenOff", prefs.getLong("last_screen_off", 0L))
                put("nightStartHour", prefs.getInt("night_start_hour", 21))
                put("nightEndHour", prefs.getInt("night_end_hour", 12))
                put("minSleepMin", prefs.getInt("min_sleep_min", 60))
                put("sleepGoalHours", prefs.getFloat("sleep_goal_hours", 8.0f).toDouble())
                put("noiseMode", noiseMode)
                put("noiseVolume", (noiseVolume * 100).toInt())
                put("noiseStopAtMs", noiseStopAtMs)
                put("history", historyArr)
            }
            return obj.toString()
        }

        @JavascriptInterface
        fun toggleManualSleep(): String {
            val prefs = SleepStorage.prefs(this@MainActivity)
            val now = System.currentTimeMillis()
            val manualStart = prefs.getLong("manual_sleep_start", 0L)
            if (manualStart == 0L) {
                prefs.edit().putLong("manual_sleep_start", now).apply()
            } else {
                prefs.edit().remove("manual_sleep_start").apply()
                SleepStorage.addSession(this@MainActivity, manualStart, now, "Вручную")
            }
            return getStateJson()
        }

        @JavascriptInterface
        fun toggleAutoService(): String {
            val prefs = SleepStorage.prefs(this@MainActivity)
            val enabled = prefs.getBoolean("auto_enabled", false)
            val serviceIntent = Intent(this@MainActivity, ScreenSleepService::class.java)
            if (!enabled) {
                prefs.edit().putBoolean("auto_enabled", true).apply()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }
            } else {
                prefs.edit().putBoolean("auto_enabled", false).remove("last_screen_off").apply()
                stopService(serviceIntent)
            }
            return getStateJson()
        }

        @JavascriptInterface
        fun updateSettings(startHour: Int, endHour: Int, minSleepMin: Int, goalHours: Float): String {
            SleepStorage.prefs(this@MainActivity).edit()
                .putInt("night_start_hour", startHour.coerceIn(0, 23))
                .putInt("night_end_hour", endHour.coerceIn(0, 23))
                .putInt("min_sleep_min", minSleepMin.coerceIn(15, 240))
                .putFloat("sleep_goal_hours", goalHours.coerceIn(4.0f, 12.0f))
                .apply()
            return getStateJson()
        }

        @JavascriptInterface
        fun addManualEntry(startMs: Long, endMs: Long, quality: String): String {
            SleepStorage.addSessionWithQuality(this@MainActivity, startMs, endMs, "Вручную", quality)
            return getStateJson()
        }

        @JavascriptInterface
        fun deleteEntry(index: Int): String {
            SleepStorage.deleteSession(this@MainActivity, index)
            return getStateJson()
        }

        @JavascriptInterface
        fun setNoise(mode: String, timerMinutes: Int): String {
            if (mode == "off" || (mode == noiseMode && timerMinutes == -1)) {
                stopNoise()
            } else {
                noiseStopAtMs = if (timerMinutes > 0) {
                    System.currentTimeMillis() + timerMinutes * 60_000L
                } else {
                    0L
                }
                startNoise(mode)
            }
            return getStateJson()
        }

        @JavascriptInterface
        fun setNoiseTimer(timerMinutes: Int): String {
            noiseStopAtMs = if (timerMinutes > 0 && noiseMode != "off") {
                System.currentTimeMillis() + timerMinutes * 60_000L
            } else {
                0L
            }
            return getStateJson()
        }

        @JavascriptInterface
        fun setNoiseVolume(percent: Int) {
            noiseVolume = (percent.coerceIn(0, 100)) / 100f
        }
    }
}
