package dev.toolbox.feature.gyroangle

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.TurnAxis
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.HoldButton
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.ReasonPanel
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolInfo
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.pointOnDial
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** 转角仪入口。签名固定，导航图直接调用。 */
@Composable
fun GyroAngleRoute(nav: AppNavigator) {
    val vm = appViewModel { GyroAngleViewModel(it.sources, it.options.of(ToolId.GYRO_ANGLE)) }
    // 角度每秒变几十次：只把 State 传下去，写数字、画表盘的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    // 圆环上的位置每个显示帧都变：只把 State 传下去，在绘制阶段读
    val trajectory = vm.dial.collectAsStateWhenSettled()
    val dial = rememberTrajectoryValue { trajectory.value }
    val held by rememberStructure(state) { state.value.held != null }
    // 只在量的过程中亮屏：点了「置零」以后的两分钟里、还没锁定时。屏幕一灭读数就断，零点也没了
    var zeroCount by remember { mutableIntStateOf(0) }
    var measuring by remember { mutableStateOf(false) }
    LaunchedEffect(zeroCount) {
        if (zeroCount == 0) return@LaunchedEffect
        measuring = true
        delay(KEEP_ON_MILLIS)
        measuring = false
    }
    KeepScreenOn(measuring && !held)
    GyroAngleScreen(
        state = state,
        dial = dial,
        onBack = nav::back,
        onZero = {
            vm.zero()
            zeroCount++
        },
        onToggleHold = vm::toggleHold,
        onAxis = vm::selectAxis,
    )
}

/** 置零以后保持亮屏多久。 */
private const val KEEP_ON_MILLIS = 120_000L

/** [GyroAngleUiState] 里决定版式的部分，变了才重组；角度由写它的地方自己读。 */
private data class GyroAngleFrame(val available: Boolean, val ready: Boolean, val held: Boolean, val axis: TurnAxis)

/**
 * 转角仪页面（无状态）。
 *
 * @param state 角度在写数字的地方才读，页面本身只看 [GyroAngleFrame] 里的那些。
 * @param dial 圆环上画的角度，见 [GyroAngleViewModel.dial]；每个显示帧都可能不同，只在绘制阶段读。
 * @param onZero 主按钮：把现在的朝向当零点。
 * @param onToggleHold 次按钮：锁定读数 / 继续。
 * @param onAxis 换一根轴，从现在的朝向重新算起。
 */
@Composable
fun GyroAngleScreen(
    state: State<GyroAngleUiState>,
    dial: State<Float?>,
    onBack: () -> Unit,
    onZero: () -> Unit,
    onToggleHold: () -> Unit,
    onAxis: (TurnAxis) -> Unit,
    modifier: Modifier = Modifier,
    fullscreen: Boolean = false,
) {
    val category = Category.MOTION.color
    val resources = LocalResources.current
    val frame by rememberStructure(state) { state.value.run { GyroAngleFrame(available, ready, held = held != null, axis) } }
    val full = rememberFullPanel(initial = fullscreen)
    val side = rememberSide(state)
    // 置零、解除锁定时空心圈从原来的位置转过去，不跳：turn 从 0 走到 1，画的是 turnFrom 和实时角度之间
    val motion = ToolboxTheme.motion
    val scope = rememberCoroutineScope()
    val turn = remember { Animatable(1f) }
    val turnFrom = remember { FloatArray(1) }
    val sweepOf = { source: State<Float?> -> lerp(turnFrom[0], source.value ?: 0f, turn.value) }
    val turnAway = {
        turnFrom[0] = sweepOf(dial)
        // UNDISPATCHED：在新的角度画出来之前就回到起点
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            turn.snapTo(0f)
            turn.animateTo(1f, motion.arrive())
        }
        Unit
    }
    ToolScaffold(
        title = stringResource(R.string.tool_gyro_angle),
        onBack = onBack,
        modifier = modifier,
        info = ToolInfo(Category.MOTION, R.string.gyroangle_info_what, R.string.gyroangle_info_principle, R.string.gyroangle_info_usage),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = frame.held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    HoldButton(
                        held = frame.held,
                        onToggle = {
                            if (frame.held) turnAway()
                            onToggleHold()
                        },
                        containerColor = category.container,
                        enabled = frame.ready,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(R.string.gyroangle_zero),
                        onClick = {
                            turnAway()
                            onZero()
                        },
                        enabled = frame.ready,
                    )
                },
            )
        },
        overlay = {
            FullPanelLayer(full, category.container, available = frame.ready) { TurnFull(state, { sweepOf(dial) }, side) }
        },
    ) {
        if (!frame.available) {
            ReasonPanel(stringResource(R.string.gyroangle_no_sensor), category.container)
            return@ToolScaffold
        }
        val shown = full.still(dial)
        val text = full.still(state)
        InstrumentStage(category.container, Modifier.opensFull(full, ToolboxTheme.shapes.stage, category.container, enabled = frame.ready)) {
            TurnRing({ sweepOf(shown) }, side, STAGE_UNITS, Modifier.fillMaxSize())
            HeroReading(
                value = { GyroAngleMath.format(text.value.angle) },
                unit = stringResource(R.string.gyroangle_unit),
                style = ToolboxTheme.typography.readingLarge,
                // 「°」挂在数字右边，往右让一点看起来才居中
                modifier = Modifier.offset(x = 4.dp).spokenAngle(text),
            )
        }
        SegmentedToggle(
            labels = TurnAxis.entries.map { stringResource(it.label) },
            selectedIndex = frame.axis.ordinal,
            onSelect = {
                val axis = TurnAxis.entries[it]
                if (axis != frame.axis) {
                    turnAway()
                    onAxis(axis)
                }
            },
            icons = TurnAxis.entries.map(AxisIcons::of),
        )
        val degree = stringResource(R.string.gyroangle_unit)
        ReadingCardRow {
            ReadingTile(stringResource(R.string.gyroangle_supplement), { state.value.supplement?.let(GyroAngleMath::format) }, degree)
            ReadingTile(stringResource(R.string.gyroangle_half), { state.value.half?.let(GyroAngleMath::format) }, degree)
        }
    }
}

