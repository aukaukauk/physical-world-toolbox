package dev.toolbox.feature.scope

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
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
import dev.toolbox.ui.components.ImmersiveMode
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LineMesh
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.liveDraw
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.sideways
import dev.toolbox.ui.components.spoken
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
    val state = vm.state.collectAsStateWhenSettled()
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

/** 决定版式和按钮的那部分状态。波形每 20 ms 一换、读数每秒约 5 次，不放进来。 */
private data class ScopeLook(val frozen: Boolean, val canFreeze: Boolean, val failure: MicFailure?, val timebase: Timebase) {
    constructor(state: ScopeUiState) : this(state.frozen, state.canFreeze, state.failure, state.timebase)
}

/**
 * 示波器页面（无状态）：主读数区（波形、横轴，异常时中间写一句状态）、三格读数（峰峰值、频率、RMS）、时基选择。
 * 平时不画纵轴刻度；点波形全屏看，全屏时波形沿屏幕长边横着画，带纵轴刻度和横轴。
 *
 * 页面这一层只取决定版式的几样（[ScopeLook]），变了才重组；波形画的时候、读数写的时候各自去读 [state]，变了只更新自己那一块。
 *
 * @param fullscreen 正在全屏看波形。
 * @param onFullscreen 点波形时 true，点全屏画面或按返回时 false。
 */
@Composable
fun ScopeScreen(
    state: State<ScopeUiState>,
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
    val look by rememberStructure(state) { ScopeLook(state.value) }
    val frozen = look.frozen
    val cover = remember { MutableTransitionState(fullscreen) }
    cover.targetState = fullscreen
    ToolScaffold(
        title = stringResource(R.string.tool_oscilloscope),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.scope_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = frozen,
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
                        enabled = frozen || (permission.isReady && look.canFreeze),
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
            ScopeFullscreen(cover = cover, state = state, onExit = { onFullscreen(false) })
        },
    ) {
        val failure = look.failure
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
                PanelSlot.Reading -> ScopePanel(state, covered = { cover.isIdle && cover.currentState }, onFullscreen = { onFullscreen(true) })
            }
        }
        val timebaseTitle = stringResource(R.string.scope_timebase_title)
        OptionGroup(
            labels = Timebase.entries.map { stringResource(R.string.scope_timebase_option, it.millisPerDivision) },
            selectedIndex = look.timebase.ordinal,
            onSelect = onSelectTimebase,
            modifier = Modifier.semantics { contentDescription = timebaseTitle },
        )
        val missing = stringResource(R.string.value_missing)
        val resources = LocalResources.current
        // 约 0.2 秒汇总一次，中间那几帧只换了波形，三张卡不用动
        val measured = rememberStructure(state) { state.value.measurements }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.scope_peak_to_peak),
                value = { measured.value?.let { ScopeMath.formatPeakToPeak(it.peakToPeak) } ?: missing },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.scope_frequency),
                value = { measured.value?.frequencyHz?.let { frequencyText(it, resources) } ?: missing },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.scope_rms),
                value = { measured.value?.let { ScopeMath.formatDb(it.rmsDbfs) } ?: missing },
                size = ReadingCardSize.Small,
            )
        }
    }
}

/** 频率，带单位。 */
private fun frequencyText(hz: Double, resources: Resources): String {
    val (text, khz) = ScopeMath.formatFrequency(hz)
    return resources.getString(if (khz) R.string.scope_khz else R.string.scope_hz, text)
}

/** 波形现在是什么状态（字符串资源）。 */
private fun statusText(state: ScopeUiState): Int = when {
    state.trace != null && state.triggered -> R.string.scope_triggered
    state.trace != null -> R.string.scope_free_run
    state.frozen -> R.string.scope_frozen_too_short
    state.noSignal -> R.string.scope_no_signal
    else -> R.string.scope_listening
}

