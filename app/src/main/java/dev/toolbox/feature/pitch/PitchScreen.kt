package dev.toolbox.feature.pitch

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SubOptionCard
import dev.toolbox.ui.components.SubOptions
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLiveReading
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberPhrase
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest

/** 音高页入口。签名固定，导航图直接调用。 */
@Composable
fun PitchRoute(nav: AppNavigator) {
    val vm = appViewModel { PitchViewModel(it.sources.microphone, options = it.options.of(ToolId.PITCH)) }
    // 有声音时读数每秒变几十次：只把 State 传下去，写数字的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    val listening by rememberStructure(state) { !state.value.paused && state.value.failure == null }
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    KeepScreenOn(gate.state.isReady && listening)
    PitchScreen(
        state = state,
        curve = vm.curve,
        permission = gate.state,
        onBack = nav::back,
        actions = PitchActions(
            onPermission = gate::performNextAction,
            onRetry = vm::retry,
            onView = vm::selectView,
            onReference = vm::selectReference,
            onTogglePause = vm::togglePause,
            onClear = vm::clear,
        ),
    )
}

/** 页面上能做的事。 */
class PitchActions(
    val onPermission: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onView: (PitchView) -> Unit = {},
    val onReference: (Int) -> Unit = {},
    val onTogglePause: () -> Unit = {},
    val onClear: () -> Unit = {},
)

/** 决定版式的那几样，变了才重组；有声音时每帧都变的读数、统计不在里面。 */
private data class PitchLayout(
    val view: PitchView,
    val referenceIndex: Int,
    val paused: Boolean,
    val failure: MicFailure?,
    val hasData: Boolean,
) {
    constructor(state: PitchUiState) : this(state.view, state.referenceIndex, state.paused, state.failure, state.hasData)
}

/**
 * 音高页面（无状态）：主读数区上面总是音名和频率，下面按「偏差 / 曲线」换图；再下面两格读数跟着换，最后是参考音。
 *
 * @param state 读数在写数字的地方才读，页面本身只看 [PitchLayout]。
 * @param curve 最近 10 秒的曲线，只有看着「曲线」时才收。
 */
@Composable
fun PitchScreen(
    state: State<PitchUiState>,
    curve: StateFlow<PitchCurve>,
    permission: PermissionUiState,
    onBack: () -> Unit,
    actions: PitchActions,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val layout by rememberStructure(state) { PitchLayout(state.value) }
    val paused = layout.paused
    ToolScaffold(
        title = stringResource(R.string.tool_pitch),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.pitch_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (paused) R.string.pitch_paused else R.string.pitch_pause),
                        onClick = actions.onTogglePause,
                        modifier = Modifier.fillMaxWidth(),
                        active = paused,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = paused || (permission.isReady && layout.failure == null),
                    )
                },
                secondary = {
                    SecondaryActionButton(stringResource(R.string.pitch_clear), actions.onClear, enabled = layout.hasData)
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.pitch_info_title),
                closeContentDescription = stringResource(R.string.pitch_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.pitch_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.pitch_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.pitch_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.pitch_info_failure)),
                ),
            )
        },
    ) {
        val failure = layout.failure
        val slot = when {
            !permission.isReady && !paused -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、读数区之间按种类换（淡出淡入、高度过渡）；读数变化不触发过渡
        PanelSwap(target = slot, key = { it::class }, modifier = Modifier.fillMaxWidth(), label = "pitch-panel") { shown ->
            when (shown) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.pitch_rationale),
                    onAction = actions.onPermission,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> MicFailurePanel(shown.failure, actions.onRetry)
                PanelSlot.Reading -> PitchPanel(state, layout.view, curve)
            }
        }
        SegmentedToggle(
            labels = stringArrayResource(R.array.pitch_views).toList(),
            selectedIndex = layout.view.ordinal,
            onSelect = { actions.onView(PitchView.entries[it]) },
        )
        StatTiles(state, layout.view)
        SubOptionCard(
            options = SubOptions(
                key = "reference",
                label = stringResource(R.string.pitch_reference_title),
                labels = PitchMath.REFERENCE_OPTIONS_HZ.map { stringResource(R.string.pitch_hz, PitchMath.formatReference(it)) },
                selectedIndex = layout.referenceIndex,
            ),
            gap = 0.dp,
            onSelect = actions.onReference,
        )
    }
}

