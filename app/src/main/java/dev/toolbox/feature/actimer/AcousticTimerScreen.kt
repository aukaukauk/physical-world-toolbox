package dev.toolbox.feature.actimer

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.drawSmoothRoundRect

/** 声学秒表入口。签名固定，导航图直接调用。 */
@Composable
fun AcousticTimerRoute(nav: AppNavigator) {
    val vm = appViewModel { AcousticTimerViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setPermitted(gate.state.isReady) }
    StopWhenHidden(state.listening, vm::stop)
    // 监听时在等一声拍手：马达那一下可能被当成一声，监听期间整个界面不出触感
    QuietHaptics(active = state.listening, reason = "actimer-listening")
    AcousticTimerScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggle,
        onClear = vm::clear,
        onThresholdDown = vm::decreaseThreshold,
        onThresholdUp = vm::increaseThreshold,
        onRetry = vm::retry,
    )
}

/**
 * 退到后台、锁屏、离开页面时停止监听（麦克风随之关闭）；回来后要再点一次开始。
 *
 * [listening] 时保持亮屏：这几页测量时不用碰屏幕，系统到时间熄屏就等于退到后台，会把测量停掉。
 * 停下、离开页面（离开组合）、退到后台（[stop] 让 [listening] 变回 false）时恢复。
 */
@Composable
internal fun StopWhenHidden(listening: Boolean, stop: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, stop) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            stop()
        }
    }
    KeepScreenOn(listening)
}

/** 声学秒表页面（无状态）。 */
@Composable
fun AcousticTimerScreen(
    state: AcousticTimerUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onClear: () -> Unit,
    onThresholdDown: () -> Unit,
    onThresholdUp: () -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val listening = state.listening
    ToolScaffold(
        title = stringResource(R.string.tool_acoustic_stopwatch),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.actimer_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (listening) R.string.actimer_stop else R.string.actimer_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = listening,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = listening || (permission.isReady && state.available),
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(R.string.actimer_clear),
                        onClick = onClear,
                        enabled = state.history.isNotEmpty(),
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.actimer_info_title),
                closeContentDescription = stringResource(R.string.actimer_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.actimer_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.actimer_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.actimer_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.actimer_info_failure)),
                ),
            )
        },
    ) {
        MicPanelSwitch(
            permission = permission,
            failure = state.failure,
            rationale = stringResource(R.string.actimer_rationale),
            onPermissionAction = onPermissionAction,
            onRetry = onRetry,
            label = "actimer-panel",
        ) { TimerPanel(state) }
        ThresholdCard(
            thresholdDb = state.thresholdDb,
            levelDb = state.levelAboveAmbientDb,
            triggerDb = state.triggerAboveAmbientDb,
            onDown = onThresholdDown,
            onUp = onThresholdUp,
        )
        HistoryCard(state.history)
    }
}

