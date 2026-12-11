package com.stesh1k.hypersleep

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.random.Random

data class PartnerDaySleep(
    val label: String,
    val durationMs: Long
)

data class PartnerInfo(
    val myCode: String = "",
    val myName: String = "Я",
    val partnerCode: String = "",
    val partnerName: String = "",
    val isSleeping: Boolean = false,
    val sleepStartMs: Long = 0L,
    val lastDurationMs: Long = 0L,
    val lastQuality: String = "",
    val lastEndMs: Long = 0L,
    val updatedAt: Long = 0L,
    val partnerWeekly: List<PartnerDaySleep> = emptyList()
)

object PartnerSync {
    private const val WORKER_URL = "https://hypersleep-sync.krakenantolic.workers.dev"

    @Volatile
    var lastError: String = ""
        private set

    fun buildPairLink(code: String): String = "$WORKER_URL/join?code=${code.trim().uppercase()}"

    fun buildQrUrl(code: String): String {
        val data = URLEncoder.encode(buildPairLink(code), "UTF-8")
        return "https://api.qrserver.com/v1/create-qr-code/?size=360x360&margin=12&data=$data"
    }

    fun getOrCreateMyCode(context: Context): String {
        val p = SleepStorage.prefs(context)
        var code = p.getString("my_pair_code", "") ?: ""
        if (code.isBlank()) {
            code = "HS-${Random.nextInt(1000, 9999)}"
            p.edit().putString("my_pair_code", code).apply()
        }
        return code
    }

    fun loadInfo(context: Context): PartnerInfo {
        val p = SleepStorage.prefs(context)
        return PartnerInfo(
            myCode = getOrCreateMyCode(context),
            myName = p.getString("my_pair_name", "Я") ?: "Я",
            partnerCode = p.getString("partner_pair_code", "") ?: "",
            partnerName = p.getString("partner_name", "") ?: "",
            isSleeping = p.getBoolean("partner_is_sleeping", false),
            sleepStartMs = p.getLong("partner_sleep_start", 0L),
            lastDurationMs = p.getLong("partner_last_duration", 0L),
            lastQuality = p.getString("partner_last_quality", "") ?: "",
            lastEndMs = p.getLong("partner_last_end", 0L),
            updatedAt = p.getLong("partner_updated_at", 0L),
            partnerWeekly = parseWeekly(p.getString("partner_weekly_json", "[]") ?: "[]")
        )
    }

    fun savePairing(context: Context, myName: String, partnerCode: String) {
        val cleanName = myName.trim().ifBlank { "Я" }
        val cleanPartner = partnerCode.trim().uppercase()
        SleepStorage.prefs(context).edit()
            .putString("my_pair_name", cleanName)
            .putString("partner_pair_code", cleanPartner)
            .apply()
        if (cleanPartner.isBlank()) clearPartnerCache(context)
    }

    fun clearPartnerCache(context: Context) {
        SleepStorage.prefs(context).edit()
            .remove("partner_name")
            .remove("partner_is_sleeping")
            .remove("partner_sleep_start")
            .remove("partner_last_duration")
            .remove("partner_last_quality")
            .remove("partner_last_end")
            .remove("partner_updated_at")
            .remove("partner_weekly_json")
            .apply()
    }

    fun syncBothBlocking(context: Context): Boolean {
        val appCtx = context.applicationContext
        val pushErr = pushMyStatusSync(appCtx)
        return fetchPartnerStatusSync(appCtx, pushErr)
    }

    fun syncBoth(context: Context, onComplete: ((Boolean) -> Unit)? = null) {
        val appCtx = context.applicationContext
        thread(isDaemon = true) {
            val ok = syncBothBlocking(appCtx)
            onComplete?.invoke(ok)
        }
    }

    fun pushMyStatus(context: Context) {
        val appCtx = context.applicationContext
        thread(isDaemon = true) { pushMyStatusSync(appCtx) }
    }

