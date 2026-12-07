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
    private const val KEY_DELETED = "deleted_spans"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isWithinNightWindow(timestamp: Long, startHour: Int, endHour: Int): Boolean {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return if (startHour <= endHour) hour in startHour..endHour else hour >= startHour || hour <= endHour
    }

    fun upsertAutoSession(
        context: Context,
        startMs: Long,
        endMs: Long,
        sleepMs: Long,
        source: String,
        segments: JSONArray
    ): Boolean {
        if (endMs <= startMs || sleepMs <= 0L) return false
        val p = prefs(context)
        if (isDeletedSpan(p, startMs, endMs)) return false

        val list = loadList(p)
        val idx = list.indexOfFirst {
            it.optString("source") == source &&
                it.optLong("start") <= endMs &&
                it.optLong("end") >= startMs
        }

        val item = buildItem(p, startMs, endMs, sleepMs, source, "", segments)
        if (idx != -1) {
            val old = list[idx]
            val same = old.optLong("start") == startMs &&
                old.optLong("end") == endMs &&
                old.optLong("durationMs") == sleepMs &&
                (old.optJSONArray("segments")?.length() ?: 0) == segments.length()
            if (same) return false
            list[idx] = item
        } else {
            list.add(item)
        }

        saveList(p, list)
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
        val p = prefs(context)
        val segs = JSONArray().put(JSONObject().apply {
            put("type", "sleep")
            put("start", startMs)
            put("end", endMs)
        })
        val list = loadList(p)
        list.add(buildItem(p, startMs, endMs, endMs - startMs, source, quality, segs))
        saveList(p, list)
    }

    fun deleteSession(context: Context, index: Int) {
        val p = prefs(context)
        val list = loadList(p)
        if (index !in list.indices) return
        val removed = list.removeAt(index)
        rememberDeletedSpan(p, removed.optLong("start"), removed.optLong("end"))
        saveList(p, list)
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
            prefs(context).edit()
                .putString(KEY_HISTORY, arr.toString())
                .remove(KEY_DELETED)
                .apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun buildItem(
        p: SharedPreferences,
        startMs: Long,
        endMs: Long,
        sleepMs: Long,
        source: String,
        quality: String,
        segments: JSONArray
    ): JSONObject {
        val goalHours = p.getFloat("sleep_goal_hours", 8.0f)
        val resolvedQuality = quality.ifBlank {
            val ratio = sleepMs.toFloat() / (goalHours * 3_600_000f)
            when {
                ratio >= 0.90f -> "Отлично"
                ratio >= 0.70f -> "Нормально"
                else -> "Слабо"
            }
        }
        return JSONObject().apply {
            put("id", System.currentTimeMillis() + Random.nextInt(1000))
            put("start", startMs)
            put("end", endMs)
            put("durationMs", sleepMs)
            put("totalSpanMs", endMs - startMs)
            put("source", source)
            put("quality", resolvedQuality)
            put("segments", segments)
        }
    }

    private fun loadList(p: SharedPreferences): MutableList<JSONObject> {
        val arr = JSONArray(p.getString(KEY_HISTORY, "[]"))
        val list = mutableListOf<JSONObject>()
        for (i in 0 until arr.length()) list.add(arr.getJSONObject(i))
        return list
    }

    private fun saveList(p: SharedPreferences, list: MutableList<JSONObject>) {
        list.sortByDescending { it.optLong("end") }
        val updated = JSONArray()
        for (i in 0 until minOf(list.size, 90)) updated.put(list[i])
        p.edit().putString(KEY_HISTORY, updated.toString()).apply()
    }

    private fun isDeletedSpan(p: SharedPreferences, startMs: Long, endMs: Long): Boolean {
        val arr = JSONArray(p.getString(KEY_DELETED, "[]"))
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val dStart = obj.optLong("start")
            val dEnd = obj.optLong("end")
            if (dStart <= endMs && dEnd >= startMs) return true
        }
        return false
    }

    private fun rememberDeletedSpan(p: SharedPreferences, startMs: Long, endMs: Long) {
        if (startMs <= 0L || endMs <= startMs) return
        val arr = JSONArray(p.getString(KEY_DELETED, "[]"))
        val updated = JSONArray().put(JSONObject().apply {
            put("start", startMs)
            put("end", endMs)
        })
        for (i in 0 until minOf(arr.length(), 24)) updated.put(arr.get(i))
        p.edit().putString(KEY_DELETED, updated.toString()).apply()
    }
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

    private val activityRecPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            GoogleSleepHelper.subscribe(this) { ok ->
                runOnUiThread {
                    syncWeb()
                    notifyWebToast(if (ok) "Google Sleep API подключён" else "Сервисы Google недоступны")
                }
            }
        } else {
            syncWeb()
            notifyWebToast("Доступ не выдан — можно включить в настройках")
        }
    }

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
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
    }

    override fun onResume() {
        super.onResume()
        val prefs = SleepStorage.prefs(this)
        val mode = prefs.getString("tracking_mode", "usage")
        if (mode == "usage" && UsageSleepAnalyzer.hasPermission(this)) {
            syncUsageInBackground(showToast = false)
        } else if (mode == "google" && GoogleSleepHelper.hasPermission(this)) {
            if (!prefs.getBoolean("google_subscribed", false)) {
                GoogleSleepHelper.subscribe(this) { runOnUiThread { syncWeb() } }
            }
        }
        syncWeb()
    }

    override fun onDestroy() {
        stopNoise()
        super.onDestroy()
    }

    private fun syncUsageInBackground(showToast: Boolean) {
        thread(isDaemon = true) {
            val count = UsageSleepAnalyzer.syncRecentSleep(this)
            runOnUiThread {
                syncWeb()
                if (showToast) {
                    val msg = if (count > 0) "Обновлено записей: $count" else "Новых ночей пока нет"
                    notifyWebToast(msg)
                }
            }
        }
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
            var b0 = 0f; var b1 = 0f; var b2 = 0f
            var b3 = 0f; var b4 = 0f; var b5 = 0f; var b6 = 0f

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
            val prefs = SleepStorage.prefs(this@MainActivity)
            val historyArr = JSONArray(prefs.getString("sleep_history", "[]"))
            val obj = JSONObject().apply {
                put("trackingMode", prefs.getString("tracking_mode", "usage"))
                put("usageGranted", UsageSleepAnalyzer.hasPermission(this@MainActivity))
                put("googleGranted", GoogleSleepHelper.hasPermission(this@MainActivity))
                put("googleSubscribed", prefs.getBoolean("google_subscribed", false))
                put("googleLastPing", prefs.getLong("google_last_ping", 0L))
                put("googleLastConf", prefs.getInt("google_last_conf", -1))
                put("manualStart", prefs.getLong("manual_sleep_start", 0L))
                put("nightStartHour", prefs.getInt("night_start_hour", 21))
                put("nightEndHour", prefs.getInt("night_end_hour", 12))
                put("minSleepMin", prefs.getInt("min_sleep_min", 60))
                put("fallAsleepMin", prefs.getInt("fall_asleep_min", 10))
                put("sleepGoalHours", prefs.getFloat("sleep_goal_hours", 8.0f).toDouble())
                put("noiseMode", noiseMode)
                put("noiseVolume", (noiseVolume * 100).toInt())
                put("noiseStopAtMs", noiseStopAtMs)
                put("history", historyArr)
            }
            return obj.toString()
        }
        @JavascriptInterface
        fun selectTrackingMode(mode: String): String {
            val clean = if (mode in listOf("usage", "google", "off")) mode else "usage"
            SleepStorage.prefs(this@MainActivity).edit().putString("tracking_mode", clean).apply()
            when (clean) {
                "usage" -> {
                    GoogleSleepHelper.unsubscribe(this@MainActivity)
                    if (UsageSleepAnalyzer.hasPermission(this@MainActivity)) {
                        syncUsageInBackground(showToast = true)
                    } else {
                        requestUsagePermission()
                    }
                }
                "google" -> {
                    if (GoogleSleepHelper.hasPermission(this@MainActivity)) {
                        GoogleSleepHelper.subscribe(this@MainActivity) { ok ->
                            runOnUiThread {
                                syncWeb()
                                notifyWebToast(if (ok) "Google Sleep API активен" else "Ошибка сервисов Google")
                            }
                        }
                    } else {
                        requestGooglePermission()
                    }
                }
                else -> GoogleSleepHelper.unsubscribe(this@MainActivity)
            }
            return getStateJson()
        }

        @JavascriptInterface
        fun requestUsagePermission() {
            runOnUiThread {
                try {
                    startActivity(
                        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName"))
                    )
                } catch (_: Exception) {
                    try {
                        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    } catch (_: Exception) {
                        notifyWebToast("Открой «Доступ к данным об использовании» в настройках")
                    }
                }
            }
        }

        @JavascriptInterface
        fun requestGooglePermission() {
            runOnUiThread {
                if (GoogleSleepHelper.hasPermission(this@MainActivity)) {
                    GoogleSleepHelper.subscribe(this@MainActivity) { ok ->
                        runOnUiThread {
                            syncWeb()
                            notifyWebToast(if (ok) "Google Sleep API активен" else "Сервисы Google недоступны")
                        }
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    activityRecPermissionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                }
            }
        }

        @JavascriptInterface
        fun syncNow() {
            val mode = SleepStorage.prefs(this@MainActivity).getString("tracking_mode", "usage")
            if (mode == "usage") {
                if (UsageSleepAnalyzer.hasPermission(this@MainActivity)) {
                    syncUsageInBackground(showToast = true)
                } else {
                    requestUsagePermission()
                }
            } else if (mode == "google") {
                requestGooglePermission()
            } else {
                runOnUiThread { notifyWebToast("Сначала выбери метод отслеживания") }
            }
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
            runOnUiThread {
                try {
                    val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                        putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                        putExtra(AlarmClock.EXTRA_MESSAGE, "HyperSleep")
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                    startActivity(intent)
                } catch (_: Exception) {
                    notifyWebToast("Не удалось открыть приложение Часы")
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