/** 全屏时横轴中间写的状态：只写「未触发」和冻结时采样不够；正常触发、刚开始听、没有信号时空着（null）。 */
private fun axisStatus(state: ScopeUiState): Int? =
    statusText(state).takeIf { if (state.trace != null) !state.triggered else state.frozen }

/** 读屏念的整句说明。 */
private fun waveformDescription(state: ScopeUiState, resources: Resources): String {
    val status = resources.getString(statusText(state))
    if (state.trace == null) return resources.getString(R.string.scope_waveform_empty, status)
    return resources.getString(
        R.string.scope_waveform_description,
        resources.getString(R.string.scope_timebase_label, state.timebase.millisPerDivision),
        resources.getString(R.string.scope_axis_scale, ScopeMath.formatScale(state.scale)),
        status,
    )
}

/**
 * 主读数区：只有波形（4 × 4 格，中线加粗），四周留白一样，不挂任何标签。不画纵轴刻度和横轴
 * （全屏时才有，时间窗看下面的时基）；没触发等状态只念在读屏的描述里，全屏时写在横轴中间。点波形进全屏。
 *
 * @param covered 被全屏那层整个盖住了：波形停在最后一帧，不跟着白画；全屏一开始退出就接上。
 */
@Composable
private fun ScopePanel(state: State<ScopeUiState>, covered: () -> Boolean, onFullscreen: () -> Unit) {
    val category = Category.SOUND.color
    val resources = LocalResources.current
    val fullscreenLabel = stringResource(R.string.scope_fullscreen_action)
    InstrumentPanel(category.container) {
        Waveform(
            state = state,
            covered = covered,
            modifier = Modifier
                .fillMaxWidth()
                .height(WaveformHeight)
                .pressable(onClickLabel = fullscreenLabel, onClick = onFullscreen)
                .spoken { waveformDescription(state.value, resources) },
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

/** 全屏时坐标轴要写的：有没有波形、量程、时基、横轴中间的状态（字符串资源）。 */
private data class AxisLook(val hasTrace: Boolean, val scale: Float, val timebase: Timebase, val status: Int?) {
    constructor(state: ScopeUiState) : this(state.trace != null, state.scale, state.timebase, axisStatus(state))
}

/**
 * 全屏看波形：分类色铺满，波形沿屏幕长边横着画（竖着拿手机时内容转 90°，把手机横过来看），
 * 左边是纵轴刻度，下面是横轴。波形照常实时更新、照常能冻结（冻结后进来看的是冻结的那一屏）。
 * 点任意处或按返回退出；进入、退出时淡入淡出（「减少动态效果」时直接出现、消失）。
 *
 * @param cover 这一层在不在、淡到哪了。
 */
@Composable
private fun ScopeFullscreen(cover: MutableTransitionState<Boolean>, state: State<ScopeUiState>, onExit: () -> Unit) {
    BackHandler(enabled = cover.targetState, onBack = onExit)
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visibleState = cover, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        val category = Category.SOUND.color
        val typography = ToolboxTheme.typography
        val axis = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
        val axisWidth = rememberAxisWidth(axis, stringResource(R.string.scope_axis_unit))
        val resources = LocalResources.current
        val look by rememberStructure(state) { AxisLook(state.value) }
        // 刻度淡出时还按最后的量程写
        val axisScale = rememberLastNonNull(look.scale.takeIf { look.hasTrace }) ?: look.scale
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
                        showScale = look.hasTrace,
                        style = axis,
                        color = category.onContainerSecondary,
                        modifier = Modifier
                            .width(axisWidth)
                            .fillMaxHeight(),
                    )
                    Spacer(Modifier.width(AxisGap))
                    Waveform(
                        state = state,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .spoken { waveformDescription(state.value, resources) },
                    )
                }
                TimeAxisRow(timebase = look.timebase, status = look.status?.let { stringResource(it) }, unitWidth = axisWidth)
            }
        }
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
 * 波形区：4 × 4 的格子，波形从左到右是整个时间窗，纵向 ±[ScopeMath.DIVISIONS_Y] / 2 格（每格 [ScopeUiState.scale] FS）。
 * 超出上下边的部分裁掉。
 *
 * 有了波形时淡入，没有了画着最后的样子淡出；换时基时中间空着的那一两帧也就不会闪一下空屏。
 *
 * 格子不变，画在下面一次就行；波形每 20 ms 换一整条，画的时候才去读 [state]，只重画它自己。
 *
 * @param covered 完全被别的东西盖住了：不读 [state]，也就不用重画。
 */