/** 两格读数：看偏差时是偏差和清晰度，看曲线时是中位数和常用范围。 */
@Composable
private fun StatTiles(state: State<PitchUiState>, view: PitchView) {
    val motion = ToolboxTheme.motion
    AnimatedContent(targetState = view, transitionSpec = { motion.contentSwap() }, label = "pitch-tiles") { shown ->
        ReadingCardRow {
            when (shown) {
                PitchView.DEVIATION -> {
                    ReadingTile(
                        label = stringResource(R.string.pitch_deviation),
                        value = { state.value.reading?.let { PitchMath.formatCents(it.centsShown) } },
                        unit = stringResource(R.string.pitch_cents_axis_label),
                    )
                    ReadingTile(
                        label = stringResource(R.string.pitch_clarity),
                        value = { state.value.reading?.let { PitchMath.formatClarity(it.clarity) } },
                        unit = null,
                    )
                }
                PitchView.CURVE -> {
                    val unit = stringResource(R.string.pitch_hz_unit)
                    ReadingTile(
                        label = stringResource(R.string.pitch_median),
                        value = { state.value.stats?.let { CurveMath.formatHz(it.medianHz) } },
                        unit = unit,
                    )
                    ReadingTile(
                        label = stringResource(R.string.pitch_usual_range),
                        value = { state.value.stats?.let { CurveMath.formatRange(it.lowHz, it.highHz) } },
                        unit = unit,
                    )
                }
            }
        }
    }
}

/** 主读数区：音名和频率，下面是偏差条或者曲线。高度固定，换图时不变高。 */
@Composable
private fun PitchPanel(state: State<PitchUiState>, view: PitchView, curve: StateFlow<PitchCurve>) {
    val motion = ToolboxTheme.motion
    val resources = LocalResources.current
    InstrumentPanel(Category.SOUND.color.container) {
        Column(Modifier.fillMaxWidth().height(PanelHeight)) {
            NoteReading(state)
            AnimatedContent(
                targetState = view,
                modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp),
                transitionSpec = { motion.contentSwap() },
                label = "pitch-view",
            ) { shown ->
                when (shown) {
                    PitchView.DEVIATION -> Column(Modifier.fillMaxSize()) {
                        Spacer(Modifier.weight(1f))
                        CentsBar(state)
                        CentsAxis()
                        Spacer(Modifier.weight(0.4f))
                    }
                    PitchView.CURVE -> PitchCurvePlot(
                        state = state,
                        curve = curve,
                        modifier = Modifier.fillMaxSize().spoken {
                            val stats = state.value.stats
                            if (stats != null) {
                                resources.getString(
                                    R.string.pitch_curve_description,
                                    CurveMath.formatHz(stats.medianHz),
                                    CurveMath.formatRange(stats.lowHz, stats.highHz),
                                )
                            } else {
                                resources.getString(R.string.pitch_curve_description_empty)
                            }
                        },
                    )
                }
            }
        }
    }
}

private val PanelHeight = 230.dp

/**
 * 音名和频率，底边对齐。没有读数时先空着；等久了音名写「—」，频率的位置说明原因（声音太小、没有明确的音高……）。
 * 「听到了 ↔ 没听到」之间淡入淡出，一直有声时换音名直接换。
 */
