package com.stesh1k.hypersleep

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.SleepClassifyEvent
import com.google.android.gms.location.SleepSegmentEvent
import com.google.android.gms.location.SleepSegmentRequest
import org.json.JSONArray
import org.json.JSONObject

class GoogleSleepReceiver : BroadcastReceiver() {

    private data class ClassifyPoint(val ts: Long, val conf: Int, val motion: Int)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val mode = SleepStorage.prefs(context).getString("tracking_mode", "usage")
            if (mode == "google" && GoogleSleepHelper.hasPermission(context)) {
                GoogleSleepHelper.subscribe(context)
            }
            return
        }

        val prefs = SleepStorage.prefs(context)
        if (SleepClassifyEvent.hasEvents(intent)) {
            val list = SleepClassifyEvent.extractEvents(intent)
            if (list.isNotEmpty()) {
                val last = list.last()
                val existing = JSONArray(prefs.getString("google_classify_log", "[]"))
                val cutoff = System.currentTimeMillis() - 36 * 3_600_000L
                val updated = JSONArray()
                for (i in 0 until existing.length()) {
                    val obj = existing.getJSONObject(i)
                    if (obj.optLong("ts") >= cutoff) updated.put(obj)
                }
                for (ev in list) {
                    updated.put(JSONObject().apply {
                        put("ts", ev.timestampMillis)
                        put("conf", ev.confidence)
                        put("motion", ev.motion)
                    })
                }
                prefs.edit()
                    .putLong("google_last_ping", last.timestampMillis)
                    .putInt("google_last_conf", last.confidence)
                    .putString("google_classify_log", updated.toString())
                    .apply()
            }
        }

        if (SleepSegmentEvent.hasEvents(intent)) {
            val minSleepMs = prefs.getInt("min_sleep_min", 60) * 60_000L
            val events = SleepSegmentEvent.extractEvents(intent)
            for (ev in events) {
                if (ev.status != SleepSegmentEvent.STATUS_SUCCESSFUL) continue
                val start = ev.startTimeMillis
                val end = ev.endTimeMillis
                val dur = end - start
                if (dur < minSleepMs || dur > 16 * 3_600_000L) continue

                val (segs, netSleepMs) = buildSegmentsFromClassify(
                    prefs.getString("google_classify_log", "[]") ?: "[]",
                    start,
                    end
                )
                SleepStorage.upsertAutoSession(
                    context = context,
                    startMs = start,
                    endMs = end,
                    sleepMs = if (netSleepMs >= minSleepMs) netSleepMs else dur,
                    source = "Google Sleep API",
                    segments = segs
                )
            }
        }
    }

    private fun buildSegmentsFromClassify(
        rawLog: String,
        start: Long,
        end: Long
    ): Pair<JSONArray, Long> {
        val arr = JSONArray(rawLog)
        val pts = mutableListOf<ClassifyPoint>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val ts = o.optLong("ts")
            if (ts in start..end) {
                pts.add(ClassifyPoint(ts, o.optInt("conf", 80), o.optInt("motion", 1)))
            }
        }
        pts.sortBy { it.ts }

        if (pts.size < 2) {
            val single = JSONArray().put(JSONObject().apply {
                put("type", "sleep")
                put("start", start)
                put("end", end)
            })
            return Pair(single, end - start)
        }

        data class Bucket(val type: String, val start: Long, val end: Long)
        val rawBuckets = mutableListOf<Bucket>()
        for (i in pts.indices) {
            val bStart = if (i == 0) start else (pts[i - 1].ts + pts[i].ts) / 2L
            val bEnd = if (i == pts.lastIndex) end else (pts[i].ts + pts[i + 1].ts) / 2L
            if (bEnd <= bStart) continue
            val isAwake = pts[i].conf < 45 || (pts[i].conf < 60 && pts[i].motion >= 4)
            val type = if (isAwake) "awake" else "sleep"
            val prev = rawBuckets.lastOrNull()
            if (prev != null && prev.type == type) {
                rawBuckets[rawBuckets.lastIndex] = Bucket(type, prev.start, bEnd)
            } else {
                rawBuckets.add(Bucket(type, bStart, bEnd))
            }
        }

        val segs = JSONArray()
        var sleepMs = 0L
        for (b in rawBuckets) {
            segs.put(JSONObject().apply {
                put("type", b.type)
                put("start", b.start)
                put("end", b.end)
            })
            if (b.type == "sleep") sleepMs += (b.end - b.start)
        }
        return Pair(segs, if (sleepMs > 0L) sleepMs else (end - start))
    }
}

object GoogleSleepHelper {
    private const val REQ_CODE = 7711

    fun hasPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACTIVITY_RECOGNITION
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, GoogleSleepReceiver::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(context, REQ_CODE, intent, flags)
    }

    @SuppressLint("MissingPermission")
    fun subscribe(context: Context, onResult: ((Boolean) -> Unit)? = null) {
        if (!hasPermission(context)) {
            onResult?.invoke(false)
            return
        }
        ActivityRecognition.getClient(context)
            .requestSleepSegmentUpdates(
                pendingIntent(context),
                SleepSegmentRequest.getDefaultSleepSegmentRequest()
            )
            .addOnSuccessListener {
                SleepStorage.prefs(context).edit().putBoolean("google_subscribed", true).apply()
                onResult?.invoke(true)
            }
            .addOnFailureListener {
                SleepStorage.prefs(context).edit().putBoolean("google_subscribed", false).apply()
                onResult?.invoke(false)
            }
    }

    fun unsubscribe(context: Context) {
        try {
            ActivityRecognition.getClient(context).removeSleepSegmentUpdates(pendingIntent(context))
        } catch (_: Exception) {
        }
        SleepStorage.prefs(context).edit().putBoolean("google_subscribed", false).apply()
    }
}
object UsageSleepAnalyzer {
    private const val LOOKBACK_MS = 36 * 3_600_000L
    private const val MIN_AWAKE_MS = 2 * 60_000L
    private const val MAX_AWAKE_MS = 75 * 60_000L
    private const val MIN_FIRST_SLEEP_MS = 25 * 60_000L
    private const val MIN_NEXT_SLEEP_MS = 10 * 60_000L
    private const val MAX_NIGHT_SPAN_MS = 16 * 3_600_000L

