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
import java.util.Calendar

class GoogleSleepReceiver : BroadcastReceiver() {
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
            val last = list.lastOrNull()
            if (last != null) {
                prefs.edit()
                    .putLong("google_last_ping", last.timestampMillis)
                    .putInt("google_last_conf", last.confidence)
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
                val segs = JSONArray().put(JSONObject().apply {
                    put("type", "sleep")
                    put("start", start)
                    put("end", end)
                })
                SleepStorage.upsertAutoSession(
                    context = context,
                    startMs = start,
                    endMs = end,
                    sleepMs = dur,
                    source = "Google Sleep API",
                    segments = segs
                )
            }
        }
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
    private const val MIN_AWAKE_MS = 5 * 60_000L
    private const val MAX_AWAKE_MS = 60 * 60_000L
    private const val MIN_SLEEP_BLOCK_MS = 25 * 60_000L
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
        val ev = UsageEvents.Event()

        while (usageEvents.hasNextEvent()) {
            usageEvents.getNextEvent(ev)
            when (ev.eventType) {
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                    if (offStart == -1L) offStart = ev.timeStamp
                }
                UsageEvents.Event.SCREEN_INTERACTIVE,
                UsageEvents.Event.KEYGUARD_HIDDEN,
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    if (offStart != -1L && ev.timeStamp > offStart) {
                        rawOff.add(Interval(offStart, ev.timeStamp))
                        offStart = -1L
                    }
                }
            }
        }

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (offStart != -1L && pm.isInteractive && now > offStart) {
            rawOff.add(Interval(offStart, now))
        }
        if (rawOff.isEmpty()) return 0

        // 1. Склеиваем короткие проверки телефона (<= 5 мин) в единый сон
        val merged = mutableListOf<Interval>()
        for (block in rawOff) {
            if (merged.isEmpty()) {
                merged.add(block)
            } else {
                val prev = merged.last()
                if (block.start - prev.end <= MIN_AWAKE_MS) {
                    merged[merged.lastIndex] = Interval(prev.start, maxOf(prev.end, block.end))
                } else {
                    merged.add(block)
                }
            }
        }

        // 2. Отсекаем короткие блокировки (например, телефон в кармане < 25 мин)
        val sleepBlocks = merged.filter { it.end - it.start >= MIN_SLEEP_BLOCK_MS }
        if (sleepBlocks.isEmpty()) return 0

        val prefs = SleepStorage.prefs(context)
        val startH = prefs.getInt("night_start_hour", 21)
        val endH = prefs.getInt("night_end_hour", 12)
        val minSleepMs = prefs.getInt("min_sleep_min", 60) * 60_000L
        val fallAsleepMs = prefs.getInt("fall_asleep_min", 10) * 60_000L

        // 3. Собираем ночные сессии с учётом пробуждений 5..60 мин
        val sessions = mutableListOf<MutableList<Interval>>()
        for (block in sleepBlocks) {
            val current = sessions.lastOrNull()
            if (current != null) {
                val prev = current.last()
                val gap = block.start - prev.end
                val canMerge = gap in 1..MAX_AWAKE_MS &&
                    SleepStorage.isWithinNightWindow(block.start, startH, endH) &&
                    (block.end - current.first().start) <= MAX_NIGHT_SPAN_MS
                if (canMerge) {
                    current.add(block)
                    continue
                }
            }
            if (SleepStorage.isWithinNightWindow(block.start, startH, endH)) {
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