private val TurnAxis.label: Int
    get() = when (this) {
        TurnAxis.X -> R.string.gyroangle_axis_x
        TurnAxis.Y -> R.string.gyroangle_axis_y
        TurnAxis.Z -> R.string.gyroangle_axis_z
    }

/** 大读数念整句。 */
@Composable
private fun Modifier.spokenAngle(state: State<GyroAngleUiState>): Modifier {
    val resources = LocalResources.current
    return spoken(clear = false) {
        val angle = state.value.angle
        if (angle == null) {
            resources.getString(R.string.gyroangle_reading_none)
        } else {
            resources.getString(R.string.gyroangle_reading_description, GyroAngleMath.format(angle))
        }
    }
}

/** 弧画在哪一边：0 是逆时针转过去的，1 是顺时针。转过 180° 换边时两边交替淡入淡出，不一下子跳过去。 */
@Composable
private fun rememberSide(state: State<GyroAngleUiState>): State<Float> {
    val motion = ToolboxTheme.motion
    val side = remember { Animatable(if (state.value.clockwise) 1f else 0f) }
    LaunchedEffect(state) {
        snapshotFlow { state.value.clockwise }.collectLatest { side.animateTo(if (it) 1f else 0f, motion.itemFade()) }
    }
    return side.asState()
}

/** 横过来的大图：左边大读数，右边圆环。 */
@Composable
private fun TurnFull(state: State<GyroAngleUiState>, sweep: () -> Float, side: State<Float>) {
    FullContent {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            FadingReading(
                value = { state.value.angle?.let(GyroAngleMath::format) },
                unit = stringResource(R.string.gyroangle_unit),
                style = fullReadingStyle(128.dp),
                unitStyle = fullUnitStyle(),
                modifier = Modifier.weight(1f).spokenAngle(state),
            )
            TurnRing(sweep, side, RING_UNITS, Modifier.fillMaxHeight().aspectRatio(1f))
        }
    }
}

/**
 * 圆环，和立着的水平仪同一种画法：实心球是手机现在的方向，始终在正上方；空心圈是置零时的方向，留在原地不动，
 * 所以手机逆时针转，它在屏幕上就顺时针转开。中间的粗弧就是读数。绕另外两根轴转时一样，画的是轴朝着自己看的样子。
 *
 * @param sweep 空心圈在屏幕上转开了多少度，顺时针为正。
 * @param side 弧在哪一边，见 [rememberSide]。
 * @param units 画布的边长合多少份，圆环的尺寸都按份算。
 */
