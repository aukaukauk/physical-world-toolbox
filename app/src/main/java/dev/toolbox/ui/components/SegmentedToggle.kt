package dev.toolbox.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.haptics.SelectionHaptic
import dev.toolbox.ui.theme.SmoothCornerShape
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 分段切换：浅灰底槽里两到三个等宽的胶囊，选中的一格是深底白字。
 * 原型里用于首页「工具 / 数据源」和指南针「磁北 / 真北」。
 *
 * 每一格的可点击区域是整格（含底槽的 4 dp 内边距），高 48 dp；胶囊本身 40 dp 高。
 * 大字体下胶囊随文字长高，文字可以换行，不会被截断：标签里最长的词（「iBeacon」）放不下时整行一起缩小字号，
 * 不在字母中间断开；中文放不下时平均分行。画法见 [SegmentRow]，它不能放进会问固有尺寸的父布局。
 *
 * 选中块是一块在各格下面滑动的深色胶囊：点另一格时用 `control()` 弹簧滑过去；按住选中块横向拖，它跟着手指走，
 * 经过的格子文字随之变白，松手按位置和速度吸到最近的一格，**松手时才回调 [onSelect]**。见 [SegmentIndicatorState]。
 *
 * 选一个参数值（ISO、光源）用同一画法的 [OptionGroup]：字小一号，读屏角色是单选按钮而不是 Tab。
 *
 * @param labels 每一格的文字，从 strings.xml 取。
 * @param selectedIndex 当前选中的格。
 * @param onSelect 点了某一格，或者把选中块拖到了另一格松手；点已选中的格也会回调，由调用方决定是否忽略。
 * @param disabledIndices 不可点的格，文字变淡，没有按下反馈，读屏会念「已停用」；拖动时选中块不会落在这些格上。
 * @param selectionHaptic 一般不用传。换了选中项以后这个分段切换本身会被换掉时（首页：每个页签的列表里各有一份，
 *   被点的那一份跟着旧列表淡出，等不到选中项变化）才传：在外面用
 *   [dev.toolbox.ui.haptics.rememberSelectionHaptic] 按页面真正的选中项建一个，几份共用，否则点了不振。
 * @param icons 给了就只画图标不写字，和 [labels] 一一对应，[labels] 留给读屏念。只给一看就懂的两三样东西用。
 */
@Composable
fun SegmentedToggle(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    disabledIndices: Set<Int> = emptySet(),
    selectionHaptic: SelectionHaptic? = null,
    icons: List<ImageVector>? = null,
) {
    SegmentRow(
        labels = labels,
        selectedIndex = selectedIndex,
        onSelect = onSelect,
        modifier = modifier,
        disabledIndices = disabledIndices,
        textStyle = ToolboxTheme.typography.segment,
        role = Role.Tab,
        hapticOrigin = "SegmentedToggle",
        sharedSelectionHaptic = selectionHaptic,
        icons = icons,
    )
}

// ── 滑动的选中块：分段切换、选项组、横向滚动的选项组、底部页签共用 ──

/**
 * 选中块的几何，纯函数。「位置」是以格为单位的小数：2.0 = 正好在第 3 格上，1.5 = 第 2、3 格中间。
 * 选中块的四边按位置在相邻两格的胶囊之间线性插值，所以各格宽度不相等（文字长短、首尾格的内边距）也走得对，
 * 版面重排（旋转、字体放大）以后位置不用换算。
 */
internal object SegmentTrack {
    /** 松手时按速度往前推多远（秒）：一格宽 150 px 时，每秒 1500 px 的甩动多走一格。 */
    const val FlingProjectionSeconds = 0.1f

    /** 在 [values]（每格一个值）之间按 [position] 线性插值；超出两端时停在两端（弹簧过冲不越出底槽）。 */
    fun lerpAt(values: FloatArray, position: Float): Float {
        if (values.isEmpty()) return 0f
        val last = values.lastIndex
        val p = position.coerceIn(0f, last.toFloat())
        val i = floor(p).toInt().coerceIn(0, last)
        val j = (i + 1).coerceAtMost(last)
        val f = p - i
        return values[i] + (values[j] - values[i]) * f
    }

