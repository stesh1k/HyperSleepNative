package com.stesh1k.hypersleep

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.SleepClassifyEvent
import com.google.android.gms.location.SleepSegmentEvent
import com.google.android.gms.location.SleepSegmentRequest
import org.json.JSONArray
import org.json.JSONObject

class GoogleSleepReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val settings = SleepStorage.loadSettings(context)
            if (settings.useGoogleTracking && GoogleSleepHelper.hasPermission(context)) {
                GoogleSleepHelper.subscribe(context) {}
            }
            return
        }

        val settings = SleepStorage.loadSettings(context)
        if (!settings.useGoogleTracking) return

        val minSleepMs = settings.minSleepMin * 60_000L
        var updated = false

        if (SleepSegmentEvent.hasEvents(intent)) {
            val events = SleepSegmentEvent.extractEvents(intent)
            for (event in events) {
                if (event.status == SleepSegmentEvent.STATUS_SUCCESSFUL) {
                    val startMs = event.startTimeMillis
                    val endMs = event.endTimeMillis
                    val durationMs = (endMs - startMs).coerceAtLeast(0L)
                    if (durationMs >= minSleepMs) {
                        val segs = JSONArray().put(JSONObject().apply {
                            put("type", "sleep")
                            put("start", startMs)
                            put("end", endMs)
                        })
                        if (SleepStorage.upsertAutoSession(
                                context = context,
                                startMs = startMs,
                                endMs = endMs,
                                sleepMs = durationMs,
                                source = "Google Sleep API",
                                segments = segs
                            )
                        ) {
                            updated = true
                        }
                    }
                }
            }
        }

        if (SleepClassifyEvent.hasEvents(intent)) {
            val last = SleepClassifyEvent.extractEvents(intent).lastOrNull()
            if (last != null) {
                SleepStorage.prefs(context).edit()
                    .putLong("google_last_ping", last.timestampMillis)
                    .putInt("google_last_conf", last.confidence)
                    .apply()
            }
        }

        if (updated) {
            SleepWidgetProvider.updateAllWidgets(context)
            PartnerSync.pushMyStatus(context)
        }
    }
}

object GoogleSleepHelper {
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

    fun subscribe(context: Context, onResult: (Boolean) -> Unit) {
        if (!hasPermission(context)) {
            onResult(false)
            return
        }
        ActivityRecognition.getClient(context)
            .requestSleepSegmentUpdates(
                pendingIntent(context),
                SleepSegmentRequest.getDefaultSleepSegmentRequest()
            )
            .addOnSuccessListener {
                SleepStorage.prefs(context).edit().putBoolean("google_subscribed", true).apply()
                onResult(true)
            }
            .addOnFailureListener {
                SleepStorage.prefs(context).edit().putBoolean("google_subscribed", false).apply()
                onResult(false)
            }
    }

    fun unsubscribe(context: Context) {
        try {
            ActivityRecognition.getClient(context).removeSleepSegmentUpdates(pendingIntent(context))
        } catch (_: Exception) {
        }
        SleepStorage.prefs(context).edit().putBoolean("google_subscribed", false).apply()
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, GoogleSleepReceiver::class.java)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        return PendingIntent.getBroadcast(context, 4041, intent, flags)
    }
}
