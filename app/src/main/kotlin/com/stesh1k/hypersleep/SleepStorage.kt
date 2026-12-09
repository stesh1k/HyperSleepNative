package com.stesh1k.hypersleep

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.random.Random

data class SleepSegment(
    val type: String,
    val start: Long,
    val end: Long
)

data class SleepSession(
    val id: Long,
    val start: Long,
    val end: Long,
    val durationMs: Long,
    val source: String,
    val quality: String,
    val segments: List<SleepSegment>
)

data class SleepSettings(
    val trackingMode: String = "usage",
    val nightStartHour: Int = 21,
    val nightEndHour: Int = 12,
    val minSleepMin: Int = 60,
    val fallAsleepMin: Int = 10,
    val sleepGoalHours: Float = 8.0f
)

object SleepStorage {
    private const val PREFS_NAME = "hypersleep_prefs"
    private const val KEY_HISTORY = "sleep_history"
    private const val KEY_DELETED = "deleted_spans"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadSettings(context: Context): SleepSettings {
        val p = prefs(context)
        return SleepSettings(
            trackingMode = p.getString("tracking_mode", "usage") ?: "usage",
            nightStartHour = p.getInt("night_start_hour", 21),
            nightEndHour = p.getInt("night_end_hour", 12),
            minSleepMin = p.getInt("min_sleep_min", 60),
            fallAsleepMin = p.getInt("fall_asleep_min", 10),
            sleepGoalHours = p.getFloat("sleep_goal_hours", 8.0f)
        )
    }

    fun saveSettings(context: Context, s: SleepSettings) {
        prefs(context).edit()
            .putString("tracking_mode", s.trackingMode)
            .putInt("night_start_hour", s.nightStartHour.coerceIn(0, 23))
            .putInt("night_end_hour", s.nightEndHour.coerceIn(0, 23))
            .putInt("min_sleep_min", s.minSleepMin.coerceIn(15, 240))
            .putInt("fall_asleep_min", s.fallAsleepMin.coerceIn(0, 45))
            .putFloat("sleep_goal_hours", s.sleepGoalHours.coerceIn(4.0f, 12.0f))
            .apply()
    }

    fun loadSessions(context: Context): List<SleepSession> {
        val list = loadList(prefs(context))
        return list.map { obj ->
            val segArr = obj.optJSONArray("segments")
            val segs = mutableListOf<SleepSegment>()
            if (segArr != null) {
                for (i in 0 until segArr.length()) {
                    val so = segArr.getJSONObject(i)
                    segs.add(
                        SleepSegment(
                            type = so.optString("type", "sleep"),
                            start = so.optLong("start"),
                            end = so.optLong("end")
                        )
                    )
                }
            }
            val start = obj.optLong("start")
            val end = obj.optLong("end")
            if (segs.isEmpty()) {
                segs.add(SleepSegment("sleep", start, end))
            }
            SleepSession(
                id = obj.optLong("id", start),
                start = start,
                end = end,
                durationMs = obj.optLong("durationMs", end - start),
                source = obj.optString("source", "Авто"),
                quality = obj.optString("quality", "Нормально"),
                segments = segs
            )
        }
    }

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
