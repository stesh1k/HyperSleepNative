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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.Settings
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
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.random.Random

object SleepStorage {
    private const val PREFS_NAME = "hypersleep_prefs"
    private const val KEY_HISTORY = "sleep_history"
    private const val MIN_AWAKE_MS = 5 * 60_000L
    private const val MAX_AWAKE_MS = 60 * 60_000L

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun handleScreenOff(context: Context): String? {
        val p = prefs(context)
        if (!p.getBoolean("auto_enabled", false)) return null

        flushExpiredSession(context)
        val now = System.currentTimeMillis()
        val sessionStart = p.getLong("session_start", 0L)

        if (sessionStart == 0L) {
            val startH = p.getInt("night_start_hour", 21)
            val endH = p.getInt("night_end_hour", 12)
            if (isWithinNightWindow(now, startH, endH)) {
                p.edit()
                    .putLong("session_start", now)
                    .putLong("last_lock", now)
                    .putLong("wake_start", 0L)
                    .putString("segments_json", "[]")
                    .apply()
                return "Сон начался в ${formatTime(now)}"
            }
            return null
        }

        val wakeStart = p.getLong("wake_start", 0L)
        if (wakeStart > 0L) {
            val awakeDur = now - wakeStart
            if (awakeDur > MIN_AWAKE_MS) {
                val lastLock = p.getLong("last_lock", sessionStart)
                val segs = JSONArray(p.getString("segments_json", "[]"))
                if (wakeStart > lastLock) {
                    segs.put(JSONObject().apply {
                        put("type", "sleep")
                        put("start", lastLock)
                        put("end", wakeStart)
                    })
                }
                segs.put(JSONObject().apply {
                    put("type", "awake")
                    put("start", wakeStart)
                    put("end", now)
                })
                p.edit()
                    .putString("segments_json", segs.toString())
                    .putLong("last_lock", now)
                    .putLong("wake_start", 0L)
                    .apply()
            } else {
                p.edit().putLong("wake_start", 0L).apply()
            }
            return "Сон продолжается (с ${formatTime(sessionStart)})"
        }
        return null
    }

    fun handleUserPresent(context: Context): String? {
        val p = prefs(context)
        if (!p.getBoolean("auto_enabled", false)) return null

        flushExpiredSession(context)
        val sessionStart = p.getLong("session_start", 0L)
        if (sessionStart == 0L) return null

        val now = System.currentTimeMillis()
        if (p.getLong("wake_start", 0L) == 0L) {
            p.edit().putLong("wake_start", now).apply()
        }
        return "Пробуждение в ${formatTime(now)} • Ждём подтверждения"
    }

    fun flushExpiredSession(context: Context): Boolean {
        val p = prefs(context)
        val sessionStart = p.getLong("session_start", 0L)
        val wakeStart = p.getLong("wake_start", 0L)
        if (sessionStart > 0L && wakeStart > 0L) {
            if (System.currentTimeMillis() - wakeStart > MAX_AWAKE_MS) {
                return finalizeCurrentSession(context, forceNow = false)
            }
        }
        return false
    }

