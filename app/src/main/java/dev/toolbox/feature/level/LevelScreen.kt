package dev.toolbox.feature.level

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.core.measure.Tilt
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberArrival
import dev.toolbox.ui.components.rememberPacedText
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.haptics.ArrivalDetector
import dev.toolbox.ui.haptics.ArrivalHaptic
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** 水平仪入口。签名固定，导航图直接调用。 */
@Composable
fun LevelRoute(nav: AppNavigator) {
    val vm = appViewModel { LevelViewModel(it.sources) }
    // 页面展开完才订阅重力传感器：转场里是完整的版式（读数「—」、没有气泡），不在容器变换中间逐帧重组。
    // 度数每秒变几十次：只把 State 传下去，写数字的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    // 气泡的轨迹每秒换 60 次，位置每个显示帧都变（带一点惯性）：只把 State 传下去，在绘制阶段读，不在这里读 value
    val trajectory = vm.bubble.collectAsStateWhenSettled()
    val bubble = rememberBubblePose { trajectory.value }
    LevelScreen(
        state = state,
        bubble = { bubble.value },
        onBack = nav::back,
        onToggleHold = vm::toggleHold,
        onZero = vm::zero,
    )
}

/** [LevelUiState] 里决定版式、颜色、触感的部分，变了才重组；度数由写它们的地方自己读。 */
private data class LevelFrame(
    val sensor: LevelSensor,
    val mode: LevelMode,
    val held: Boolean,
    val zeroed: Boolean,
    val canZero: Boolean,
    val isLevel: Boolean,
    val farFromLevel: Boolean,
    /** 还没有读数。 */
    val waiting: Boolean,
    /** 气泡有地方画：有读数，屏幕也没朝下。 */
    val present: Boolean,
    /** 立着时哪条边在上面；还没有读数时为 null。 */
    val edge: Int?,
) {
    constructor(s: LevelUiState) : this(
        s.sensor, s.mode, s.held, s.zeroed, s.canZero, s.isLevel, s.farFromLevel,
        waiting = s.tilt == null,
        present = s.off != null,
        edge = s.upright?.edge,
    )
}

/**
 * 水平仪页面，只收状态。
 *
 * @param state 度数在写数字的地方才读，页面本身只看 [LevelFrame] 里的那些。
 * @param bubble 气泡位置，每个显示帧都可能不同；只在绘制阶段调用。
 */
@Composable
internal fun LevelScreen(
    state: State<LevelUiState>,
    bubble: () -> BubblePose,
    onBack: () -> Unit,
    onToggleHold: () -> Unit,
    onZero: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val frame by rememberStructure(state) { LevelFrame(state.value) }
    val available = frame.sensor != LevelSensor.NONE
    // 调平的那一刻轻轻一下，和仪表区变深色同一个判定；离开 1° 以外才重新上膛，报出后 0.4 s 内的抖动不算离开
    val levelDetector = remember { ArrivalDetector() }
    ArrivalHaptic(levelDetector, inside = frame.isLevel, beyondExit = frame.farFromLevel, origin = "level.arrive")
    ToolScaffold(
        title = stringResource(R.string.tool_level),
        onBack = onBack,
        backContentDescription = stringResource(R.string.level_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.level_show_info),
        held = frame.held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (frame.held) R.string.level_held else R.string.level_hold),
                        onClick = onToggleHold,
                        active = frame.held,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = available,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (frame.zeroed) R.string.level_zero_again else R.string.level_zero),
                        onClick = onZero,
                        enabled = frame.canZero,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.level_info_title),
                closeContentDescription = stringResource(R.string.level_close_info),
                rows = levelInfoRows(frame.sensor),
            )
        },
    ) {
        if (!available) {
            NoteCard(label = null, text = stringResource(R.string.level_no_sensor))
            return@ToolScaffold
        }
        LevelStage(frame, state, bubble)
        PanelSwap(frame.mode != LevelMode.FLAT, key = { it }, label = "level-cards") { standing ->
            if (standing) UprightCards(state) else FlatCards(state)
        }
    }
}

@Composable
private fun FlatCards(state: State<LevelUiState>) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.level_tilt),
            value = { state.value.tilt?.let { LevelMath.formatMagnitude(it.total) } ?: missing },
            size = ReadingCardSize.Large,
        )
        ReadingCard(
            label = stringResource(R.string.level_x),
            value = { state.value.tilt?.let { LevelMath.formatSigned(it.x) } ?: missing },
            size = ReadingCardSize.Large,
        )
        ReadingCard(
            label = stringResource(R.string.level_y),
            value = { state.value.tilt?.let { LevelMath.formatSigned(it.y) } ?: missing },
            size = ReadingCardSize.Large,
        )
    }
}

