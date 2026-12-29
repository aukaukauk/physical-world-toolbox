package dev.toolbox.feature.gyroangle

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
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
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StillPicture
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.drawCapsule
import dev.toolbox.ui.components.liveDrawWithCache
import dev.toolbox.ui.components.pointOnDial
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 转角仪入口。签名固定，导航图直接调用。 */
@Composable
fun GyroAngleRoute(nav: AppNavigator) {
    val vm = appViewModel { GyroAngleViewModel(it.sources) }
    // 角度每秒变几十次：只把 State 传下去，写数字、画表盘的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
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
        onBack = nav::back,
        onZero = {
            vm.zero()
            zeroCount++
        },
        onToggleHold = vm::toggleHold,
    )
}

/** 置零以后保持亮屏多久。 */
private const val KEEP_ON_MILLIS = 120_000L

/** [GyroAngleUiState] 里决定版式的部分，变了才重组；角度由写它的地方自己读。 */
private data class GyroAngleFrame(val available: Boolean, val ready: Boolean, val held: Boolean)

/**
 * 转角仪页面（无状态）。
 *
 * @param state 角度在写数字、画表盘的地方才读，页面本身只看 [GyroAngleFrame] 里的那些。
 * @param onZero 主按钮：把现在的朝向当零点。
 * @param onToggleHold 次按钮：锁定读数 / 继续。
 */
@Composable
fun GyroAngleScreen(
    state: State<GyroAngleUiState>,
    onBack: () -> Unit,
    onZero: () -> Unit,
    onToggleHold: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val resources = LocalResources.current
    val frame by rememberStructure(state) { state.value.run { GyroAngleFrame(available, ready, held = held != null) } }
    // 置零、解除锁定时零点线从原来的位置转过去，不跳：turn 从 0 走到 1，画的是 turnFrom 和实时角度之间
    val motion = ToolboxTheme.motion
    val scope = rememberCoroutineScope()
    val turn = remember { Animatable(1f) }
    val turnFrom = remember { FloatArray(1) }
    val sweep = { lerp(turnFrom[0], state.value.sweep, turn.value) }
    val turnAway = {
        turnFrom[0] = sweep()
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
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.gyroangle_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = frame.held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(R.string.gyroangle_zero),
                        onClick = {
                            turnAway()
                            onZero()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = frame.ready,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (frame.held) R.string.gyroangle_resume else R.string.gyroangle_hold),
                        onClick = {
                            if (frame.held) turnAway()
                            onToggleHold()
                        },
                        enabled = frame.ready,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.gyroangle_info_title),
                closeContentDescription = stringResource(R.string.gyroangle_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.gyroangle_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.gyroangle_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.gyroangle_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.gyroangle_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.gyroangle_info_failure)),
                ),
            )
        },
    ) {
        if (!frame.available) {
            NoteBar(text = stringResource(R.string.gyroangle_no_sensor))
            return@ToolScaffold
        }
        // 读数在左上角，大表盘在下面
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HeroReading(
                value = { GyroAngleMath.format(state.value.angle) },
                unit = stringResource(R.string.gyroangle_unit),
                style = ToolboxTheme.typography.readingPanelCompact,
                modifier = Modifier.spoken(clear = false) {
                    val angle = state.value.angle
                    if (angle == null) {
                        resources.getString(R.string.gyroangle_reading_none)
                    } else {
                        resources.getString(R.string.gyroangle_reading_description, GyroAngleMath.format(angle))
                    }
                },
            )
            TurnDial(sweep, Modifier.align(Alignment.CenterHorizontally))
        }
        val missing = stringResource(R.string.value_missing)
        val inDegrees = { value: Float? ->
            value?.let { resources.getString(R.string.gyroangle_degrees, GyroAngleMath.format(it)) } ?: missing
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.gyroangle_supplement),
                value = { inDegrees(state.value.supplement) },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.gyroangle_half),
                value = { inDegrees(state.value.half) },
                size = ReadingCardSize.Small,
            )
        }
    }
}

/** 零点线在屏幕上转开了多少度，顺时针为正：手机逆时针转，零点在屏幕上顺时针转开。没有读数时是 0。 */
private val GyroAngleUiState.sweep: Float
    get() {
        val degrees = angle?.takeIf { it.isFinite() }?.coerceIn(0f, 180f) ?: 0f
        return if (clockwise) -degrees else degrees
    }

/**
 * 大表盘（正方形，最宽 [DialMaxSize]）：实线是手机现在的方向，始终朝上；虚线是置零时的方向，连同一圈刻度留在原地不动，
 * 所以手机逆时针转，它们在屏幕上就顺时针转开。两条线之间的弧就是读数。读屏念一句说明。
 */
