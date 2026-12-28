package dev.toolbox.feature.scope

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ImmersiveMode
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** 示波器入口。签名固定，导航图直接调用。 */
@Composable
fun ScopeRoute(nav: AppNavigator) {
    val vm = appViewModel { ScopeViewModel(it.sources.microphone, options = it.options.of(ToolId.OSCILLOSCOPE)) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    // 全屏看波形时隐藏系统栏；离开页面时恢复
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    ImmersiveMode(fullscreen)
    ScopeScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggleFreeze = vm::toggleFreeze,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onRetry = vm::retry,
        onSelectTimebase = vm::selectTimebase,
        fullscreen = fullscreen,
        onFullscreen = { fullscreen = it },
    )
}

/**
 * 示波器页面（无状态）：主读数区（波形、横轴，异常时中间写一句状态）、三格读数（峰峰值、频率、RMS）、时基选择。
 * 平时不画纵轴刻度；点波形全屏看，全屏时波形沿屏幕长边横着画，带纵轴刻度和横轴。
 *
 * @param fullscreen 正在全屏看波形。
 * @param onFullscreen 点波形时 true，点全屏画面或按返回时 false。
 */
@Composable
fun ScopeScreen(
    state: ScopeUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggleFreeze: () -> Unit,
    onRawData: () -> Unit,
    onRetry: () -> Unit = {},
    onSelectTimebase: (Int) -> Unit = {},
    fullscreen: Boolean = false,
    onFullscreen: (Boolean) -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val frozen = state.frozen
    ToolScaffold(
        title = stringResource(R.string.tool_oscilloscope),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.scope_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (frozen) R.string.scope_frozen else R.string.scope_freeze),
                        onClick = onToggleFreeze,
                        modifier = Modifier.fillMaxWidth(),
                        active = frozen,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = frozen || (permission.isReady && state.canFreeze),
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.scope_info_title),
                closeContentDescription = stringResource(R.string.scope_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.scope_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.scope_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.scope_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.scope_info_failure)),
                ),
            )
            ScopeFullscreen(visible = fullscreen, state = state, onExit = { onFullscreen(false) })
        },
    ) {
        val failure = state.failure
        val slot = when {
            !permission.isReady && !frozen -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、波形区之间按种类换（淡出淡入、高度过渡）；波形和读数变化不触发过渡
        PanelSwap(target = slot, key = { it::class }, modifier = Modifier.fillMaxWidth(), label = "scope-panel") { shown ->
            when (shown) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.scope_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> MicFailurePanel(shown.failure, onRetry)
                PanelSlot.Reading -> ScopePanel(state, onFullscreen = { onFullscreen(true) })
            }
        }
        val m = state.measurements
        val missing = stringResource(R.string.value_missing)
        val frequency = m?.frequencyHz?.let { hz ->
            val (text, khz) = ScopeMath.formatFrequency(hz)
            stringResource(if (khz) R.string.scope_khz else R.string.scope_hz, text)
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.scope_peak_to_peak),
                value = m?.let { ScopeMath.formatPeakToPeak(it.peakToPeak) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.scope_frequency),
                value = frequency ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.scope_rms),
                value = m?.let { ScopeMath.formatDb(it.rmsDbfs) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ControlCard(title = stringResource(R.string.scope_timebase_title)) {
            OptionGroup(
                labels = Timebase.entries.map { stringResource(R.string.scope_timebase_option, it.millisPerDivision) },
                selectedIndex = state.timebase.ordinal,
                onSelect = onSelectTimebase,
            )
        }
    }
}

/** 横轴中间的状态（异常时才有）和读屏念的整句说明。 */
private class ScopeStatus(val axis: String?, val description: String)

@Composable
private fun scopeStatus(state: ScopeUiState): ScopeStatus {
    val trace = state.trace
    val statusText = stringResource(
        when {
            trace != null && state.triggered -> R.string.scope_triggered
            trace != null -> R.string.scope_free_run
            state.frozen -> R.string.scope_frozen_too_short
            state.noSignal -> R.string.scope_no_signal
            else -> R.string.scope_listening
        },
    )
    // 横轴中间只写「未触发」和冻结时采样不够；正常触发、刚开始听、没有信号时空着
    val axis = statusText.takeIf { (trace != null && !state.triggered) || (trace == null && state.frozen) }
    val description = if (trace != null) {
        stringResource(
            R.string.scope_waveform_description,
            stringResource(R.string.scope_timebase_label, state.timebase.millisPerDivision),
            stringResource(R.string.scope_axis_scale, ScopeMath.formatScale(state.scale)),
            statusText,
        )
    } else {
        stringResource(R.string.scope_waveform_empty, statusText)
    }
    return ScopeStatus(axis, description)
}

