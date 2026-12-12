package com.stesh1k.hypersleep

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

object UsageSleepAnalyzer {
    private const val LOOKBACK_MS = 72 * 3_600_000L
    private const val MIN_AWAKE_MS = 2 * 60_000L
    private const val MAX_AWAKE_MS = 50 * 60_000L
    private const val MIN_FIRST_SLEEP_MS = 40 * 60_000L
    private const val MIN_NEXT_SLEEP_MS = 10 * 60_000L
    private const val MAX_NIGHT_SPAN_MS = 14 * 3_600_000L
    private const val POST_WAKE_COOLDOWN_MS = 6 * 3_600_000L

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

    private fun canStartNightSleep(timestamp: Long, startH: Int, endH: Int): Boolean {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val latestBedtimeHour = minOf(endH, 10)
        return if (startH > latestBedtimeHour) {
            hour >= startH || hour < latestBedtimeHour
        } else {
            hour in startH until latestBedtimeHour
        }
    }

    private fun isBeforeMorningEnd(timestamp: Long, startH: Int, endH: Int): Boolean {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return if (startH > endH) {
            hour >= startH || hour < endH
        } else {
            hour in startH until endH
        }
    }

    private fun totalSleepMs(group: List<Interval>): Long =
        group.sumOf { (it.end - it.start).coerceAtLeast(0L) }

    fun syncRecentSleep(context: Context): Int {
        if (!hasPermission(context)) return 0

        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return 0
        val now = System.currentTimeMillis()
        val windowStart = now - LOOKBACK_MS
        val usageEvents = usm.queryEvents(windowStart, now) ?: return 0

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
                UsageEvents.Event.KEYGUARD_HIDDEN -> {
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
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    // Считаем пробуждением только если экран реально включался
                    if (offStart != -1L && screenOnStart > offStart) {
                        unlockedSinceOff = true
                        rawOff.add(Interval(offStart, screenOnStart))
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
                    isBeforeMorningEnd(block.start, startH, endH) &&
                    (block.end - current.first().start) <= MAX_NIGHT_SPAN_MS
                if (canMerge) {
                    current.add(block)
                    continue
                }
            }

            if ((block.end - block.start) >= MIN_FIRST_SLEEP_MS &&
                canStartNightSleep(block.start, startH, endH)
            ) {
                if (current != null) {
                    val prevSessionEnd = current.last().end
                    val cooledDown = (block.start - prevSessionEnd) >= POST_WAKE_COOLDOWN_MS
                    if (!cooledDown) {
                        // Если вечерняя пауза была короткой, а новый сон длиннее — заменяем её настоящим сном
                        val prevSleep = totalSleepMs(current)
                        val newSleep = block.end - block.start
                        if (prevSleep < minSleepMs || newSleep > prevSleep) {
                            sessions[sessions.lastIndex] = mutableListOf(block)
                        }
                        continue
                    }
                }
                sessions.add(mutableListOf(block))
            }
        }

        var syncedCount = 0
        for (group in sessions) {
            // Пропускаем обрезанные по левой границе 72-часового окна записи, чтобы не перезатирать старые полные ночи
            if (group.first().start - windowStart < 15 * 60_000L) continue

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
