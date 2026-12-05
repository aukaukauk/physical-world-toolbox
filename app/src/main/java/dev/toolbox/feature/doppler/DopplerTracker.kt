package dev.toolbox.feature.doppler

import dev.toolbox.core.measure.DisplayHysteresis
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * 跟踪器每帧的输出。
 *
 * @property phase 找声源 / 校零 / 测速 / 声源丢了。
 * @property frameVelocity 这一帧的速度（m/s，正数是靠近）；只在测速中、这一帧有效时有值。曲线和「最快」用它，不平滑。
 * @property displayVelocity 大读数：最近几帧有效速度的平均，再过一遍显示防跳；声源丢了时停在最后一个值。
 * @property shiftHz 这一帧相对静止时的频移（Hz）；只在测速中、这一帧有效时有值。
 * @property peakAmplitude 这一帧最强谱线的幅度（满幅为 1），诊断用。
 * @property refHz 校零得到的静止频偏（相对载波，Hz）；还没校零时为 null。
 * @property zeroingSlow 校零已经等了 [ListenTracker.SLOW_ZEROING_FRAMES] 帧以上还没稳下来。
 */
data class DopplerReading(
    val phase: DopplerPhase,
    val frameVelocity: Double? = null,
    val displayVelocity: Double? = null,
    val shiftHz: Double? = null,
    val peakAmplitude: Double? = null,
    val refHz: Double? = null,
    val zeroingSlow: Boolean = false,
)

/**
 * 听另一台手机发出的单频声（双机模式）：每帧在 ±[SEARCH_BINS] 格里找最强的谱线，够强、够突出就算有效，
 * 抛物线插值得到频偏。
 *
 * - 找声源：出现有效帧就开始校零。
 * - 校零：攒 [ZERO_FRAMES] 个有效帧的频偏，最大最小差不超过 [ZERO_SPREAD_HZ] 时取中位数当静止频偏（两台手机的音频时钟
 *   有几十 ppm 的差，在 18 kHz 上就是 1 Hz 上下，靠这一步吃掉）；差太大说明还在动，丢掉最旧的继续攒。遇到无效帧从头找。
 * - 测速：v = c·(频偏 − 静止频偏) / (载波 + 静止频偏)。连续 [LOST_FRAMES] 帧以上无效算声源丢了，读数停住、静止频偏保留，
 *   再听到就接着测。
 *
 * 不是线程安全的。
 */
class ListenTracker(private val carrierHz: Double) {

    private val window = DoubleArray(2 * SEARCH_BINS + 1)
    private val zeroing = ArrayDeque<Double>()
    private val recent = ArrayDeque<Double>()
    private val hysteresis = DisplayHysteresis(DISPLAY_STEP.toFloat())

    var phase: DopplerPhase = DopplerPhase.SEARCHING
        private set

    /** 校零得到的静止频偏（Hz）。 */
    var refHz: Double? = null
        private set

    private var misses = 0
    private var display: Double? = null

    /**
     * 从开始校零起、到测上为止等了多少帧；-1 表示还没开始校零。信号弱时有效帧时断时续，短暂掉回「找声源」也接着数，
     * 不然一直闪断的人永远等不到「还没稳下来」那句；连续无效超过 [LOST_FRAMES] 帧算声源真的没了，回到 -1 重新数。
     */
    private var waitingFrames = -1

    /** 「找声源」时连续无效的帧数。 */
    private var searchMisses = 0

