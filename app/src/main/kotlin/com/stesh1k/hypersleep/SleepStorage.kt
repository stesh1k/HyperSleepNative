package com.stesh1k.hypersleep

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.abs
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
    val useUsageTracking: Boolean = true,
    val useGoogleTracking: Boolean = true,
    val nightStartHour: Int = 21,
    val nightEndHour: Int = 12,
    val minSleepMin: Int = 60,
    val fallAsleepMin: Int = 10,
    val sleepGoalHours: Float = 8.0f
)

data class CustomTrack(
    val uri: String,
    val name: String
)

object SleepStorage {
    private const val PREFS_NAME = "hypersleep_prefs"
    private const val KEY_HISTORY = "sleep_history"
    private const val KEY_DELETED = "deleted_spans"
    private const val KEY_TRACKS = "custom_tracks"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadSettings(context: Context): SleepSettings {
        val p = prefs(context)
        val legacyMode = p.getString("tracking_mode", null)
        val defaultUsage = legacyMode == null || legacyMode == "usage"
        val defaultGoogle = legacyMode == null || legacyMode == "google"
        return SleepSettings(
            useUsageTracking = p.getBoolean("use_usage_tracking", defaultUsage),
            useGoogleTracking = p.getBoolean("use_google_tracking", defaultGoogle),
            nightStartHour = p.getInt("night_start_hour", 21),
            nightEndHour = p.getInt("night_end_hour", 12),
            minSleepMin = p.getInt("min_sleep_min", 60),
            fallAsleepMin = p.getInt("fall_asleep_min", 10),
            sleepGoalHours = p.getFloat("sleep_goal_hours", 8.0f)
        )
    }

    fun saveSettings(context: Context, s: SleepSettings) {
        prefs(context).edit()
            .putBoolean("use_usage_tracking", s.useUsageTracking)
            .putBoolean("use_google_tracking", s.useGoogleTracking)
            .putInt("night_start_hour", s.nightStartHour.coerceIn(0, 23))
            .putInt("night_end_hour", s.nightEndHour.coerceIn(0, 23))
            .putInt("min_sleep_min", s.minSleepMin.coerceIn(15, 240))
            .putInt("fall_asleep_min", s.fallAsleepMin.coerceIn(0, 45))
            .putFloat("sleep_goal_hours", s.sleepGoalHours.coerceIn(4.0f, 12.0f))
            .apply()
    }

    @Synchronized
    fun loadSessions(context: Context): List<SleepSession> {
        return loadList(prefs(context)).map { obj ->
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
            if (segs.isEmpty()) segs.add(SleepSegment("sleep", start, end))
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

    @Synchronized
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
            it.optString("source") != "Вручную" &&
                it.optLong("start") <= endMs &&
                it.optLong("end") >= startMs
        }

        val old = if (idx != -1) list[idx] else null
        val isGoogle = source == "Google Sleep API"

        val uStart = if (!isGoogle) startMs else (old?.optLong("usageStart", 0L) ?: 0L)
        val uEnd = if (!isGoogle) endMs else (old?.optLong("usageEnd", 0L) ?: 0L)
        val uSegs = if (!isGoogle) segments else old?.optJSONArray("usageSegments")

        val gStart = if (isGoogle) startMs else (old?.optLong("googleStart", 0L) ?: 0L)
        val gEnd = if (isGoogle) endMs else (old?.optLong("googleEnd", 0L) ?: 0L)

        var finalStart = startMs
        var finalEnd = endMs
        var finalSleepMs = sleepMs
        var finalSource = source
        var finalSegs = segments

        if (uStart > 0L && gStart > 0L) {
            finalSource = "Гибрид (AI + Google)"
            val usageDur = (uEnd - uStart).coerceAtLeast(1L)
            val candStart = if (abs(uStart - gStart) <= 3 * 3_600_000L) maxOf(uStart, gStart) else uStart
            val candEnd = if (abs(uEnd - gEnd) <= 2 * 3_600_000L) minOf(uEnd, gEnd) else uEnd
            val candDur = candEnd - candStart

            // Не даём короткому сигналу Google Sleep обрезать реальный длинный сон
            if (candDur >= 30 * 60_000L && candDur >= (usageDur * 0.75).toLong()) {
                finalStart = candStart
                finalEnd = candEnd
            } else {
                finalStart = uStart
                finalEnd = uEnd
            }

            if (uSegs != null && uSegs.length() > 0) {
                val clipped = clipSegments(uSegs, finalStart, finalEnd)
                if (clipped.first.length() > 0 && clipped.second > 0L) {
                    finalSegs = clipped.first
                    finalSleepMs = clipped.second
                } else {
                    finalSegs = JSONArray().put(JSONObject().apply {
                        put("type", "sleep")
                        put("start", finalStart)
                        put("end", finalEnd)
                    })
                    finalSleepMs = finalEnd - finalStart
                }
            } else {
                finalSleepMs = finalEnd - finalStart
            }
        }

        val item = buildItem(p, finalStart, finalEnd, finalSleepMs, finalSource, "", finalSegs).apply {
            if (uStart > 0L) {
                put("usageStart", uStart)
                put("usageEnd", uEnd)
                if (uSegs != null) put("usageSegments", uSegs)
            }
            if (gStart > 0L) {
                put("googleStart", gStart)
                put("googleEnd", gEnd)
            }
        }

        if (old != null) {
            val same = old.optLong("start") == finalStart &&
                old.optLong("end") == finalEnd &&
                old.optLong("durationMs") == finalSleepMs &&
                old.optString("source") == finalSource &&
                (old.optJSONArray("segments")?.length() ?: 0) == finalSegs.length()
            if (same) return false
            list[idx] = item
        } else {
            list.add(item)
        }

        saveList(p, list)
        return true
    }

