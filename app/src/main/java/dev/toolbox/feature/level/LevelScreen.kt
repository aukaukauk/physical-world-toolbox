package dev.toolbox.feature.level

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.measure.AngleMath
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.core.measure.Tilt
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.tr
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FullDial
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.HoldButton
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.ReasonPanel
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolInfo
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.rememberArrival
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberPacedText
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.haptics.ArrivalDetector
import dev.toolbox.ui.haptics.ArrivalHaptic
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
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
    val available: Boolean,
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
        s.available, s.mode, s.held, s.zeroed, s.canZero, s.isLevel, s.farFromLevel,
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
    fullscreen: Boolean = false,
) {
    val category = Category.MOTION.color
    val frame by rememberStructure(state) { LevelFrame(state.value) }
    // 调平的那一刻轻轻一下，和仪表区变深色同一个判定；离开 1° 以外才重新上膛，报出后 0.4 s 内的抖动不算离开
    val levelDetector = remember { ArrivalDetector() }
    ArrivalHaptic(levelDetector, inside = frame.isLevel, beyondExit = frame.farFromLevel, origin = "level.arrive")
    val full = rememberFullPanel(initial = fullscreen)
    val look = rememberLevelLook(frame, state)
    // 深色铺满以后底色就是它，全屏长大、缩小时两头一样
    val ground = if (look.poured) ToolboxTheme.colors.inkFill else category.container
    ToolScaffold(
        title = stringResource(R.string.tool_level),
        onBack = onBack,
        modifier = modifier,
        info = ToolInfo(Category.MOTION, R.string.level_info_what, R.string.level_info_principle, R.string.level_info_usage),
        held = frame.held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    HoldButton(frame.held, onToggleHold, category.container, enabled = frame.available)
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
            FullPanelLayer(full, ground, available = frame.available, keepScreenOn = !frame.held, carried = true) {
                LevelFull(full, frame, look, state, bubble)
            }
        },
    ) {
        if (!frame.available) {
            ReasonPanel(stringResource(R.string.level_no_sensor), category.container)
            return@ToolScaffold
        }
        InstrumentStage(
            category.container,
            Modifier.onSizeChanged { look.panelWidth = it.width }.opensFull(full, ToolboxTheme.shapes.stage, ground, enabled = frame.available),
        ) {
            // 全屏盖住时这里不画，气泡停在原处
            LevelFace(frame, look, bubble = { if (full.covered) BubblePose.Hidden else bubble() })
        }
        val cards = full.still(state)
        PanelSwap(frame.mode != LevelMode.FLAT, key = { it }, label = "level-cards") { standing ->
            if (standing) UprightCards(cards) else FlatCards(cards)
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
            value = { state.value.tilt?.let { AngleMath.formatSigned(it.x) } ?: missing },
            size = ReadingCardSize.Large,
        )
        ReadingCard(
            label = stringResource(R.string.level_y),
            value = { state.value.tilt?.let { AngleMath.formatSigned(it.y) } ?: missing },
            size = ReadingCardSize.Large,
        )
    }
}

@Composable
private fun UprightCards(state: State<LevelUiState>) {
    // 屏幕朝下时不测，写「—」
    val measured = { state.value.run { upright.takeIf { mode != LevelMode.FACE_DOWN } } }
    ReadingCardRow {
        ReadingTile(stringResource(R.string.level_rise), { measured()?.let { UprightMath.formatRise(it.roll) } }, stringResource(R.string.level_unit_mm))
        ReadingTile(stringResource(R.string.level_lean), { measured()?.let { AngleMath.formatSigned(it.lean) } }, null)
    }
}

/** 表盘上各处的动画，页面上的仪表区和全屏用同一份，换过去时接得上。都在绘制阶段读，只有 [poured] 决定底色。 */
@Stable
private class LevelLook(
    val pour: State<Float>,
    val ringScale: State<Float>,
    val stand: State<Float>,
    val turn: State<Float>,
    val presence: State<Float>,
    val arrival: State<Float>,
    /** 立着时写在中间的度数。 */
    val number: () -> String,
) {
    /** 深色铺满了。 */
    val poured: Boolean by derivedStateOf { pour.value >= 1f }

    /** 气泡最后的位置，淡出时还画在那里；只在绘制阶段读写，不是状态。 */
    var lastBubble = BubblePose.Hidden

    /** 页面上的仪表区多宽（px），全屏里的字按它放大。 */
    var panelWidth = 0

    /** 离中心 [reach]（最远的角算 1）以内的字已经被铺开的深色盖住了几成。 */
    fun covered(reach: Float): Float = (pour.value / reach).coerceIn(0f, 1f)
}