    /**
     * [lerpAt] 的反函数：选中块中心在 [x] 时的位置。[centers] 是各格中心，单调（从左往右，或从右往左排的语言里反过来）。
     * 超出首尾两格中心时停在两端。
     */
    fun positionAt(x: Float, centers: FloatArray): Float {
        if (centers.size < 2) return 0f
        val ascending = centers.last() >= centers.first()
        fun before(a: Float, b: Float) = if (ascending) a <= b else a >= b
        if (before(x, centers.first())) return 0f
        if (before(centers.last(), x)) return centers.lastIndex.toFloat()
        for (i in 0 until centers.lastIndex) {
            val a = centers[i]
            val b = centers[i + 1]
            if (before(a, x) && before(x, b)) return if (a == b) i.toFloat() else i + (x - a) / (b - a)
        }
        return centers.lastIndex.toFloat()
    }

    /** 每格多少像素（[position] 附近相邻两格中心的距离），把手指的像素速度换成每秒几格。 */
    fun pitchAt(position: Float, centers: FloatArray): Float {
        if (centers.size < 2) return 1f
        val i = floor(position.coerceIn(0f, centers.lastIndex.toFloat())).toInt().coerceIn(0, centers.lastIndex - 1)
        return abs(centers[i + 1] - centers[i]).coerceAtLeast(1f)
    }

    /** 第 [index] 格被选中块盖住多少（0–1）：正好停在上面是 1，离开一格以上是 0。文字颜色按它在两种颜色之间插值。 */
    fun coverage(position: Float, index: Int): Float = (1f - abs(position - index)).coerceIn(0f, 1f)

    /** 离 [position] 最近的可选的格；一样近时取编号小的。没有可选的格时返回 -1。 */
    fun nearestEnabled(position: Float, count: Int, disabled: Set<Int>): Int {
        var best = -1
        var bestDistance = Float.MAX_VALUE
        for (i in 0 until count) {
            if (i in disabled) continue
            val d = abs(position - i)
            if (d < bestDistance) {
                best = i
                bestDistance = d
            }
        }
        return best
    }

    /**
     * 松手时吸到哪一格：位置按速度（每秒几格）往前推 [FlingProjectionSeconds]，再取最近的可选的格。
     * 一格也选不了时停回 [fallback]。
     */
    fun settleIndex(position: Float, velocity: Float, count: Int, disabled: Set<Int>, fallback: Int): Int {
        if (count <= 0) return fallback
        val projected = (position + velocity * FlingProjectionSeconds).coerceIn(0f, (count - 1).toFloat())
        val nearest = nearestEnabled(projected, count, disabled)
        return if (nearest >= 0) nearest else fallback
    }

    /** 除了 [selected] 还有没有能拖过去的格。没有（例如录制中别的格都锁住了）就不接管拖动，样子和点击都和以前一样。 */
    fun canDrag(count: Int, selected: Int, disabled: Set<Int>): Boolean =
        selected in 0 until count && (0 until count).any { it != selected && it !in disabled }
}

/**
 * 每一格选中块应该盖住的矩形（像素，在画选中块的那一层的坐标里）。排版时由各格的 [record] 写，绘制和手势里读。
 * 只有矩形真的变了才让选中块重画；不触发重组。
 */
@Stable
internal class SegmentSpans {
    private var starts = FloatArray(0)
    private var ends = FloatArray(0)
    private var tops = FloatArray(0)
    private var bottoms = FloatArray(0)
    private var centers = FloatArray(0)
    private var version by mutableIntStateOf(0)

    /** 格数变了时调（组合阶段）；新的矩形在同一帧的排版里写进来。 */
    fun ensureCount(count: Int) {
        if (starts.size == count) return
        starts = FloatArray(count)
        ends = FloatArray(count)
        tops = FloatArray(count)
        bottoms = FloatArray(count)
        centers = FloatArray(count)
    }

    val count: Int get() = starts.size

    /** 在一格胶囊的 `onPlaced` 里调：记下它在父布局里的矩形。 */
    fun record(index: Int, coordinates: LayoutCoordinates) {
        if (index !in starts.indices) return
        val p = coordinates.positionInParent()
        val w = coordinates.size.width
        val h = coordinates.size.height
        set(index, p.x, p.y, p.x + w, p.y + h)
    }

    fun set(index: Int, left: Float, top: Float, right: Float, bottom: Float) {
        if (index !in starts.indices) return
        if (starts[index] == left && ends[index] == right && tops[index] == top && bottoms[index] == bottom) return
        starts[index] = left
        ends[index] = right
        tops[index] = top
        bottoms[index] = bottom
        centers[index] = (left + right) / 2f
        version++
    }