/**
 * 主读数区：只有波形（4 × 4 格，中线加粗），四周留白一样，不挂任何标签。不画纵轴刻度和横轴
 * （全屏时才有，时间窗看下面的时基）；没触发等状态只念在读屏的描述里，全屏时写在横轴中间。点波形进全屏。
 */
@Composable
private fun ScopePanel(state: ScopeUiState, onFullscreen: () -> Unit) {
    val category = Category.SOUND.color
    val status = scopeStatus(state)
    val fullscreenLabel = stringResource(R.string.scope_fullscreen_action)
    InstrumentPanel(category.container) {
        Waveform(
            trace = state.trace,
            scale = state.scale,
            modifier = Modifier
                .fillMaxWidth()
                .height(WaveformHeight)
                .pressable(onClickLabel = fullscreenLabel, onClick = onFullscreen)
                .semantics { contentDescription = status.description },
            zeroLine = true,
        )
    }
}

/**
 * 全屏时的横轴：左边 0、右边时间窗，中间是 [status]（可为空）。先留出纵轴那一栏（[unitWidth]），
 * 写纵轴的单位，横轴和波形左右对齐。
 */
@Composable
private fun TimeAxisRow(timebase: Timebase, status: String?, unitWidth: Dp) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val axis = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { }) {
        Text(
            text = stringResource(R.string.scope_axis_unit),
            style = axis,
            color = category.onContainerSecondary,
            textAlign = TextAlign.End,
            modifier = Modifier.width(unitWidth),
        )
        Spacer(Modifier.width(AxisGap))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.scope_axis_start), style = axis, color = category.onContainerSecondary)
            // 两头的刻度先量，状态用剩下的宽度，放不下时在中间折行
            Text(
                text = status.orEmpty(),
                style = typography.labelSmall,
                color = category.onContainerSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(horizontal = 8.dp),
            )
            Text(
                stringResource(R.string.scope_axis_end, timebase.millisPerDivision * ScopeMath.DIVISIONS_X),
                style = axis,
                color = category.onContainerSecondary,
            )
        }
    }
}

/**
 * 全屏看波形：分类色铺满，波形沿屏幕长边横着画（竖着拿手机时内容转 90°，把手机横过来看），
 * 左边是纵轴刻度，下面是横轴。波形照常实时更新、照常能冻结（冻结后进来看的是冻结的那一屏）。
 * 点任意处或按返回退出；进入、退出时淡入淡出（「减少动态效果」时直接出现、消失）。
 */
@Composable
private fun ScopeFullscreen(visible: Boolean, state: ScopeUiState, onExit: () -> Unit) {
    BackHandler(enabled = visible, onBack = onExit)
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible = visible, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        val category = Category.SOUND.color
        val typography = ToolboxTheme.typography
        val axis = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
        val axisWidth = rememberAxisWidth(axis, stringResource(R.string.scope_axis_unit))
        val status = scopeStatus(state)
        // 刻度淡出时还按最后的量程写
        val axisScale = rememberLastNonNull(state.scale.takeIf { state.trace != null }) ?: state.scale
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(category.container)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.scope_exit_fullscreen),
                    onClick = onExit,
                )
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .sideways()
                    .padding(FullscreenMargin),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    VerticalAxis(
                        labels = remember(axisScale) { ScopeMath.axisLabels(axisScale) },
                        showScale = state.trace != null,
                        style = axis,
                        color = category.onContainerSecondary,
                        modifier = Modifier
                            .width(axisWidth)
                            .fillMaxHeight(),
                    )
                    Spacer(Modifier.width(AxisGap))
                    Waveform(
                        trace = state.trace,
                        scale = state.scale,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics { contentDescription = status.description },
                        zeroLine = true,
                    )
                }
                TimeAxisRow(timebase = state.timebase, status = status.axis, unitWidth = axisWidth)
            }
        }
    }
}

/**
 * 把内容转 90°（顺时针）铺满：按交换了宽高的尺寸量内容，再转过来放回原来的框里。
 * 竖屏时内容就沿长边排；不转 Activity，所以进出全屏不会重建页面、不打断麦克风。
 */
