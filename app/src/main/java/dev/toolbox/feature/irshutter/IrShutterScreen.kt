package dev.toolbox.feature.irshutter

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.ir.IrTransmitter
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.irremote.SendBlock
import dev.toolbox.feature.irremote.formatCarrier
import dev.toolbox.feature.irremote.formatRanges
import dev.toolbox.feature.irremote.formatShiftPercent
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChoiceTiles
import dev.toolbox.ui.components.CompactStepperRow
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SubOptionCard
import dev.toolbox.ui.components.SubOptions
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.liveDraw
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** 红外快门入口。签名固定，导航图直接调用。 */
@Composable
fun IrShutterRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel {
        IrShutterViewModel(
            SystemShutterEmitter(IrTransmitter(context.applicationContext)),
            options = it.options.of(ToolId.IR_SHUTTER),
            nowMillis = SystemClock::elapsedRealtime,
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()

    // 退到后台、锁屏、离开页面：停掉间隔拍摄和正在发的。配置变化重建（深色模式、接上键盘、折叠屏展开）
    // 不算离开：ViewModel 留着，拍摄接着走
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = LocalActivity.current
    DisposableEffect(lifecycleOwner, vm, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) vm.stopAll()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (activity?.isChangingConfigurations != true) vm.stopAll()
        }
    }
    // 间隔拍摄中保持亮屏：熄屏就会退到后台、停止
    KeepScreenOn(state.running)

    IrShutterScreen(
        state = state,
        actions = IrShutterActions(
            onBack = nav::back,
            onBrand = vm::selectBrand,
            onCommand = vm::selectCommand,
            onStepInterval = vm::stepInterval,
            onStepShots = vm::stepShots,
            onToggleRun = vm::toggleRun,
            onShootOnce = vm::shootOnce,
        ),
    )
}

/** 页面的回调，打包成一个对象，预览里用 [IrShutterActions.Noop]。 */
data class IrShutterActions(
    val onBack: () -> Unit,
    val onBrand: (CameraBrand) -> Unit,
    val onCommand: (ShutterCommand) -> Unit,
    val onStepInterval: (up: Boolean) -> Unit,
    val onStepShots: (up: Boolean) -> Unit,
    val onToggleRun: () -> Unit,
    val onShootOnce: () -> Unit,
) {
    companion object {
        val Noop = IrShutterActions({}, {}, {}, {}, {}, {}, {})
    }
}

/** 红外快门页面（无状态）：最上面是大快门，点一下拍一张；下面选相机、指令，调间隔和张数；底部开始间隔拍摄。 */
@Composable
fun IrShutterScreen(state: IrShutterUiState, actions: IrShutterActions, modifier: Modifier = Modifier) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    // 间隔拍摄开始 / 停止各一下（按状态出：没开成不振）
    ToggleHaptic(on = state.running, origin = "irshutter")

    ToolScaffold(
        title = stringResource(R.string.tool_ir_shutter),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.irshutter_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.hasEmitter) null else {
            { BottomBar(state, actions) }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.irshutter_info_title),
                closeContentDescription = stringResource(R.string.irshutter_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.irshutter_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.irshutter_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.irshutter_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.irshutter_info_failure)),
                ),
            )
        },
    ) {
        if (!state.hasEmitter) {
            InstrumentPanel(containerColor = category.container) {
                Text(stringResource(R.string.irshutter_no_emitter), style = ToolboxTheme.typography.bodyStrong, color = colors.ink)
            }
            return@ToolScaffold
        }
        ShutterPanel(state, actions.onShootOnce)
        val gap = ToolboxDimens.SectionGapCompact
        // 发不了、失败的说明紧跟在品牌下面：放在最底下会被底部按钮挡住
        FollowedBy(
            value = shutterNote(state),
            gap = gap,
            above = {
                ChoiceTiles(
                    labels = stringArrayResource(R.array.irshutter_brands).toList(),
                    selectedIndex = state.brand.ordinal,
                    onSelect = { actions.onBrand(CameraBrand.entries[it]) },
                    columns = CameraBrand.entries.size,
                    tileHeight = 52.dp,
                    textStyle = ToolboxTheme.typography.label,
                )
            },
        ) { NoteBar(text = it) }
        val commands = state.commands
        val commandNames = stringArrayResource(R.array.irshutter_commands)
        // 指令那一行会收起，和间隔放在同一个子项里，间距跟着它一起收
        Column(Modifier.fillMaxWidth()) {
            // 只有快门一条指令的牌子没有这一行
            SubOptionCard(
                options = if (commands.size > 1) {
                    SubOptions(
                        key = commands,
                        label = stringResource(R.string.irshutter_command_label),
                        labels = commands.map { commandNames[it.ordinal] },
                        selectedIndex = commands.indexOf(state.command),
                    )
                } else {
                    null
                },
                gap = gap,
                onSelect = { index -> commands.getOrNull(index)?.let(actions.onCommand) },
            )
            // 录像指令不能间隔拍，用不上这两行
            AnimatedVisibility(
                visible = state.command != ShutterCommand.VIDEO,
                enter = ToolboxTheme.motion.expandEnter(),
                exit = ToolboxTheme.motion.collapseExit(),
            ) { IntervalCard(state, actions) }
        }
    }
}

