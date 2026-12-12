package com.stesh1k.hypersleep

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    private var uiState by mutableStateOf(HyperSleepUiState())
    private val snackbarHostState = SnackbarHostState()
    private var partnerPollJob: Job? = null
    private var onboardingStep = 0

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            NoisePlayer.refreshNotification(this)
        } else if (onboardingStep == 0) {
            showMessage("Разреши уведомления в настройках, чтобы управлять плеером из шторки")
        }
        if (onboardingStep == 1) {
            continueOnboarding(2)
        }
    }

    private val activityRecPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            GoogleSleepHelper.subscribe(this) { ok ->
                runOnUiThread {
                    refreshState(updateWidget = false)
                    if (onboardingStep == 0) {
                        showMessage(if (ok) "Google Sleep API подключён" else "Сервисы Google недоступны")
                    }
                }
            }
        } else {
            refreshState(updateWidget = false)
            if (onboardingStep == 0) {
                showMessage("Доступ не выдан — можно включить в настройках")
            }
        }
        if (onboardingStep == 2) {
            continueOnboarding(3)
        }
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(SleepStorage.exportBackupJson(this).toByteArray(Charsets.UTF_8))
                }
                showMessage("Резервная копия сохранена")
            } catch (_: Exception) {
                showMessage("Ошибка сохранения файла")
            }
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
                if (SleepStorage.importBackupJson(this, raw)) {
                    refreshState(updateWidget = true)
                    showMessage("История сна восстановлена")
                } else {
                    showMessage("Неверный формат файла")
                }
            } catch (_: Exception) {
                showMessage("Не удалось прочитать файл")
            }
        }
    }

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            val added = uris.map { uri ->
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }
                CustomTrack(uri = uri.toString(), name = resolveTrackName(uri))
            }
            SleepStorage.addCustomTracks(this, added)
            refreshState(updateWidget = false)
            showMessage("Добавлено треков: ${added.size}")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.parseColor("#0A0A0D")

        PartnerSyncReceiver.scheduleNext(this)
        NoisePlayer.onStateChanged = { runOnUiThread { refreshAudioOnly() } }
        NoisePlayer.onProgressChanged = { runOnUiThread { refreshAudioProgressOnly() } }
        NoisePlayer.onError = { msg -> runOnUiThread { showMessage(msg) } }
        refreshState(updateWidget = true)

        val actions = HyperSleepActions(
            onToggleUsageTracking = { enabled -> setUsageTracking(enabled) },
            onToggleGoogleTracking = { enabled -> setGoogleTracking(enabled) },
            onDisableAllTracking = { disableAllTracking() },
            onRequestUsagePermission = { requestUsagePermission() },
            onRequestGooglePermission = { requestGooglePermission() },
            onOpenAppDetails = { openAppDetailsSettings() },
            onRequestBatteryUnrestricted = { requestIgnoreBatteryOptimizationsPopup() },
            onSyncNow = { syncNow() },
            onToggleManualSleep = { toggleManualSleep() },
            onUpdateSettings = { updated ->
                SleepStorage.saveSettings(this, updated)
                refreshState(updateWidget = false)
            },
            onAddManualEntry = { startMs, endMs, quality ->
                SleepStorage.addSessionWithQuality(this, startMs, endMs, "Вручную", quality)
                refreshState(updateWidget = true)
                syncPartnerInBackground(showToast = false)
                showMessage("Запись добавлена")
            },
            onDeleteEntry = { sessionId ->
                SleepStorage.deleteSessionById(this, sessionId)
                refreshState(updateWidget = true)
                syncPartnerInBackground(showToast = false)
                showMessage("Запись удалена")
            },
            onSetAlarm = { hour, minute -> setSystemAlarm(hour, minute) },
            onToggleNoise = { mode, timerMin ->
                NoisePlayer.toggleOrStart(this, mode, timerMin)
                if (NoisePlayer.mode != "off") ensureNotificationPermission()
                refreshAudioOnly()
            },
            onChangeNoiseTimer = { timerMin ->
                NoisePlayer.updateTimer(timerMin)
                refreshAudioOnly()
            },
            onChangeNoiseVolume = { percent ->
                NoisePlayer.updateVolume(percent)
                refreshAudioOnly()
            },
            onSeekNoise = { posMs ->
                NoisePlayer.seekTo(posMs)
                refreshAudioProgressOnly()
            },
            onSeekNoiseBy = { deltaMs ->
                NoisePlayer.seekBy(deltaMs)
                refreshAudioProgressOnly()
            },
            onTogglePauseNoise = {
                NoisePlayer.togglePause()
                refreshAudioOnly()
            },
            onSkipNextNoise = {
                NoisePlayer.skipNext()
                refreshAudioOnly()
            },
            onSkipPrevNoise = {
                NoisePlayer.skipPrevious()
                refreshAudioOnly()
            },
            onAddCustomTrack = { pickAudioLauncher.launch(arrayOf("audio/*")) },
            onDeleteCustomTrack = { uri ->
                if (NoisePlayer.mode == "custom:$uri") NoisePlayer.stop()
                SleepStorage.removeCustomTrack(this, uri)
                refreshState(updateWidget = false)
            },
            onExportBackup = {
                val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
                exportBackupLauncher.launch("Restly_backup_$stamp.json")
            },
            onImportBackup = { importBackupLauncher.launch(arrayOf("application/json", "*/*")) },
            onSavePartner = { myName, partnerCode ->
                PartnerSync.savePairing(this, myName, partnerCode)
                refreshState(updateWidget = true)
                syncPartnerInBackground(showToast = partnerCode.isNotBlank())
            },
            onSyncPartner = { syncPartnerInBackground(showToast = true) },
            onSharePartnerLink = { shareMyPartnerLink() }
        )

        setContent {
            HyperSleepApp(
                state = uiState,
                snackbarHostState = snackbarHostState,
                actions = actions
            )
        }

        handleDeepLink(intent)
        startInitialPermissionsFlow()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        val uri = intent?.data ?: return
        val isCustom = uri.scheme == "restly" && uri.host == "pair"
        val isHttps = uri.scheme == "https" &&
            uri.host == "hypersleep-sync.krakenantolic.workers.dev" &&
            uri.path?.startsWith("/join") == true
        if (isCustom || isHttps) {
            val code = uri.getQueryParameter("code")?.trim()?.uppercase() ?: ""
            if (code.isNotBlank()) {
                val myInfo = PartnerSync.loadInfo(this)
                if (code == myInfo.myCode.trim().uppercase()) {
                    showMessage("Это твой собственный код")
                    return
                }
                PartnerSync.savePairing(this, myInfo.myName, code)
                refreshState(updateWidget = true)
                syncPartnerInBackground(showToast = true)
                showMessage("Партнёр $code привязан!")
            }
        }
    }

    private fun shareMyPartnerLink() {
        val info = PartnerSync.loadInfo(this)
        val link = PartnerSync.buildPairLink(info.myCode)
        val text = "Присоединяйся ко мне в Restly!\nМой код: ${info.myCode}\nСсылка для привязки: $link"
        try {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            startActivity(Intent.createChooser(sendIntent, "Поделиться кодом Restly"))
        } catch (_: Exception) {
            showMessage("Не удалось открыть меню отправки")
        }
    }

    override fun onResume() {
        super.onResume()
        PartnerSyncReceiver.scheduleNext(this)
        val settings = SleepStorage.loadSettings(this)
        if (settings.useUsageTracking && UsageSleepAnalyzer.hasPermission(this)) {
            syncUsageInBackground(showToast = false)
        }
        if (settings.useGoogleTracking && GoogleSleepHelper.hasPermission(this)) {
            val prefs = SleepStorage.prefs(this)
            if (!prefs.getBoolean("google_subscribed", false)) {
                GoogleSleepHelper.subscribe(this) { runOnUiThread { refreshState(updateWidget = false) } }
            }
        }
        refreshState(updateWidget = false)
        startPartnerPolling()
    }

    override fun onPause() {
        partnerPollJob?.cancel()
        partnerPollJob = null
        super.onPause()
    }

    override fun onDestroy() {
        NoisePlayer.onStateChanged = null
        NoisePlayer.onProgressChanged = null
        NoisePlayer.onError = null
        super.onDestroy()
    }

    private fun startInitialPermissionsFlow() {
        val prefs = SleepStorage.prefs(this)
        if (prefs.getBoolean("initial_permissions_asked", false)) return
        prefs.edit().putBoolean("initial_permissions_asked", true).apply()
        continueOnboarding(1)
    }

    private fun continueOnboarding(step: Int) {
        if (step <= 1) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                onboardingStep = 1
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        if (step <= 2) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !GoogleSleepHelper.hasPermission(this)) {
                onboardingStep = 2
                activityRecPermissionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                return
            } else if (GoogleSleepHelper.hasPermission(this)) {
                GoogleSleepHelper.subscribe(this) { runOnUiThread { refreshState(updateWidget = false) } }
            }
        }
        onboardingStep = 0
        requestIgnoreBatteryOptimizationsPopup()
    }

    private fun isBatteryOptimizationIgnored(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(packageName) == true
        } else {
            true
        }
    }

    private fun requestIgnoreBatteryOptimizationsPopup() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !isBatteryOptimizationIgnored()) {
            try {
                val intent = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Exception) {
                openAppDetailsSettings()
            }
        } else {
            showMessage("Фоновая работа уже разрешена")
        }
    }

    private fun openAppDetailsSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Exception) {
            showMessage("Открой «О приложении» в настройках телефона")
        }
    }

    private fun startPartnerPolling() {
        partnerPollJob?.cancel()
        partnerPollJob = lifecycleScope.launch {
            while (isActive) {
                if (PartnerSync.loadInfo(this@MainActivity).partnerCode.isNotBlank()) {
                    syncPartnerInBackground(showToast = false)
                }
                delay(60_000L)
            }
        }
    }

    private fun refreshAudioProgressOnly() {
        uiState = uiState.copy(
            noisePositionMs = NoisePlayer.currentPositionMs,
            noiseDurationMs = NoisePlayer.durationMs
        )
    }

    private fun refreshAudioOnly() {
        uiState = uiState.copy(
            noiseMode = NoisePlayer.mode,
            noiseVolume = NoisePlayer.volumePercent,
            noiseStopAtMs = NoisePlayer.stopAtMs,
            noisePositionMs = NoisePlayer.currentPositionMs,
            noiseDurationMs = NoisePlayer.durationMs,
            noisePaused = NoisePlayer.isPaused
        )
    }

    private fun refreshState(updateWidget: Boolean) {
        val prefs = SleepStorage.prefs(this)
        uiState = uiState.copy(
            settings = SleepStorage.loadSettings(this),
            usageGranted = UsageSleepAnalyzer.hasPermission(this),
            googleGranted = GoogleSleepHelper.hasPermission(this),
            googleSubscribed = prefs.getBoolean("google_subscribed", false),
            googleLastPing = prefs.getLong("google_last_ping", 0L),
            batteryUnrestricted = isBatteryOptimizationIgnored(),
            manualStartMs = prefs.getLong("manual_sleep_start", 0L),
            noiseMode = NoisePlayer.mode,
            noiseVolume = NoisePlayer.volumePercent,
            noiseStopAtMs = NoisePlayer.stopAtMs,
            noisePositionMs = NoisePlayer.currentPositionMs,
            noiseDurationMs = NoisePlayer.durationMs,
            noisePaused = NoisePlayer.isPaused,
            customTracks = SleepStorage.loadCustomTracks(this),
            sessions = SleepStorage.loadSessions(this),
            partner = PartnerSync.loadInfo(this)
        )
        if (updateWidget) {
            SleepWidgetProvider.updateAllWidgets(this)
        }
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun syncPartnerInBackground(showToast: Boolean) {
        uiState = uiState.copy(isSyncingPartner = true)
        PartnerSync.syncBoth(this) { ok ->
            runOnUiThread {
                uiState = uiState.copy(isSyncingPartner = false)
                refreshState(updateWidget = ok)
                if (showToast) {
                    val hasPartner = PartnerSync.loadInfo(this).partnerCode.isNotBlank()
                    if (hasPartner) {
                        val msg = if (ok) "Данные партнёра обновлены" else PartnerSync.lastError.ifBlank { "Партнёр ещё не отправлял данные" }
                        showMessage(msg)
                    }
                }
            }
        }
    }

    private fun resolveTrackName(uri: Uri): String {
        var name: String? = null
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx != -1) name = cursor.getString(idx)
                }
            }
        } catch (_: Exception) {
        }
        val clean = (name ?: uri.lastPathSegment ?: "Аудиотрек").substringBeforeLast('.')
        return clean.ifBlank { "Аудиотрек" }
    }

    private fun showMessage(text: String) {
        lifecycleScope.launch { snackbarHostState.showSnackbar(text) }
    }

    private fun setUsageTracking(enabled: Boolean) {
        val updated = SleepStorage.loadSettings(this).copy(useUsageTracking = enabled)
        SleepStorage.saveSettings(this, updated)
        if (enabled) {
            if (UsageSleepAnalyzer.hasPermission(this)) syncUsageInBackground(showToast = true)
            else requestUsagePermission()
        }
        refreshState(updateWidget = false)
    }

    private fun setGoogleTracking(enabled: Boolean) {
        val updated = SleepStorage.loadSettings(this).copy(useGoogleTracking = enabled)
        SleepStorage.saveSettings(this, updated)
        if (enabled) {
            if (GoogleSleepHelper.hasPermission(this)) {
                GoogleSleepHelper.subscribe(this) { ok ->
                    runOnUiThread {
                        refreshState(updateWidget = false)
                        showMessage(if (ok) "Google Sleep API активен" else "Ошибка сервисов Google")
                    }
                }
            } else {
                requestGooglePermission()
            }
        } else {
            GoogleSleepHelper.unsubscribe(this)
        }
        refreshState(updateWidget = false)
    }

    private fun disableAllTracking() {
        val updated = SleepStorage.loadSettings(this).copy(useUsageTracking = false, useGoogleTracking = false)
        SleepStorage.saveSettings(this, updated)
        GoogleSleepHelper.unsubscribe(this)
        refreshState(updateWidget = false)
    }

    private fun requestUsagePermission() {
        try {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (_: Exception) {
                showMessage("Открой «Доступ к данным об использовании» в настройках")
            }
        }
    }

    private fun requestGooglePermission() {
        if (GoogleSleepHelper.hasPermission(this)) {
            GoogleSleepHelper.subscribe(this) { ok ->
                runOnUiThread {
                    refreshState(updateWidget = false)
                    showMessage(if (ok) "Google Sleep API активен" else "Сервисы Google недоступны")
                }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activityRecPermissionLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
        }
    }

    private fun syncNow() {
        val s = SleepStorage.loadSettings(this)
        if (!s.useUsageTracking && !s.useGoogleTracking) {
            showMessage("Включи хотя бы один метод отслеживания")
            return
        }
        if (s.useUsageTracking) {
            if (UsageSleepAnalyzer.hasPermission(this)) syncUsageInBackground(showToast = true)
            else {
                requestUsagePermission()
                return
            }
        }
        if (s.useGoogleTracking) {
            if (GoogleSleepHelper.hasPermission(this)) {
                GoogleSleepHelper.subscribe(this) { ok ->
                    runOnUiThread {
                        refreshState(updateWidget = false)
                        if (!s.useUsageTracking) showMessage(if (ok) "Google Sleep API активен" else "Сервисы Google недоступны")
                    }
                }
            } else {
                requestGooglePermission()
            }
        }
    }

    private fun syncUsageInBackground(showToast: Boolean) {
        thread(isDaemon = true) {
            val count = UsageSleepAnalyzer.syncRecentSleep(this)
            runOnUiThread {
                refreshState(updateWidget = count > 0)
                if (count > 0) syncPartnerInBackground(showToast = false)
                if (showToast) showMessage(if (count > 0) "Обновлено записей: $count" else "Новых ночей пока нет")
            }
        }
    }

    private fun toggleManualSleep() {
        val prefs = SleepStorage.prefs(this)
        val now = System.currentTimeMillis()
        val manualStart = prefs.getLong("manual_sleep_start", 0L)
        if (manualStart == 0L) {
            prefs.edit().putLong("manual_sleep_start", now).apply()
        } else {
            prefs.edit().remove("manual_sleep_start").apply()
            SleepStorage.addSessionWithQuality(this, manualStart, now, "Вручную", "")
            showMessage("Сессия сна сохранена")
        }
        refreshState(updateWidget = true)
        syncPartnerInBackground(showToast = false)
    }

    private fun setSystemAlarm(hour: Int, minute: Int) {
        try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour.coerceIn(0, 23))
                putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                putExtra(AlarmClock.EXTRA_MESSAGE, "Restly")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            }
            startActivity(intent)
        } catch (_: Exception) {
            showMessage("Не удалось открыть приложение Часы")
        }
    }
}
