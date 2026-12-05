package dev.toolbox.feature.inputtest

import dev.toolbox.core.source.SampleRateMeter
import kotlin.math.max
import kotlin.math.min

/** 一个扳机：当前值、系统声明的轴，和见过的最小、最大值（还没收到过数据时为 null）。 */
data class TriggerView(val value: Float, val axis: AxisInfo, val seenMin: Float?, val seenMax: Float?) {
    /** 当前值在声明范围里的位置，0..1，画横条用。 */
    val fraction: Float
        get() {
            val span = axis.max - axis.min
            if (span <= 0f || !value.isFinite()) return 0f
            return ((value - axis.min) / span).coerceIn(0f, 1f)
        }

    /** 见过的最大值不到头（在范围的 50%–98% 之间）时给出这个值，页面写「按到底应当接近满量程」。 */
    val shortOfFull: Float?
        get() {
            val top = seenMax ?: return null
            val span = axis.max - axis.min
            if (span <= 0f) return null
            val f = (top - axis.min) / span
            return top.takeIf { f in SHORT_LOW..SHORT_HIGH }
        }

    /** 见过的最小值离静止位置（范围下限）超过 2% 时给出这个值：松开后停不回去。 */
    val restsAbove: Float?
        get() {
            val bottom = seenMin ?: return null
            val span = axis.max - axis.min
            if (span <= 0f) return null
            return bottom.takeIf { (it - axis.min) / span > REST_MARGIN }
        }

    private companion object {
        const val SHORT_LOW = 0.5f
        const val SHORT_HIGH = 0.98f
        const val REST_MARGIN = 0.02f
    }
}

/**
 * 一台手柄的各轴、两个摇杆、两个扳机和事件率。只在主线程用。
 *
 * 每个采样按 [axes] 的顺序传一组值（[onSample]）。方向键轴换算成方向键，和上一次比较后对 [keys] 发按下 / 松开，
 * 所以走按键和走轴两种上报方式点亮的是同一组方向键胶囊。
 */
class GamepadTracker(val axes: List<AxisInfo>, private val keys: KeyTracker) {
    val layout: GamepadLayout = GamepadLayout.from(axes.map { it.axis }.toSet())

    /** 每个轴在采样数组里的位置。 */
    private val index: Map<Int, Int> = axes.withIndex().associate { (i, a) -> a.axis to i }

    /** 按 [axes] 顺序的轴号，给事件监听者取值用。 */
    val axisIds: IntArray = axes.map { it.axis }.toIntArray()

    private val values = FloatArray(axes.size)

    val left: StickTracker? = layout.left?.let { StickTracker() }
    val right: StickTracker? = layout.right?.let { StickTracker() }

    private val triggerMin = floatArrayOf(Float.NaN, Float.NaN)
    private val triggerMax = floatArrayOf(Float.NaN, Float.NaN)

    private val rate = SampleRateMeter(capacity = RATE_CAPACITY)
    private var lastSampleMillis = NO_SAMPLE
    private var hat: Set<Int> = emptySet()

    /** 收到过多少个采样。 */
    var samples = 0L
        private set

    fun onSample(timeMillis: Long, sample: FloatArray) {
        val n = min(sample.size, values.size)
        sample.copyInto(values, endIndex = n)
        layout.left?.let { left?.add(value(it.x), value(it.y)) }
        layout.right?.let { right?.add(value(it.x), value(it.y)) }
        layout.leftTrigger?.let { track(0, value(it)) }
        layout.rightTrigger?.let { track(1, value(it)) }
        rate.onSample(timeMillis * NANOS_PER_MILLI)
        lastSampleMillis = timeMillis
        samples++
        layout.hat?.let { h ->
            val now = hatKeys(value(h.x), value(h.y))
            if (now != hat) {
                for (code in hat - now) keys.up(code, 0)
                for (code in now - hat) keys.down(code, 0, dpadName(code))
                hat = now
            }
        }
    }

    /** 这个轴的最近值；不是本机的轴返回 NaN。 */
    fun value(axis: Int): Float = index[axis]?.let { values[it] } ?: Float.NaN

    /** 至少有一个摇杆推出去超过一半，或方向键轴按着（页面据此判断「用户在用这台」）。 */
    fun isActive(): Boolean {
        fun far(s: StickTracker?) = s != null && (s.x * s.x + s.y * s.y) > ACTIVE_RADIUS * ACTIVE_RADIUS
        return far(left) || far(right) || hat.isNotEmpty()
    }

    /** 最近 1 秒的事件率（Hz）；停下超过 1 秒、或还没有两个采样时为 null。 */
    fun rateHz(nowMillis: Long): Float? {
        if (lastSampleMillis == NO_SAMPLE || nowMillis - lastSampleMillis > RATE_STALE_MILLIS) return null
        return rate.rate()
    }

    fun trigger(left: Boolean): TriggerView? {
        val axis = (if (left) layout.leftTrigger else layout.rightTrigger) ?: return null
        val info = axes[index.getValue(axis)]
        val i = if (left) 0 else 1
        return TriggerView(value(axis), info, triggerMin[i].takeIf { !it.isNaN() }, triggerMax[i].takeIf { !it.isNaN() })
    }

    /** 清掉两个摇杆的轨迹和圆度统计。 */
    fun clearTrails() {
        left?.clear()
        right?.clear()
    }

    /** 页面看不见时调：方向键轴的「按着」跟着按键一起清掉，回来后重新按轴值算。 */
    fun resetHat() {
        hat = emptySet()
    }

    private fun track(i: Int, v: Float) {
        if (!v.isFinite()) return
        triggerMin[i] = if (triggerMin[i].isNaN()) v else min(triggerMin[i], v)
        triggerMax[i] = if (triggerMax[i].isNaN()) v else max(triggerMax[i], v)
    }

    private companion object {
        const val RATE_CAPACITY = 1024
        const val RATE_STALE_MILLIS = 1_000L
        const val NANOS_PER_MILLI = 1_000_000L
        const val NO_SAMPLE = Long.MIN_VALUE
        const val ACTIVE_RADIUS = 0.5f

        fun dpadName(code: Int): String = StandardButtons.DPAD.first { it.code == code }.name
    }
}