@Composable
private fun rememberLevelLook(frame: LevelFrame, state: State<LevelUiState>): LevelLook {
    val motion = ToolboxTheme.motion
    val standing = frame.mode != LevelMode.FLAT
    val pour = animateFloatAsState(if (frame.isLevel) 1f else 0f, motion.statePour(), label = "level-pour")
    val ringScale = animateFloatAsState(if (frame.isLevel) 1.1f else 1f, motion.control(), label = "level-ring")
    // 0 平放，1 立着
    val stand = animateFloatAsState(if (standing) 1f else 0f, motion.layoutChange(), label = "level-stand")
    val turn = rememberEdgeTurn(frame.edge.takeIf { standing })
    val presence = rememberPresence(frame.present)
    val arrival = rememberArrival(frame.present)
    val number = rememberPacedText(DigitPace.MAIN) { state.value.upright?.let { LevelMath.formatMagnitude(it.roll) }.orEmpty() }
    return remember(pour, ringScale, stand, turn, presence, arrival, number) { LevelLook(pour, ringScale, stand, turn, presence, arrival, number) }
}

/**
 * 表盘。平放：两圈参考环、十字线、中心环、气泡。立着：气泡沿一个大圆走，中心环挪到最上面那条边上，
 * 气泡进环就是水平，中间写歪了多少度。两种放法共用同一个气泡、同一个环，换的时候环和气泡自己走过去；
 * 手机换一条边立着时，环和数字跟着转到正的方向。
 *
 * 气泡有一点惯性（[BubbleMotion]），跑得快时顺着方向略微拉长。调平后深色从中心很快铺满整块，中心环略微放大；
 * 离开水平时深色收回中心。只有「没有读数、屏幕朝下 ↔ 有读数」时气泡淡入淡出。
 * 都在绘制阶段读取，不引起重组。
 *
 * @param spot 全屏时此刻的框，它的底色和圆角由全屏那一层画；页面上为 null，占满仪表区。
 * @param flatNumber 平放时的度数，读屏念；页面上卡片里有，不传。
 */
