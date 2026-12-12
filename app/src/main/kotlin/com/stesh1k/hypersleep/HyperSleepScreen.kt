package com.stesh1k.hypersleep

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private val BgBlack = Color(0xFF000000)
private val CardDark = Color(0xFF101014)
private val CardDark2 = Color(0xFF17171D)
private val BorderDark = Color(0xFF23232C)
private val TextPrimary = Color(0xFFF4F4F6)
private val TextMuted = Color(0xFF8E8E9A)
private val AccentPurple = Color(0xFF7C6BFF)
private val GreenOk = Color(0xFF22C55E)
private val AmberWarn = Color(0xFFF59E0B)

data class HyperSleepUiState(
    val settings: SleepSettings = SleepSettings(),
    val usageGranted: Boolean = false,
    val googleGranted: Boolean = false,
    val googleSubscribed: Boolean = false,
    val googleLastPing: Long = 0L,
    val batteryUnrestricted: Boolean = true,
    val manualStartMs: Long = 0L,
    val noiseMode: String = "off",
    val noiseVolume: Int = 50,
    val noiseStopAtMs: Long = 0L,
    val noisePositionMs: Int = 0,
    val noiseDurationMs: Int = 0,
    val noisePaused: Boolean = false,
    val customTracks: List<CustomTrack> = emptyList(),
    val sessions: List<SleepSession> = emptyList(),
    val partner: PartnerInfo = PartnerInfo(),
    val isSyncingPartner: Boolean = false
)

data class HyperSleepActions(
    val onToggleUsageTracking: (Boolean) -> Unit,
    val onToggleGoogleTracking: (Boolean) -> Unit,
    val onDisableAllTracking: () -> Unit,
    val onRequestUsagePermission: () -> Unit,
    val onRequestGooglePermission: () -> Unit,
    val onOpenAppDetails: () -> Unit,
    val onRequestBatteryUnrestricted: () -> Unit,
    val onSyncNow: () -> Unit,
    val onToggleManualSleep: () -> Unit,
    val onUpdateSettings: (SleepSettings) -> Unit,
    val onAddManualEntry: (Long, Long, String) -> Unit,
    val onDeleteEntry: (Long) -> Unit,
    val onSetAlarm: (Int, Int) -> Unit,
    val onToggleNoise: (String, Int) -> Unit,
    val onChangeNoiseTimer: (Int) -> Unit,
    val onChangeNoiseVolume: (Int) -> Unit,
    val onSeekNoise: (Int) -> Unit,
    val onSeekNoiseBy: (Int) -> Unit,
    val onTogglePauseNoise: () -> Unit,
    val onSkipNextNoise: () -> Unit,
    val onSkipPrevNoise: () -> Unit,
    val onAddCustomTrack: () -> Unit,
    val onDeleteCustomTrack: (String) -> Unit,
    val onExportBackup: () -> Unit,
    val onImportBackup: () -> Unit,
    val onSavePartner: (String, String) -> Unit,
    val onSyncPartner: () -> Unit,
    val onSharePartnerLink: () -> Unit
)