@Composable
private fun TimerPanel(state: AcousticTimerUiState) {
    val snapshot = state.snapshot
    val hasResult = state.history.isNotEmpty()
    val status = when {
        !state.listening -> if (hasResult) R.string.actimer_status_last else R.string.actimer_status_idle
        snapshot == null || snapshot.phase == TimerPhase.CALIBRATING -> R.string.actimer_status_preparing
        snapshot.phase == TimerPhase.TIMING -> R.string.actimer_status_timing
        snapshot.phase == TimerPhase.STOPPED && hasResult -> R.string.actimer_status_stopped
        else -> R.string.actimer_status_waiting
    }
    val seconds = state.displaySeconds
        ?: if (state.listening && snapshot != null && snapshot.phase != TimerPhase.CALIBRATING) 0.0 else null
    val valueText = seconds?.let { formatFixed(it, 3) } ?: stringResource(R.string.value_missing)
    val description = stringResource(R.string.actimer_reading_description, valueText)
    InstrumentPanel(Category.SOUND.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(status), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        HeroReading(
            value = valueText,
            unit = stringResource(R.string.actimer_unit_seconds),
            style = ToolboxTheme.typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        // 换一种说明时淡出淡入、高度平滑过渡（数字静音这一条要静音持续一会儿才出现，不会在阈值附近来回开合）
        val note = when {
            state.listening && snapshot?.noSignal == true -> noSignalNoteText()
            state.notice == TimerNotice.INTERRUPTED -> PanelNoteText(
                TimerNotice.INTERRUPTED,
                stringResource(R.string.actimer_notice_interrupted),
                stringResource(R.string.actimer_notice_interrupted_hint),
            )
            state.notice == TimerNotice.TIMEOUT -> PanelNoteText(
                TimerNotice.TIMEOUT,
                stringResource(R.string.actimer_notice_timeout),
                stringResource(R.string.actimer_hint_waiting),
            )
            else -> hintFor(state, snapshot?.phase).let { PanelNoteText(it, stringResource(it)) }
        }
        SwappingPanelNote(note, label = "actimer-note")
    }
}

private fun hintFor(state: AcousticTimerUiState, phase: TimerPhase?): Int = when {
    !state.listening -> R.string.actimer_hint_idle
    phase == null || phase == TimerPhase.CALIBRATING -> R.string.actimer_hint_calibrating
    phase == TimerPhase.TIMING -> R.string.actimer_hint_timing
    phase == TimerPhase.STOPPED && state.history.isNotEmpty() -> R.string.actimer_hint_stopped
    else -> R.string.actimer_hint_waiting
}

/**
 * 触发阈值：步进器（比环境声高多少 dB），下面一条电平条帮着定阈值：
 * 条的长度是这一帧最响的 1 ms 比环境声高多少，竖线是触发线，越过竖线就算一声。
 */
@Composable
internal fun ThresholdCard(thresholdDb: Int, levelDb: Float?, triggerDb: Float?, onDown: () -> Unit, onUp: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard {
        StepperRow(
            value = stringResource(R.string.actimer_threshold_value, thresholdDb),
            caption = stringResource(R.string.actimer_threshold_caption),
            onDecrement = onDown,
            onIncrement = onUp,
            canDecrement = thresholdDb > ClapDetector.MIN_THRESHOLD_DB,
            canIncrement = thresholdDb < ClapDetector.MAX_THRESHOLD_DB,
        )
        val levelText = levelDb?.let { stringResource(R.string.actimer_level_value, formatSigned(it.toDouble(), 0)) }
            ?: stringResource(R.string.value_missing)
        val meterDescription = stringResource(R.string.actimer_level_description, levelText)
        LevelMeter(
            levelDb = levelDb,
            triggerDb = triggerDb ?: thresholdDb.toFloat(),
            modifier = Modifier.semantics { contentDescription = meterDescription },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.actimer_level_label), style = typography.label, color = colors.inkSecondary)
            NumericText(levelText, style = typography.numericCaption, color = colors.inkSecondary)
        }
    }
}

/** 电平条：0 到 [METER_RANGE_DB]（比环境声高多少），竖线是触发线。没在监听时是空的。 */
@Composable
private fun LevelMeter(levelDb: Float?, triggerDb: Float, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val accent = Category.SOUND.color.container
    // 底轨和电平都是平滑胶囊；各用一条可复用的路径，电平变了只重写那一条，不每次新建
    val trackPath = remember { SmoothRoundRectPath() }
    val levelPath = remember { SmoothRoundRectPath() }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(14.dp),
    ) {
        val radius = size.height / 2f
        drawSmoothRoundRect(trackPath, colors.track, cornerRadius = radius)
        val level = levelDb
        if (level != null && level > 0f) {
            val w = size.width * (level / METER_RANGE_DB).coerceIn(0f, 1f)
            drawSmoothRoundRect(levelPath, if (level >= triggerDb) colors.ink else accent, size = Size(w, size.height), cornerRadius = radius)
        }
        val x = size.width * (triggerDb / METER_RANGE_DB).coerceIn(0f, 1f)
        val stroke = 3.dp.toPx()
        drawLine(colors.ink, Offset(x, -2.dp.toPx()), Offset(x, size.height + 2.dp.toPx()), strokeWidth = stroke)
    }
}

private const val METER_RANGE_DB = 50f

