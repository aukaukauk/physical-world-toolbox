package dev.toolbox.feature.hid

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/*
 * 触摸板的手势识别：手指的位置进来，移动、按键、滚动、缩放、划动出去。纯逻辑，单元测试覆盖。
 * 手势照笔记本触摸板的习惯；对方是 Windows 还是 Mac 只影响最后按哪几个键、往哪边滚（见 [swipeKeystroke]）。
 */

/** 对方是哪一类系统：快捷键和滚动方向不一样。顺序同选项。Linux、Android 的习惯和 Windows 一样。 */
enum class HostSystem { WINDOWS, MAC }

/** 几根手指一起划的方向，按手指走的方向算。 */
enum class SwipeDirection { UP, DOWN, LEFT, RIGHT }

/** 识别出来的动作。长度都是 dp，向右、向下为正。 */
interface TouchpadSink {
    fun move(dx: Float, dy: Float)

    /** 按下或松开一个鼠标键。 */
    fun button(mask: Int, pressed: Boolean)

    /** 单击一个鼠标键。 */
    fun click(mask: Int)

    fun scroll(dx: Float, dy: Float)

    /** 两指之间的距离变了多少，张开为正。 */
    fun zoom(spread: Float)

    fun swipe(fingers: Int, direction: SwipeDirection)

    /** 手指全抬起来了：没凑满一格的余数丢掉，按住的修饰键松开。 */
    fun release()

    object None : TouchpadSink {
        override fun move(dx: Float, dy: Float) = Unit
        override fun button(mask: Int, pressed: Boolean) = Unit
        override fun click(mask: Int) = Unit
        override fun scroll(dx: Float, dy: Float) = Unit
        override fun zoom(spread: Float) = Unit
        override fun swipe(fingers: Int, direction: SwipeDirection) = Unit
        override fun release() = Unit
    }
}

/** 一根按着的手指（dp）。 */
data class TouchPoint(val id: Long, val x: Float, val y: Float)

/** 一指轻点最长多久（毫秒）。 */
const val TAP_MAX_MILLIS = 200L

/** 几根手指一起轻点最长多久：手指先后落下、抬起，放宽一些。 */
const val MULTI_TAP_MAX_MILLIS = 300L

/** 轻点允许的最大移动（dp）。 */
const val TAP_MAX_DP = 8f

/** 轻点以后左键多按着这么久（毫秒）：这期间再按下不抬手就是拖动。 */
const val TAP_DRAG_MILLIS = 180L

/**
 * 一块触摸板上的手势。每次手指有变化时调 [onTouch]；[waiting] 时过了 [TAP_DRAG_MILLIS] 还没有新的手指就调 [settle]。只在一个线程上用。
 *
 * - 一指：移动；轻点左键；轻点后马上再按住移动是拖动，再轻点一下是双击。
 * - 两指：滚动（一次手势只滚一个方向）、捏合；轻点右键。
 * - 三指、四指：划一下；三指轻点中键。
 */
class TouchpadGestures(private val sink: TouchpadSink) {
    private enum class Mode { UNDECIDED, MOVE, DRAG, SCROLL_X, SCROLL_Y, ZOOM, DONE }

    private var mode = Mode.UNDECIDED
    private var last = emptyList<TouchPoint>()

    /** 这几根手指凑齐时的位置，判断手势从它算起。 */
    private var anchor = emptyList<TouchPoint>()

    /** 每根手指刚落下的位置，判断轻点用。 */
    private val starts = mutableMapOf<Long, TouchPoint>()
    private var startMillis = 0L
    private var fingers = 0
    private var canTap = true

    /** 已经滚过、缩放过、划过，后到的手指不再触发第二次划动。 */
    private var acted = false

    /** 轻点按下的左键还没松。 */
    private var held = false

    /** 轻点过、手指都抬着，等看下一次按下是不是拖动。 */
    val waiting: Boolean get() = held && last.isEmpty()