@Composable
private fun NoteReading(state: State<PitchUiState>) {
    val typography = ToolboxTheme.typography
    val colors = ToolboxTheme.colors
    val resources = LocalResources.current
    val missing = stringResource(R.string.value_missing)
    val note = rememberLiveReading(missing = null) { state.value.reading?.let { PitchMath.noteLabel(it.midi) } }
    val hertz = rememberPhrase(R.string.pitch_hz)
    val hz = rememberLiveReading(missing = null) { state.value.reading?.let { hertz(PitchMath.formatHz(it.frequencyHz)) } }
    val heard = !note.absent
    val status by rememberStructure(state) { state.value.status }
    // 为什么没有读数，只在没有读数时显示
    val statusText = stringResource(
        when (status) {
            PitchStatus.QUIET -> R.string.pitch_status_quiet
            PitchStatus.UNCLEAR -> R.string.pitch_status_unclear
            PitchStatus.NO_SIGNAL -> R.string.pitch_no_signal
            else -> R.string.pitch_status_listening
        },
    )
    val longWait = rememberLongWait(!heard)
    val line = when {
        heard -> NoteLine(note.text, hz.text, "")
        // 没有信号时不写字，只留「—」（读屏照样念原因）
        longWait -> NoteLine({ missing }, null, if (status == PitchStatus.NO_SIGNAL) "" else statusText)
        else -> NoteLine({ "" }, null, "")
    }
    val swap = rememberValueSwap(if (heard) PitchStatus.PITCHED else status.takeIf { longWait }, line, waiting = !heard)
    val (shownNote, shownHz, shownStatus) = swap.shown
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = swap.alpha() }
            .spoken(clear = false) {
                val reading = state.value.reading
                if (reading != null) {
                    resources.getString(
                        R.string.pitch_reading_description,
                        PitchMath.noteLabel(reading.midi),
                        PitchMath.formatHz(reading.frequencyHz),
                        PitchMath.formatCents(reading.centsShown),
                    )
                } else {
                    resources.getString(R.string.pitch_no_reading_description, statusText)
                }
            },
    ) {
        // 带升号的音名（A#2）更宽，放不下时字号缩小；行高仍按原字号占着，主读数区不随音名变矮
        NumericText(
            text = shownNote,
            style = typography.readingPanelCompact,
            color = colors.ink,
            keepLineHeight = true,
            modifier = Modifier
                .weight(1f, fill = false)
                .alignByBaseline(),
        )
        Spacer(Modifier.width(12.dp))
        if (shownHz != null) {
            NumericText(
                text = shownHz,
                style = typography.readingStat,
                color = colors.ink,
                modifier = Modifier.alignByBaseline(),
                autoShrink = false,
            )
        } else {
            // 和音名底边对齐；它比音名先量，太长时自己折行，音名的「—」用剩下的宽度
            Text(
                text = shownStatus,
                style = typography.bodyStrong,
                color = Category.SOUND.color.onContainerSecondary,
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

/** 偏差条下面的刻度字。 */
@Composable
private fun CentsAxis() {
    val typography = ToolboxTheme.typography
    val color = Category.SOUND.color.onContainerSecondary
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).clearAndSetSemantics { }, horizontalArrangement = Arrangement.SpaceBetween) {
        val axis = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
        Text(stringResource(R.string.pitch_cents_axis_low), style = axis, color = color)
        Text(stringResource(R.string.pitch_cents_axis_label), style = typography.labelSmall, color = color)
        Text(stringResource(R.string.pitch_cents_axis_high), style = axis, color = color)
    }
}

/** 主读数区那一行写什么：音名和频率（写的时候才读），或者「—」和原因；[hz] 为 null 时写 [status]。 */
private data class NoteLine(val note: () -> String, val hz: (() -> String)?, val status: String)

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/**
 * 偏差条：浅色底轨、正中一条竖线（音准），白色圆点在 −50..+50 音分之间移动，超出的贴边。
 * 圆点位置按读数过渡（不回弹）追着读数走，在绘制阶段读，读数变化只重画这一条。
 * 听到声音时圆点在当时的位置淡入，没声音了停在原处淡出。
 */
@Composable
private fun CentsBar(state: State<PitchUiState>) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val spec = remember(motion) { motion.readingFollow<Float>() }
    val heard by rememberStructure(state) { state.value.reading != null }
    val presence = rememberPresence(heard)
    val position = remember {
        val cents = Snapshot.withoutReadObservation { state.value.reading?.cents }
        Animatable(cents?.let(PitchMath::centsPosition) ?: 0.5f)
    }
    LaunchedEffect(state, spec) {
        snapshotFlow { state.value.reading?.cents }.collectLatest { cents ->
            if (cents == null) return@collectLatest
            val target = PitchMath.centsPosition(cents)
            // 还看不见时直接放到位，不从上一次停的地方滑过来
            if (presence.value == 0f) position.snapTo(target) else position.animateTo(target, spec)
        }
    }
    // 圆点的描边每帧都一样，按像素宽记住，不在绘制里每帧新建
    val borderPx = with(LocalDensity.current) { 4.dp.toPx() }
    val ring = remember(borderPx) { Stroke(borderPx) }
    LiveCanvas(
        Modifier
            .fillMaxWidth()
            .height(32.dp),
    ) {
        val trackH = 8.dp.toPx()
        val dot = 24.dp.toPx()
        val inset = dot / 2f
        drawRoundRect(
            color = colors.meterOff,
            topLeft = Offset(0f, (size.height - trackH) / 2f),
            size = Size(size.width, trackH),
            cornerRadius = CornerRadius(trackH / 2f),
        )
        val markW = 4.dp.toPx()
        val markH = 28.dp.toPx()
        drawRoundRect(
            color = colors.ink,
            topLeft = Offset(size.width / 2f - markW / 2f, (size.height - markH) / 2f),
            size = Size(markW, markH),
            cornerRadius = CornerRadius(markW / 2f),
        )
        val alpha = presence.value
        if (alpha > 0f) {
            // 圆点的圆心在两端各留半个圆点，贴边时也是完整的
            val x = inset + position.value * (size.width - 2f * inset)
            val center = Offset(x, size.height / 2f)
            drawCircle(colors.card, radius = dot / 2f, center = center, alpha = alpha)
            drawCircle(colors.ink, radius = dot / 2f - ring.width / 2f, center = center, alpha = alpha, style = ring)
        }
    }
}