@Composable
private fun UprightCards(state: State<LevelUiState>) {
    val missing = stringResource(R.string.value_missing)
    // 屏幕朝下时不测，写「—」
    val measured = { state.value.run { upright.takeIf { mode != LevelMode.FACE_DOWN } } }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.level_rise),
            value = { measured()?.let { UprightMath.formatRise(it.roll) } ?: missing },
            size = ReadingCardSize.Large,
        )
        ReadingCard(
            label = stringResource(R.string.level_lean),
            value = { measured()?.let { LevelMath.formatSigned(it.lean) } ?: missing },
            size = ReadingCardSize.Large,
        )
    }
}

/**
 * 正方形仪表区。平放：两圈参考环、十字线、中心环、气泡。立着：气泡沿一个大圆走，中心环挪到最上面那条边上，
 * 气泡进环就是水平，中间写歪了多少度。两种放法共用同一个气泡、同一个环，换的时候环和气泡自己走过去；
 * 手机换一条边立着时，环和数字跟着转到正的方向。
 *
 * 气泡有一点惯性（[BubbleMotion]），跑得快时顺着方向略微拉长。调平后深色从中心很快铺满整块，中心环略微放大；
 * 离开水平时深色收回中心。只有「没有读数、屏幕朝下 ↔ 有读数」时气泡淡入淡出。
 * 都在绘制阶段读取，不引起重组。
 */