    private data class Interval(val start: Long, val end: Long)

    fun hasPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun syncRecentSleep(context: Context): Int {
        if (!hasPermission(context)) return 0

        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return 0
        val now = System.currentTimeMillis()
        val usageEvents = usm.queryEvents(now - LOOKBACK_MS, now) ?: return 0

        val rawOff = mutableListOf<Interval>()
        var offStart = -1L
        var screenOnStart = -1L
        var unlockedSinceOff = false
        val ev = UsageEvents.Event()

        while (usageEvents.hasNextEvent()) {
            usageEvents.getNextEvent(ev)
            when (ev.eventType) {
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                    if (offStart == -1L) {
                        offStart = ev.timeStamp
                    } else if (screenOnStart > offStart) {
                        val awakeDur = ev.timeStamp - screenOnStart
                        if (unlockedSinceOff || awakeDur >= 90_000L) {
                            rawOff.add(Interval(offStart, screenOnStart))
                            offStart = ev.timeStamp
                        }
                    }
                    screenOnStart = -1L
                    unlockedSinceOff = false
                }
                UsageEvents.Event.SCREEN_INTERACTIVE -> {
                    if (offStart != -1L && screenOnStart == -1L) {
                        screenOnStart = ev.timeStamp
                    }
                }
                UsageEvents.Event.KEYGUARD_HIDDEN,
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    if (offStart != -1L) {
                        unlockedSinceOff = true
                        val wakeTs = if (screenOnStart > offStart) screenOnStart else ev.timeStamp
                        if (wakeTs > offStart) {
                            rawOff.add(Interval(offStart, wakeTs))
                        }
                        offStart = -1L
                        screenOnStart = -1L
                        unlockedSinceOff = false
                    }
                }
            }
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (offStart != -1L && pm.isInteractive) {
            val wakeTs = if (screenOnStart > offStart) screenOnStart else now
            if ((unlockedSinceOff || (now - wakeTs) >= 60_000L) && wakeTs > offStart) {
                rawOff.add(Interval(offStart, wakeTs))
            }
        }
        if (rawOff.isEmpty()) return 0

        val merged = mutableListOf<Interval>()
        for (block in rawOff) {
            if (merged.isEmpty()) {
                merged.add(block)
            } else {
                val prev = merged.last()
                if (block.start - prev.end < MIN_AWAKE_MS) {
                    merged[merged.lastIndex] = Interval(prev.start, maxOf(prev.end, block.end))
                } else {
                    merged.add(block)
                }
            }
        }

        val sleepBlocks = merged.filter { it.end - it.start >= MIN_NEXT_SLEEP_MS }
        if (sleepBlocks.isEmpty()) return 0

        val prefs = SleepStorage.prefs(context)
        val startH = prefs.getInt("night_start_hour", 21)
        val endH = prefs.getInt("night_end_hour", 12)
        val minSleepMs = prefs.getInt("min_sleep_min", 60) * 60_000L
        val fallAsleepMs = prefs.getInt("fall_asleep_min", 10) * 60_000L

        val sessions = mutableListOf<MutableList<Interval>>()
        for (block in sleepBlocks) {
            val current = sessions.lastOrNull()
            if (current != null) {
                val prev = current.last()
                val gap = block.start - prev.end
                val canMerge = gap in MIN_AWAKE_MS..MAX_AWAKE_MS &&
                    (block.end - current.first().start) <= MAX_NIGHT_SPAN_MS
                if (canMerge) {
                    current.add(block)
                    continue
                }
            }
            if ((block.end - block.start) >= MIN_FIRST_SLEEP_MS &&
                SleepStorage.isWithinNightWindow(block.start, startH, endH)
            ) {
                sessions.add(mutableListOf(block))
            }
        }

        var syncedCount = 0
        for (group in sessions) {
            val segs = JSONArray()
            var sleepMs = 0L
            var sessionStart = group.first().start
            val sessionEnd = group.last().end

            if (sessionEnd - sessionStart > MAX_NIGHT_SPAN_MS) continue

            for (i in group.indices) {
                var bStart = group[i].start
                val bEnd = group[i].end
                if (i == 0 && fallAsleepMs > 0L && (bEnd - bStart) > fallAsleepMs + 5 * 60_000L) {
                    bStart += fallAsleepMs
                    sessionStart = bStart
                }
                if (i > 0) {
                    val prevEnd = group[i - 1].end
                    if (bStart > prevEnd) {
                        segs.put(JSONObject().apply {
                            put("type", "awake")
                            put("start", prevEnd)
                            put("end", bStart)
                        })
                    }
                }
                segs.put(JSONObject().apply {
                    put("type", "sleep")
                    put("start", bStart)
                    put("end", bEnd)
                })
                sleepMs += (bEnd - bStart).coerceAtLeast(0L)
            }

            if (sleepMs >= minSleepMs && sessionEnd > sessionStart) {
                if (SleepStorage.upsertAutoSession(
                        context = context,
                        startMs = sessionStart,
                        endMs = sessionEnd,
                        sleepMs = sleepMs,
                        source = "Данные об использовании",
                        segments = segs
                    )
                ) {
                    syncedCount++
                }
            }
        }
        return syncedCount
    }
}