    fun finalizeCurrentSession(context: Context, forceNow: Boolean): Boolean {
        val p = prefs(context)
        val rawStart = p.getLong("session_start", 0L)
        if (rawStart == 0L) return false

        val now = System.currentTimeMillis()
        val wakeStart = p.getLong("wake_start", 0L)
        val sessionEnd = if (!forceNow && wakeStart > rawStart) wakeStart else now
        val lastLock = p.getLong("last_lock", rawStart)
        val segs = JSONArray(p.getString("segments_json", "[]"))

        if (sessionEnd > lastLock) {
            segs.put(JSONObject().apply {
                put("type", "sleep")
                put("start", lastLock)
                put("end", sessionEnd)
            })
        }

        p.edit()
            .remove("session_start")
            .remove("last_lock")
            .remove("wake_start")
            .remove("segments_json")
            .apply()

        val fallAsleepMs = p.getInt("fall_asleep_min", 10) * 60_000L
        var adjustedStart = rawStart
        if (fallAsleepMs > 0L && segs.length() > 0) {
            val first = segs.getJSONObject(0)
            if (first.optString("type") == "sleep") {
                val fStart = first.optLong("start")
                val fEnd = first.optLong("end")
                if (fEnd - fStart > fallAsleepMs + 5 * 60_000L) {
                    first.put("start", fStart + fallAsleepMs)
                    adjustedStart = fStart + fallAsleepMs
                }
            }
        }

        var sleepMs = 0L
        for (i in 0 until segs.length()) {
            val s = segs.getJSONObject(i)
            if (s.optString("type") == "sleep") {
                sleepMs += (s.optLong("end") - s.optLong("start")).coerceAtLeast(0L)
            }
        }

        val minSleepMs = p.getInt("min_sleep_min", 60) * 60_000L
        if (sleepMs < minSleepMs || sessionEnd <= adjustedStart) return false

        saveHistoryItem(context, adjustedStart, sessionEnd, sleepMs, "Авто (экран)", "", segs)
        return true
    }

    fun addSessionWithQuality(
        context: Context,
        startMs: Long,
        endMs: Long,
        source: String,
        quality: String
    ) {
        if (endMs <= startMs) return
        val segs = JSONArray().put(JSONObject().apply {
            put("type", "sleep")
            put("start", startMs)
            put("end", endMs)
        })
        saveHistoryItem(context, startMs, endMs, endMs - startMs, source, quality, segs)
    }

