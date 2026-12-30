package dev.toolbox.feature.actimer

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FadingNumber
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.GlidePace
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberGlidingValue
import dev.toolbox.ui.components.rememberPhrase
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberReadingSwap
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.drawSmoothRoundRect

/** 声学秒表入口。签名固定，导航图直接调用。 */
@Composable
fun AcousticTimerRoute(nav: AppNavigator) {
    val vm = appViewModel { AcousticTimerViewModel(it.sources.microphone, options = it.options.of(ToolId.ACOUSTIC_STOPWATCH)) }
    val state = vm.state.collectAsStateWhenSettled()
    val listening by rememberStructure(state) { state.value.listening }
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setPermitted(gate.state.isReady) }
    StopWhenHidden(listening, vm::stop)
    // 监听时在等一声拍手：马达那一下可能被当成一声，监听期间整个界面不出触感
    QuietHaptics(active = listening, reason = "actimer-listening")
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
 * 退到后台、锁屏、离开页面时停止监听（麦克风随之关闭）；回来后要再点一次开始（打开页面时自动开始，见 ViewModel）。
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

/** 声学秒表页面（无状态）。电平和走着的时间每 20 ms 变一次，谁画谁读，页面不跟着重组。 */
@Composable
fun AcousticTimerScreen(
    state: State<AcousticTimerUiState>,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onClear: () -> Unit,
    onThresholdDown: () -> Unit,
    onThresholdUp: () -> Unit,
    onRetry: () -> Unit = {},
    fullscreen: Boolean = false,
) {
    val full = rememberFullPanel(initial = fullscreen)
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    // 每一帧都变的都在 snapshot 里，去掉它，剩下的变了才重组
    val steady by rememberStructure(state) { state.value.copy(snapshot = null) }
    val listening = steady.listening
    ToolScaffold(
        title = stringResource(R.string.tool_acoustic_stopwatch),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.actimer_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            // 「清空」在历史卡片的标题右边，底栏只有一个按钮
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (listening) R.string.actimer_stop else R.string.actimer_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = listening,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = listening || (permission.isReady && steady.available),
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tool_acoustic_stopwatch),
                what = stringResource(R.string.actimer_info_what),
                principle = stringResource(R.string.actimer_info_principle),
                usage = stringResource(R.string.actimer_info_usage),
            )
            FullPanelLayer(full, category.container, available = permission.isReady && steady.failure == null, keepScreenOn = false) { TimerFull(state) }
        },
    ) {
        MicPanelSwitch(
            permission = permission,
            failure = steady.failure,
            rationale = stringResource(R.string.actimer_rationale),
            onPermissionAction = onPermissionAction,
            onRetry = onRetry,
            label = "actimer-panel",
        ) { TimerPanel(full.still(state), full) }
        ThresholdCard(
            state = state,
            thresholdDb = steady.thresholdDb,
            onDown = onThresholdDown,
            onUp = onThresholdUp,
        )
        HistoryCard(steady.history, onClear)
    }
}

/** 主读数区：只有大读数，不挂状态标签、不写提示。 */
@Composable
private fun TimerPanel(state: State<AcousticTimerUiState>, full: FullPanel) {
    val container = Category.SOUND.color.container
    InstrumentPanel(container, Modifier.opensFull(full, ToolboxTheme.shapes.panel, container)) {
        Seconds(state, ToolboxTheme.typography.readingPanel, ToolboxTheme.typography.unitLarge)
    }
}

/** 横过来的大图：只有铺满的读数。 */
@Composable
private fun TimerFull(state: State<AcousticTimerUiState>) = FullContent {
    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
        Seconds(state, fullReadingStyle(196.dp), fullUnitStyle())
    }
}

/** 正在走的，或者量到的时间。 */
@Composable
private fun Seconds(state: State<AcousticTimerUiState>, style: TextStyle, unitStyle: TextStyle) {
    val missing = stringResource(R.string.value_missing)
    val resources = LocalResources.current
    val value = {
        val s = state.value
        val phase = s.phase
        val seconds = s.displaySeconds ?: if (s.listening && phase != null && phase != TimerPhase.CALIBRATING) 0.0 else null
        seconds?.let { formatFixed(it, 3) } ?: missing
    }
    HeroReading(
        value = value,
        // 秒表：每一位都要走
        pace = DigitPace.DIRECT,
        unit = stringResource(R.string.actimer_unit_seconds),
        style = style,
        unitStyle = unitStyle,
        modifier = Modifier.spoken(clear = false) { resources.getString(R.string.actimer_reading_description, value()) },
    )
}

/**
 * 触发阈值：步进器（比环境声高多少 dB），下面一条电平条帮着定阈值：
 * 条的长度是这一帧最响的 1 ms 比环境声高多少，竖线是触发线，越过竖线就算一声。
 */
@Composable
internal fun ThresholdCard(state: State<AcousticTimerUiState>, thresholdDb: Int, onDown: () -> Unit, onUp: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val resources = LocalResources.current
    val decibels = rememberPhrase(R.string.actimer_level_value)
    val level = { state.value.levelAboveAmbientDb?.let { decibels(formatSigned(it.toDouble(), 0)) } ?: missing }
    ControlCard {
        StepperRow(
            value = stringResource(R.string.actimer_threshold_value, thresholdDb),
            caption = stringResource(R.string.actimer_threshold_caption),
            onDecrement = onDown,
            onIncrement = onUp,
            canDecrement = thresholdDb > ClapDetector.MIN_THRESHOLD_DB,
            canIncrement = thresholdDb < ClapDetector.MAX_THRESHOLD_DB,
        )
        LevelMeter(
            state = state,
            thresholdDb = thresholdDb.toFloat(),
            modifier = Modifier.spoken { resources.getString(R.string.actimer_level_description, level()) },
        )
        // 电平条下面只写数，靠右（读屏念电平条的描述）
        FadingNumber(
            level,
            style = typography.numericCaption,
            color = colors.inkSecondary,
            modifier = Modifier
                .align(Alignment.End)
                .clearAndSetSemantics { },
        )
    }
}