@Composable
private fun Waveform(state: State<ScopeUiState>, modifier: Modifier = Modifier, covered: () -> Boolean = { false }) {
    val colors = ToolboxTheme.colors
    val present by rememberStructure(state) { state.value.trace != null }
    val presence = rememberPresence(present)
    val wave = remember { WaveLine() }
    Spacer(
        modifier
            .clipToBounds()
            .drawBehind {
                val grid = 2.dp.toPx()
                for (i in 1 until ScopeMath.DIVISIONS_X) {
                    val x = size.width * i / ScopeMath.DIVISIONS_X
                    drawLine(colors.meterOff, Offset(x, 0f), Offset(x, size.height), grid)
                }
                for (i in 1 until ScopeMath.DIVISIONS_Y) {
                    val y = size.height * i / ScopeMath.DIVISIONS_Y
                    // 中线（0）画粗一点，作为波形上下对称的参照
                    val bold = i == ScopeMath.DIVISIONS_Y / 2
                    drawLine(colors.meterOff, Offset(0f, y), Offset(size.width, y), if (bold) grid * 2f else grid)
                }
            }
            .liveDraw(bleed = 0.dp) {
                if (!covered()) wave.follow(state.value)
                wave.draw(this, colors.ink.copy(alpha = colors.ink.alpha * presence.value))
            },
    )
}

/**
 * 波形那条线。每个点有上下两个值（时间窗里的采样比点多时取包络），按「上一点的末端离哪头近就先画哪头」连成一条线，
 * 尖峰不丢，也不会画出多余的斜线。
 *
 * 没有波形了以后留着最后一份，淡出时画的还是它。只在绘制阶段用，不是状态。
 */
private class WaveLine {
    private val mesh = LineMesh()
    private var trace: ScopeTrace? = null
    private var scale = 0f

    /** 记下现在的波形；没有波形时留着上一份。 */
    fun follow(state: ScopeUiState) {
        trace = state.trace ?: return
        scale = state.scale
    }

    fun draw(scope: DrawScope, color: Color) {
        val wave = trace ?: return
        if (wave.size < 2 || scale <= 0f || color.alpha <= 0f) return
        val width = scope.size.width
        val height = scope.size.height
        val mid = height / 2f
        // 半屏高度对应 DIVISIONS_Y / 2 格
        val pxPerFs = mid / (scale * ScopeMath.DIVISIONS_Y / 2f)
        fun yOf(v: Float): Float = (mid - v * pxPerFs).coerceIn(-height, 2f * height)
        val stepX = width / (wave.size - 1)
        mesh.draw(scope, color, with(scope) { 3.dp.toPx() }, 0f, width) {
            var lastY = 0f
            for (k in 0 until wave.size) {
                val x = k * stepX
                val lo = yOf(wave.min[k])
                val hi = yOf(wave.max[k])
                // 起笔从下面那头开始。不用 Pair（每个点都会装箱两个 Float）
                val loFirst = k == 0 || abs(lo - lastY) <= abs(hi - lastY)
                val first = if (loFirst) lo else hi
                val second = if (loFirst) hi else lo
                if (k == 0) moveTo(x, first) else lineTo(x, first)
                if (second != first) lineTo(x, second)
                lastY = second
            }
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
        ScopeScreen(rememberUpdatedState(state), permission, {}, {}, {}, {}, fullscreen = fullscreen)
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