    /** 读一次版本号：在绘制阶段调，矩形变了就重画。 */
    fun observe() {
        version
    }

    fun startAt(position: Float) = SegmentTrack.lerpAt(starts, position)
    fun endAt(position: Float) = SegmentTrack.lerpAt(ends, position)
    fun topAt(position: Float) = SegmentTrack.lerpAt(tops, position)
    fun bottomAt(position: Float) = SegmentTrack.lerpAt(bottoms, position)
    fun centerAt(position: Float) = SegmentTrack.lerpAt(centers, position)
    fun positionAt(x: Float) = SegmentTrack.positionAt(x, centers)
    fun pitchAt(position: Float) = SegmentTrack.pitchAt(position, centers)
    val firstCenter: Float get() = centers.firstOrNull() ?: 0f
    val lastCenter: Float get() = centers.lastOrNull() ?: 0f
}

/**
 * 选中块的状态：位置（以格为单位，见 [SegmentTrack]）用 `control()` 弹簧走，拖动时直接跟手指。
 * 位置只在绘制阶段读（选中块、各格文字颜色），滑动和拖动期间不重组。
 *
 * - 点另一格：从当前位置、带着当前速度滑过去（连点、滑到一半又点别的都不会顿）。
 * - 第一次出现、格数变了、原来没有选中项：直接放在选中的格上，不从 0 飞过来。版面重排时位置不变，自然就在对的地方。
 * - 拖动：[startDrag] / [dragTo] / [release]。松手时先从拖到的地方带着手指的速度吸过去；
 *   页面没有接受这次选择（选中项没变成落位的那一格），落位后再滑回真正选中的格。
 */
@Stable
internal class SegmentIndicatorState(initial: Int, initialCount: Int, private val scope: CoroutineScope) {
    private val anim = Animatable(initial.toFloat(), visibilityThreshold = PositionThreshold)
    private var dragging by mutableStateOf(false)
    private var dragPosition by mutableFloatStateOf(initial.toFloat())
    private val pressScale = Animatable(1f)
    private var pressedIndex = -1
    private var pressJob: Job? = null

    /** 页面给的选中项和格数（组合时更新）。 */
    var selected by mutableIntStateOf(initial)
        private set
    private var count by mutableIntStateOf(initialCount)

    /** 拖动松手后正在吸向的格；页面随后把选中项改成它时不再重新起一段动画（否则会丢掉松手时的速度）。 */
    private var settlingTo = -1

    var motion: ToolboxMotion = ToolboxMotion(reduced = false)

    /** 当前位置。在绘制阶段读。 */
    val position: Float get() = if (dragging) dragPosition else anim.value

    /** 选中项在范围里才画选中块。 */
    val visible: Boolean get() = selected in 0 until count.coerceAtLeast(0)

    /** 按下选中块时的缩放（和别的按钮一样缩到 0.94 再弹回）。 */
    val scale: Float get() = pressScale.value

    /** 选中块的轮廓路径（平滑胶囊）：滑动时每帧都画，尺寸不变就复用，变了也只是重写这一条，不每帧新建。只在绘制阶段用。 */
    val outlinePath = SmoothRoundRectPath()

    /** 每次组合后调（SideEffect）：页面给的选中项或格数变了才动。 */
    fun update(selectedIndex: Int, itemCount: Int) {
        if (selectedIndex == selected && itemCount == count) return
        val wasVisible = visible
        val countChanged = count != itemCount
        selected = selectedIndex
        count = itemCount
        if (!visible || dragging) return
        val target = selectedIndex.toFloat()
        when {
            countChanged || !wasVisible -> {
                settlingTo = -1
                scope.launch(start = CoroutineStart.UNDISPATCHED) { anim.snapTo(target) }
            }
            // 拖动松手后正吸向这一格：页面刚接受了它，让那段带速度的动画走完
            settlingTo == selectedIndex -> Unit
            else -> {
                settlingTo = -1
                scope.launch { anim.animateTo(target, motion.control(PositionThreshold)) }
            }
        }
    }

