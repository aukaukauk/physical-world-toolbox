package dev.toolbox.feature.inputtest

import dev.toolbox.core.source.SampleRateMeter
import kotlin.math.max
import kotlin.math.min

/**
 * 一个扳机：当前值（还没收到过数据时是 NaN）、系统声明的轴，和见过的最小、最大值（还没收到过数据时为 null）。
 * [released] 是按过一半以后，最近一次松开回到底部并停稳时的最低值；还没有按下再松开过时为 null。
 * [pressed] 是按过一半、又松开过没有。
 */
data class TriggerView(
    val value: Float,
    val axis: AxisInfo,
    val seenMin: Float?,
    val seenMax: Float?,
    val released: Float?,
    val pressed: Boolean,
) {
    /** 当前值在声明范围里的位置，0..1，画横条用。 */
    val fraction: Float
        get() {
            val span = axis.max - axis.min
            if (span <= 0f || !value.isFinite()) return 0f
            return ((value - axis.min) / span).coerceIn(0f, 1f)
        }

    /**
     * 见过的最大值不到头（在范围的 50%–98% 之间）时给出这个值，页面写「按到底应当接近满量程」。
     * 第一次按下去、还没松开时不给：按到底的路上总要经过这一段，写出来只是一闪。
     */
    val shortOfFull: Float?
        get() {
            if (!pressed) return null
            val top = seenMax ?: return null
            val span = axis.max - axis.min
            if (span <= 0f) return null
            val f = (top - axis.min) / span
            return top.takeIf { f in SHORT_LOW..SHORT_HIGH }
        }

    /** 松开后回到的位置离范围下限超过 2% 时给出这个值：松开后停不回去。 */
    val restsAbove: Float?
        get() {
            val bottom = released ?: return null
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
 * 一台手柄的各轴、两个摇杆、两个扳机和上报频率。只在主线程用。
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
    private val triggerAxes: Array<AxisInfo?> = arrayOf(layout.leftTrigger?.let(::axisInfo), layout.rightTrigger?.let(::axisInfo))

    // 松开后回到哪里：按过一半算按下，回到底部那一段（[REST_FRACTION]）才算松开；松开后的最低值和它出现的时间；
    // 上一次已经停稳的结果（按着、正在回落时照旧显示它）
    private val triggerHeld = booleanArrayOf(false, false)
    private val triggerPressed = booleanArrayOf(false, false)
    private val releaseMin = floatArrayOf(Float.NaN, Float.NaN)
    private val releaseMillis = longArrayOf(0L, 0L)
    private val settledRelease = floatArrayOf(Float.NaN, Float.NaN)

    private val rate = SampleRateMeter(capacity = RATE_CAPACITY)
    private var lastSampleMillis = NO_SAMPLE
    private var hat: Set<Int> = emptySet()

    /** 收到过多少个采样。 */
    var samples = 0L
        private set

    fun onSample(timeMillis: Long, sample: FloatArray) {
        val n = min(sample.size, values.size)
        sample.copyInto(values, endIndex = n)
        layout.left?.let { left?.follow(value(it.x), value(it.y)) }
        layout.right?.let { right?.follow(value(it.x), value(it.y)) }
        layout.leftTrigger?.let { track(0, value(it), timeMillis) }
        layout.rightTrigger?.let { track(1, value(it), timeMillis) }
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

    /** 最近 1 秒的上报频率（Hz）；停下超过 1 秒、或还没有两个采样时为 null。 */
    fun rateHz(nowMillis: Long): Float? {
        if (lastSampleMillis == NO_SAMPLE || nowMillis - lastSampleMillis > RATE_STALE_MILLIS) return null
        return rate.rate()
    }

    /** [nowMillis] 和采样时间同一个基准：松开以后停稳了没有，按它算。 */
    fun trigger(left: Boolean, nowMillis: Long): TriggerView? {
        val axis = (if (left) layout.leftTrigger else layout.rightTrigger) ?: return null
        val info = axisInfo(axis)
        val i = if (left) 0 else 1
        // 还没收到过采样时数组里是初值 0，不是读数（推测出来的 −1..1 扳机会画成半满）
        val current = if (samples == 0L) Float.NaN else value(axis)
        val released = if (releaseSettled(i, nowMillis)) releaseMin[i] else settledRelease[i]
        return TriggerView(
            current,
            info,
            triggerMin[i].takeIf { !it.isNaN() },
            triggerMax[i].takeIf { !it.isNaN() },
            released.takeIf { !it.isNaN() },
            triggerPressed[i],
        )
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

    private fun axisInfo(axis: Int): AxisInfo = axes[index.getValue(axis)]

    /** 摇杆没动就不往轨迹里加点：只动别的轴时，这个摇杆的轨迹不该被它静止位置的重复点挤掉。 */
    private fun StickTracker.follow(x: Float, y: Float) {
        if (!hasData || x != this.x || y != this.y) add(x, y)
    }

    private fun track(i: Int, v: Float, timeMillis: Long) {
        if (!v.isFinite()) return
        triggerMin[i] = if (triggerMin[i].isNaN()) v else min(triggerMin[i], v)
        triggerMax[i] = if (triggerMax[i].isNaN()) v else max(triggerMax[i], v)
        val axis = triggerAxes[i] ?: return
        val span = axis.max - axis.min
        if (span <= 0f) return
        val f = (v - axis.min) / span
        when {
            // 按着：退到一半以下、手指还搭着不算松开，要回到底部那一段
            triggerHeld[i] -> if (f <= REST_FRACTION) {
                triggerHeld[i] = false
                triggerPressed[i] = true
                releaseMin[i] = v
                releaseMillis[i] = timeMillis
            }
            // 还没按过一半
            releaseMin[i].isNaN() -> if (f > PRESSED_FRACTION) triggerHeld[i] = true
            // 松开以后又推出了底部那一段：手又按上去了。上一次松开要是已经停稳就留着它，没停稳的不算，
            // 这一次回到底部停稳以后再换
            f > REST_FRACTION -> {
                if (releaseSettled(i, timeMillis)) settledRelease[i] = releaseMin[i]
                triggerHeld[i] = true
                releaseMin[i] = Float.NaN
            }
            v < releaseMin[i] -> {
                releaseMin[i] = v
                releaseMillis[i] = timeMillis
            }
        }
    }

    /** 松开以后一直在底部那一段，最低值已经 [RELEASE_SETTLE_MILLIS] 没再往下走：回落走完了，这个值就是停下的位置。 */
    private fun releaseSettled(i: Int, nowMillis: Long): Boolean =
        !triggerHeld[i] && !releaseMin[i].isNaN() && nowMillis - releaseMillis[i] >= RELEASE_SETTLE_MILLIS

    private companion object {
        const val RATE_CAPACITY = 1024
        const val RATE_STALE_MILLIS = 1_000L
        const val NANOS_PER_MILLI = 1_000_000L
        const val NO_SAMPLE = Long.MIN_VALUE
        const val ACTIVE_RADIUS = 0.5f

        /** 扳机推过声明范围的这么多才算按下。 */
        const val PRESSED_FRACTION = 0.5f

        /**
         * 按下以后回到声明范围底部的这么多以内才算松开，从这时起找停下的位置；松开以后再推出这一段就算又按上了。
         * 弹簧老化卡住的位置只比底部高几个百分点；手指半按着搭在扳机上，读数一般在这之上。
         */
        const val REST_FRACTION = 0.25f

        /** 松开后的最低值这么久没再往下走，才当作停稳了；回落途中的值不是停下的位置。 */
        const val RELEASE_SETTLE_MILLIS = 300L

        fun dpadName(code: Int): String = StandardButtons.DPAD.first { it.code == code }.name
    }
}
