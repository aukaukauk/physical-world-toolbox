package dev.toolbox.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.abs
import kotlin.math.pow

/*
 * 柱子和电平条怎么跟着读数走，各页一样：
 *
 * - 一般的柱子（每分钟步数、振动频谱、电波钟的一帧）：[GlidePace.EVEN]，升降一样快，约四分之一秒走到；
 * - 声音（频谱、电平条）：[GlidePace.SOUND]，升得快、落得慢，像专业的音频表。声音一下就过去了，柱子慢慢落下来，
 *   瞬间的峰值才看得清，也不会乱抖。只影响画法：数字、峰值和录下来的都是原来的读数。
 *
 * 第一次有读数时都从最低处长上去。
 */
internal enum class GlidePace(private val up: Float, private val down: Float) {
    EVEN(1f, 1f),

    /** 升到九成约 0.07 秒，落到一成约 0.4 秒。 */
    SOUND(3f, 0.5f),
    ;

    /** [glide] 这一步按平常的快慢走 [share] 成，往上该走几成。 */
    fun up(share: Float): Float = paced(share, up)

    /** 往下该走几成。 */
    fun down(share: Float): Float = paced(share, down)

    private fun paced(share: Float, speed: Float): Float = if (speed == 1f) share else 1f - (1f - share).pow(speed)
}

/** 一排柱子的高度（0 到 1），一起走。开始时都是 0。 */
internal class BarMotion(val size: Int) {
    private val shown = FloatArray(size)

    /** 有柱子动了就加一：没变就不用重画。 */
    var moves = 0
        private set

    /** 第 [index] 根现在多高。 */
    operator fun get(index: Int): Float = shown[index]

    /** 往 [heights] 靠近，低的升 [up] 成、高的落 [down] 成，返回是不是还有没到的；null 是没有数据，都落到 0。[heights] 只读，不留着。 */
    fun approach(heights: FloatArray?, up: Float, down: Float = up): Boolean =
        approach(up, down) { i -> if (heights != null && i < heights.size) heights[i] else 0f }

    /** 同上，第几根该多高由 [height] 说。 */
    inline fun approach(up: Float, down: Float, height: (Int) -> Float): Boolean {
        var moved = false
        var away = false
        for (i in 0 until size) {
            val target = height(i)
            val now = this[i]
            val next = now + (target - now) * (if (target > now) up else down)
            val near = abs(target - next) < NEAR
            if (!near) away = true
            // 差一点点就算到了；原地没动时不算
            if (put(i, if (near) target else next)) moved = true
        }
        if (moved) count()
        return away
    }

    @PublishedApi
    internal fun put(index: Int, height: Float): Boolean {
        if (shown[index] == height) return false
        shown[index] = height
        return true
    }

    @PublishedApi
    internal fun count() {
        moves++
    }

    companion object {
        /** 柱子最高一百多 dp，差千分之一不到半个像素。 */
        const val NEAR = 0.001f
    }
}

/** 正在走的一排柱子。画的时候先 [read] 一次，有柱子动了才重画。 */
@Stable
internal class GlidingBars(count: Int) {
    private val bars = BarMotion(count)
    private val moves = mutableIntStateOf(0)

    /** 现在各有多高（0 到 1）。在绘制阶段调，读到的状态只有「动没动」。 */
    fun read(): BarMotion {
        moves.intValue
        return bars
    }

    fun approach(up: Float, down: Float, height: (Int) -> Float): Boolean =
        bars.approach(up, down, height).also { moves.intValue = bars.moves }
}

/**
 * [count] 根柱子平滑地追着 [target] 走，不重组。
 *
 * @param target 现在的一组数据，null 是没有，柱子都落回最低。没变时要给同一个对象，不要每次新建。
 * @param height 这组数据里第几根该多高（0 到 1）。
 */
@Composable
internal fun <T : Any> rememberGlidingBars(
    count: Int,
    pace: GlidePace,
    target: () -> T?,
    height: (data: T, index: Int) -> Float,
): GlidingBars {
    val instant = ToolboxTheme.motion.reduced
    val bars = remember(count) { GlidingBars(count) }
    val aim = rememberUpdatedState(target)
    val measure = rememberUpdatedState(height)
    LaunchedEffect(bars, pace, instant) {
        glide({ aim.value() }, instant) { data, share ->
            bars.approach(pace.up(share), pace.down(share)) { i -> if (data == null) 0f else measure.value(data, i) }
        }
    }
    return bars
}

/** 同上，高度已经算好、一直是同一个数组的。 */
@Composable
internal fun rememberGlidingBars(heights: FloatArray, pace: GlidePace = GlidePace.EVEN): GlidingBars =
    rememberGlidingBars(heights.size, pace, { heights }) { data, i -> data[i] }

/**
 * 一个位置（0 到 1）平滑地追着 [target] 走，在绘制阶段读。null 是现在没有读数：停在原处，由调用方淡出。
 *
 * @param rest 还没有过读数时停在哪。
 * @param jump 现在看不见，直接放到位。
 */
@Composable
internal fun rememberGlidingValue(
    pace: GlidePace,
    rest: Float,
    jump: () -> Boolean = { false },
    target: () -> Float?,
): FloatState {
    val instant = ToolboxTheme.motion.reduced
    val aim = rememberUpdatedState(target)
    val hidden = rememberUpdatedState(jump)
    val shown = remember { mutableFloatStateOf(rest) }
    LaunchedEffect(pace, instant) {
        glide({ aim.value() }, instant) { to, share ->
            if (to == null) return@glide false
            val now = shown.floatValue
            val next = if (hidden.value()) to else now + (to - now) * (if (to > now) pace.up(share) else pace.down(share))
            val near = abs(to - next) < BarMotion.NEAR
            shown.floatValue = if (near) to else next
            !near
        }
    }
    return shown
}