/** 历史：最新的在前，最多显示 [HISTORY_ROWS] 条。 */
@Composable
private fun HistoryCard(history: List<TimerRecord>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    // 多一条记录、清空时卡片高度平滑过渡（最多 6 行，只动卡片的高度，不做逐行动画）
    ControlCard(
        title = stringResource(R.string.actimer_history),
        modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange()),
    ) {
        if (history.isEmpty()) {
            Text(stringResource(R.string.actimer_history_empty), style = typography.note, color = colors.inkSecondary)
            return@ControlCard
        }
        Column {
            history.take(HISTORY_ROWS).forEach { record ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(colors.background),
                )
                val value = stringResource(R.string.actimer_history_value, formatFixed(record.seconds, 3))
                val number = stringResource(R.string.actimer_history_number, record.number)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 36.dp)
                        .semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NumericText(number, style = typography.numericLabel, color = colors.inkSecondary)
                    NumericText(value, style = typography.readingInline, color = colors.ink)
                }
            }
        }
        if (history.size > HISTORY_ROWS) {
            Text(
                stringResource(R.string.actimer_history_more, history.size - HISTORY_ROWS),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
    }
}

private const val HISTORY_ROWS = 6

// ---- 预览 ----

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

private val sampleHistory = listOf(
    TimerRecord(4, 1.284),
    TimerRecord(3, 0.917),
    TimerRecord(2, 2.051),
    TimerRecord(1, 1.402),
)

@Composable
private fun TimerPreview(state: AcousticTimerUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        AcousticTimerScreen(state, permission, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "声学秒表 · 计时中", widthDp = 390, heightDp = 844)
@Composable
private fun TimerTimingPreview() = TimerPreview(
    AcousticTimerUiState(
        listening = true,
        snapshot = TimerSnapshot(TimerPhase.TIMING, 0.732, levelDbfs = -48f, ambientDbfs = -62f, triggerDbfs = -42f),
        history = sampleHistory,
    ),
)

@Preview(name = "声学秒表 · 上次结果", widthDp = 390, heightDp = 844)
@Composable
private fun TimerLastPreview() = TimerPreview(AcousticTimerUiState(history = sampleHistory))

@Preview(name = "声学秒表 · 等第一声", widthDp = 390, heightDp = 844)
@Composable
private fun TimerWaitingPreview() = TimerPreview(
    AcousticTimerUiState(
        listening = true,
        snapshot = TimerSnapshot(TimerPhase.WAITING, null, levelDbfs = -58f, ambientDbfs = -62f, triggerDbfs = -42f),
    ),
)

@Preview(name = "声学秒表 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun TimerNoSignalPreview() = TimerPreview(
    AcousticTimerUiState(listening = true, snapshot = TimerSnapshot(TimerPhase.CALIBRATING, null, noSignal = true)),
)

@Preview(name = "声学秒表 · 计时作废", widthDp = 390, heightDp = 844)
@Composable
private fun TimerInterruptedPreview() = TimerPreview(
    AcousticTimerUiState(
        listening = true,
        snapshot = TimerSnapshot(TimerPhase.STOPPED, 1.284, ambientDbfs = -62f, triggerDbfs = -42f, levelDbfs = -70f),
        history = sampleHistory,
        notice = TimerNotice.INTERRUPTED,
    ),
)

@Preview(name = "声学秒表 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun TimerFailedPreview() = TimerPreview(AcousticTimerUiState(listening = true, failure = MicFailure.OPEN_FAILED))

@Preview(name = "声学秒表 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun TimerPermissionPreview() = TimerPreview(
    AcousticTimerUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)

@Preview(name = "声学秒表 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun TimerNarrowPreview() = TimerPreview(
    AcousticTimerUiState(
        listening = true,
        snapshot = TimerSnapshot(TimerPhase.TIMING, 125.408, levelDbfs = -30f, ambientDbfs = -62f, triggerDbfs = -42f),
        history = listOf(TimerRecord(7, 3.006), TimerRecord(6, 0.021), TimerRecord(5, 61.5)) + sampleHistory,
    ),
)