    /** 开始拖：停下正在走的动画，从当前位置接着拖。 */
    fun startDrag() {
        dragPosition = anim.value
        dragging = true
        settlingTo = -1
        pressJob?.cancel()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            anim.stop()
            pressScale.snapTo(1f)
        }
    }

    fun dragTo(position: Float) {
        dragPosition = position
    }

    /**
     * 松手：带着 [velocity]（每秒几格）吸到 [target]。[target] 是页面最后没接受时，落位后滑回 [selected]。
     */
    fun release(target: Int, velocity: Float) {
        val from = dragPosition
        settlingTo = target
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            anim.snapTo(from)
            dragging = false
            anim.animateTo(target.toFloat(), motion.control(PositionThreshold), initialVelocity = velocity)
            settlingTo = -1
            if (selected != target && visible) anim.animateTo(selected.toFloat(), motion.control(PositionThreshold))
        }
    }

    /** 一格的按下 / 松开：按的是选中块所在的格，选中块跟着缩放。 */
    fun onInteraction(index: Int, interaction: Interaction) {
        when (interaction) {
            is PressInteraction.Press -> {
                if (dragging || index != selected || position.roundToInt() != index) return
                pressedIndex = index
                animatePress(PressedScale, pressed = true)
            }
            is PressInteraction.Release, is PressInteraction.Cancel -> {
                if (pressedIndex != index) return
                pressedIndex = -1
                animatePress(1f, pressed = false)
            }
        }
    }

    private fun animatePress(target: Float, pressed: Boolean) {
        pressJob?.cancel()
        pressJob = scope.launch {
            if (motion.reduced) {
                pressScale.snapTo(target)
            } else {
                pressScale.animateTo(target, if (pressed) motion.pressDown() else motion.pressRelease())
            }
        }
    }
}

/** 选中块的状态，跟着 [selectedIndex] 和格数走。 */
@Composable
internal fun rememberSegmentIndicator(selectedIndex: Int, count: Int): SegmentIndicatorState {
    val scope = rememberCoroutineScope()
    val state = remember { SegmentIndicatorState(selectedIndex, count, scope) }
    val motion = ToolboxTheme.motion
    // 组合提交后、排版和绘制之前同步更新：选中项一变，同一帧里就开始滑
    SideEffect {
        state.motion = motion
        state.update(selectedIndex, count)
    }
    return state
}

/** 选中块位置的可见阈值（以格为单位）：一格 150 px 时约 0.15 px。 */
private const val PositionThreshold = 0.001f

/** 第 [index] 格文字（图标）的颜色：没被盖住是 [base]，被选中块完全盖住是 [selected]，中间按盖住的比例插值。在绘制阶段求值。 */
internal fun SegmentIndicatorState.contentColor(index: Int, base: () -> Color, selected: Color): ColorProducer =
    ColorProducer {
        val c = if (visible) SegmentTrack.coverage(position, index) else 0f
        if (c <= 0f) base() else if (c >= 1f) selected else lerp(base(), selected, c)
    }

/** 在各格下面画选中块（放在各格父布局的 `drawBehind` 里，和 [SegmentSpans.record] 同一个坐标系）。 */
internal fun DrawScope.drawSegmentIndicator(state: SegmentIndicatorState, spans: SegmentSpans, color: Color, shape: Shape) {
    spans.observe()
    if (!state.visible || spans.count == 0) return
    val p = state.position
    val left = spans.startAt(p)
    val top = spans.topAt(p)
    val right = spans.endAt(p)
    val bottom = spans.bottomAt(p)
    if (right <= left || bottom <= top) return
    val size = Size(right - left, bottom - top)
    val s = state.scale
    translate(left, top) {
        if (s == 1f) {
            drawIndicatorShape(state, shape, size, color)
        } else {
            scale(s, pivot = Offset(size.width / 2f, size.height / 2f)) { drawIndicatorShape(state, shape, size, color) }
        }
    }
}

/**
 * 在原点画选中块。平滑圆角（主题的胶囊）不走 `createOutline`（那样滑动时每帧都新建一条路径），
 * 用选中块自己那条可复用的路径，外形和各格 `clip` 出来的一样；别的形状照常取轮廓。
 */
private fun DrawScope.drawIndicatorShape(state: SegmentIndicatorState, shape: Shape, size: Size, color: Color) {
    if (shape is SmoothCornerShape) {
        drawPath(state.outlinePath.update(shape, size, layoutDirection, this), color)
    } else {
        drawOutline(shape.createOutline(size, layoutDirection, this), color)
    }
}