    private fun clipSegments(raw: JSONArray, boundStart: Long, boundEnd: Long): Pair<JSONArray, Long> {
        val out = JSONArray()
        var sleepTotal = 0L
        for (i in 0 until raw.length()) {
            val seg = raw.getJSONObject(i)
            val s = maxOf(seg.optLong("start"), boundStart)
            val e = minOf(seg.optLong("end"), boundEnd)
            if (e > s) {
                val type = seg.optString("type", "sleep")
                out.put(JSONObject().apply {
                    put("type", type)
                    put("start", s)
                    put("end", e)
                })
                if (type == "sleep") sleepTotal += (e - s)
            }
        }
        return out to sleepTotal
    }

    @Synchronized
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

    @Synchronized
    fun deleteSessionById(context: Context, id: Long) {
        val p = prefs(context)
        val list = loadList(p)
        val idx = list.indexOfFirst { it.optLong("id", it.optLong("start")) == id }
        if (idx == -1) return
        val removed = list.removeAt(idx)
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

    fun loadCustomTracks(context: Context): List<CustomTrack> {
        val raw = prefs(context).getString(KEY_TRACKS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<CustomTrack>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val uri = obj.optString("uri")
                val name = obj.optString("name")
                if (uri.isNotBlank() && name.isNotBlank()) list.add(CustomTrack(uri, name))
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addCustomTracks(context: Context, tracks: List<CustomTrack>) {
        if (tracks.isEmpty()) return
        val existing = loadCustomTracks(context).toMutableList()
        for (t in tracks) {
            if (existing.none { it.uri == t.uri }) existing.add(t)
        }
        saveCustomTracks(context, existing)
    }

    fun removeCustomTrack(context: Context, uri: String) {
        saveCustomTracks(context, loadCustomTracks(context).filterNot { it.uri == uri })
    }

    private fun saveCustomTracks(context: Context, tracks: List<CustomTrack>) {
        val arr = JSONArray()
        for (t in tracks) {
            arr.put(JSONObject().apply {
                put("uri", t.uri)
                put("name", t.name)
            })
        }
        prefs(context).edit().putString(KEY_TRACKS, arr.toString()).apply()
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
        val newDur = (endMs - startMs).coerceAtLeast(1L)
        val arr = JSONArray(p.getString(KEY_DELETED, "[]"))
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val dStart = obj.optLong("start")
            val dEnd = obj.optLong("end")
            val overlap = (minOf(endMs, dEnd) - maxOf(startMs, dStart)).coerceAtLeast(0L)
            // Блокируем только если это практически та же самая удалённая запись (>= 70% совпадения)
            if (overlap >= (newDur * 0.70).toLong()) return true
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
