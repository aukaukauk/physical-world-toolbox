package dev.toolbox.core.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 电平换算、淡入淡出和总音量平滑。纯函数，单元测试覆盖（`AudioLevelTest`）。
 *
 * 工具页上的「电平」都是相对满幅的分贝（dBFS）：0 dB 是数字满幅，−6 dB 是一半幅度。
 * 这是 app 自己乘上去的数字增益，系统的媒体音量另外再乘一次，所以同一个电平在不同手机、不同音量下响度不同。
 */
object AudioLevel {

    /** 工具页电平步进器的范围和步长（dB）。 */
    const val MIN_DB = -36
    const val MAX_DB = 0
    const val STEP_DB = 3

    /** 默认电平：适中，不吓人。配合系统音量再调。 */
    const val DEFAULT_DB = -12

    /** 电平高于这个值时提示「接近满幅」。 */
    const val LOUD_DB = -6

    /** 分贝 → 线性增益。低于 [MIN_DB] − 1 时当作静音。 */
    fun dbToGain(db: Double): Float = if (db.isNaN() || db < MIN_DB - 1) 0f else 10.0.pow(db / 20.0).toFloat()

    /** 线性增益 → 分贝；0 或负数为负无穷。 */
    fun gainToDb(gain: Double): Double = if (gain <= 0.0 || gain.isNaN()) Double.NEGATIVE_INFINITY else 20.0 * log10(gain)

    /** 步进一格，夹在范围内；非整格的值先对齐到格点。 */
    fun stepDb(db: Int, up: Boolean): Int {
        val snapped = (db.toDouble() / STEP_DB).roundToInt() * STEP_DB
        val next = when {
            up && snapped > db -> snapped
            !up && snapped < db -> snapped
            up -> snapped + STEP_DB
            else -> snapped - STEP_DB
        }
        return next.coerceIn(MIN_DB, MAX_DB)
    }

    /** 直接输入的电平：四舍五入到整数分贝，夹到 [MIN_DB]..[MAX_DB]（不必落在 [STEP_DB] 的格子上）。 */
    fun clampDb(db: Double): Int = db.roundToInt().coerceIn(MIN_DB, MAX_DB)

    /** 电平的单位。 */
    const val UNIT = "dB"

    /** 「−12 dB」：负号用 U+2212。 */
    fun formatDb(db: Int): String = if (db < 0) "−${-db} dB" else "$db dB"

    /**
     * 升余弦淡变：[progress] 从 0 到 1 时增益从 0 平滑升到 1，两端斜率为 0（不会在开头或结尾「咔」一下）。
     * 超出 0..1 的部分夹住。
     */
    fun raisedCosine(progress: Double): Float {
        val p = progress.coerceIn(0.0, 1.0)
        return (0.5 - 0.5 * cos(PI * p)).toFloat()
    }
}

/**
 * 按采样逐点推进的增益：淡入、淡出、总音量的平滑都用它。音频线程上用，不分配内存。
 *
 * - [fadeTo] 0 或 1：升余弦曲线，在 [frames] 帧内走完（开始、停止时的淡入淡出）。
 * - [glideTo] 任意值：线性滑过去，速度是每帧 [perFrame]（总音量变化，免得拉步进器时出现「拉链声」）。
 *
 * 不是线程安全的：只在音频线程上调用。别的线程改目标值，经过 `@Volatile` 字段转交。
 */
class GainRamp(initial: Float = 0f) {
    /** 当前增益（这一帧乘上去的值）。 */
    var value: Float = initial
        private set

    private var mode = Mode.HOLD
    private var start = initial
    private var target = initial
    private var total = 0
    private var done = 0
    private var step = 0f

    private enum class Mode { HOLD, CURVE, LINEAR }

    /** 正在变化（还没到目标）。 */
    val moving: Boolean get() = mode != Mode.HOLD

    /** 升余弦淡变到 [to]，[frames] 帧走完；[frames] ≤ 0 时立即到位。 */
    fun fadeTo(to: Float, frames: Int) {
        if (frames <= 0) {
            value = to
            target = to
            mode = Mode.HOLD
            return
        }
        start = value
        target = to
        total = frames
        done = 0
        mode = Mode.CURVE
    }

    /** 以每帧 [perFrame] 的速度线性滑到 [to]。已经在往同一个目标滑时不重新起步。 */
    fun glideTo(to: Float, perFrame: Float) {
        if (to == target && mode != Mode.CURVE) return
        target = to
        if (value == to) {
            mode = Mode.HOLD
            return
        }
        step = if (to > value) perFrame else -perFrame
        mode = Mode.LINEAR
    }

    /** 推进一帧，返回这一帧的增益。 */
    fun next(): Float {
        when (mode) {
            Mode.HOLD -> Unit
            Mode.CURVE -> {
                done++
                value = start + (target - start) * AudioLevel.raisedCosine(done.toDouble() / total)
                if (done >= total) {
                    value = target
                    mode = Mode.HOLD
                }
            }
            Mode.LINEAR -> {
                val v = value + step
                if ((step > 0 && v >= target) || (step < 0 && v <= target)) {
                    value = target
                    mode = Mode.HOLD
                } else {
                    value = v
                }
            }
        }
        return value
    }
}