/**
 * 按住选中块横向拖（只给分段切换和选项组；底部页签和横向滚动的选项组不加）。
 *
 * - 起手要落在选中块上（左右各放宽 [HitSlop]），并且先走出触摸阈值、横向分量大于纵向，才接管；
 *   竖着划交给外面的纵向滚动，没走出阈值就松手算轻点，交给各格自己的点击。
 * - 拖动途中选中块跟着手指在首尾两格之间走，每经过一格（离它最近的可选的格变了）调一次 [onHover]（触感）。
 * - 松手按位置和速度吸到一格（[SegmentTrack.settleIndex]），调 [onSettle]（落位的格、最后一次 [onHover] 的格）。
 *   拖动被系统取消时不提交，滑回原来的格。
 * - 屏幕边缘的系统返回手势由系统先拿走，这里不做排除区域。
 */
internal fun Modifier.segmentDrag(
    state: SegmentIndicatorState,
    spans: SegmentSpans,
    disabled: () -> Set<Int>,
    onHover: (Int) -> Unit,
    onSettle: (target: Int, lastHover: Int) -> Unit,
): Modifier = pointerInput(state, spans) {
    val hitSlop = HitSlop.toPx()
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val count = spans.count
        val blocked = disabled()
        if (!state.visible || !SegmentTrack.canDrag(count, state.selected, blocked)) return@awaitEachGesture
        val startPosition = state.position
        val x = down.position.x
        if (x < spans.startAt(startPosition) - hitSlop || x > spans.endAt(startPosition) + hitSlop) return@awaitEachGesture

        // 先确认是横向拖动
        val slop = viewConfiguration.touchSlop
        var total = Offset.Zero
        val pointer = down.id
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == pointer } ?: return@awaitEachGesture
            if (!change.pressed || change.isConsumed) return@awaitEachGesture
            total += change.positionChange()
            if (total.getDistance() >= slop) {
                if (abs(total.x) <= abs(total.y)) return@awaitEachGesture
                change.consume()
                break
            }
        }

        val tracker = VelocityTracker()
        tracker.resetTracking()
        state.startDrag()
        // 选中块接着手指已经走过的距离，不落后一个触摸阈值
        var center = spans.centerAt(startPosition) + total.x
        val lo = minOf(spans.firstCenter, spans.lastCenter)
        val hi = maxOf(spans.firstCenter, spans.lastCenter)
        fun moveTo(c: Float): Float {
            val p = spans.positionAt(c.coerceIn(lo, hi))
            state.dragTo(p)
            return p
        }
        var position = moveTo(center)
        var hover = SegmentTrack.nearestEnabled(startPosition, count, blocked).let { if (it < 0) state.selected else it }
        fun checkHover() {
            val now = SegmentTrack.nearestEnabled(position, count, blocked)
            if (now >= 0 && now != hover) {
                hover = now
                onHover(now)
            }
        }
        checkHover()
        val completed = horizontalDrag(pointer) { change ->
            tracker.addPointerInputChange(change)
            center += change.positionChange().x
            position = moveTo(center)
            change.consume()
            checkHover()
        }
        if (completed) {
            val pxPerSecond = tracker.calculateVelocity().x
            // 每秒几格：中心在各格之间单调排列，方向跟着排列方向
            val direction = if (spans.lastCenter >= spans.firstCenter) 1f else -1f
            val velocity = pxPerSecond / spans.pitchAt(position) * direction
            val target = SegmentTrack.settleIndex(position, velocity, count, blocked, state.selected)
            state.release(target, velocity)
            onSettle(target, hover)
        } else {
            state.release(state.selected, 0f)
        }
    }
}

/** 拖动起手时选中块左右各放宽多少还算按在它上面（相邻两格之间的缝和底槽内边距）。 */
private val HitSlop = 4.dp

@Preview(name = "分段切换", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SegmentedTogglePreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            var a by remember { mutableIntStateOf(0) }
            SegmentedToggle(listOf("工具", "数据源"), a, { a = it })
            SegmentedToggle(listOf("磁北", "真北"), 0, {}, disabledIndices = setOf(1))
            SegmentedToggle(listOf("闪光灯", "屏幕"), 0, {}, icons = listOf(ToolboxIcons.Bolt, ToolboxIcons.Phone))
        }
    }
}