private fun Modifier.sideways(): Modifier = layout { measurable, constraints ->
    val w = constraints.maxWidth
    val h = constraints.maxHeight
    val placeable = measurable.measure(Constraints.fixed(h, w))
    layout(w, h) {
        placeable.placeWithLayer((w - h) / 2, (h - w) / 2) { rotationZ = 90f }
    }
}

/**
 * 纵轴刻度这一栏的宽度：取所有量程下最宽的刻度（和单位）。自动换挡时刻度的位数会变，栏宽固定，
 * 波形和格子才不会跟着左右挪。只在字号、密度变了时重新量。
 */
@Composable
private fun rememberAxisWidth(style: TextStyle, unit: String): Dp {
    val measurer = rememberTextMeasurer()
    val px = remember(measurer, style, unit) {
        // 数字是等宽的（tnum），同样的写法字数越多越宽；正负号宽度可能不同，字数最多的几个都量
        val labels = ScopeMath.SCALE_STEPS.flatMap { ScopeMath.axisLabels(it) }.distinct()
        val longest = labels.maxOf { it.length }
        (labels.filter { it.length == longest } + unit).maxOf { measurer.measure(it, style).size.width }
    }
    return with(LocalDensity.current) { px.toDp() }
}

/**
 * 纵轴刻度（[ScopeMath.axisLabels]），右对齐，竖直方向对着波形区的上沿、横格线和下沿：
 * 中间三个以格线为中心，最上、最下两个分别贴顶、贴底，不出波形区。
 * 刻度文字只在量程变了时重新量；装饰性的，读屏念波形的说明（里面有每格多少 FS）。
 *
 * @param showScale 为 false（还没有波形）时只标中线的 0：这时量程没有意义。
 */
@Composable
private fun VerticalAxis(labels: List<String>, showScale: Boolean, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val layouts = remember(labels, measurer, style) { labels.map { measurer.measure(it, style) } }
    val zero = ScopeMath.DIVISIONS_Y / 2
    val scalePresence = rememberPresence(showScale)
    Canvas(modifier) {
        layouts.forEachIndexed { i, layout ->
            val h = layout.size.height.toFloat()
            val top = (size.height * i / ScopeMath.DIVISIONS_Y - h / 2f).coerceIn(0f, (size.height - h).coerceAtLeast(0f))
            drawText(
                layout,
                color = color,
                topLeft = Offset(size.width - layout.size.width, top),
                alpha = if (i == zero) 1f else scalePresence.value,
            )
        }
    }
}

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/** 波形区的高度。 */
private val WaveformHeight = 200.dp

/** 纵轴刻度和波形之间的间距。 */
private val AxisGap = 6.dp

/** 全屏时波形四周的留白。 */
private val FullscreenMargin = 24.dp

/**
 * 波形区：4 × 4 的格子，波形从左到右是整个时间窗，纵向 ±[ScopeMath.DIVISIONS_Y] / 2 格（每格 [scale] FS）。
 *
 * 每个点有上下两个值（时间窗里的采样比点多时取包络），按「上一点的末端离哪头近就先画哪头」连成一条线，
 * 尖峰不丢，也不会画出多余的斜线。超出上下边的部分裁掉。
 *
 * 有了波形时淡入，没有了画着最后的样子淡出；换时基时中间空着的那一两帧也就不会闪一下空屏。
 */
