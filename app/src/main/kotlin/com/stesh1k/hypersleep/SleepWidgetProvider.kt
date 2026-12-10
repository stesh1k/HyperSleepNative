package com.stesh1k.hypersleep

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class SleepWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val appCtx = context.applicationContext
        updateAllWidgets(appCtx)
        PartnerSyncReceiver.scheduleNext(appCtx)

        val pendingResult = goAsync()
        thread(isDaemon = true) {
            try {
                PartnerSync.syncBothBlocking(appCtx)
                updateAllWidgets(appCtx)
            } catch (_: Exception) {
            } finally {
                try {
                    pendingResult.finish()
                } catch (_: Exception) {
                }
            }
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        PartnerSyncReceiver.scheduleNext(context.applicationContext)
    }

    companion object {
        fun updateAllWidgets(context: Context) {
            val appCtx = context.applicationContext
            val manager = AppWidgetManager.getInstance(appCtx)
            val ids = manager.getAppWidgetIds(ComponentName(appCtx, SleepWidgetProvider::class.java))
            if (ids.isEmpty()) return

            val info = PartnerSync.loadInfo(appCtx)
            val manualStart = SleepStorage.prefs(appCtx).getLong("manual_sleep_start", 0L)
            val latestSession = SleepStorage.loadSessions(appCtx).firstOrNull()

            val myStatus = when {
                manualStart > 0L -> "😴 Спит с ${formatTime(manualStart)}"
                latestSession != null -> {
                    val q = latestSession.quality.ifBlank { "" }
                    val dur = formatDur(latestSession.durationMs)
                    if (q.isNotEmpty()) "$dur • $q" else dur
                }
                else -> "Нет записей"
            }

            val partnerTitle = when {
                info.partnerName.isNotBlank() -> info.partnerName
                info.partnerCode.isNotBlank() -> info.partnerCode
                else -> "Партнёр"
            }

            val partnerStatus = when {
                info.partnerCode.isBlank() -> "Введи код в приложении"
                info.isSleeping -> {
                    if (info.sleepStartMs > 0L) "😴 Спит с ${formatTime(info.sleepStartMs)}"
                    else "😴 Сейчас спит"
                }
                info.lastDurationMs > 0L -> {
                    val dur = formatDur(info.lastDurationMs)
                    if (info.lastQuality.isNotBlank()) "$dur • ${info.lastQuality}" else dur
                }
                info.updatedAt > 0L -> "Онлайн • сна пока нет"
                else -> "Ожидание данных"
            }

            val updatedText = if (info.updatedAt > 0L) {
                "обн. ${formatTime(info.updatedAt)}"
            } else {
                "тап для входа"
            }

            val openIntent = Intent(appCtx, MainActivity::class.java)
            val pi = PendingIntent.getActivity(
                appCtx,
                8081,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val views = RemoteViews(appCtx.packageName, R.layout.widget_sleep).apply {
                setTextViewText(R.id.widget_my_name, info.myName)
                setTextViewText(R.id.widget_my_status, myStatus)
                setTextViewText(R.id.widget_partner_name, partnerTitle)
                setTextViewText(R.id.widget_partner_status, partnerStatus)
                setTextViewText(R.id.widget_updated, updatedText)
                setOnClickPendingIntent(R.id.widget_root, pi)
            }

            manager.updateAppWidget(ids, views)
        }

        private fun formatTime(ms: Long): String =
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

        private fun formatDur(ms: Long): String {
            val totalMin = (ms / 60_000L).coerceAtLeast(0L)
            return "${totalMin / 60}ч ${totalMin % 60}м"
        }
    }
}