    private fun saveHistoryItem(
        context: Context,
        startMs: Long,
        endMs: Long,
        sleepMs: Long,
        source: String,
        quality: String,
        segments: JSONArray
    ) {
        val p = prefs(context)
        val arr = JSONArray(p.getString(KEY_HISTORY, "[]"))
        val goalHours = p.getFloat("sleep_goal_hours", 8.0f)
        val resolvedQuality = quality.ifBlank {
            val ratio = sleepMs.toFloat() / (goalHours * 3_600_000f)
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
            put("durationMs", sleepMs)
            put("totalSpanMs", endMs - startMs)
            put("source", source)
            put("quality", resolvedQuality)
            put("segments", segments)
        }
        val updated = JSONArray().put(item)
        for (i in 0 until minOf(arr.length(), 89)) {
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

    fun exportBackupJson(context: Context): String {
        val p = prefs(context)
        return JSONObject().apply {
            put("app", "HyperSleep")
            put("exportedAt", System.currentTimeMillis())
            put("sleepGoalHours", p.getFloat("sleep_goal_hours", 8.0f).toDouble())
            put("history", JSONArray(p.getString(KEY_HISTORY, "[]")))
        }.toString(2)
    }

    fun importBackupJson(context: Context, raw: String): Boolean {
        return try {
            val root = JSONObject(raw)
            val arr = root.getJSONArray("history")
            prefs(context).edit().putString(KEY_HISTORY, arr.toString()).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun isWithinNightWindow(timestamp: Long, startHour: Int, endHour: Int): Boolean {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return if (startHour <= endHour) hour in startHour..endHour else hour >= startHour || hour <= endHour
    }

    fun formatTime(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
}
class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    @Volatile
    private var noiseMode: String = "off"

    @Volatile
    private var noiseVolume: Float = 0.5f

    @Volatile
    private var noiseStopAtMs: Long = 0L

    private var noiseThread: Thread? = null

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(SleepStorage.exportBackupJson(this).toByteArray(Charsets.UTF_8))
                }
                notifyWebToast("Резервная копия сохранена")
            } catch (_: Exception) {
                notifyWebToast("Ошибка сохранения файла")
            }
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
                if (SleepStorage.importBackupJson(this, raw)) {
                    syncWeb()
                    notifyWebToast("История сна восстановлена")
                } else {
                    notifyWebToast("Неверный формат файла")
                }
            } catch (_: Exception) {
                notifyWebToast("Не удалось прочитать файл")
            }
        }
    }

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
            isLongClickable = false
            isHapticFeedbackEnabled = false
            setOnLongClickListener { true }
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
        SleepStorage.flushExpiredSession(this)
        syncWeb()
    }

    override fun onDestroy() {
        stopNoise()
        super.onDestroy()
    }

    private fun syncWeb() {
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(window.syncFromAndroid){window.syncFromAndroid();}", null)
        }
    }

    private fun notifyWebToast(msg: String) {
        val safe = msg.replace("'", "\\'")
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(window.showToast){window.showToast('$safe');}", null)
        }
    }

    private fun isBatteryUnrestricted(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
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
                    runOnUiThread { syncWeb() }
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
            SleepStorage.flushExpiredSession(this@MainActivity)
            val prefs = SleepStorage.prefs(this@MainActivity)
            val historyArr = JSONArray(prefs.getString("sleep_history", "[]"))
            val obj = JSONObject().apply {
                put("autoEnabled", prefs.getBoolean("auto_enabled", false))
                put("manualStart", prefs.getLong("manual_sleep_start", 0L))
                put("sessionStart", prefs.getLong("session_start", 0L))
                put("wakeStart", prefs.getLong("wake_start", 0L))
                put("nightStartHour", prefs.getInt("night_start_hour", 21))
                put("nightEndHour", prefs.getInt("night_end_hour", 12))
                put("minSleepMin", prefs.getInt("min_sleep_min", 60))
                put("fallAsleepMin", prefs.getInt("fall_asleep_min", 10))
                put("sleepGoalHours", prefs.getFloat("sleep_goal_hours", 8.0f).toDouble())
                put("batteryUnrestricted", isBatteryUnrestricted())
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
                SleepStorage.addSessionWithQuality(this@MainActivity, manualStart, now, "Вручную", "")
            }
            return getStateJson()
        }

        @JavascriptInterface
        fun finishAutoNightNow(): String {
            val saved = SleepStorage.finalizeCurrentSession(this@MainActivity, forceNow = true)
            runOnUiThread {
                notifyWebToast(if (saved) "Ночь сохранена в статистику" else "Слишком короткий сон для сохранения")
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
                prefs.edit()
                    .putBoolean("auto_enabled", false)
                    .remove("session_start")
                    .remove("last_lock")
                    .remove("wake_start")
                    .remove("segments_json")
                    .apply()
                stopService(serviceIntent)
            }
            return getStateJson()
        }

        @JavascriptInterface
        fun updateSettings(
            startHour: Int,
            endHour: Int,
            minSleepMin: Int,
            fallAsleepMin: Int,
            goalHours: Float
        ): String {
            SleepStorage.prefs(this@MainActivity).edit()
                .putInt("night_start_hour", startHour.coerceIn(0, 23))
                .putInt("night_end_hour", endHour.coerceIn(0, 23))
                .putInt("min_sleep_min", minSleepMin.coerceIn(15, 240))
                .putInt("fall_asleep_min", fallAsleepMin.coerceIn(0, 45))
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
        fun setSystemAlarm(hour: Int, minute: Int) {
            try {
                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                    putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                    putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                    putExtra(AlarmClock.EXTRA_MESSAGE, "HyperSleep")
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                }
                startActivity(intent)
            } catch (_: Exception) {
                runOnUiThread { notifyWebToast("Не удалось открыть приложение Часы") }
            }
        }

        @JavascriptInterface
        fun requestBatteryUnrestricted() {
            try {
                val intent = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                } catch (_: Exception) {
                }
            }
        }

        @JavascriptInterface
        fun triggerExportBackup() {
            val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
            runOnUiThread { exportBackupLauncher.launch("HyperSleep_backup_$stamp.json") }
        }

        @JavascriptInterface
        fun triggerImportBackup() {
            runOnUiThread { importBackupLauncher.launch(arrayOf("application/json", "*/*")) }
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