@Composable
private fun TurnDial(liveSweep: () -> Float, modifier: Modifier = Modifier) {
    val ink = ToolboxTheme.colors.ink
    val description = stringResource(R.string.gyroangle_dial_description)
    Spacer(
        modifier
            .widthIn(max = DialMaxSize)
            .fillMaxWidth()
            .aspectRatio(1f)
            .semantics { contentDescription = description }
            .liveDrawWithCache {
                val s = size.width / DIAL_SIZE
                val center = Offset(size.width / 2f, size.height / 2f)
                val ring = Stroke(width = 3f * s)
                val arc = Stroke(width = 3f * s, cap = StrokeCap.Round)
                val dash = PathEffect.dashPathEffect(floatArrayOf(8f * s, 8f * s))
                // 刻度和虚线跟着零点整圈转，样子不变：录一份，每一帧转个角度贴上去
                val zeroSide = StillPicture()
                val paintZeroSide: DrawScope.() -> Unit = { drawZeroSide(center, s, ink, dash) }
                onDrawBehind {
                    val sweep = liveSweep()
                    drawCircle(ink.copy(alpha = RING_ALPHA), radius = RING_RADIUS * s, center = center, style = ring)
                    rotate(sweep, center) { zeroSide.draw(this, key = Unit, block = paintZeroSide) }
                    drawArc(
                        color = ink.copy(alpha = ARC_ALPHA),
                        startAngle = UP,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = center - Offset(ARC_RADIUS * s, ARC_RADIUS * s),
                        size = Size(2f * ARC_RADIUS * s, 2f * ARC_RADIUS * s),
                        style = arc,
                    )
                    drawLine(ink, center, pointOnDial(center, ARM_LENGTH * s, UP), 4.5f * s, StrokeCap.Round)
                    drawCircle(ink, radius = 7f * s, center = center)
                }
            },
    )
}

/** 跟着零点转的那些，画成零点朝上的样子：一圈刻度每 10° 一道，每 30° 一道长的，每 90° 一道最长；再加零点的虚线。 */
private fun DrawScope.drawZeroSide(center: Offset, s: Float, ink: Color, dash: PathEffect) {
    for (i in 0 until TICKS) {
        val length = when {
            i % QUARTER_TICK_EVERY == 0 -> QUARTER_TICK
            i % LONG_TICK_EVERY == 0 -> LONG_TICK
            else -> SHORT_TICK
        }
        val direction = UP + i * (360f / TICKS)
        drawCapsule(
            color = ink.copy(alpha = if (i % LONG_TICK_EVERY == 0) TICK_ALPHA else MINOR_TICK_ALPHA),
            start = pointOnDial(center, (RING_RADIUS - TICK_INSET - length) * s, direction),
            end = pointOnDial(center, (RING_RADIUS - TICK_INSET) * s, direction),
            width = 2.5f * s,
        )
    }
    // 线长正好是七段虚线，末端那个圆点有没有全看舍入误差：多画一丝，让它一直在，虚线就和实线一样长
    drawLine(
        color = ink.copy(alpha = ZERO_ALPHA),
        start = center,
        end = pointOnDial(center, ARM_LENGTH * s + 0.05f, UP),
        strokeWidth = 3f * s,
        cap = StrokeCap.Round,
        pathEffect = dash,
    )
}

/** 表盘最宽多少，和 G 值仪表的表盘一样大。 */
private val DialMaxSize = 300.dp

// 表盘的设计尺寸（边长 300 的正方形），绘制时按实际宽度等比缩放
private const val DIAL_SIZE = 300f
private const val RING_RADIUS = 148f
private const val TICK_INSET = 10f
private const val ARM_LENGTH = 112f
private const val ARC_RADIUS = 44f
private const val QUARTER_TICK = 20f
private const val LONG_TICK = 13f
private const val SHORT_TICK = 7f
private const val TICKS = 36
private const val LONG_TICK_EVERY = 3
private const val QUARTER_TICK_EVERY = 9
private const val RING_ALPHA = 0.25f
private const val TICK_ALPHA = 0.55f
private const val MINOR_TICK_ALPHA = 0.3f
private const val ZERO_ALPHA = 0.6f
private const val ARC_ALPHA = 0.45f

/** 画布的角度里「朝上」是 −90°（0° 朝右，顺时针为正）。 */
private const val UP = -90f

// ── 预览 ──

@Composable
private fun GyroAnglePreviewFrame(state: GyroAngleUiState) {
    ToolboxTheme(reducedMotion = true) {
        GyroAngleScreen(state = rememberUpdatedState(state), onBack = {}, onZero = {}, onToggleHold = {})
    }
}

@Preview(name = "转动中", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleTurningPreview() = GyroAnglePreviewFrame(GyroAngleUiState(liveAngle = 37.4f))

@Preview(name = "刚置零", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleZeroPreview() = GyroAnglePreviewFrame(GyroAngleUiState(liveAngle = 0f))

@Preview(name = "已锁定 · 顺时针", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleHeldPreview() = GyroAnglePreviewFrame(
    GyroAngleUiState(liveAngle = 12f, held = HeldAngle(112.5f, clockwise = true)),
)

@Preview(name = "等读数", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleWaitingPreview() = GyroAnglePreviewFrame(GyroAngleUiState())

@Preview(name = "没有陀螺仪", widthDp = 390, heightDp = 844)
@Composable
private fun GyroAngleNoSensorPreview() = GyroAnglePreviewFrame(GyroAngleUiState(available = false))

@Preview(name = "360 dp 大字", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun GyroAngleNarrowPreview() = GyroAnglePreviewFrame(GyroAngleUiState(liveAngle = 90f))