    /** @param points 现在按着的全部手指；空的就是都抬起来了。 */
    fun onTouch(points: List<TouchPoint>, millis: Long) {
        if (points.isEmpty()) {
            if (last.isNotEmpty()) finish(millis)
            return
        }
        if (last.isEmpty()) {
            startMillis = millis
            mode = Mode.UNDECIDED
            fingers = 0
            canTap = true
            acted = false
            starts.clear()
        }
        // 确认手势后就不会再当成轻点，不必在每个采样点查起点、算距离。
        if (canTap && !acted) {
            for (p in points) {
                val start = starts.getOrPut(p.id) { p }
                canTap = hypot(p.x - start.x, p.y - start.y) < TAP_MAX_DP
                if (!canTap) break
            }
        }
        if (points.size != last.size || points.indices.any { points[it].id != last[it].id }) {
            fingersChanged(points)
        } else {
            moved(points)
        }
        last = points
    }

    private fun fingersChanged(points: List<TouchPoint>) {
        val more = points.size > last.size
        fingers = max(fingers, points.size)
        anchor = points
        when {
            // 拖动时多搭上一根手指不打断
            mode == Mode.DRAG -> Unit
            !more -> mode = Mode.DONE
            // 划过一次就等全部抬起，后到的手指不再触发第二次
            acted && fingers > 2 -> mode = Mode.DONE
            else -> mode = Mode.UNDECIDED
        }
        if (points.size > 1 && mode != Mode.DRAG) letGo()
    }

    private fun moved(points: List<TouchPoint>) {
        when (mode) {
            Mode.UNDECIDED -> decide(points)
            Mode.MOVE, Mode.DRAG -> {
                val dx = meanX(points) - meanX(last)
                val dy = meanY(points) - meanY(last)
                // 移动门槛小于轻点允许的抖动。确实移动过就不再补一次点击。
                if (dx != 0f || dy != 0f) canTap = false
                sink.move(dx, dy)
            }
            Mode.SCROLL_X -> sink.scroll(meanX(points) - meanX(last), 0f)
            Mode.SCROLL_Y -> sink.scroll(0f, meanY(points) - meanY(last))
            Mode.ZOOM -> sink.zoom(spread(points) - spread(last))
            Mode.DONE -> Unit
        }
    }

    private fun decide(points: List<TouchPoint>) {
        val dx = meanX(points) - meanX(anchor)
        val dy = meanY(points) - meanY(anchor)
        val distance = hypot(dx, dy)
        when (points.size) {
            1 -> if (distance > MOVE_SLOP_DP) mode = if (held) Mode.DRAG else Mode.MOVE
            2 -> {
                val pinch = abs(spread(points) - spread(anchor))
                if (pinch > PINCH_SLOP_DP && pinch > distance) {
                    mode = Mode.ZOOM
                } else if (distance > SCROLL_SLOP_DP && distance >= pinch) {
                    mode = if (abs(dx) > abs(dy)) Mode.SCROLL_X else Mode.SCROLL_Y
                }
                if (mode != Mode.UNDECIDED) acted = true
            }
            else -> if (distance > SWIPE_DP) {
                mode = Mode.DONE
                acted = true
                val direction = when {
                    abs(dx) > abs(dy) -> if (dx > 0) SwipeDirection.RIGHT else SwipeDirection.LEFT
                    dy > 0 -> SwipeDirection.DOWN
                    else -> SwipeDirection.UP
                }
                sink.swipe(points.size, direction)
            }
        }
    }

    private fun finish(millis: Long) {
        val limit = if (fingers > 1) MULTI_TAP_MAX_MILLIS else TAP_MAX_MILLIS
        val tap = canTap && !acted && millis - startMillis in 0 until limit
        last = emptyList()
        if (held) {
            letGo()
            if (tap) sink.click(MOUSE_LEFT)
        } else if (tap) {
            when (fingers) {
                1 -> {
                    sink.button(MOUSE_LEFT, true)
                    held = true
                }
                2 -> sink.click(MOUSE_RIGHT)
                3 -> sink.click(MOUSE_MIDDLE)
            }
        }
        sink.release()
    }

