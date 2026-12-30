package dev.toolbox.feature.actimer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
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
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingList
import dev.toolbox.ui.components.ReadingRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SliderRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberRowFades
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.random.Random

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
        onMode = vm::setMode,
        onThreshold = vm::setThreshold,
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

/** 声学秒表页面（无状态）。声音和走着的时间每 20 ms 变一次，谁画谁读，页面不跟着重组。 */
@Composable
fun AcousticTimerScreen(
    state: State<AcousticTimerUiState>,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onClear: () -> Unit,
    onMode: (Int) -> Unit,
    onThreshold: (Int) -> Unit,
    onRetry: () -> Unit = {},
    fullscreen: Boolean = false,
) {
    val full = rememberFullPanel(initial = fullscreen)
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    // 每一帧都变的都在 snapshot 和 track 里，去掉它们，剩下的变了才重组
    val steady by rememberStructure(state) { state.value.copy(snapshot = null, track = SoundTrack.EMPTY) }
    val listening = steady.listening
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
                        enabled = listening || (permission.isReady && steady.available),
                    )
                },
                secondary = {
                    SecondaryActionButton(stringResource(R.string.actimer_clear), onClear, enabled = steady.history.isNotEmpty())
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
        OptionGroup(
            labels = stringArrayResource(R.array.actimer_modes).toList(),
            selectedIndex = steady.mode.ordinal,
            onSelect = onMode,
        )
        ControlCard {
            SliderRow(
                label = stringResource(R.string.actimer_threshold),
                value = steady.thresholdDb,
                range = ClapDetector.MIN_THRESHOLD_DB.toInt()..ClapDetector.MAX_THRESHOLD_DB.toInt(),
                text = "+${steady.thresholdDb}",
                unit = stringResource(R.string.actimer_unit_db),
                onValue = onThreshold,
            )
        }
        Results(steady.history)
    }
}

/** 主读数区：时间，下面是最近几秒的声音。 */
@Composable
private fun TimerPanel(state: State<AcousticTimerUiState>, full: FullPanel) {
    val container = Category.SOUND.color.container
    InstrumentPanel(container, Modifier.opensFull(full, ToolboxTheme.shapes.panel, container)) {
        Seconds(state, ToolboxTheme.typography.readingPanel, ToolboxTheme.typography.unitLarge)
        SoundTrackPlot(state, Modifier.fillMaxWidth().height(112.dp))
    }
}

/** 横过来的大图：铺满的读数和声音。 */
@Composable
private fun TimerFull(state: State<AcousticTimerUiState>) = FullContent {
    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
        Seconds(state, fullReadingStyle(168.dp), fullUnitStyle())
    }
    SoundTrackPlot(state, Modifier.fillMaxWidth().height(120.dp), dash = 8.dp)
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

/** 每次的结果，最新的在前；还没有时整张卡片不出现。 */
@Composable
private fun Results(history: List<TimerRecord>) {
    val motion = ToolboxTheme.motion
    // 清空时卡片收起来的途中还画着原来的几行
    val rows = rememberLastNonNull(history.ifEmpty { null }).orEmpty()
    val rowMotion = rememberRowMotion()
    AnimatedVisibility(history.isNotEmpty(), enter = motion.expandEnter(), exit = motion.collapseExit()) {
        val fades = rememberRowFades()
        LookaheadScope {
            val lookahead = takeIf { rowMotion }
            ReadingList {
                rows.forEachIndexed { i, record ->
                    key(record.number) {
                        fades.MotionRow(lookahead) {
                            ReadingRow(
                                label = record.number.toString(),
                                value = formatFixed(record.seconds, 3),
                                unit = stringResource(R.string.actimer_unit_seconds),
                                first = i == 0,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---- 预览 ----

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

private val sampleHistory = listOf(
    TimerRecord(4, 1.284),
    TimerRecord(3, 0.917),
    TimerRecord(2, 2.051),
    TimerRecord(1, 1.402),
)

/** 一段假的声音：[claps] 是几处响声在第几条，[timed] 是在计时的那几条。 */
private fun sampleTrack(claps: List<Int> = emptyList(), timed: (Int) -> Boolean = { false }): SoundTrack {
    val random = Random(5)
    return SoundTrack(
        levels = FloatArray(SoundTrackRecorder.BARS) { i ->
            val quiet = 3f + random.nextFloat() * 4f
            claps.filter { it <= i }.maxOfOrNull { 46f - (i - it) * 14f }?.coerceAtLeast(quiet) ?: quiet
        },
        timed = BooleanArray(SoundTrackRecorder.BARS, timed),
        filled = 1f,
    )
}

private val timingTrack = sampleTrack(listOf(6, 22, 40)) { it in 6..22 || it >= 40 }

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
        snapshot = TimerSnapshot(TimerPhase.TIMING, 0.732, ambientDbfs = -62f, triggerDbfs = -42f, track = timingTrack),
        history = sampleHistory,
    ),
)

@Preview(name = "声学秒表 · 全屏", widthDp = 390, heightDp = 844)
@Composable
private fun TimerFullPreview() = TimerPreview(
    AcousticTimerUiState(
        listening = true,
        snapshot = TimerSnapshot(TimerPhase.TIMING, 12.483, ambientDbfs = -62f, triggerDbfs = -42f, track = timingTrack),
    ),
    fullscreen = true,
)

@Preview(name = "声学秒表 · 上次结果", widthDp = 390, heightDp = 844)
@Composable
private fun TimerLastPreview() = TimerPreview(
    AcousticTimerUiState(mode = TimerMode.CONTINUOUS, history = sampleHistory, track = sampleTrack(listOf(4, 15, 24, 31)) { it in 4..31 }),
)

@Preview(name = "声学秒表 · 等第一声", widthDp = 390, heightDp = 844)
@Composable
private fun TimerWaitingPreview() = TimerPreview(
    AcousticTimerUiState(
        listening = true,
        snapshot = TimerSnapshot(TimerPhase.WAITING, null, ambientDbfs = -62f, triggerDbfs = -42f, track = sampleTrack()),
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
        snapshot = TimerSnapshot(TimerPhase.STOPPED, 1.284, ambientDbfs = -62f, triggerDbfs = -42f, track = sampleTrack(listOf(20))),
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
        snapshot = TimerSnapshot(TimerPhase.TIMING, 125.408, ambientDbfs = -62f, triggerDbfs = -42f, track = timingTrack),
        history = listOf(TimerRecord(7, 3.006), TimerRecord(6, 0.021), TimerRecord(5, 61.5)) + sampleHistory,
    ),
)