    private fun pushMyStatusSync(context: Context): String {
        return try {
            val p = SleepStorage.prefs(context)
            val myCode = getOrCreateMyCode(context)
            val myName = p.getString("my_pair_name", "Я") ?: "Я"
            val manualStart = p.getLong("manual_sleep_start", 0L)
            val sessions = SleepStorage.loadSessions(context)
            val latest = sessions.firstOrNull()

            val dayFmt = SimpleDateFormat("EE", Locale("ru"))
            val weeklyArr = JSONArray()
            sessions.take(7).reversed().forEach { s ->
                val dayLabel = dayFmt.format(Date(s.end)).replace(".", "").take(2).uppercase()
                weeklyArr.put(JSONObject().apply {
                    put("label", dayLabel)
                    put("durationMs", s.durationMs)
                })
            }

            val payload = JSONObject().apply {
                put("code", myCode)
                put("name", myName)
                put("isSleeping", manualStart > 0L)
                put("sleepStartMs", manualStart)
                put("lastDurationMs", latest?.durationMs ?: 0L)
                put("lastQuality", latest?.quality ?: "")
                put("lastEndMs", latest?.end ?: 0L)
                put("updatedAt", System.currentTimeMillis())
                put("weekly", weeklyArr)
            }.toString()

            val conn = (URL("$WORKER_URL/push").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            conn.disconnect()
            when {
                code in 200..299 -> ""
                code >= 500 -> "Ошибка сервера ($code) — проверь привязку SLEEP_KV"
                else -> "Ошибка отправки ($code)"
            }
        } catch (_: Exception) {
            "Нет связи с сервером — проверь интернет или VPN"
        }
    }

    private fun fetchPartnerStatusSync(context: Context, pushError: String): Boolean {
        val p = SleepStorage.prefs(context)
        val partnerCode = (p.getString("partner_pair_code", "") ?: "").trim()
        if (partnerCode.isBlank()) {
            lastError = ""
            return false
        }

        return try {
            val encoded = URLEncoder.encode(partnerCode, "UTF-8")
            val conn = (URL("$WORKER_URL/partner?code=$encoded").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
            }
            val code = conn.responseCode
            if (code == 200) {
                val raw = conn.inputStream.bufferedReader(Charsets.UTF_8).readText()
                conn.disconnect()
                val obj = JSONObject(raw)
                val weeklyStr = obj.optJSONArray("weekly")?.toString() ?: "[]"
                p.edit()
                    .putString("partner_name", obj.optString("name", partnerCode))
                    .putBoolean("partner_is_sleeping", obj.optBoolean("isSleeping", false))
                    .putLong("partner_sleep_start", obj.optLong("sleepStartMs", 0L))
                    .putLong("partner_last_duration", obj.optLong("lastDurationMs", 0L))
                    .putString("partner_last_quality", obj.optString("lastQuality", ""))
                    .putLong("partner_last_end", obj.optLong("lastEndMs", 0L))
                    .putLong("partner_updated_at", obj.optLong("updatedAt", System.currentTimeMillis()))
                    .putString("partner_weekly_json", weeklyStr)
                    .apply()
                lastError = ""
                true
            } else {
                conn.disconnect()
                lastError = when {
                    code == 404 -> "Код $partnerCode не найден — партнёр ещё не отправил данные (проверь VPN у партнёра)"
                    code >= 500 -> "Ошибка сервера ($code) — проверь привязку SLEEP_KV"
                    pushError.isNotBlank() -> pushError
                    else -> "Ошибка сервера ($code)"
                }
                false
            }
        } catch (_: Exception) {
            lastError = pushError.ifBlank { "Нет связи с сервером — проверь интернет или VPN" }
            false
        }
    }

    private fun parseWeekly(raw: String): List<PartnerDaySleep> {
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<PartnerDaySleep>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    PartnerDaySleep(
                        label = obj.optString("label", ""),
                        durationMs = obj.optLong("durationMs", 0L)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }
}