    /** 轻点以后等够了，没有接着拖：松开左键。 */
    fun settle() {
        if (waiting) letGo()
    }

    /** 手势被系统打断或页面没了：什么都不算，按着的都松开。 */
    fun cancel() {
        last = emptyList()
        letGo()
        sink.release()
    }

    private fun letGo() {
        if (!held) return
        held = false
        sink.button(MOUSE_LEFT, false)
    }

    // onTouch 收到的是按次序排列的触点。每帧求当前值和上一帧的均值，沿用 Double 累加的顺序。
    private inline fun mean(points: List<TouchPoint>, coordinate: (TouchPoint) -> Float): Float {
        var sum = 0.0
        for (i in points.indices) sum += coordinate(points[i]).toDouble()
        return sum.toFloat() / points.size
    }

    private fun meanX(points: List<TouchPoint>) = mean(points) { it.x }

    private fun meanY(points: List<TouchPoint>) = mean(points) { it.y }

    private fun spread(points: List<TouchPoint>) = hypot(points[0].x - points[1].x, points[0].y - points[1].y)

    private companion object {
        /** 一指走过这么远才开始移动光标，轻点时的抖动不带着光标走。 */
        const val MOVE_SLOP_DP = 2f
        const val SCROLL_SLOP_DP = 5f
        const val PINCH_SLOP_DP = 10f

        /** 三四指一起走过这么远算划了一下。 */
        const val SWIPE_DP = 28f
    }
}

/**
 * 三指、四指划动在对方电脑上按什么键：
 * - 向上看所有窗口，向下回桌面（Mac 是看当前应用的窗口）；
 * - 左右：Windows 上三指换应用、四指换桌面，Mac 上都是换桌面。手指往左走，去右边那个。
 */
fun swipeKeystroke(system: HostSystem, fingers: Int, direction: SwipeDirection): Keystroke {
    val arrow = when (direction) {
        SwipeDirection.UP -> HidKeys.ARROW_UP
        SwipeDirection.DOWN -> HidKeys.ARROW_DOWN
        SwipeDirection.LEFT -> HidKeys.ARROW_RIGHT
        SwipeDirection.RIGHT -> HidKeys.ARROW_LEFT
    }
    return when {
        system == HostSystem.MAC -> Keystroke(MODIFIER_LEFT_CTRL, arrow)
        direction == SwipeDirection.UP -> Keystroke(MODIFIER_LEFT_GUI, HidKeys.TAB)
        direction == SwipeDirection.DOWN -> Keystroke(MODIFIER_LEFT_GUI, HidKeys.D)
        fingers >= 4 -> Keystroke(MODIFIER_LEFT_GUI or MODIFIER_LEFT_CTRL, arrow)
        else -> Keystroke(MODIFIER_LEFT_ALT, HidKeys.TAB)
    }
}

/** 手指走这么远（dp）滚一格。 */
const val SCROLL_DP_PER_NOTCH = 18f

/** 两指距离变这么多（dp）缩放一格。 */
const val ZOOM_DP_PER_NOTCH = 24f

/**
 * 两指滚动换成横滚、竖滚的格数（带小数）：画面跟着手指走。
 * 滚轮向上、横滚向右为正。Mac 默认开着「自然滚动」，会把鼠标滚轮再反一次，所以先反过来。
 */
fun scrollStep(dxDp: Float, dyDp: Float, system: HostSystem): PointerDelta {
    val sign = if (system == HostSystem.MAC) -1f else 1f
    return PointerDelta(-sign * dxDp / SCROLL_DP_PER_NOTCH, sign * dyDp / SCROLL_DP_PER_NOTCH)
}