@Composable
private fun Waveform(trace: ScopeTrace?, scale: Float, modifier: Modifier = Modifier, zeroLine: Boolean = false) {
    val colors = ToolboxTheme.colors
    val path = remember { Path() }
    val shown = rememberLastNonNull(trace?.let { it to scale })
    val presence = rememberPresence(trace != null)
    // 波形的线型每帧都一样，按像素宽记住，不在绘制里每帧新建
    val lineWidth = with(LocalDensity.current) { 3.dp.toPx() }
    val line = remember(lineWidth) { Stroke(width = lineWidth, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    Canvas(modifier.clipToBounds()) {
        val grid = 2.dp.toPx()
        for (i in 1 until ScopeMath.DIVISIONS_X) {
            val x = size.width * i / ScopeMath.DIVISIONS_X
            drawLine(colors.meterOff, Offset(x, 0f), Offset(x, size.height), grid)
        }
        for (i in 1 until ScopeMath.DIVISIONS_Y) {
            val y = size.height * i / ScopeMath.DIVISIONS_Y
            // 中线（0）可以画粗一点，作为波形上下对称的参照
            val bold = zeroLine && i == ScopeMath.DIVISIONS_Y / 2
            drawLine(colors.meterOff, Offset(0f, y), Offset(size.width, y), if (bold) grid * 2f else grid)
        }
        val (wave, step) = shown ?: return@Canvas
        if (wave.size < 2 || step <= 0f) return@Canvas
        val mid = size.height / 2f
        // 半屏高度对应 DIVISIONS_Y / 2 格
        val pxPerFs = mid / (step * ScopeMath.DIVISIONS_Y / 2f)
        val limit = size.height
        fun y(v: Float): Float = (mid - v * pxPerFs).coerceIn(-limit, 2f * limit)
        path.reset()
        var lastY = 0f
        val stepX = size.width / (wave.size - 1)
        for (k in 0 until wave.size) {
            val x = k * stepX
            val lo = y(wave.min[k])
            val hi = y(wave.max[k])
            if (k == 0) {
                path.moveTo(x, lo)
                if (hi != lo) path.lineTo(x, hi)
                lastY = hi
                continue
            }
            // 不用 Pair（每个点都会装箱两个 Float）
            val loFirst = abs(lo - lastY) <= abs(hi - lastY)
            val first = if (loFirst) lo else hi
            val second = if (loFirst) hi else lo
            path.lineTo(x, first)
            if (second != first) path.lineTo(x, second)
            lastY = second
        }
        drawPath(path, colors.ink, alpha = presence.value, style = line)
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
                    MicFailure.OPEN_FAILED -> R.string.scope_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.scope_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.scope_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

/** 预览用：220 Hz 加一点三次谐波，5 ms / 格（20 ms 的时间窗），峰值约 [amplitude] FS。 */
private fun sampleTrace(amplitude: Double = 0.4): ScopeTrace {
    val n = ScopeMath.TRACE_POINTS
    val v = FloatArray(n) { k ->
        val phase = 2 * PI * 220.0 * (k.toDouble() / (n - 1) * 0.020)
        (amplitude * (sin(phase) * 0.8 + 0.25 * sin(3 * phase + 0.6))).toFloat()
    }
    return ScopeTrace(v, v.copyOf())
}

private val sampleState = ScopeUiState(
    trace = sampleTrace(),
    triggered = true,
    scale = 0.2f,
    measurements = ScopeMeasurements(peakToPeak = 0.82f, rmsDbfs = -10.3f, frequencyHz = 220.4, triggered = true),
)

@Composable
private fun ScopePreview(state: ScopeUiState, permission: PermissionUiState = granted, fullscreen: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        ScopeScreen(state, permission, {}, {}, {}, {}, fullscreen = fullscreen)
    }
}

@Preview(name = "示波器 · 全屏", widthDp = 390, heightDp = 844)
@Composable
private fun ScopeFullscreenPreview() = ScopePreview(sampleState, fullscreen = true)

@Preview(name = "示波器 · 有波形", widthDp = 390, heightDp = 844)
@Composable
private fun ScopeTracePreview() = ScopePreview(sampleState)

@Preview(name = "示波器 · 很安静 · 刻度四位小数", widthDp = 360, heightDp = 800)
@Composable
private fun ScopeQuietPreview() = ScopePreview(sampleState.copy(trace = sampleTrace(amplitude = 0.0008), scale = 0.0005f))

@Preview(name = "示波器 · 已冻结 · 自由运行", widthDp = 390, heightDp = 844)
@Composable
private fun ScopeFrozenPreview() = ScopePreview(sampleState.copy(triggered = false, frozen = true))

@Preview(name = "示波器 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun ScopeNoSignalPreview() = ScopePreview(ScopeUiState(noSignal = true))

@Preview(name = "示波器 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun ScopeFailedPreview() = ScopePreview(ScopeUiState(failure = MicFailure.STREAM_ERROR))

@Preview(name = "示波器 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun ScopePermissionPreview() =
    ScopePreview(ScopeUiState(), PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested))

@Preview(name = "示波器 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun ScopeNarrowPreview() = ScopePreview(
    sampleState.copy(
        timebase = Timebase.MS_1,
        measurements = ScopeMeasurements(peakToPeak = 0.0123f, rmsDbfs = -45.6f, frequencyHz = 12_345.0, triggered = true),
    ),
)