@Composable
private fun BottomBar(state: IrShutterUiState, actions: IrShutterActions) {
    val category = Category.LIGHT_COLOR.color
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(if (state.running) R.string.irshutter_stop else R.string.irshutter_start),
                onClick = actions.onToggleRun,
                modifier = Modifier.fillMaxWidth(),
                active = state.running,
                activeContainerColor = category.container,
                activeContentColor = ToolboxTheme.colors.ink,
                enabled = state.canToggleRun,
            )
        },
    )
}

/**
 * 分类色的主读数区：一个大快门，里面是六片光圈叶片。点一下拍一张；间隔拍摄中不能点，外圈走到下一张，满一圈就拍。
 * 拍过以后叶片张开，中间写已拍的张数。这个牌子在本机发不出去时整个变淡。
 */
@Composable
private fun ShutterPanel(state: IrShutterUiState, onShoot: () -> Unit) {
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val shots = state.shownShots
    val label = stringResource(if (state.command == ShutterCommand.VIDEO) R.string.irshutter_send_once else R.string.irshutter_shoot_once)
    val taken = shots?.let { stringResource(R.string.irshutter_taken_description, it) }
    val progress = rememberShotProgress(state)
    // 都在绘制阶段读
    val ring = animateColorAsState(
        if (state.running) category.onContainerSecondary.copy(alpha = 0.22f) else colors.ink,
        motion.controlColor(),
        label = "shutter-ring",
    )
    val strength = animateFloatAsState(if (state.plan.first == null) 0.35f else 1f, motion.controlColor(), label = "shutter-strength")
    val open = animateFloatAsState(if (state.running || shots != null) IRIS_OPEN else IRIS_IDLE, motion.stateEmphasis(), label = "shutter-iris")
    val blade = category.onContainerSecondary.copy(alpha = 0.18f)
    InstrumentPanel(containerColor = category.container) {
        Box(
            Modifier
                .align(Alignment.CenterHorizontally)
                .padding(vertical = 8.dp)
                .size(ShutterSize)
                .graphicsLayer { alpha = strength.value }
                // 间隔拍摄时圈一直在走，只重画这一块
                .liveDraw {
                    val stroke = RingStroke.toPx()
                    val inset = Offset(stroke / 2, stroke / 2)
                    val oval = Size(size.width - stroke, size.height - stroke)
                    drawArc(ring.value, 0f, 360f, useCenter = false, topLeft = inset, size = oval, style = Stroke(stroke))
                    if (state.running && progress.floatValue > 0f) {
                        drawArc(
                            colors.ink, -90f, 360f * progress.floatValue, useCenter = false,
                            topLeft = inset, size = oval, style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .size(DiscSize)
                    .semantics(mergeDescendants = true) {
                        contentDescription = label
                        if (taken != null) stateDescription = taken
                    }
                    .pressable(enabled = state.canShoot, onClick = onShoot)
                    .clip(CircleShape)
                    .drawBehind { drawIris(open.value, blade, category.container) },
                contentAlignment = Alignment.Center,
            ) {
                // 第一张淡入、清零淡出；数字往上跳时直接换
                val swap = rememberValueSwap(shots != null, shots)
                val shown = swap.shown
                if (shown != null) {
                    HeroReading(
                        value = shown.toString(),
                        unit = null,
                        // 三位数起小一号，圆里放得下
                        style = if (shown < 100) ToolboxTheme.typography.readingPanelCompact else ToolboxTheme.typography.readingLarge,
                        modifier = Modifier
                            .padding(horizontal = 14.dp)
                            .graphicsLayer { alpha = swap.alpha() }
                            .clearAndSetSemantics {},
                    )
                }
            }
        }
    }
}

private val ShutterSize = 214.dp
private val DiscSize = 174.dp
private val RingStroke = 8.dp

/** 光圈中间的开口占半径几成：平时收着一些，写张数时张开，数字不压在叶片的线上。 */
private const val IRIS_IDLE = 0.36f
private const val IRIS_OPEN = 0.88f

/** 六片光圈叶片：一个圆盘上六条线，围出中间六边形的开口，[open] 是开口占半径几成。外面由调用方裁成圆。 */
private fun DrawScope.drawIris(open: Float, blade: Color, line: Color) {
    val radius = size.minDimension / 2
    drawCircle(blade, radius)
    // 每条线从开口的一个角出发，经过下一个角，一直画到圆外
    fun corner(i: Int): Offset {
        val angle = Math.PI / 3 * i - Math.PI / 2
        return center + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * (radius * open)
    }
    repeat(6) { i ->
        val from = corner(i)
        val along = corner(i + 1) - from
        drawLine(line, from, from + along * (2 * radius / along.getDistance()), 2.5.dp.toPx(), StrokeCap.Round)
    }
}

/** 到下一张走了几成。ViewModel 每整秒报一次剩余，中间按帧补上，圈才走得匀；在绘制阶段读。 */
@Composable
private fun rememberShotProgress(state: IrShutterUiState): FloatState {
    val interval = state.intervalSeconds * 1000L
    val next = state.nextInMillis
    val progress = remember { mutableFloatStateOf(if (next == null) 0f else intervalProgress(next.toFloat(), interval)) }
    // 预览只画一帧，停在给的那个时刻
    if (LocalInspectionMode.current) return progress
    val step = ringStepMillis(interval, with(LocalDensity.current) { (ShutterSize - RingStroke).toPx() } * PI.toFloat())
    LaunchedEffect(state.running, next, interval, step) {
        if (!state.running || next == null) {
            progress.floatValue = 0f
            return@LaunchedEffect
        }
        val start = withFrameNanos { it }
        var now = start
        while (true) {
            // 先画这一刻的：刚拍完要立刻归零，之后才隔 step 画一次
            val left = next - (now - start) / 1_000_000f
            progress.floatValue = intervalProgress(left, interval)
            if (left <= 0f) break
            if (step > 0) delay(step)
            now = withFrameNanos { it }
        }
    }
    return progress
}

/** 间隔和张数各一行步进。 */
@Composable
private fun IntervalCard(state: IrShutterUiState, actions: IrShutterActions) {
    val shots = state.shots
    Column(
        Modifier
            .fillMaxWidth()
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.card)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        CompactStepperRow(
            label = stringResource(R.string.irshutter_interval_label),
            value = state.intervalSeconds.toString(),
            unit = stringResource(R.string.irshutter_unit_seconds),
            onDecrement = { actions.onStepInterval(false) },
            onIncrement = { actions.onStepInterval(true) },
            canDecrement = state.intervalIndex > 0,
            canIncrement = state.intervalIndex < INTERVAL_LADDER_SECONDS.lastIndex,
            decrementContentDescription = stringResource(R.string.irshutter_interval_shorter),
            incrementContentDescription = stringResource(R.string.irshutter_interval_longer),
        )
        CompactStepperRow(
            label = stringResource(R.string.irshutter_shots_label),
            value = shots?.toString() ?: stringResource(R.string.irshutter_shots_unlimited),
            onDecrement = { actions.onStepShots(false) },
            onIncrement = { actions.onStepShots(true) },
            canDecrement = state.shotsIndex > 0,
            canIncrement = state.shotsIndex < SHOTS_LADDER.lastIndex,
            decrementContentDescription = stringResource(R.string.irshutter_shots_fewer),
            incrementContentDescription = stringResource(R.string.irshutter_shots_more),
        )
    }
}

/**
 * 要告诉用户的一句话，没有时为 null。先后：这个牌子在本机发不了；上一次发射失败；载波挪到最近频点、
 * 偏得多（超过 2%），相机可能收不到；间隔拍摄因为离开页面停了。
 */
@Composable
private fun shutterNote(state: IrShutterUiState): String? {
    val (plan, block) = state.plan
    val from = plan?.snappedFromHz
    return when {
        block != null -> blockText(block, state.carrierRanges)
        state.failure != null -> stringResource(R.string.irshutter_failure, state.failure)
        plan != null && from != null && plan.degraded -> {
            val to = plan.pattern.carrierHz
            stringResource(R.string.irshutter_degraded, formatCarrier(from), formatCarrier(to), formatShiftPercent(from, to))
        }
        state.stopReason == ShutterStopReason.BACKGROUND -> stringResource(R.string.irshutter_stopped_background)
        else -> null
    }
}

@Composable
private fun blockText(block: SendBlock, ranges: List<IntRange>): String = when (block) {
    SendBlock.NoEmitter -> stringResource(R.string.irshutter_block_no_emitter)
    SendBlock.NoRanges -> stringResource(R.string.irshutter_block_no_ranges)
    is SendBlock.CarrierOutOfRange -> stringResource(R.string.irshutter_block_carrier, formatCarrier(block.carrierHz), formatRanges(ranges))
    is SendBlock.Invalid -> stringResource(R.string.irshutter_block_invalid, block.problems.joinToString("；"))
}

// ── 预览 ──

private val PreviewRanges = listOf(30_000..57_000)

@Composable
private fun IrShutterPreviewFrame(state: IrShutterUiState) {
    ToolboxTheme(reducedMotion = true) {
        IrShutterScreen(state, IrShutterActions.Noop)
    }
}

@Preview(name = "待机 · 索尼", widthDp = 390, heightDp = 1500)
@Composable
private fun IrShutterIdlePreview() = IrShutterPreviewFrame(IrShutterUiState(carrierRanges = PreviewRanges))

@Preview(name = "拍摄中 · 第 12 张", widthDp = 390, heightDp = 1500)
@Composable
private fun IrShutterRunningPreview() = IrShutterPreviewFrame(
    IrShutterUiState(
        carrierRanges = PreviewRanges,
        phase = ShutterPhase.RUNNING,
        shotsTaken = 12,
        nextInMillis = 3_200,
    ),
)

@Preview(name = "已拍完 · 30 张", widthDp = 390, heightDp = 1500)
@Composable
private fun IrShutterDonePreview() = IrShutterPreviewFrame(
    IrShutterUiState(carrierRanges = PreviewRanges, phase = ShutterPhase.DONE, shotsTaken = 30),
)

@Preview(name = "发射失败 · 已停止", widthDp = 390, heightDp = 1600)
@Composable
private fun IrShutterFailedPreview() = IrShutterPreviewFrame(
    IrShutterUiState(
        carrierRanges = PreviewRanges,
        phase = ShutterPhase.STOPPED,
        stopReason = ShutterStopReason.FAILED,
        shotsTaken = 4,
        failure = "IllegalArgumentException",
    ),
)

@Preview(name = "佳能 · 只有 38 kHz，降级发", widthDp = 390, heightDp = 1600)
@Composable
private fun IrShutterCanonDegradedPreview() = IrShutterPreviewFrame(
    IrShutterUiState(carrierRanges = listOf(38_000..38_000), brand = CameraBrand.CANON),
)

@Preview(name = "佳能 · 只有 40 kHz，发不了", widthDp = 390, heightDp = 1600)
@Composable
private fun IrShutterCanonBlockedPreview() = IrShutterPreviewFrame(
    IrShutterUiState(carrierRanges = listOf(40_000..40_000), brand = CameraBrand.CANON),
)

@Preview(name = "索尼 · 录像指令", widthDp = 390, heightDp = 1500)
@Composable
private fun IrShutterVideoPreview() = IrShutterPreviewFrame(
    IrShutterUiState(carrierRanges = PreviewRanges, command = ShutterCommand.VIDEO),
)

@Preview(name = "没有红外发射头", widthDp = 390, heightDp = 844)
@Composable
private fun IrShutterNoEmitterPreview() = IrShutterPreviewFrame(IrShutterUiState(hasEmitter = false))

@Preview(name = "拍摄中 · 不限张数 · 360 dp 大字", widthDp = 360, heightDp = 1800, fontScale = 1.3f)
@Composable
private fun IrShutterLargeFontPreview() = IrShutterPreviewFrame(
    IrShutterUiState(
        carrierRanges = PreviewRanges,
        shotsIndex = SHOTS_LADDER.lastIndex,
        phase = ShutterPhase.RUNNING,
        shotsTaken = 128,
        nextInMillis = 800,
    ),
)
