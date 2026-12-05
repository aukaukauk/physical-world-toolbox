package dev.toolbox.feature.pdr

import dev.toolbox.core.measure.LowPass
import dev.toolbox.feature.altitude.BaroMath
import dev.toolbox.feature.altitude.FloorCounter
import dev.toolbox.feature.steps.StepTracker

/**
 * 把步伐检测、方向、气压三路事件拼成一条轨迹（纯 Kotlin，不线程安全，由 ViewModel 用一把锁包住）。
 *
 * 方向按传感器时间戳存进 [HeadingHistory]，每来一步按这一步落地的时刻回头查当时的方向，所以步伐检测晚到
 * 也不会用错方向。气压一阶低通后换成高度，减去开始时的高度交给 [FloorCounter] 数楼层。
 *
 * @param hasBarometer 本机有气压计；没有时楼层一直是 null。
 */
internal class PdrEngine(
    private val hasBarometer: Boolean,
    initialMode: HeadingMode = HeadingMode.GYRO,
) {
    var session = PdrSession(mode = initialMode)
        private set

    /** 步长（厘米），下一步起生效。 */
    var strideCm: Int = StepTracker.DEFAULT_STRIDE_CM
        set(value) {
            field = value.coerceIn(StepTracker.MIN_STRIDE_CM, StepTracker.MAX_STRIDE_CM)
        }

    private val history = HeadingHistory()
    private val pressureFilter = LowPass(PRESSURE_TAU_SECONDS)
    private val floorCounter = FloorCounter()
    private var altitude: Double? = null
    private var baseAltitude: Double? = null

    /** 当前的楼层变化；没有气压计或者还没开始为 null。 */
    val floors: Int?
        get() = if (hasBarometer && session.state != PdrState.IDLE) floorCounter.floors else null

    /** 一条方向读数。[mode] 是它来自哪一路，和当前参照不同的（换参照时还在路上的）丢掉。 */
    fun onHeading(mode: HeadingMode, timestampNanos: Long, values: FloatArray) {
        if (mode != session.mode) return
        PdrMath.forwardHeading(values)?.let { history.add(timestampNanos, it) }
    }

    /** 一条气压读数（hPa）。返回楼层变化有没有变。 */
    fun onPressure(timestampNanos: Long, hpa: Float): Boolean {
        val filtered = pressureFilter.update(floatArrayOf(hpa), timestampNanos)[0]
        val alt = BaroMath.altitude(filtered.toDouble())?.takeIf { it.isFinite() } ?: return false
        altitude = alt
        if (session.state == PdrState.IDLE) return false
        val base = baseAltitude ?: alt.also { baseAltitude = it }
        val before = floorCounter.floors
        return floorCounter.update(alt - base) != before
    }

    /** 一步落地（[timestampNanos] 是落地的时刻）。返回这一步记没记下。 */
    fun onStep(timestampNanos: Long): Boolean {
        val before = session
        val window = before.headingWindow(timestampNanos)
        val heading = history.mean(window.first, window.last)
        session = before.onStep(timestampNanos, heading, strideCm / 100.0, floorCounter.floors)
        return session !== before
    }

    /** 开始或继续。从待机开始时楼层从 0 数起，以此刻的高度为起点（还没有气压读数时取下一条）。 */
    fun start(nowNanos: Long) {
        if (session.state == PdrState.IDLE) {
            floorCounter.reset()
            baseAltitude = altitude
        }
        session = session.start(nowNanos)
    }

    fun stop(nowNanos: Long, auto: Boolean = false) {
        session = session.stop(nowNanos, auto)
    }

    /** 记录中停下，否则开始或继续。 */
    fun toggle(nowNanos: Long) = if (session.recording) stop(nowNanos) else start(nowNanos)

    fun clear() {
        session = session.cleared()
        floorCounter.reset()
        baseAltitude = null
    }

    /** 换方向参照（只在待机时有效）。换了以后旧参照系里的方向全部作废。 */
    fun setMode(mode: HeadingMode) {
        if (mode == session.mode) return
        val next = session.withMode(mode)
        if (next !== session) {
            session = next
            history.clear()
        }
    }

    companion object {
        /** 气压低通的时间常数（秒）：压掉气压计噪声和走路时的气流，换层（几秒）跟得上。待真机定。 */
        const val PRESSURE_TAU_SECONDS = 1f
    }
}