    fun push(frame: BasebandFrame): DopplerReading {
        // 找最强的一格，底噪取这一段的中位数
        var best = -SEARCH_BINS
        var bestPower = -1.0
        for (b in -SEARCH_BINS..SEARCH_BINS) {
            val p = frame.at(b)
            window[b + SEARCH_BINS] = p
            if (p > bestPower) {
                bestPower = p
                best = b
            }
        }
        window.sort()
        val floor = window[SEARCH_BINS]
        val valid = bestPower >= MIN_POWER && bestPower >= VALID_RATIO * floor
        val offset = if (valid) (best + parabolicDelta(frame.at(best - 1), bestPower, frame.at(best + 1))) * frame.binHz else null

        var frameVelocity: Double? = null
        var shift: Double? = null
        when (phase) {
            DopplerPhase.SEARCHING, DopplerPhase.ZEROING -> {
                if (waitingFrames >= 0) waitingFrames++
                if (offset == null) {
                    zeroing.clear()
                    phase = DopplerPhase.SEARCHING
                    searchMisses++
                    if (searchMisses > LOST_FRAMES) waitingFrames = -1
                } else {
                    searchMisses = 0
                    if (waitingFrames < 0) waitingFrames = 0
                    phase = DopplerPhase.ZEROING
                    zeroing.addLast(offset)
                    if (zeroing.size >= ZERO_FRAMES) {
                        if (zeroing.max() - zeroing.min() <= ZERO_SPREAD_HZ) {
                            refHz = median(zeroing)
                            zeroing.clear()
                            phase = DopplerPhase.TRACKING
                            misses = 0
                            waitingFrames = -1
                        } else {
                            zeroing.removeFirst()
                        }
                    }
                }
            }
            DopplerPhase.TRACKING, DopplerPhase.LOST -> {
                val ref = refHz ?: 0.0
                if (offset != null) {
                    misses = 0
                    phase = DopplerPhase.TRACKING
                    shift = offset - ref
                    val v = DopplerMath.velocity(offset - ref, carrierHz + ref)
                    frameVelocity = v
                    recent.addLast(v)
                    if (recent.size > DISPLAY_FRAMES) recent.removeFirst()
                    display = hysteresis.apply(recent.average().toFloat()).toDouble()
                } else {
                    misses++
                    if (phase == DopplerPhase.TRACKING && misses > LOST_FRAMES) {
                        phase = DopplerPhase.LOST
                        recent.clear()
                    }
                }
            }
            DopplerPhase.IDLE, DopplerPhase.EMITTING -> Unit
        }
        return DopplerReading(
            phase = phase,
            frameVelocity = frameVelocity,
            displayVelocity = display,
            shiftHz = shift,
            peakAmplitude = sqrt(bestPower.coerceAtLeast(0.0)),
            refHz = refHz,
            zeroingSlow = phase == DopplerPhase.ZEROING && waitingFrames > SLOW_ZEROING_FRAMES,
        )
    }

    /** 重新校零：回到「找声源」，清掉读数。 */
    fun rezero() {
        phase = DopplerPhase.SEARCHING
        refHz = null
        zeroing.clear()
        recent.clear()
        misses = 0
        display = null
        waitingFrames = -1
        searchMisses = 0
        hysteresis.reset()
    }

    companion object {
        /** 找峰的范围（格）：48 kHz 时 ±703 Hz，18 kHz 上约 ±13 m/s。超出会折返成反号。 */
        const val SEARCH_BINS = 120

        /** 峰的绝对下限（功率，满幅正弦为 1）：−70 dBFS。 */
        const val MIN_POWER = 1e-7

        /** 峰至少比底噪中位数高这么多倍（20 dB）才算听到了。真机上调。 */
        const val VALID_RATIO = 100.0

        /** 校零攒多少个有效帧（约 1 s）。 */
        const val ZERO_FRAMES = 47

        /** 校零时频偏的最大最小差不超过它才算静止（Hz）。真机上调。 */
        const val ZERO_SPREAD_HZ = 1.5

        /** 连续这么多帧以上无效（约 0.5 s）算声源丢了。 */
        const val LOST_FRAMES = 24

        /** 大读数平均最近几个有效帧（约 0.25 s）。 */
        const val DISPLAY_FRAMES = 12

        /** 大读数的最后一位：0.01 m/s。 */
        const val DISPLAY_STEP = 0.01

        /** 校零等了这么多帧（约 3 s）还没稳下来，说明里换一句。 */
        const val SLOW_ZEROING_FRAMES = 141

        /** 对数功率三点抛物线插值的顶点偏移（格），夹在 ±0.5。 */
        fun parabolicDelta(left: Double, center: Double, right: Double): Double {
            val a = ln(left.coerceAtLeast(TINY))
            val b = ln(center.coerceAtLeast(TINY))
            val c = ln(right.coerceAtLeast(TINY))
            val denom = a - 2 * b + c
            return if (denom == 0.0) 0.0 else (0.5 * (a - c) / denom).coerceIn(-0.5, 0.5)
        }

        private fun median(values: Collection<Double>): Double {
            val sorted = values.sorted()
            val n = sorted.size
            return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
        }

        private const val TINY = 1e-30
    }
}