@Composable
private fun BoxScope.LevelFace(
    frame: LevelFrame,
    look: LevelLook,
    bubble: () -> BubblePose,
    spot: FullSpot? = null,
    flatNumber: (() -> String)? = null,
) {
    val category = Category.MOTION.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val poured = look.poured
    val spread = remember { Path() }
    val stage = ToolboxTheme.shapes.stage

    // 状态不另外贴标签：调平了整块变深色，屏幕朝下时中间有字。读屏听不到颜色，把状态接在说明后面
    val status = stringResource(
        when {
            frame.mode == LevelMode.FACE_DOWN -> R.string.level_status_out_of_range
            frame.waiting -> R.string.level_status_waiting
            frame.isLevel -> R.string.level_status_level
            else -> R.string.level_status_not_level
        },
    )
    val hasNumber = frame.edge != null
    val spokenNumber = when (frame.mode) {
        LevelMode.UPRIGHT -> look.number.takeIf { hasNumber }
        LevelMode.FLAT -> flatNumber
        LevelMode.FACE_DOWN -> null
    }
    val stageText = stringResource(R.string.level_stage_description)
    LiveCanvas(
        Modifier
            .fillMaxSize()
            .spoken(clear = false) { stageText + tr("，", ", ") + if (spokenNumber != null) tr("$status，${spokenNumber()}", "$status, ${spokenNumber()}") else status },
        // 气泡贴边冲过头时比仪表区大一点点，在边上切平
        bleed = 0.dp,
    ) {
        // 从正中走到位
        val part = look.arrival.value
        val pose = (bubble().takeIf { it.visible }?.also { look.lastBubble = it } ?: look.lastBubble)
            .let { if (part == 1f) it else it.copy(x = it.x * part, y = it.y * part) }
        val filled = look.pour.value
        val area = spot?.area ?: Rect(Offset.Zero, size)
        val center = spot?.center(look.stand.value) ?: area.center
        val dial = DialPose(center, area.minDimension / LevelMath.STAGE_UNITS, pose, look.presence.value, look.ringScale.value, look.stand.value, look.turn.value)
        val fillStage = { if (spot == null) drawOutline(stage.createOutline(size, layoutDirection, this), colors.inkFill) else drawRect(colors.inkFill) }
        if (poured) {
            // 铺满了：深色就是整块的形状，表盘碰不到四个角，不用裁。全屏的底色已经换成深色
            if (spot == null) fillStage()
            drawDial(category.container, colors.inkFill, dial)
            return@LiveCanvas
        }
        drawDial(colors.ink, category.container, dial)
        if (filled > 0f) {
            // 铺开的深色圆里是反过来的颜色，圆外还是原来的；圆伸到四个角以外的部分按仪表区的形状去掉
            spread.reset()
            val far = hypot(maxOf(center.x - area.left, area.right - center.x), maxOf(center.y - area.top, area.bottom - center.y))
            spread.addOval(Rect(center, far * POUR_REACH * filled))
            clipPath(spread) {
                fillStage()
                drawDial(category.container, colors.inkFill, dial)
            }
        }
    }
    if (hasNumber) {
        PouredNumber(look.number, ToolboxTheme.typography.readingPanelCompact, covered = { look.covered(POUR_OVER_NUMBER) }) {
            // 环走过一半，中间空出来了才写数字
            alpha = (look.stand.value * 2f - 1f).coerceIn(0f, 1f) * look.presence.value
            rotationZ = look.turn.value
            spot?.run { follow(look) }
        }
    }
    // 盖在仪表区中间，不占版面：只淡入淡出。判定带回差（UprightMath.mode），在分界附近抖动时不会一直开合
    AnimatedVisibility(
        visible = frame.mode == LevelMode.FACE_DOWN,
        modifier = Modifier.align(Alignment.Center).graphicsLayer { spot?.run { follow(look, sideways = true) } },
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

/** 全屏长到哪了，坐标是全屏那一层的。都在绘制阶段读。 */
@Stable
private class FullSpot(private val full: FullPanel) {
    var layer: LayoutCoordinates? by mutableStateOf(null)

    /** 平放时表盘的位置，[FullDial] 左边那个正方形。 */
    var seat: LayoutCoordinates? by mutableStateOf(null)

    private val screen: Size get() = layer?.size?.toSize() ?: Size.Zero

    /** 此刻的框。表盘按它的宽度定大小。 */
    val area: Rect get() = full.frame(layer, screen)

    /** 表盘的正中：立着时（[stand] 为 1）在框的正中，平放时边长大边让到一侧，给度数腾地方。 */
    fun center(stand: Float): Offset {
        val middle = area.center
        val host = layer?.takeIf { it.isAttached } ?: return middle
        val aside = seat?.takeIf { it.isAttached }?.let { host.localBoundingBoxOf(it, clipBounds = false).center } ?: return middle
        return middle + (aside - screen.center) * (full.grown * (1f - stand))
    }

    /** 表盘中间的字跟着表盘走，按框比页面上的仪表区宽多少放大。[sideways] 的随着长大横过来。 */
    fun GraphicsLayerScope.follow(look: LevelLook, sideways: Boolean = false) {
        val at = center(look.stand.value)
        translationX = at.x - screen.width / 2f
        translationY = at.y - screen.height / 2f
        if (look.panelWidth > 0) {
            scaleX = area.minDimension / look.panelWidth
            scaleY = scaleX
        }
        if (sideways) rotationZ = 90f * full.grown
    }

    /** 表盘旁边的度数多浓：长到一半以后才出现。 */
    val aside: Float get() = ((full.grown - 0.5f) * 2f).coerceIn(0f, 1f)
}

/** 深色从中心铺开，会盖到数字：两种颜色各写一份，按盖住了几成交替，都在绘制阶段读。[place] 里定浓淡和位置。 */
@Composable
private fun BoxScope.PouredNumber(
    text: () -> String,
    style: TextStyle,
    covered: () -> Float,
    alignment: Alignment = Alignment.Center,
    autoShrink: Boolean = false,
    place: GraphicsLayerScope.() -> Unit,
) {
    listOf(ToolboxTheme.colors.ink to false, Category.MOTION.color.container to true).forEach { (color, over) ->
        NumericText(
            text = text,
            style = style,
            color = color,
            autoShrink = autoShrink,
            modifier = Modifier
                .align(alignment)
                .clearAndSetSemantics { }
                .graphicsLayer {
                    place()
                    alpha *= if (over) covered() else 1f - covered()
                },
        )
    }
}

/**
 * 全屏，横着看：平放时表盘从仪表区走到左边，度数写在右边；立着时表盘在正中，度数和页面上一样写在里面，跟着朝上的那条边转。
 * 深色铺满整块屏幕。表盘是圆的，横过来还是同一个，所以直接按手机的方向画，气泡和手机真的往哪边歪对得上。
 */
@Composable
private fun LevelFull(full: FullPanel, frame: LevelFrame, look: LevelLook, state: State<LevelUiState>, bubble: () -> BubblePose) {
    val spot = remember(full) { FullSpot(full) }
    val tilt = rememberPacedText(DigitPace.MAIN) { state.value.tilt?.let { LevelMath.formatMagnitude(it.total) }.orEmpty() }
    Box(Modifier.fillMaxSize().onPlaced { spot.layer = it }) {
        LevelFace(frame, look, bubble, spot = spot, flatNumber = tilt)
        FullDial(
            dial = { Box(Modifier.fillMaxSize().onPlaced { spot.seat = it }) },
            reading = {
                PouredNumber(
                    tilt,
                    fullReadingStyle(140.dp),
                    covered = { look.covered(POUR_BESIDE_DIAL) },
                    alignment = Alignment.CenterStart,
                    autoShrink = true,
                ) {
                    alpha = spot.aside * (1f - look.stand.value * 2f).coerceIn(0f, 1f) * look.presence.value
                }
            },
        )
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

/** 表盘这一帧的样子：[center] 是正中，[unit] 是设计图上的 1 有多长（px），[stand] 从平放（0）到立着（1），[turn] 是环在大圆上转到的角度（度，从顶边起顺时针）。 */
private class DialPose(val center: Offset, val unit: Float, val bubble: BubblePose, val presence: Float, val ringScale: Float, val stand: Float, val turn: Float)

/** 用一种颜色画整个表盘，[back] 是底色：参考环、十字线（平放）或四边的小点（立着）、环和气泡。 */
private fun DrawScope.drawDial(mark: Color, back: Color, dial: DialPose) {
    val s = dial.unit
    val c = dial.center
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

/** 深色铺满时圆的半径是中心到四个角的几倍：盖得住四个角，留一点富余。 */
private const val POUR_REACH = 1.02f

/** 深色铺到几成时盖住了中间的数字。 */
private const val POUR_OVER_NUMBER = 0.35f

/** 深色铺到几成时盖住了全屏里表盘旁边的数字。 */
private const val POUR_BESIDE_DIAL = 0.8f

// ── 预览 ──

@Composable
private fun LevelPreviewFrame(state: LevelUiState, bubble: LevelBubble, fullscreen: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        LevelScreen(rememberUpdatedState(state), bubble = { BubblePose.at(bubble) }, onBack = {}, onToggleHold = {}, onZero = {}, fullscreen = fullscreen)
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

@Preview(name = "全屏 · 平放", widthDp = 390, heightDp = 844)
@Composable
private fun LevelFullFlatPreview() {
    LevelPreviewFrame(LevelUiState(tilt = Tilt(1.2f, -0.8f, 1.44f)), LevelBubble(1.2f, -0.8f, true), fullscreen = true)
}

@Preview(name = "全屏 · 平放已水平", widthDp = 390, heightDp = 844)
@Composable
private fun LevelFullLevelPreview() {
    LevelPreviewFrame(LevelUiState(tilt = Tilt(0.2f, -0.1f, 0.22f)), LevelBubble(0.2f, -0.1f, true), fullscreen = true)
}

@Preview(name = "全屏 · 横着立", widthDp = 390, heightDp = 844)
@Composable
private fun LevelFullSidePreview() {
    LevelPreviewFrame(
        LevelUiState(mode = LevelMode.UPRIGHT, tilt = Tilt(0f, 89f, 90f), upright = UprightTilt(-12.4f, 3.1f, 1)),
        LevelBubble.upright(77.6f),
        fullscreen = true,
    )
}

@Preview(name = "全屏 · 屏幕朝下", widthDp = 390, heightDp = 844)
@Composable
private fun LevelFullFaceDownPreview() {
    LevelPreviewFrame(
        LevelUiState(mode = LevelMode.FACE_DOWN, tilt = Tilt(2f, 8f, 172f), upright = UprightTilt(2f, -82f, 0)),
        LevelBubble.Hidden,
        fullscreen = true,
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
    LevelPreviewFrame(LevelUiState(available = false), LevelBubble.Hidden)
}
