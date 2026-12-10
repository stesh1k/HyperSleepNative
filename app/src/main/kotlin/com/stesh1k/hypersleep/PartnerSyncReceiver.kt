package com.stesh1k.hypersleep

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import kotlin.concurrent.thread

class PartnerSyncReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        scheduleNext(appCtx)

        val pendingResult = goAsync()
        thread(isDaemon = true) {
            try {
                val settings = SleepStorage.loadSettings(appCtx)
                if (settings.useUsageTracking && UsageSleepAnalyzer.hasPermission(appCtx)) {
                    UsageSleepAnalyzer.syncRecentSleep(appCtx)
                }
                PartnerSync.syncBothBlocking(appCtx)
                SleepWidgetProvider.updateAllWidgets(appCtx)
            } catch (_: Exception) {
            } finally {
                try {
                    pendingResult.finish()
                } catch (_: Exception) {
                }
            }
        }
    }

    companion object {
        const val ACTION_BACKGROUND_SYNC = "com.stesh1k.hypersleep.ACTION_BACKGROUND_SYNC"
        private const val INTERVAL_MS = 15 * 60_000L

        fun scheduleNext(context: Context) {
            val appCtx = context.applicationContext
            val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val intent = Intent(appCtx, PartnerSyncReceiver::class.java).apply {
                action = ACTION_BACKGROUND_SYNC
            }
            val pi = PendingIntent.getBroadcast(
                appCtx,
                9091,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val triggerAt = SystemClock.elapsedRealtime() + INTERVAL_MS
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        pi
                    )
                } else {
                    alarmManager.set(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        triggerAt,
                        pi
                    )
                }
            } catch (_: Exception) {
            }
        }
    }
}
