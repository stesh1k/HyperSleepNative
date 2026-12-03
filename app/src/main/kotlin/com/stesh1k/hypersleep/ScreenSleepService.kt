package com.stesh1k.hypersleep

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.util.Calendar

class ScreenSleepService : Service() {

    companion object {
        const val CHANNEL_ID = "hypersleep_tracking_channel"
        const val NOTIFICATION_ID = 101
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> handleScreenOff(context)
                Intent.ACTION_USER_PRESENT -> handleUserPresent(context)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = buildNotification("Авто-отслеживание сна активно")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleScreenOff(context: Context) {
        val prefs = SleepStorage.prefs(context)
        if (!prefs.getBoolean("auto_enabled", true)) return

        val now = System.currentTimeMillis()
        val startHour = prefs.getInt("night_start_hour", 21)
        val endHour = prefs.getInt("night_end_hour", 12)

        if (isWithinNightWindow(now, startHour, endHour) && prefs.getLong("last_screen_off", 0L) == 0L) {
            prefs.edit().putLong("last_screen_off", now).apply()
            updateNotification("Экран заблокирован в ${SleepStorage.formatTime(now)}")
        }
    }

    private fun handleUserPresent(context: Context) {
        val prefs = SleepStorage.prefs(context)
        if (!prefs.getBoolean("auto_enabled", true)) return

        val lockTime = prefs.getLong("last_screen_off", 0L)
        if (lockTime == 0L) return

        val now = System.currentTimeMillis()
        prefs.edit().remove("last_screen_off").apply()

        val duration = now - lockTime
        val minSleepMs = prefs.getInt("min_sleep_min", 60) * 60_000L

        if (duration >= minSleepMs) {
            SleepStorage.addSession(context, lockTime, now, "Авто (экран)")
            updateNotification("Сон сохранён: ${SleepStorage.formatDuration(duration)}")
        } else {
            updateNotification("Авто-отслеживание сна активно")
        }
    }

    private fun isWithinNightWindow(timestamp: Long, startHour: Int, endHour: Int): Boolean {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return if (startHour <= endHour) {
            hour in startHour..endHour
        } else {
            hour >= startHour || hour <= endHour
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Отслеживание сна HyperSleep",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Фоновый контроль блокировки и разблокировки экрана"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("HyperSleep")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }
}
