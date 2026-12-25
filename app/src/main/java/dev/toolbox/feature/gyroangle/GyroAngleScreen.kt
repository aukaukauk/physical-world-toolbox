package dev.toolbox.feature.gyroangle

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 转角仪入口。签名固定，导航图直接调用。 */
@Composable
fun GyroAngleRoute(nav: AppNavigator) {
    val vm = appViewModel { GyroAngleViewModel(it.sources) }
    val state by vm.state.collectAsStateWhenSettled()
    // 只在量的过程中亮屏：点了「置零」以后的两分钟里、还没锁定时。屏幕一灭读数就断，零点也没了
    var zeroCount by remember { mutableIntStateOf(0) }
    var measuring by remember { mutableStateOf(false) }
    LaunchedEffect(zeroCount) {
        if (zeroCount == 0) return@LaunchedEffect
        measuring = true
        delay(KEEP_ON_MILLIS)
        measuring = false
    }
    KeepScreenOn(measuring && state.held == null)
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

/**
 * 转角仪页面（无状态）。
 *
 * @param onZero 主按钮：把现在的朝向当零点。
 * @param onToggleHold 次按钮：锁定读数 / 继续。
 */
@Composable
fun GyroAngleScreen(
    state: GyroAngleUiState,
    onBack: () -> Unit,
    onZero: () -> Unit,
    onToggleHold: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    // 置零、解除锁定时零点线从原来的位置转过去，不跳：turn 从 0 走到 1，画的是 turnFrom 和实时角度之间
    val motion = ToolboxTheme.motion
    val scope = rememberCoroutineScope()
    val turn = remember { Animatable(1f) }
    val turnFrom = remember { FloatArray(1) }
    val sweep = state.sweep
    val turnAway = {
        turnFrom[0] = lerp(turnFrom[0], sweep, turn.value)
        // UNDISPATCHED：在新的角度画出来之前就回到起点
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            turn.snapTo(0f)
            turn.animateTo(1f, motion.dialTurn())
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
                        enabled = state.ready,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (state.held != null) R.string.gyroangle_resume else R.string.gyroangle_hold),
                        onClick = {
                            if (state.held != null) turnAway()
                            onToggleHold()
                        },
                        enabled = state.ready,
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
        if (!state.available) {
            NoteBar(text = stringResource(R.string.gyroangle_no_sensor))
            return@ToolScaffold
        }
        // 和 G 值仪表一个排法：大表盘在上，读数在下
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TurnDial({ lerp(turnFrom[0], sweep, turn.value) }, Modifier.align(Alignment.CenterHorizontally))
            val text = GyroAngleMath.format(state.angle)
            val description = if (state.angle == null) {
                stringResource(R.string.gyroangle_reading_none)
            } else {
                stringResource(R.string.gyroangle_reading_description, text)
            }
            HeroReading(
                value = text,
                unit = stringResource(R.string.gyroangle_unit),
                style = ToolboxTheme.typography.readingPanelCompact,
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
            )
        }
        val missing = stringResource(R.string.value_missing)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.gyroangle_supplement),
                value = state.supplement?.let { stringResource(R.string.gyroangle_degrees, GyroAngleMath.format(it)) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.gyroangle_half),
                value = state.half?.let { stringResource(R.string.gyroangle_degrees, GyroAngleMath.format(it)) } ?: missing,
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
    Canvas(
        modifier
            .widthIn(max = DialMaxSize)
            .fillMaxWidth()
            .aspectRatio(1f)
            .semantics { contentDescription = description },
    ) {
        val s = size.width / DIAL_SIZE
        val center = Offset(size.width / 2f, size.height / 2f)
        fun at(radius: Float, degrees: Float): Offset {
            val a = Math.toRadians(degrees.toDouble())
            return center + Offset((radius * s * cos(a)).toFloat(), (radius * s * sin(a)).toFloat())
        }
        val sweep = liveSweep()
        val zero = UP + sweep
        drawCircle(ink.copy(alpha = RING_ALPHA), radius = RING_RADIUS * s, center = center, style = Stroke(width = 3f * s))
        // 刻度跟着零点：每 10° 一道，每 30° 一道长的，每 90° 一道最长
        for (i in 0 until TICKS) {
            val length = when {
                i % QUARTER_TICK_EVERY == 0 -> QUARTER_TICK
                i % LONG_TICK_EVERY == 0 -> LONG_TICK
                else -> SHORT_TICK
            }
            val direction = zero + i * (360f / TICKS)
            drawLine(
                color = ink.copy(alpha = if (i % LONG_TICK_EVERY == 0) TICK_ALPHA else MINOR_TICK_ALPHA),
                start = at(RING_RADIUS - TICK_INSET - length, direction),
                end = at(RING_RADIUS - TICK_INSET, direction),
                strokeWidth = 2.5f * s,
                cap = StrokeCap.Round,
            )
        }
        drawLine(
            color = ink.copy(alpha = ZERO_ALPHA),
            start = center,
            end = at(ARM_LENGTH, zero),
            strokeWidth = 3f * s,
            cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f * s, 8f * s)),
        )
        drawArc(
            color = ink.copy(alpha = ARC_ALPHA),
            startAngle = UP,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = center - Offset(ARC_RADIUS * s, ARC_RADIUS * s),
            size = Size(2f * ARC_RADIUS * s, 2f * ARC_RADIUS * s),
            style = Stroke(width = 3f * s, cap = StrokeCap.Round),
        )
        drawLine(ink, center, at(ARM_LENGTH, UP), 4.5f * s, StrokeCap.Round)
        drawCircle(ink, radius = 7f * s, center = center)
    }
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
        GyroAngleScreen(state = state, onBack = {}, onZero = {}, onToggleHold = {})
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