@Composable
fun HyperSleepApp(
    state: HyperSleepUiState,
    snackbarHostState: SnackbarHostState,
    actions: HyperSleepActions
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(state.manualStartMs, state.noiseStopAtMs) {
        while (true) {
            nowMs = System.currentTimeMillis()
            val fastTick = state.manualStartMs > 0L || state.noiseStopAtMs > 0L
            delay(if (fastTick) 1000L else 20_000L)
        }
    }

    val s = state.settings
    val usageActive = s.useUsageTracking && state.usageGranted
    val googleActive = s.useGoogleTracking && state.googleGranted
    val anyEnabled = s.useUsageTracking || s.useGoogleTracking
    val missingPermission = (s.useUsageTracking && !state.usageGranted) || (s.useGoogleTracking && !state.googleGranted)
    val isReady = usageActive || googleActive
    val badgeText = when {
        !anyEnabled -> "Авто: Выкл"
        usageActive && googleActive -> "Гибрид AI + Google"
        usageActive -> "Restly AI"
        googleActive -> "Google Sleep"
        else -> "Нет доступа"
    }

    Scaffold(
        containerColor = BgBlack,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = Color(0xFF1F1F29),
                    contentColor = TextPrimary,
                    shape = RoundedCornerShape(14.dp)
                )
            }
        },
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(BgBlack)
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = TextPrimary, fontWeight = FontWeight.Bold)) { append("Rest") }
                        withStyle(SpanStyle(color = AccentPurple, fontWeight = FontWeight.Bold)) { append("ly") }
                    },
                    fontSize = 22.sp
                )
                Surface(
                    onClick = { selectedTab = 3 },
                    shape = CircleShape,
                    color = CardDark2,
                    border = BorderStroke(1.dp, if (isReady) AccentPurple.copy(alpha = 0.5f) else BorderDark)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(if (isReady) GreenOk else TextMuted)
                        )
                        Text(
                            text = badgeText,
                            fontSize = 12.sp,
                            color = if (isReady) Color(0xFFD8D3FF) else TextMuted,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0A0A0D), tonalElevation = 0.dp) {
                val items = listOf(
                    Triple("Сон", Icons.Rounded.Bedtime, 0),
                    Triple("Статистика", Icons.Rounded.BarChart, 1),
                    Triple("Звуки", Icons.Rounded.Headphones, 2),
                    Triple("Настройки", Icons.Rounded.Settings, 3)
                )
                items.forEach { (label, icon, index) ->
                    NavigationBarItem(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        icon = { Icon(icon, contentDescription = label) },
                        label = { Text(label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = AccentPurple,
                            selectedTextColor = AccentPurple,
                            indicatorColor = AccentPurple.copy(alpha = 0.16f),
                            unselectedIconColor = TextMuted,
                            unselectedTextColor = TextMuted
                        )
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (selectedTab) {
                0 -> SleepTab(
                    state = state,
                    nowMs = nowMs,
                    isReady = !missingPermission,
                    onOpenSettings = { selectedTab = 3 },
                    onToggleManual = actions.onToggleManualSleep,
                    onSetAlarm = actions.onSetAlarm,
                    onSavePartner = actions.onSavePartner,
                    onSyncPartner = actions.onSyncPartner,
                    onSharePartnerLink = actions.onSharePartnerLink
                )
                1 -> StatsTab(
                    state = state,
                    onGoalDelta = { delta ->
                        val next = (state.settings.sleepGoalHours + delta).coerceIn(4.0f, 12.0f)
                        actions.onUpdateSettings(state.settings.copy(sleepGoalHours = next))
                    },
                    onOpenManualDialog = { showManualDialog = true },
                    onDeleteEntry = actions.onDeleteEntry
                )
                2 -> SoundsTab(
                    state = state,
                    nowMs = nowMs,
                    onToggleNoise = actions.onToggleNoise,
                    onChangeTimer = actions.onChangeNoiseTimer,
                    onChangeVolume = actions.onChangeNoiseVolume,
                    onSeekNoise = actions.onSeekNoise,
                    onSeekNoiseBy = actions.onSeekNoiseBy,
                    onTogglePauseNoise = actions.onTogglePauseNoise,
                    onSkipNextNoise = actions.onSkipNextNoise,
                    onSkipPrevNoise = actions.onSkipPrevNoise,
                    onAddCustomTrack = actions.onAddCustomTrack,
                    onDeleteCustomTrack = actions.onDeleteCustomTrack
                )
                3 -> SettingsTab(
                    state = state,
                    onToggleUsage = actions.onToggleUsageTracking,
                    onToggleGoogle = actions.onToggleGoogleTracking,
                    onDisableAll = actions.onDisableAllTracking,
                    onRequestBatteryUnrestricted = actions.onRequestBatteryUnrestricted,
                    onSyncNow = actions.onSyncNow,
                    onOpenHelp = { showHelpDialog = true },
                    onUpdateSettings = actions.onUpdateSettings,
                    onExportBackup = actions.onExportBackup,
                    onImportBackup = actions.onImportBackup
                )
            }
        }
    }

    if (showManualDialog) {
        ManualSleepDialog(
            onDismiss = { showManualDialog = false },
            onSave = { startMs, endMs, quality ->
                actions.onAddManualEntry(startMs, endMs, quality)
                showManualDialog = false
            }
        )
    }

    if (showHelpDialog) {
        HelpPermissionDialog(
            onDismiss = { showHelpDialog = false },
            onOpenAppDetails = {
                showHelpDialog = false
                actions.onOpenAppDetails()
            },
            onOpenSystemSettings = {
                showHelpDialog = false
                actions.onRequestUsagePermission()
            }
        )
    }
}

@Composable
private fun SleepTab(
    state: HyperSleepUiState,
    nowMs: Long,
    isReady: Boolean,
    onOpenSettings: () -> Unit,
    onToggleManual: () -> Unit,
    onSetAlarm: (Int, Int) -> Unit,
    onSavePartner: (String, String) -> Unit,
    onSyncPartner: () -> Unit,
    onSharePartnerLink: () -> Unit
) {
    val isSleeping = state.manualStartMs > 0L
    val anyEnabled = state.settings.useUsageTracking || state.settings.useGoogleTracking
    var showPartnerDialog by remember { mutableStateOf(false) }
    var showQrDialog by remember { mutableStateOf(false) }

    if (showPartnerDialog) {
        PartnerPairDialog(
            info = state.partner,
            onDismiss = { showPartnerDialog = false },
            onSave = { name, code ->
                onSavePartner(name, code)
                showPartnerDialog = false
            }
        )
    }

    if (showQrDialog) {
        PartnerQrDialog(
            info = state.partner,
            onDismiss = { showQrDialog = false },
            onShareLink = onSharePartnerLink
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            PartnerSleepCard(
                info = state.partner,
                isSyncing = state.isSyncingPartner,
                onOpenPairDialog = { showPartnerDialog = true },
                onOpenQrDialog = { showQrDialog = true },
                onSyncNow = onSyncPartner
            )
        }

        if (!isReady && anyEnabled) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = AmberWarn.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Авто-отслеживание сна пока не настроено — выдай доступ в настройках.",
                            color = Color(0xFFFDE68A),
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = onOpenSettings,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AmberWarn,
                                contentColor = Color.Black
                            ),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Настроить", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderDark)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 22.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val ringColor = if (isSleeping) GreenOk.copy(alpha = 0.65f) else AccentPurple.copy(alpha = 0.55f)
                    val bgBrush = if (isSleeping) {
                        Brush.radialGradient(listOf(Color(0xFF123020), Color(0xFF0B0F0D)))
                    } else {
                        Brush.radialGradient(listOf(Color(0xFF211C40), Color(0xFF0D0D12)))
                    }

                    Box(
                        modifier = Modifier
                            .size(192.dp)
                            .clip(CircleShape)
                            .background(bgBrush)
                            .border(2.dp, ringColor, CircleShape)
                            .clickable(onClick = onToggleManual),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.sleep_moon),
                                contentDescription = "Режим сна",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(RoundedCornerShape(18.dp))
                            )
                            Text(
                                text = if (isSleeping) "Проснуться" else "Лечь спать",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = TextPrimary
                            )
                            val subTimer = if (isSleeping) {
                                val sec = ((nowMs - state.manualStartMs) / 1000L).coerceAtLeast(0L)
                                "${pad2((sec / 3600).toInt())}:${pad2(((sec % 3600) / 60).toInt())}:${pad2((sec % 60).toInt())}"
                            } else {
                                "Ручной таймер"
                            }
                            Text(
                                text = subTimer,
                                fontSize = 13.sp,
                                color = if (isSleeping) GreenOk else TextMuted
                            )
                        }
                    }
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderDark)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Калькулятор пробуждения", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                        Text("Тап = будильник", fontSize = 12.sp, color = TextMuted)
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Нажми на время, чтобы сразу поставить системный будильник:",
                        fontSize = 12.sp,
                        color = TextMuted
                    )
                    Spacer(Modifier.height(12.dp))

                    val baseMs = nowMs + (state.settings.fallAsleepMin.coerceAtLeast(5)) * 60_000L
                    val cycles = listOf(3, 4, 5, 6)
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        cycles.chunked(2).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                rowItems.forEach { c ->
                                    val cal = Calendar.getInstance().apply {
                                        timeInMillis = baseMs + c * 90 * 60_000L
                                    }
                                    val hh = cal.get(Calendar.HOUR_OF_DAY)
                                    val mm = cal.get(Calendar.MINUTE)
                                    val isBest = c == 5
                                    val hrsText = (c * 1.5).toString().removeSuffix(".0")

                                    Surface(
                                        onClick = { onSetAlarm(hh, mm) },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (isBest) AccentPurple.copy(alpha = 0.12f) else CardDark2,
                                        border = BorderStroke(
                                            1.dp,
                                            if (isBest) AccentPurple.copy(alpha = 0.65f) else BorderDark
                                        )
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "${pad2(hh)}:${pad2(mm)}",
                                                    fontSize = 20.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = TextPrimary
                                                )
                                                Icon(
                                                    Icons.Rounded.Alarm,
                                                    contentDescription = null,
                                                    tint = if (isBest) AccentPurple else TextMuted,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                            Spacer(Modifier.height(3.dp))
                                            Text(
                                                text = "$c циклов • $hrsText ч сна",
                                                fontSize = 12.sp,
                                                color = TextMuted
                                            )
                                            if (isBest) {
                                                Spacer(Modifier.height(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = AccentPurple.copy(alpha = 0.25f)
                                                ) {
                                                    Text(
                                                        text = "Оптимально",
                                                        fontSize = 10.sp,
                                                        color = Color(0xFFD8D3FF),
                                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsTab(
    state: HyperSleepUiState,
    onGoalDelta: (Float) -> Unit,
    onOpenManualDialog: () -> Unit,
    onDeleteEntry: (Long) -> Unit
) {
    val sessions = state.sessions
    var sessionToDelete by remember { mutableStateOf<SleepSession?>(null) }
    val avgMs = if (sessions.isNotEmpty()) {
        sessions.sumOf { it.durationMs } / sessions.size
    } else {
        0L
    }

    sessionToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { sessionToDelete = null },
            containerColor = Color(0xFF121217),
            title = { Text("Удалить запись?", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "Сон за ${formatDateMs(target.start)} (${formatDurationMs(target.durationMs)}) будет удалён из истории.",
                    fontSize = 13.sp,
                    color = TextMuted
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteEntry(target.id)
                        sessionToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                ) {
                    Text("Удалить", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { sessionToDelete = null }) {
                    Text("Отмена", color = TextMuted)
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val boxes = listOf(
                    formatDurationMs(avgMs) to "Средний сон",
                    String.format(Locale.US, "%.1f ч", state.settings.sleepGoalHours) to "Цель сна",
                    sessions.size.toString() to "Записей"
                )
                boxes.forEach { (value, label) ->
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        color = CardDark,
                        border = BorderStroke(1.dp, BorderDark)
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(value, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                            Spacer(Modifier.height(4.dp))
                            Text(label, fontSize = 11.sp, color = TextMuted)
                        }
                    }
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderDark)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("График за 7 ночей", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilledIconButton(
                                onClick = { onGoalDelta(-0.5f) },
                                modifier = Modifier.size(28.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = CardDark2)
                            ) {
                                Icon(Icons.Rounded.Remove, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Text("Цель", fontSize = 12.sp, color = TextMuted)
                            FilledIconButton(
                                onClick = { onGoalDelta(0.5f) },
                                modifier = Modifier.size(28.dp),
                                colors = IconButtonDefaults.filledIconButtonColors(containerColor = CardDark2)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    val recent = sessions.take(7).reversed()
                    if (recent.isEmpty()) {
                        Text(
                            text = "Пока нет данных для графика",
                            fontSize = 12.sp,
                            color = TextMuted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp)
                        )
                    } else {
                        val goalMs = (state.settings.sleepGoalHours * 3_600_000f).coerceAtLeast(1f)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(112.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            recent.forEach { item ->
                                val ratio = (item.durationMs / goalMs).coerceIn(0.12f, 1f)
                                val reachedGoal = item.durationMs >= goalMs * 0.9f
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(26.dp)
                                            .height((88f * ratio).dp)
                                            .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                                            .background(if (reachedGoal) GreenOk else AccentPurple)
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(formatDateMs(item.end), fontSize = 10.sp, color = TextMuted)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Button(
                onClick = onOpenManualDialog,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AccentPurple)
            ) {
                Text("+ Добавить сон вручную", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        }

        if (sessions.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = CardDark,
                    border = BorderStroke(1.dp, BorderDark)
                ) {
                    Text(
                        text = "История сна пуста",
                        fontSize = 13.sp,
                        color = TextMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    )
                }
            }
        } else {
            itemsIndexed(sessions, key = { idx, s -> "${s.id}_$idx" }) { _, session ->
                SessionCard(session = session, onDelete = { sessionToDelete = session })
            }
        }
    }
}

@Composable
private fun SessionCard(session: SleepSession, onDelete: () -> Unit) {
    val totalSpan = (session.end - session.start).coerceAtLeast(1L)
    val awakeSegs = session.segments.filter { it.type == "awake" }
    val totalAwakeMin = (awakeSegs.sumOf { (it.end - it.start).coerceAtLeast(0L) } / 60_000L).toInt()

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = CardDark,
        border = BorderStroke(1.dp, BorderDark)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = formatDurationMs(session.durationMs),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("чистого сна", fontSize = 12.sp, color = TextMuted)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${formatDateMs(session.start)} • ${session.source}",
                        fontSize = 12.sp,
                        color = TextMuted
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = CardDark2
                    ) {
                        Text(
                            text = session.quality,
                            fontSize = 11.sp,
                            color = TextPrimary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Удалить", tint = TextMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1B1B24)),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                session.segments.forEach { seg ->
                    val weight = ((seg.end - seg.start).toFloat() / totalSpan).coerceAtLeast(0.02f)
                    Box(
                        modifier = Modifier
                            .weight(weight)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (seg.type == "awake") AmberWarn else AccentPurple)
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(formatTimeMs(session.start), fontSize = 11.sp, color = TextMuted)
                if (awakeSegs.isNotEmpty()) {
                    Text(
                        text = "Пробуждений: ${awakeSegs.size} ($totalAwakeMin м)",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = AmberWarn
                    )
                } else {
                    Text("Непрерывный сон", fontSize = 11.sp, color = TextMuted)
                }
                Text(formatTimeMs(session.end), fontSize = 11.sp, color = TextMuted)
            }

            if (awakeSegs.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                val details = awakeSegs.joinToString(", ") { seg ->
                    val mins = ((seg.end - seg.start) / 60_000L).coerceAtLeast(1L)
                    "${formatTimeMs(seg.start)}–${formatTimeMs(seg.end)} ($mins м)"
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = AmberWarn.copy(alpha = 0.09f),
                    border = BorderStroke(1.dp, AmberWarn.copy(alpha = 0.25f))
                ) {
                    Text(
                        text = "⏰ Просыпался: $details",
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = Color(0xFFFCD34D),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SoundsTab(
    state: HyperSleepUiState,
    nowMs: Long,
    onToggleNoise: (String, Int) -> Unit,
    onChangeTimer: (Int) -> Unit,
    onChangeVolume: (Int) -> Unit,
    onSeekNoise: (Int) -> Unit,
    onSeekNoiseBy: (Int) -> Unit,
    onTogglePauseNoise: () -> Unit,
    onSkipNextNoise: () -> Unit,
    onSkipPrevNoise: () -> Unit,
    onAddCustomTrack: () -> Unit,
    onDeleteCustomTrack: (String) -> Unit
) {
    var selectedTimerMin by remember { mutableIntStateOf(30) }
    var isDraggingSeek by remember { mutableStateOf(false) }
    var dragSeekMs by remember { mutableFloatStateOf(0f) }

    val timerStatus = when {
        state.noiseMode == "off" -> "Выкл"
        state.noisePaused -> "На паузе"
        state.noiseStopAtMs > nowMs -> {
            val rem = ((state.noiseStopAtMs - nowMs + 59_999L) / 60_000L).toInt()
            "Выключится через $rem мин"
        }
        else -> "Играет без таймера"
    }

    val isCustomActive = state.noiseMode.startsWith("custom:")
    val activeUri = if (isCustomActive) state.noiseMode.removePrefix("custom:") else ""
    val activeTrack = if (isCustomActive) state.customTracks.find { it.uri == activeUri } else null

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderDark)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Фоновый шум для сна", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                        Text(timerStatus, fontSize = 12.sp, color = if (state.noiseMode != "off") AccentPurple else TextMuted)
                    }
                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val sounds = listOf(
                            Triple("white", "Белый шум", R.drawable.noise_white),
                            Triple("pink", "Розовый шум", R.drawable.noise_pink)
                        )
                        sounds.forEach { (id, title, resId) ->
                            val active = state.noiseMode == id
                            Surface(
                                onClick = { onToggleNoise(id, selectedTimerMin) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(16.dp),
                                color = if (active) AccentPurple.copy(alpha = 0.16f) else CardDark2,
                                border = BorderStroke(1.dp, if (active) AccentPurple else BorderDark)
                            ) {
                                Column(
                                    modifier = Modifier.padding(vertical = 16.dp, horizontal = 12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Image(
                                        painter = painterResource(id = resId),
                                        contentDescription = title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(58.dp)
                                            .clip(RoundedCornerShape(15.dp))
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "Громкость: ${state.noiseVolume}%",
                        fontSize = 12.sp,
                        color = TextMuted
                    )
                    Slider(
                        value = state.noiseVolume.toFloat(),
                        onValueChange = { onChangeVolume(it.toInt()) },
                        valueRange = 5f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = AccentPurple,
                            activeTrackColor = AccentPurple,
                            inactiveTrackColor = CardDark2
                        )
                    )
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderDark)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Моя музыка", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                        Button(
                            onClick = onAddCustomTrack,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentPurple),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("+ Добавить", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                    }

                    if (isCustomActive) {
                        Spacer(Modifier.height(12.dp))
                        val durMs = state.noiseDurationMs.coerceAtLeast(1)
                        val displayPosMs = if (isDraggingSeek) {
                            dragSeekMs.toInt()
                        } else {
                            state.noisePositionMs.coerceIn(0, durMs)
                        }

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = CardDark2,
                            border = BorderStroke(1.dp, AccentPurple.copy(alpha = 0.5f))
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = activeTrack?.name ?: "Моя музыка",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    IconButton(
                                        onClick = { onToggleNoise("off", 0) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.Stop,
                                            contentDescription = "Остановить",
                                            tint = TextMuted,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }

                                Slider(
                                    value = displayPosMs.toFloat(),
                                    onValueChange = {
                                        isDraggingSeek = true
                                        dragSeekMs = it
                                    },
                                    onValueChangeFinished = {
                                        onSeekNoise(dragSeekMs.toInt())
                                        isDraggingSeek = false
                                    },
                                    valueRange = 0f..durMs.toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = AccentPurple,
                                        activeTrackColor = AccentPurple,
                                        inactiveTrackColor = Color(0xFF252530)
                                    )
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(formatTrackTime(displayPosMs), fontSize = 11.sp, color = TextMuted)
                                    Text(formatTrackTime(state.noiseDurationMs), fontSize = 11.sp, color = TextMuted)
                                }

                                Spacer(Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(onClick = onSkipPrevNoise) {
                                        Icon(
                                            Icons.Rounded.SkipPrevious,
                                            contentDescription = "Предыдущий трек",
                                            tint = TextPrimary,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                    Surface(
                                        onClick = { onSeekNoiseBy(-15_000) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0xFF22222C)
                                    ) {
                                        Text(
                                            text = "-15с",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = TextPrimary,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                                        )
                                    }
                                    FilledIconButton(
                                        onClick = onTogglePauseNoise,
                                        modifier = Modifier.size(44.dp),
                                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = AccentPurple)
                                    ) {
                                        Icon(
                                            imageVector = if (state.noisePaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                                            contentDescription = if (state.noisePaused) "Продолжить" else "Пауза",
                                            tint = Color.White,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                    Surface(
                                        onClick = { onSeekNoiseBy(15_000) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0xFF22222C)
                                    ) {
                                        Text(
                                            text = "+15с",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = TextPrimary,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                                        )
                                    }
                                    IconButton(onClick = onSkipNextNoise) {
                                        Icon(
                                            Icons.Rounded.SkipNext,
                                            contentDescription = "Следующий трек",
                                            tint = TextPrimary,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    if (state.customTracks.isEmpty()) {
                        Text(
                            text = "Добавь свои MP3 или мелодии для сна с телефона — они играют по порядку и выключаются по таймеру.",
                            fontSize = 12.sp,
                            color = TextMuted
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            state.customTracks.forEach { track ->
                                val trackMode = "custom:${track.uri}"
                                val playing = state.noiseMode == trackMode
                                Surface(
                                    onClick = { onToggleNoise(trackMode, selectedTimerMin) },
                                    shape = RoundedCornerShape(12.dp),
                                    color = if (playing) AccentPurple.copy(alpha = 0.16f) else CardDark2,
                                    border = BorderStroke(1.dp, if (playing) AccentPurple else BorderDark)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (playing) Icons.Rounded.StopCircle else Icons.Rounded.PlayCircle,
                                            contentDescription = null,
                                            tint = if (playing) AccentPurple else TextPrimary,
                                            modifier = Modifier.size(24.dp)
                                        )
                                        Text(
                                            text = track.name,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = { onDeleteCustomTrack(track.uri) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Удалить", tint = TextMuted, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderDark)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Таймер автоотключения", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Spacer(Modifier.height(10.dp))
                    val presets = listOf(0 to "Без таймера", 15 to "15 мин", 30 to "30 мин", 60 to "60 мин", 90 to "90 мин")
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        presets.chunked(3).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                row.forEach { (mins, lbl) ->
                                    val selected = selectedTimerMin == mins
                                    Surface(
                                        onClick = {
                                            selectedTimerMin = mins
                                            onChangeTimer(mins)
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) AccentPurple else CardDark2,
                                        border = BorderStroke(1.dp, if (selected) AccentPurple else BorderDark)
                                    ) {
                                        Text(
                                            text = lbl,
                                            fontSize = 12.sp,
                                            color = if (selected) Color.White else TextPrimary,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    state: HyperSleepUiState,
    onToggleUsage: (Boolean) -> Unit,
    onToggleGoogle: (Boolean) -> Unit,
    onDisableAll: () -> Unit,
    onRequestBatteryUnrestricted: () -> Unit,
    onSyncNow: () -> Unit,
    onOpenHelp: () -> Unit,
    onUpdateSettings: (SleepSettings) -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit
) {
    val s = state.settings
    val anyEnabled = s.useUsageTracking || s.useGoogleTracking

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderDark)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Методы отслеживания сна", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Можно включить оба метода сразу: Google определит точное время засыпания по датчикам, а алгоритм Restly добавит ночные пробуждения.",
                        fontSize = 12.sp,
                        color = TextMuted
                    )
                    Spacer(Modifier.height(12.dp))

                    MethodOptionCard(
                        title = "Алгоритм Restly",
                        statusText = if (state.usageGranted) "Уполномоченный" else "Нет доступа • нажми для выдачи",
                        statusOk = state.usageGranted,
                        description = "Данные об использовании: фиксирует точные ночные разблокировки экрана от 2 до 50 мин.",
                        checked = s.useUsageTracking,
                        icon = Icons.Rounded.PhoneAndroid,
                        extraHelpLabel = "? Как разблокировать доступ",
                        onHelpClick = onOpenHelp,
                        onToggle = { onToggleUsage(!s.useUsageTracking) }
                    )

                    Spacer(Modifier.height(10.dp))

                    val googleStatus = when {
                        !state.googleGranted -> "Нет доступа • нажми для выдачи"
                        state.googleLastPing > 0L -> "Уполномоченный • сигнал в ${formatTimeMs(state.googleLastPing)}"
                        state.googleSubscribed -> "Уполномоченный • активен"
                        else -> "Уполномоченный"
                    }
                    MethodOptionCard(
                        title = "Google Sleep API",
                        statusText = googleStatus,
                        statusOk = state.googleGranted,
                        description = "Распознавание деятельности: анализирует свет, движение и покой телефона через сервисы Google.",
                        checked = s.useGoogleTracking,
                        icon = Icons.Rounded.DirectionsRun,
                        onToggle = { onToggleGoogle(!s.useGoogleTracking) }
                    )

                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val actionLabel = when {
                            s.useUsageTracking && !state.usageGranted -> "Выдать доступ к статистике"
                            s.useGoogleTracking && !state.googleGranted -> "Разрешить физ. активность"
                            else -> "Проверить сон сейчас"
                        }
                        Button(
                            onClick = onSyncNow,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(11.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentPurple)
                        ) {
                            Text(actionLabel, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                        OutlinedButton(
                            onClick = onDisableAll,
                            shape = RoundedCornerShape(11.dp),
                            border = BorderStroke(1.dp, if (!anyEnabled) Color(0xFFEF4444).copy(alpha = 0.5f) else BorderDark)
                        ) {
                            Text(
                                "Выкл",
                                fontSize = 13.sp,
                                color = if (!anyEnabled) Color(0xFFFCA5A5) else TextMuted
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onRequestBatteryUnrestricted,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(
                            1.dp,
                            if (state.batteryUnrestricted) GreenOk.copy(alpha = 0.4f) else AccentPurple.copy(alpha = 0.6f)
                        )
                    ) {
                        Text(
                            text = if (state.batteryUnrestricted) {
                                "Работа в фоне: Разрешена"
                            } else {
                                "Разрешить работу в фоне (всплывающее окно)"
                            },
                            fontSize = 12.sp,
                            color = if (state.batteryUnrestricted) GreenOk else Color(0xFFD8D3FF)
                        )
                    }
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderDark)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Параметры ночного окна", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "После «Конца утра» дневная активность не засчитывается как сон — дневной сон можно добавить вручную.",
                        fontSize = 12.sp,
                        color = TextMuted
                    )
                    Spacer(Modifier.height(8.dp))

                    SettingStepperRow(
                        label = "Начало ночи",
                        valueText = "${pad2(s.nightStartHour)}:00",
                        onMinus = { onUpdateSettings(s.copy(nightStartHour = (s.nightStartHour + 23) % 24)) },
                        onPlus = { onUpdateSettings(s.copy(nightStartHour = (s.nightStartHour + 1) % 24)) }
                    )
                    SettingStepperRow(
                        label = "Конец утра",
                        valueText = "${pad2(s.nightEndHour)}:00",
                        onMinus = { onUpdateSettings(s.copy(nightEndHour = (s.nightEndHour + 23) % 24)) },
                        onPlus = { onUpdateSettings(s.copy(nightEndHour = (s.nightEndHour + 1) % 24)) }
                    )
                    SettingStepperRow(
                        label = "Время на засыпание",
                        valueText = "${s.fallAsleepMin} м",
                        onMinus = { onUpdateSettings(s.copy(fallAsleepMin = (s.fallAsleepMin - 5).coerceAtLeast(0))) },
                        onPlus = { onUpdateSettings(s.copy(fallAsleepMin = (s.fallAsleepMin + 5).coerceAtMost(45))) }
                    )
                    SettingStepperRow(
                        label = "Мин. запись сна",
                        valueText = "${s.minSleepMin} м",
                        onMinus = { onUpdateSettings(s.copy(minSleepMin = (s.minSleepMin - 15).coerceAtLeast(15))) },
                        onPlus = { onUpdateSettings(s.copy(minSleepMin = (s.minSleepMin + 15).coerceAtMost(240))) }
                    )
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CardDark,
                border = BorderStroke(1.dp, BorderDark)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Резервная копия данных", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onExportBackup,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BorderDark)
                        ) {
                            Text("Экспорт JSON", fontSize = 13.sp, color = TextPrimary)
                        }
                        OutlinedButton(
                            onClick = onImportBackup,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, BorderDark)
                        ) {
                            Text("Импорт JSON", fontSize = 13.sp, color = TextPrimary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MethodOptionCard(
    title: String,
    statusText: String,
    statusOk: Boolean,
    description: String,
    checked: Boolean,
    icon: ImageVector,
    extraHelpLabel: String? = null,
    onHelpClick: (() -> Unit)? = null,
    onToggle: () -> Unit
) {
    Surface(
        onClick = onToggle,
        shape = RoundedCornerShape(14.dp),
        color = if (checked) AccentPurple.copy(alpha = 0.10f) else CardDark2,
        border = BorderStroke(1.dp, if (checked) AccentPurple else BorderDark)
    ) {
        Column(modifier = Modifier.padding(13.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(Color(0xFF101016))
                        .border(1.dp, BorderDark, RoundedCornerShape(11.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = AccentPurple, modifier = Modifier.size(20.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                    Text(
                        text = statusText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (statusOk) GreenOk else AmberWarn
                    )
                }
                Switch(
                    checked = checked,
                    onCheckedChange = { onToggle() },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = AccentPurple,
                        uncheckedThumbColor = TextMuted,
                        uncheckedTrackColor = Color(0xFF1E1E26)
                    )
                )
            }
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = Color(0xFF22222C))
            Spacer(Modifier.height(8.dp))
            Text(description, fontSize = 11.sp, lineHeight = 15.sp, color = TextMuted)
            if (extraHelpLabel != null && onHelpClick != null) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    onClick = onHelpClick,
                    shape = RoundedCornerShape(8.dp),
                    color = AccentPurple.copy(alpha = 0.18f),
                    border = BorderStroke(1.dp, AccentPurple.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = extraHelpLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFD8D3FF),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingStepperRow(
    label: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit
) {
    HorizontalDivider(color = Color(0xFF1B1B22), modifier = Modifier.padding(vertical = 6.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 13.sp, color = TextPrimary)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledIconButton(
                onClick = onMinus,
                modifier = Modifier.size(28.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = CardDark2)
            ) {
                Icon(Icons.Rounded.Remove, contentDescription = null, modifier = Modifier.size(16.dp))
            }
            Text(
                text = valueText,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 52.dp)
            )
            FilledIconButton(
                onClick = onPlus,
                modifier = Modifier.size(28.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = CardDark2)
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun ManualSleepDialog(
    onDismiss: () -> Unit,
    onSave: (Long, Long, String) -> Unit
) {
    var startH by remember { mutableIntStateOf(23) }
    var startM by remember { mutableIntStateOf(30) }
    var endH by remember { mutableIntStateOf(7) }
    var endM by remember { mutableIntStateOf(30) }
    var quality by remember { mutableStateOf("Отлично") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF121217),
        title = { Text("Добавить запись сна", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingStepperRow(
                    label = "Засыпание (час)",
                    valueText = "${pad2(startH)}:${pad2(startM)}",
                    onMinus = { startH = (startH + 23) % 24 },
                    onPlus = { startH = (startH + 1) % 24 }
                )
                SettingStepperRow(
                    label = "Засыпание (мин)",
                    valueText = "${pad2(startM)} м",
                    onMinus = { startM = (startM + 50) % 60 },
                    onPlus = { startM = (startM + 10) % 60 }
                )
                SettingStepperRow(
                    label = "Пробуждение (час)",
                    valueText = "${pad2(endH)}:${pad2(endM)}",
                    onMinus = { endH = (endH + 23) % 24 },
                    onPlus = { endH = (endH + 1) % 24 }
                )
                SettingStepperRow(
                    label = "Пробуждение (мин)",
                    valueText = "${pad2(endM)} м",
                    onMinus = { endM = (endM + 50) % 60 },
                    onPlus = { endM = (endM + 10) % 60 }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Отлично", "Нормально", "Слабо").forEach { q ->
                        val active = quality == q
                        Surface(
                            onClick = { quality = q },
                            shape = RoundedCornerShape(8.dp),
                            color = if (active) AccentPurple else CardDark2
                        ) {
                            Text(
                                text = q,
                                fontSize = 12.sp,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val endCal = Calendar.getInstance().apply {
                        set(Calendar.HOUR_OF_DAY, endH)
                        set(Calendar.MINUTE, endM)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    val startCal = (endCal.clone() as Calendar).apply {
                        set(Calendar.HOUR_OF_DAY, startH)
                        set(Calendar.MINUTE, startM)
                    }
                    if (startCal.timeInMillis >= endCal.timeInMillis) {
                        startCal.add(Calendar.DAY_OF_YEAR, -1)
                    }
                    onSave(startCal.timeInMillis, endCal.timeInMillis, quality)
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentPurple)
            ) {
                Text("Сохранить", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена", color = TextMuted)
            }
        }
    )
}

@Composable
private fun HelpPermissionDialog(
    onDismiss: () -> Unit,
    onOpenAppDetails: () -> Unit,
    onOpenSystemSettings: () -> Unit
) {
    val steps = listOf(
        "Нажми кнопку «1. Открыть «О приложении»» ниже. В HyperOS пролистай в самый низ и включи «Разрешить запрещенные настройки» (на чистом Android: три точки ⋮ сверху ➔ «Разрешить доступ к настройкам с ограниченным доступом»). Там же можно включить «Автозапуск».",
        "Вернись назад, нажми «2. Выдать доступ к статистике» и включи тумблер напротив Restly."
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF121217),
        title = { Text("Разблокировка в Android 13+", color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                steps.forEachIndexed { idx, stepText ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(AccentPurple),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("${idx + 1}", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                        Text(stepText, fontSize = 12.sp, lineHeight = 16.sp, color = TextPrimary, modifier = Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(4.dp))
                OutlinedButton(
                    onClick = onOpenAppDetails,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, AccentPurple)
                ) {
                    Text("1. Открыть «О приложении»", color = Color(0xFFD8D3FF), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = onOpenSystemSettings,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentPurple)
                ) {
                    Text("2. Выдать доступ к статистике", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Закрыть", color = TextMuted)
            }
        }
    )
}

@Composable
private fun PartnerSleepCard(
    info: PartnerInfo,
    isSyncing: Boolean,
    onOpenPairDialog: () -> Unit,
    onOpenQrDialog: () -> Unit,
    onSyncNow: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val hasPartner = info.partnerCode.isNotBlank()

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = CardDark,
        border = BorderStroke(1.dp, if (info.isSleeping) GreenOk.copy(alpha = 0.45f) else BorderDark)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.Favorite, contentDescription = null, tint = AccentPurple, modifier = Modifier.size(18.dp))
                    Text("Сон партнёра", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        onClick = { clipboard.setText(AnnotatedString(info.myCode)) },
                        shape = RoundedCornerShape(8.dp),
                        color = CardDark2,
                        border = BorderStroke(1.dp, BorderDark)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(info.myCode, fontSize = 11.sp, color = Color(0xFFD8D3FF))
                            Icon(Icons.Rounded.ContentCopy, contentDescription = "Копировать", tint = TextMuted, modifier = Modifier.size(12.dp))
                        }
                    }
                    Surface(
                        onClick = onOpenQrDialog,
                        shape = RoundedCornerShape(8.dp),
                        color = AccentPurple.copy(alpha = 0.18f),
                        border = BorderStroke(1.dp, AccentPurple.copy(alpha = 0.5f))
                    ) {
                        Box(modifier = Modifier.padding(5.dp)) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = "QR и ссылка", tint = Color(0xFFD8D3FF), modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (!hasPartner) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Введи код партнёра, чтобы видеть его сон здесь и на виджете.",
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = TextMuted,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = onOpenPairDialog,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentPurple),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text("Связать", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                }
            } else {
                val pName = info.partnerName.ifBlank { info.partnerCode }
                val updSuffix = if (info.updatedAt > 0L) " • обн. ${formatTimeMs(info.updatedAt)}" else ""
                val statusLine = when {
                    info.isSleeping -> {
                        if (info.sleepStartMs > 0L) "Сейчас спит (с ${formatTimeMs(info.sleepStartMs)})"
                        else "Сейчас спит"
                    }
                    info.lastDurationMs > 0L -> {
                        val q = if (info.lastQuality.isNotBlank()) " • ${info.lastQuality}" else ""
                        "Последний сон: ${formatDurationMs(info.lastDurationMs)}$q$updSuffix"
                    }
                    info.updatedAt > 0L -> "На связи • сна пока нет$updSuffix"
                    else -> "Ожидание данных от партнёра"
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (info.isSleeping) GreenOk else AccentPurple)
                            )
                            Text(pName, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = statusLine,
                            fontSize = 12.sp,
                            color = if (info.isSleeping) GreenOk else TextMuted
                        )
                    }
                    Row {
                        IconButton(onClick = onSyncNow, enabled = !isSyncing, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Обновить", tint = TextPrimary, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = onOpenPairDialog, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Rounded.Edit, contentDescription = "Изменить", tint = TextMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                if (info.partnerWeekly.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = Color(0xFF1D1D26))
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Сон партнёра за неделю", fontSize = 11.sp, color = TextMuted)
                        val avgPartner = info.partnerWeekly.sumOf { it.durationMs } / info.partnerWeekly.size
                        Text("Среднее: ${formatDurationMs(avgPartner)}", fontSize = 11.sp, color = Color(0xFFD8D3FF), fontWeight = FontWeight.Medium)
                    }
                    Spacer(Modifier.height(10.dp))
                    val maxGoalMs = (8.5f * 3_600_000f)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(78.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        info.partnerWeekly.forEach { day ->
                            val ratio = (day.durationMs / maxGoalMs).coerceIn(0.14f, 1f)
                            val hrs = day.durationMs / 3_600_000f
                            val barColor = when {
                                hrs >= 7.0f -> GreenOk
                                hrs >= 5.0f -> AmberWarn
                                else -> Color(0xFFEF4444)
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = String.format(Locale.US, "%.0fч", hrs),
                                    fontSize = 9.sp,
                                    color = TextMuted
                                )
                                Spacer(Modifier.height(2.dp))
                                Box(
                                    modifier = Modifier
                                        .width(18.dp)
                                        .height((46f * ratio).dp)
                                        .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp, bottomStart = 2.dp, bottomEnd = 2.dp))
                                        .background(barColor)
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(day.label, fontSize = 10.sp, color = TextMuted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PartnerQrDialog(
    info: PartnerInfo,
    onDismiss: () -> Unit,
    onShareLink: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var qrBitmap by remember(info.myCode) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(info.myCode) { mutableStateOf(false) }

    LaunchedEffect(info.myCode) {
        failed = false
        val bmp = withContext(Dispatchers.IO) {
            try {
                val url = URL(PartnerSync.buildQrUrl(info.myCode))
                url.openStream().use { BitmapFactory.decodeStream(it) }
            } catch (_: Exception) {
                null
            }
        }
        if (bmp != null) qrBitmap = bmp else failed = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF121217),
        title = { Text("QR-код и ссылка", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(210.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = qrBitmap
                    when {
                        bmp != null -> Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "QR код Restly",
                            modifier = Modifier.fillMaxSize().padding(8.dp)
                        )
                        failed -> Text(
                            text = "Не удалось загрузить QR\n(проверь интернет)",
                            color = Color.Black,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                        else -> CircularProgressIndicator(color = AccentPurple)
                    }
                }
                Text(
                    text = "Код: ${info.myCode}",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = AccentPurple
                )
                Text(
                    text = "Партнёр может отсканировать QR-код камерой или перейти по ссылке — Restly откроется и привяжет вас автоматически.",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = TextMuted,
                    textAlign = TextAlign.Center
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { clipboard.setText(AnnotatedString(PartnerSync.buildPairLink(info.myCode))) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, BorderDark)
                    ) {
                        Text("Ссылка", fontSize = 12.sp, color = TextPrimary)
                    }
                    Button(
                        onClick = onShareLink,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentPurple)
                    ) {
                        Text("Поделиться", fontSize = 12.sp, color = Color.White)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Закрыть", color = TextMuted)
            }
        }
    )
}

@Composable
private fun PartnerPairDialog(
    info: PartnerInfo,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var name by remember { mutableStateOf(info.myName) }
    var code by remember { mutableStateOf(info.partnerCode) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF121217),
        title = { Text("Связка с партнёром", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Твой код: ${info.myCode}", fontSize = 12.sp, color = AccentPurple, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Твоё имя") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = AccentPurple,
                        unfocusedBorderColor = BorderDark
                    )
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.uppercase() },
                    singleLine = true,
                    label = { Text("Код партнёра (напр. HS-1234)") },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary,
                        focusedBorderColor = AccentPurple,
                        unfocusedBorderColor = BorderDark
                    )
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(name, code) },
                colors = ButtonDefaults.buttonColors(containerColor = AccentPurple)
            ) {
                Text("Сохранить", color = Color.White)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена", color = TextMuted)
            }
        }
    )
}

private fun pad2(v: Int): String = v.toString().padStart(2, '0')

private fun formatDurationMs(ms: Long): String {
    val totalMin = (ms / 60_000L).coerceAtLeast(0L)
    return "${totalMin / 60}ч ${totalMin % 60}м"
}

private fun formatTrackTime(ms: Int): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    return "${pad2(totalSec / 60)}:${pad2(totalSec % 60)}"
}

private fun formatTimeMs(ms: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

private fun formatDateMs(ms: Long): String =
    SimpleDateFormat("dd.MM", Locale.getDefault()).format(Date(ms))
