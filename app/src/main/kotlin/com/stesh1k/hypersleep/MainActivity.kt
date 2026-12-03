package com.stesh1k.hypersleep

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
        if (endMs <= startMs) return
        val p = prefs(context)
        val arr = JSONArray(p.getString(KEY_HISTORY, "[]"))
        val item = JSONObject().apply {
            put("start", startMs)
            put("end", endMs)
            put("durationMs", endMs - startMs)
            put("source", source)
        }
        val updated = JSONArray().put(item)
        for (i in 0 until minOf(arr.length(), 49)) {
            updated.put(arr.get(i))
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

    private lateinit var statusText: TextView
    private lateinit var historyText: TextView
    private lateinit var manualToggleBtn: Button
    private lateinit var serviceToggleBtn: Button
    private lateinit var noiseToggleBtn: Button

    @Volatile
    private var isNoisePlaying = false
    private var noiseThread: Thread? = null

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val root = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 64, 40, 64)
        }

        val title = TextView(this).apply {
            text = "HyperSleep"
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, 24)
        }

        statusText = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.LTGRAY)
            setPadding(24, 24, 24, 24)
            setBackgroundColor(Color.parseColor("#141414"))
        }

        manualToggleBtn = Button(this).apply {
            text = "Лечь спать (вручную)"
            setOnClickListener { toggleManualSleep() }
        }

        serviceToggleBtn = Button(this).apply {
            setOnClickListener { toggleAutoService() }
        }

        noiseToggleBtn = Button(this).apply {
            text = "Белый шум: Выкл"
            setOnClickListener { toggleWhiteNoise() }
        }

        val historyTitle = TextView(this).apply {
            text = "История сна"
            textSize = 20f
            setTextColor(Color.WHITE)
            setPadding(0, 32, 0, 12)
        }

        historyText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#CCCCCC"))
            setPadding(24, 24, 24, 24)
            setBackgroundColor(Color.parseColor("#141414"))
        }

        val spacer1 = TextView(this).apply { height = 20 }
        val spacer2 = TextView(this).apply { height = 20 }
        val spacer3 = TextView(this).apply { height = 20 }

        container.addView(title)
        container.addView(statusText)
        container.addView(spacer1)
        container.addView(manualToggleBtn)
        container.addView(spacer2)
        container.addView(serviceToggleBtn)
        container.addView(spacer3)
        container.addView(noiseToggleBtn)
        container.addView(historyTitle)
        container.addView(historyText)

        root.addView(container)
        setContentView(root)

        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    override fun onDestroy() {
        stopWhiteNoise()
        super.onDestroy()
    }

    private fun toggleManualSleep() {
        val prefs = SleepStorage.prefs(this)
        val now = System.currentTimeMillis()
        val manualStart = prefs.getLong("manual_sleep_start", 0L)
        if (manualStart == 0L) {
            prefs.edit().putLong("manual_sleep_start", now).apply()
        } else {
            prefs.edit().remove("manual_sleep_start").apply()
            SleepStorage.addSession(this, manualStart, now, "Вручную")
        }
        refreshUi()
    }

    private fun toggleAutoService() {
        val prefs = SleepStorage.prefs(this)
        val enabled = prefs.getBoolean("auto_enabled", false)
        val serviceIntent = Intent(this, ScreenSleepService::class.java)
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
        refreshUi()
    }

    private fun toggleWhiteNoise() {
        if (isNoisePlaying) {
            stopWhiteNoise()
        } else {
            startWhiteNoise()
        }
        refreshUi()
    }

    private fun startWhiteNoise() {
        if (isNoisePlaying) return
        isNoisePlaying = true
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
            while (isNoisePlaying) {
                for (i in buffer.indices) {
                    val sample = (Random.nextFloat() * 2f - 1f) * 0.25f
                    buffer[i] = (sample * Short.MAX_VALUE).toInt().toShort()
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

    private fun stopWhiteNoise() {
        isNoisePlaying = false
        noiseThread = null
    }

    private fun refreshUi() {
        val prefs = SleepStorage.prefs(this)
        val autoEnabled = prefs.getBoolean("auto_enabled", false)
        val manualStart = prefs.getLong("manual_sleep_start", 0L)
        val startHour = prefs.getInt("night_start_hour", 21)
        val endHour = prefs.getInt("night_end_hour", 12)
        val minSleepMin = prefs.getInt("min_sleep_min", 60)

        serviceToggleBtn.text = if (autoEnabled) {
            "Авто-сон по экрану: Вкл"
        } else {
            "Авто-сон по экрану: Выкл"
        }

        manualToggleBtn.text = if (manualStart > 0L) {
            "Проснуться (идёт сон с ${SleepStorage.formatTime(manualStart)})"
        } else {
            "Лечь спать (вручную)"
        }

        noiseToggleBtn.text = if (isNoisePlaying) {
            "Белый шум: Вкл (нажми для стопа)"
        } else {
            "Белый шум: Выкл"
        }

        val activeLine = when {
            manualStart > 0L -> "Ручной сон идёт с ${SleepStorage.formatDateTime(manualStart)}"
            autoEnabled -> "Авто-мониторинг ждёт ночную блокировку"
            else -> "Авто-мониторинг выключен"
        }

        statusText.text = """
            $activeLine
            Ночное окно: ${String.format(Locale.getDefault(), "%02d:00", startHour)} – ${String.format(Locale.getDefault(), "%02d:00", endHour)}
            Мин. длительность записи: $minSleepMin мин
        """.trimIndent()

        val list = SleepStorage.getHistory(this)
        if (list.isEmpty()) {
            historyText.text = "Записей пока нет. Сон запишется вручную или после утренней разблокировки."
        } else {
            historyText.text = list.take(15).joinToString("\n\n") { obj ->
                val s = obj.optLong("start")
                val e = obj.optLong("end")
                val dur = obj.optLong("durationMs")
                val src = obj.optString("source", "Авто")
                "• ${SleepStorage.formatDateTime(s)} → ${SleepStorage.formatTime(e)} (${SleepStorage.formatDuration(dur)}) [$src]"
            }
        }
    }
}