/**
 * 电平条：0 到 [METER_RANGE_DB]（比环境声高多少），竖线是触发线。没在监听时是空的。
 * 开始有电平时淡入，停了画着最后的长度淡出；竖线同时在设的阈值 [thresholdDb] 和实际的触发线之间移过去。
 */
@Composable
private fun LevelMeter(state: State<AcousticTimerUiState>, thresholdDb: Float, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val present by rememberStructure(state) { state.value.levelAboveAmbientDb != null }
    val presence = rememberPresence(present)
    val last = remember { LastLevel() }
    // 没在监听时停在最后的长度淡出，不往回缩
    val length = rememberGlidingValue(GlidePace.SOUND, rest = 0f) { state.value.levelAboveAmbientDb?.let { (it / METER_RANGE_DB).coerceIn(0f, 1f) } }
    val accent = Category.SOUND.color.container
    // 底轨和电平都是平滑胶囊；各用一条可复用的路径，电平变了只重写那一条，不每次新建
    val trackPath = remember { SmoothRoundRectPath() }
    val levelPath = remember { SmoothRoundRectPath() }
    LiveCanvas(
        modifier
            .fillMaxWidth()
            .height(14.dp),
    ) {
        state.value.levelAboveAmbientDb?.let { last.level = it }
        state.value.triggerAboveAmbientDb?.let { last.trigger = it }
        val lastLevel = last.level
        val lastTrigger = last.trigger ?: thresholdDb
        val radius = size.height / 2f
        drawSmoothRoundRect(trackPath, colors.track, cornerRadius = radius)
        val live = presence.value
        val w = size.width * length.floatValue
        if (lastLevel != null && w > 0f) {
            drawSmoothRoundRect(
                path = levelPath,
                color = if (lastLevel >= lastTrigger) colors.ink else accent,
                size = Size(w, size.height),
                cornerRadius = radius,
                alpha = live,
            )
        }
        val trigger = thresholdDb + (lastTrigger - thresholdDb) * live
        val x = size.width * (trigger / METER_RANGE_DB).coerceIn(0f, 1f)
        val stroke = 3.dp.toPx()
        drawLine(colors.ink, Offset(x, -2.dp.toPx()), Offset(x, size.height + 2.dp.toPx()), strokeWidth = stroke)
    }
}

/** 最后一次的电平和触发线，淡出时画的还是它们。只在绘制时读写，不是状态。 */
private class LastLevel {
    var level: Float? = null
    var trigger: Float? = null
}

private const val METER_RANGE_DB = 50f

/**
 * 历史：最新的在前，固定留 [HISTORY_ROWS] 行，没有记录的行是「—」，多一条记录时卡片高度不变。
 * 标题右边是纯文字的「清空」（同取色仪），没有记录时变淡、不可点。
 */
@Composable
private fun HistoryCard(history: List<TimerRecord>, onClear: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    ControlCard(
        title = stringResource(R.string.actimer_history),
        trailing = {
            val canClear = history.isNotEmpty()
            val clearColor by animateColorAsState(
                if (canClear) colors.ink else colors.inkSecondary.copy(alpha = DISABLED_ALPHA),
                ToolboxTheme.motion.controlColor(),
                label = "actimer-clear",
            )
            Box(
                Modifier
                    .heightIn(min = ToolboxDimens.MinTouchTarget)
                    .pressable(enabled = canClear, onClickLabel = stringResource(R.string.actimer_clear_action), onClick = onClear)
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.actimer_clear),
                    style = typography.pillButton,
                    color = clearColor,
                )
            }
        },
    ) {
        Column {
            for (i in 0 until HISTORY_ROWS) {
                val record = history.getOrNull(i)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(colors.background),
                )
                val value = record?.let { stringResource(R.string.actimer_history_value, formatFixed(it.seconds, 3)) } ?: missing
                val number = record?.let { stringResource(R.string.actimer_history_number, it.number) }.orEmpty()
                val swap = rememberReadingSwap(record == null, Triple(number, value, record != null), Triple("", "", false))
                val (shownNumber, shownValue, recorded) = swap.shown
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 36.dp)
                        .graphicsLayer { alpha = swap.alpha() }
                        .semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NumericText(shownNumber, style = typography.numericLabel, color = colors.inkSecondary)
                    NumericText(shownValue, style = typography.readingInline, color = if (recorded) colors.ink else colors.inkSecondary)
                }
            }
        }
    }
}

private const val HISTORY_ROWS = 4

private const val DISABLED_ALPHA = 0.45f

// ---- 预览 ----

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

private val sampleHistory = listOf(
    TimerRecord(4, 1.284),
    TimerRecord(3, 0.917),
    TimerRecord(2, 2.051),
    TimerRecord(1, 1.402),
)

@Composable
private fun TimerPreview(state: AcousticTimerUiState, permission: PermissionUiState = granted, fullscreen: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        AcousticTimerScreen(rememberUpdatedState(state), permission, {}, {}, {}, {}, {}, {}, fullscreen = fullscreen)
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

@Preview(name = "声学秒表 · 全屏", widthDp = 390, heightDp = 844)
@Composable
private fun TimerFullPreview() = TimerPreview(
    AcousticTimerUiState(
        listening = true,
        snapshot = TimerSnapshot(TimerPhase.TIMING, 12.483, levelDbfs = -48f, ambientDbfs = -62f, triggerDbfs = -42f),
    ),
    fullscreen = true,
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