@Composable
private fun TurnRing(sweep: () -> Float, side: State<Float>, units: Float, modifier: Modifier = Modifier) {
    val ink = ToolboxTheme.colors.ink
    val back = Category.MOTION.color.container
    val description = stringResource(R.string.gyroangle_dial_description)
    LiveCanvas(modifier.semantics { contentDescription = description }) {
        val s = size.minDimension / units
        val rail = RAIL * s
        val degrees = sweep()
        drawCircle(ink, rail, center, alpha = GUIDE_ALPHA, style = Stroke(3f * s))
        // 换边只在半圈附近发生；转得少时另一边差不多是一整圈，不能画
        val other = if (abs(degrees) > 90f) if (degrees < 0f) 1f - side.value else side.value else 0f
        drawTurnArc(ink, rail, degrees, s, alpha = 1f - other)
        if (other > 0f) drawTurnArc(ink, rail, degrees - if (degrees < 0f) -360f else 360f, s, alpha = other)
        val zero = pointOnDial(center, rail, UP + degrees)
        drawCircle(back, ZERO_RADIUS * s, zero)
        drawCircle(ink, ZERO_RADIUS * s, zero, style = Stroke(4f * s))
        drawCircle(ink, BALL_RADIUS * s, pointOnDial(center, rail, UP))
    }
}

private fun DrawScope.drawTurnArc(ink: Color, rail: Float, degrees: Float, s: Float, alpha: Float) = drawArc(
    color = ink,
    startAngle = UP,
    sweepAngle = degrees,
    useCenter = false,
    topLeft = center - Offset(rail, rail),
    size = Size(2f * rail, 2f * rail),
    alpha = alpha,
    style = Stroke(12f * s, cap = StrokeCap.Round),
)

// 圆环的尺寸，仪表区边长 350 份
private const val STAGE_UNITS = 350f
private const val RAIL = 137f
private const val ZERO_RADIUS = 29f
private const val BALL_RADIUS = 23f
private const val GUIDE_ALPHA = 0.22f

/** 圆环连空心圈一共多大：全屏时撑满高度。 */
private const val RING_UNITS = 2f * (RAIL + ZERO_RADIUS + 2f)

/** 画布的角度里「朝上」是 −90°（0° 朝右，顺时针为正）。 */
private const val UP = -90f

// ── 预览 ──

@Composable
private fun GyroAnglePreviewFrame(state: GyroAngleUiState, fullscreen: Boolean = false) {
    val sweep = (state.angle ?: 0f) * if (state.clockwise) -1f else 1f
    ToolboxTheme(reducedMotion = true) {
        GyroAngleScreen(rememberUpdatedState(state), rememberUpdatedState(sweep), onBack = {}, onZero = {}, onToggleHold = {}, onAxis = {}, fullscreen = fullscreen)
    }
}

@Preview(name = "转动中", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleTurningPreview() = GyroAnglePreviewFrame(GyroAngleUiState(liveAngle = 37.4f))

@Preview(name = "刚置零", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleZeroPreview() = GyroAnglePreviewFrame(GyroAngleUiState(axis = TurnAxis.Y, liveAngle = 0f))

@Preview(name = "已锁定 · 顺时针", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleHeldPreview() = GyroAnglePreviewFrame(
    GyroAngleUiState(axis = TurnAxis.Z, liveAngle = 12f, held = HeldAngle(112.5f, clockwise = true)),
)

@Preview(name = "全屏", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleFullPreview() = GyroAnglePreviewFrame(GyroAngleUiState(liveAngle = 112.4f), fullscreen = true)

@Preview(name = "全屏 · 小角度", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleFullSmallPreview() = GyroAnglePreviewFrame(GyroAngleUiState(liveAngle = 37.4f), fullscreen = true)

@Preview(name = "等读数", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleWaitingPreview() = GyroAnglePreviewFrame(GyroAngleUiState())

@Preview(name = "没有陀螺仪", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleNoSensorPreview() = GyroAnglePreviewFrame(GyroAngleUiState(available = false))

@Preview(name = "360 dp 大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun GyroAngleNarrowPreview() = GyroAnglePreviewFrame(GyroAngleUiState(liveAngle = 90f))