/** 麦克风打不开或中途断了：占主读数区的位置，说明原因，给「重试」。 */
@Composable
private fun MicFailurePanel(failure: MicFailure, onRetry: () -> Unit) {
    InstrumentPanel(
        containerColor = Category.SOUND.color.container,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(
                when (failure) {
                    MicFailure.OPEN_FAILED -> R.string.pitch_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.pitch_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.pitch_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

private val sampleReading = PitchReading(frequencyHz = 444.6, midi = 69, cents = 18.0, centsShown = 18, clarity = 0.94f)

/** 预览用的一段说话：几句话之间有停顿，每句里几个音节，句尾往下走；最后几个点正在说话。 */
private val speech = PitchCurve(
    FloatArray(PitchHistory.TRACE_POINTS) { i ->
        val t = i / 50.0
        val phrase = t % 2.5
        when {
            i >= PitchHistory.TRACE_POINTS - 12 -> 180f
            phrase > 1.9 || phrase % 0.38 > 0.32 -> Float.NaN
            else -> (171 + (0.95 - phrase) / 0.95 * 14 + sin(phrase % 0.38 / 0.32 * Math.PI) * 4 + sin(t * 1.3 + 0.5) * 5).toFloat()
        }
    },
)

/** 预览用的一段旋律：六个音。 */
private val melody = PitchCurve(
    FloatArray(PitchHistory.TRACE_POINTS) { i ->
        val notes = doubleArrayOf(392.0, 440.0, 493.9, 587.3, 493.9, 440.0)
        val at = i * notes.size / PitchHistory.TRACE_POINTS.toDouble()
        if (at % 1 > 0.86 && i < PitchHistory.TRACE_POINTS - 80) Float.NaN else (notes[at.toInt()] * (1.004 + 0.006 * sin(i * 0.4))).toFloat()
    },
)

private val speaking = PitchUiState(
    view = PitchView.CURVE,
    reading = PitchReading(frequencyHz = 180.0, midi = 54, cents = -47.0, centsShown = -47, clarity = 0.93f),
    status = PitchStatus.PITCHED,
    traced = true,
    stats = PitchStats(medianHz = 171.4, lowHz = 148.2, highHz = 197.6, voicedSeconds = 23.0),
)

@Composable
private fun PitchPreview(state: PitchUiState, curve: PitchCurve = PitchCurve.EMPTY, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        PitchScreen(rememberUpdatedState(state), remember(curve) { MutableStateFlow(curve) }, permission, {}, PitchActions())
    }
}

@Preview(name = "音高 · 偏差", widthDp = 390, heightDp = 844)
@Composable
private fun PitchReadingPreview() = PitchPreview(PitchUiState(reading = sampleReading, status = PitchStatus.PITCHED))

@Preview(name = "音高 · 曲线，说话", widthDp = 390, heightDp = 844)
@Composable
private fun PitchCurvePreview() = PitchPreview(speaking, speech)

@Preview(name = "音高 · 曲线，旋律", widthDp = 390, heightDp = 844)
@Composable
private fun PitchMelodyPreview() = PitchPreview(
    PitchUiState(
        view = PitchView.CURVE,
        reading = sampleReading,
        status = PitchStatus.PITCHED,
        traced = true,
        window = CurveMath.window(melody.values, CurveWindow.SPEECH),
        stats = PitchStats(medianHz = 442.0, lowHz = 392.0, highHz = 587.0, voicedSeconds = 8.6),
    ),
    melody,
)

@Preview(name = "音高 · 升号，已暂停，442 Hz", widthDp = 390, heightDp = 844)
@Composable
private fun PitchPausedPreview() = PitchPreview(
    PitchUiState(
        referenceIndex = 1,
        reading = PitchReading(frequencyHz = 1108.7, midi = 85, cents = -7.0, centsShown = -7, clarity = 0.91f),
        status = PitchStatus.PITCHED,
        paused = true,
    ),
)

@Preview(name = "音高 · 声音太小", widthDp = 390, heightDp = 844)
@Composable
private fun PitchQuietPreview() = PitchPreview(PitchUiState(status = PitchStatus.QUIET))

@Preview(name = "音高 · 曲线，等待", widthDp = 390, heightDp = 844)
@Composable
private fun PitchCurveWaitingPreview() = PitchPreview(PitchUiState(view = PitchView.CURVE))

@Preview(name = "音高 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun PitchFailedPreview() = PitchPreview(PitchUiState(failure = MicFailure.OPEN_FAILED))

@Preview(name = "音高 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun PitchPermissionPreview() =
    PitchPreview(PitchUiState(), permission = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested))

@Preview(name = "音高 · 窄屏大字", widthDp = 360, heightDp = 900, fontScale = 1.3f)
@Composable
private fun PitchNarrowPreview() = PitchPreview(speaking, speech)