@Composable
private fun LevelStage(frame: LevelFrame, state: State<LevelUiState>, bubble: () -> BubblePose) {
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val level = frame.isLevel
    val pour = animateFloatAsState(if (level) 1f else 0f, motion.statePour(), label = "level-pour")
    val ringScale = animateFloatAsState(if (level) 1.1f else 1f, motion.control(), label = "level-ring")

    val standing = frame.mode != LevelMode.FLAT
    // 0 平放，1 立着
    val stand = animateFloatAsState(if (standing) 1f else 0f, motion.layoutChange(), label = "level-stand")
    val turn = rememberEdgeTurn(frame.edge.takeIf { standing })

    val presence = rememberPresence(frame.present)
    val arrival = rememberArrival(frame.present)
    // 气泡最后的位置，淡出时还画在那里；只在绘制阶段读写，不是状态
    val lastBubble = remember { arrayOf(BubblePose.Hidden) }
    val spread = remember { Path() }
    val stage = ToolboxTheme.shapes.stage

    // 状态不另外贴标签：调平了整块变深色，屏幕朝下时中间有字。读屏听不到颜色，把状态接在说明后面
    val status = stringResource(
        when {
            frame.mode == LevelMode.FACE_DOWN -> R.string.level_status_out_of_range
            frame.waiting -> R.string.level_status_waiting
            level -> R.string.level_status_level
            else -> R.string.level_status_not_level
        },
    )
    val number = rememberPacedText(DigitPace.MAIN) { state.value.upright?.let { LevelMath.formatMagnitude(it.roll) }.orEmpty() }
    val hasNumber = frame.edge != null
    val withNumber = hasNumber && frame.mode == LevelMode.UPRIGHT
    val stageText = stringResource(R.string.level_stage_description)

    InstrumentStage(containerColor = category.container) {
        LiveCanvas(
            Modifier
                .fillMaxSize()
                .spoken(clear = false) { stageText + "，" + if (withNumber) "$status，${number()}" else status },
            // 气泡贴边冲过头时比仪表区大一点点，在边上切平
            bleed = 0.dp,
        ) {
            // 从正中走到位
            val part = arrival.value
            val pose = (bubble().takeIf { it.visible }?.also { lastBubble[0] = it } ?: lastBubble[0]).let { if (part == 1f) it else it.copy(x = it.x * part, y = it.y * part) }
            val filled = pour.value
            val dial = DialPose(pose, presence.value, ringScale.value, stand.value, turn.value)
            if (filled < 1f) drawDial(colors.ink, category.container, dial)
            if (filled >= 1f) {
                // 铺满了：深色就是整块仪表区的形状，表盘碰不到四个角，不用裁
                drawOutline(stage.createOutline(size, layoutDirection, this), colors.inkFill)
                drawDial(category.container, colors.inkFill, dial)
            } else if (filled > 0f) {
                // 铺开的深色圆里是反过来的颜色，圆外还是原来的；圆伸到四个角以外的部分按仪表区的形状去掉
                spread.reset()
                spread.addOval(Rect(center, size.maxDimension * POUR_REACH * filled))
                clipPath(spread) {
                    drawOutline(stage.createOutline(size, layoutDirection, this), colors.inkFill)
                    drawDial(category.container, colors.inkFill, dial)
                }
            }
        }
        if (hasNumber) {
            // 深色从中心铺开，先盖到数字：两种颜色各写一份，按铺开的程度交替，都在绘制阶段读
            listOf(colors.ink to false, category.container to true).forEach { (color, poured) ->
                NumericText(
                    text = number,
                    style = ToolboxTheme.typography.readingPanelCompact,
                    color = color,
                    autoShrink = false,
                    modifier = Modifier
                        .clearAndSetSemantics { }
                        .graphicsLayer {
                            val covered = (pour.value / POUR_OVER_NUMBER).coerceIn(0f, 1f)
                            // 环走过一半，中间空出来了才写数字
                            alpha = (stand.value * 2f - 1f).coerceIn(0f, 1f) * presence.value * (if (poured) covered else 1f - covered)
                            rotationZ = turn.value
                        },
                )
            }
        }
        // 盖在仪表区中间，不占版面：只淡入淡出。判定带回差（UprightMath.mode），在分界附近抖动时不会一直开合
        AnimatedVisibility(
            visible = frame.mode == LevelMode.FACE_DOWN,
            enter = fadeIn(motion.itemFade()),
            exit = fadeOut(motion.itemFade()),
        ) {
            Text(
                text = stringResource(R.string.level_face_down),
                style = ToolboxTheme.typography.bodyStrong,
                color = colors.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 40.dp)
                    .background(category.container, ToolboxTheme.shapes.card)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

/**
 * 最上面那条边（[edge]，0–3，平放时为 null）换算成环和数字转过的角度，抄近路转过去，不绕大圈。
 * 从平放立起来时直接就在那条边上，不在淡入的时候转。
 */
@Composable
private fun rememberEdgeTurn(edge: Int?): State<Float> {
    val motion = ToolboxTheme.motion
    val turn = remember { Animatable((edge ?: 0) * 90f) }
    var standing by remember { mutableStateOf(edge != null) }
    LaunchedEffect(edge) {
        if (edge == null) {
            standing = false
            return@LaunchedEffect
        }
        val target = turn.value + UprightMath.wrap(edge * 90f - turn.value)
        if (standing) {
            turn.animateTo(target, motion.layoutChange())
        } else {
            standing = true
            turn.snapTo(target)
        }
    }
    return turn.asState()
}

/** 表盘这一帧的样子：[stand] 从平放（0）到立着（1），[turn] 是环在大圆上转到的角度（度，从顶边起顺时针）。 */
private class DialPose(val bubble: BubblePose, val presence: Float, val ringScale: Float, val stand: Float, val turn: Float)

/** 用一种颜色画整个表盘，[back] 是底色：参考环、十字线（平放）或四边的小点（立着）、环和气泡。 */
private fun DrawScope.drawDial(mark: Color, back: Color, dial: DialPose) {
    val s = size.minDimension / LevelMath.STAGE_UNITS
    val c = center
    val stand = dial.stand
    val guide = mark.copy(alpha = mark.alpha * 0.22f)
    val rail = UprightMath.RAIL_RADIUS
    // 外圈：平放时外径 290，立着时缩到气泡走的大圆。线宽 3
    drawCircle(guide, radius = lerp(143.5f, rail, stand) * s, center = c, style = Stroke(3f * s))
    if (stand < 1f) {
        val fading = 1f - stand
        drawCircle(guide, radius = (95f - 1.5f) * s, center = c, style = Stroke(3f * s), alpha = fading)
        // 十字线：290 × 3
        drawRect(guide, topLeft = Offset(c.x - 145f * s, c.y - 1.5f * s), size = Size(290f * s, 3f * s), alpha = fading)
        drawRect(guide, topLeft = Offset(c.x - 1.5f * s, c.y - 145f * s), size = Size(3f * s, 290f * s), alpha = fading)
    }
    if (stand > 0f) {
        for (i in 0..3) {
            val at = Offset(c.x + (if (i == 1) rail else if (i == 3) -rail else 0f) * s, c.y + (if (i == 0) -rail else if (i == 2) rail else 0f) * s)
            drawCircle(back, radius = 9f * s, center = at, alpha = stand)
            drawCircle(mark, radius = 5f * s, center = at, alpha = 0.4f * stand)
        }
    }
    // 环：平放时在中心，外径 84；立着时在最上面那条边上，小一圈。线宽 4
    val turn = Math.toRadians(dial.turn.toDouble())
    val ringAt = Offset(c.x + (rail * stand * sin(turn)).toFloat() * s, c.y - (rail * stand * cos(turn)).toFloat() * s)
    val ringRadius = lerp(40f, 34f, stand) * s * dial.ringScale
    if (stand > 0f) drawCircle(back, radius = ringRadius, center = ringAt, alpha = stand)
    drawCircle(mark, radius = ringRadius, center = ringAt, style = Stroke(4f * s * dial.ringScale))
    val pose = dial.bubble
    if (!pose.visible) return
    // 气泡：直径 60（立着时 52），跑动时顺着方向拉长、垂直方向收窄，面积不变
    val at = Offset(c.x + pose.x * s, c.y + pose.y * s)
    val long = 1f + pose.stretch
    withTransform({
        rotate(Math.toDegrees(atan2(pose.vy, pose.vx).toDouble()).toFloat(), at)
        scale(long, 1f / long, at)
    }) {
        drawCircle(mark, radius = lerp(30f, 26f, stand) * s, center = at, alpha = dial.presence)
    }
}

/** 深色铺满时圆的半径是边长的几倍：盖得住四个角（√2 / 2 ≈ 0.71）。 */
private const val POUR_REACH = 0.72f

/** 深色铺到几成时盖住了中间的数字。 */
private const val POUR_OVER_NUMBER = 0.35f

/** 白色说明卡片：[label] 加粗在前，后面是说明。 */
@Composable
private fun NoteCard(label: String?, text: String) {
    val colors = ToolboxTheme.colors
    val annotated = buildAnnotatedString {
        if (label != null) {
            withStyle(SpanStyle(fontWeight = FontWeight.ExtraBold, color = colors.ink)) { append(label) }
            append(' ')
        }
        append(text)
    }
    Text(
        text = annotated,
        style = ToolboxTheme.typography.note,
        color = colors.inkSecondary,
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.card, ToolboxTheme.shapes.card)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    )
}

@Composable
private fun levelInfoRows(sensor: LevelSensor) = listOf(
    InfoSheetRow(stringResource(R.string.level_info_what_label), stringResource(R.string.level_info_what)),
    InfoSheetRow(
        stringResource(R.string.level_source_label),
        stringResource(if (sensor == LevelSensor.GRAVITY) R.string.level_source_gravity else R.string.level_source_accelerometer),
    ),
    InfoSheetRow(stringResource(R.string.level_info_range_label), stringResource(R.string.level_info_range)),
    InfoSheetRow(stringResource(R.string.level_info_error_label), stringResource(R.string.level_info_error)),
    InfoSheetRow(stringResource(R.string.level_info_failure_label), stringResource(R.string.level_info_failure)),
)

// ── 预览 ──

@Composable
private fun LevelPreviewFrame(state: LevelUiState, bubble: LevelBubble) {
    ToolboxTheme(reducedMotion = true) {
        LevelScreen(rememberUpdatedState(state), bubble = { BubblePose.at(bubble) }, onBack = {}, onToggleHold = {}, onZero = {})
    }
}

@Preview(name = "未水平", widthDp = 390, heightDp = 844)
@Composable
private fun LevelNotLevelPreview() {
    LevelPreviewFrame(
        LevelUiState(tilt = Tilt(1.2f, -0.8f, 1.44f)),
        LevelBubble(1.2f, -0.8f, true),
    )
}

@Preview(name = "已水平 · 已锁定", widthDp = 390, heightDp = 844)
@Composable
private fun LevelLevelPreview() {
    LevelPreviewFrame(
        LevelUiState(tilt = Tilt(0.2f, -0.1f, 0.22f), held = true, zeroed = true),
        LevelBubble(0.2f, -0.1f, true),
    )
}

@Preview(name = "立着", widthDp = 390, heightDp = 844)
@Composable
private fun LevelUprightPreview() {
    LevelPreviewFrame(
        LevelUiState(mode = LevelMode.UPRIGHT, tilt = Tilt(0f, 89f, 90f), upright = UprightTilt(2.3f, -0.6f, 0)),
        LevelBubble.upright(2.3f),
    )
}

@Preview(name = "立着 · 已水平", widthDp = 390, heightDp = 844)
@Composable
private fun LevelUprightLevelPreview() {
    LevelPreviewFrame(
        LevelUiState(mode = LevelMode.UPRIGHT, tilt = Tilt(0f, 89f, 90f), upright = UprightTilt(0.1f, 0.4f, 0)),
        LevelBubble.upright(0.1f),
    )
}

@Preview(name = "横着立", widthDp = 390, heightDp = 844)
@Composable
private fun LevelUprightSidePreview() {
    LevelPreviewFrame(
        LevelUiState(mode = LevelMode.UPRIGHT, tilt = Tilt(0f, 89f, 90f), upright = UprightTilt(-12.4f, 3.1f, 1)),
        LevelBubble.upright(77.6f),
    )
}

@Preview(name = "屏幕朝下 · 360 dp 大字", widthDp = 360, heightDp = 740, fontScale = 1.3f)
@Composable
private fun LevelFaceDownPreview() {
    LevelPreviewFrame(
        LevelUiState(mode = LevelMode.FACE_DOWN, tilt = Tilt(2f, 8f, 172f), upright = UprightTilt(2f, -82f, 0)),
        LevelBubble.Hidden,
    )
}

@Preview(name = "没有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun LevelNoSensorPreview() {
    LevelPreviewFrame(LevelUiState(sensor = LevelSensor.NONE), LevelBubble.Hidden)
}
