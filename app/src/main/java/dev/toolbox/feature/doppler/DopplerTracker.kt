package dev.toolbox.feature.doppler

import dev.toolbox.core.measure.DisplayHysteresis
import kotlin.math.abs
import kotlin.math.exp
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
 * @property direction 单机模式下手的动向（确认过的）；只在测速中有值。
 */
data class DopplerReading(
    val phase: DopplerPhase,
    val frameVelocity: Double? = null,
    val displayVelocity: Double? = null,
    val shiftHz: Double? = null,
    val peakAmplitude: Double? = null,
    val refHz: Double? = null,
    val zeroingSlow: Boolean = false,
    val direction: GestureDirection? = null,
)

/** 单机模式下手的动向：没动、靠近、离开、两侧都有（在动）。 */
enum class GestureDirection { STILL, APPROACH, RECEDE, MOVING }

/** 吃谱帧、出读数的跟踪器：双机用 [ListenTracker]，单机用 [ReflectTracker]。 */
interface SpectrumTracker {
    val phase: DopplerPhase

    fun push(frame: BasebandFrame): DopplerReading

    /** 重新校零：回到起点，清掉读数。 */
    fun rezero()
}

/**
 * 听另一台手机发出的单频声（双机模式）：每帧在 ±[SEARCH_BINS] 格里找最强的谱线，够强、够突出就算有效，
 * 抛物线插值得到频偏。
 *
 * - 找声源：出现有效帧就开始校零。
 * - 校零：攒 [ZERO_FRAMES] 个有效帧的频偏，最大最小差不超过 [ZERO_SPREAD_HZ] 时取中位数当静止频偏（两台手机的音频时钟
 *   有几十 ppm 的差，在 18 kHz 上就是 1 Hz 上下，靠这一步吃掉）；差太大说明还在动，丢掉最旧的继续攒。遇到无效帧攒下的作废、
 *   从头攒，但连续无效超过 [LOST_FRAMES] 帧才回到「找声源」：信号在门限上下时有效帧时断时续，状态不在两者之间来回跳。
 * - 测速：v = c·(频偏 − 静止频偏) / (载波 + 静止频偏)。连续 [LOST_FRAMES] 帧以上无效算声源丢了，读数停住、静止频偏保留，
 *   再听到就接着测。
 *
 * 不是线程安全的。
 */
class ListenTracker(private val carrierHz: Double) : SpectrumTracker {

    private val window = DoubleArray(2 * SEARCH_BINS + 1)
    private val zeroing = ArrayDeque<Double>()
    private val recent = ArrayDeque<Double>()
    private val hysteresis = DisplayHysteresis(DISPLAY_STEP.toFloat())

    override var phase: DopplerPhase = DopplerPhase.SEARCHING
        private set

    /** 校零得到的静止频偏（Hz）。 */
    var refHz: Double? = null
        private set

    private var misses = 0
    private var display: Double? = null

    /**
     * 从开始校零起、到测上为止等了多少帧；-1 表示还没开始校零。信号弱时有效帧时断时续，中间短暂无效也接着数，
     * 不然一直闪断的人永远等不到「还没稳下来」那句；连续无效超过 [LOST_FRAMES] 帧算声源真的没了，回到 -1 重新数。
     */
    private var waitingFrames = -1

    /** 「找声源」「校零」时连续无效的帧数。 */
    private var searchMisses = 0

    override fun push(frame: BasebandFrame): DopplerReading {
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
                    searchMisses++
                    if (searchMisses > LOST_FRAMES) {
                        phase = DopplerPhase.SEARCHING
                        waitingFrames = -1
                    }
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
            DopplerPhase.IDLE, DopplerPhase.EMITTING, DopplerPhase.WEAK -> Unit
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
    override fun rezero() {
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

/**
 * 单机模式：本机扬声器放载波，本机麦克风听手的反射。谱帧要来自 `removeCarrier = true` 的 [DopplerAnalyzer]：放和录是同一个
 * 时钟，直达声和静止物体的反射都在直流，减掉以后剩下的只有动的东西。
 *
 * 只看载波两侧 |b| 在 [MIN_BIN]..[MAX_BIN] 的格（更靠里的是手机自己轻微晃动的残留），每侧按 [BANDS] 分四个子带，各自和基线比：
 * - 自检：载波幅度到 [MIN_CARRIER] 才往下走。任何阶段载波连续 [WEAK_FRAMES] 帧不够就是「太弱」，之后够了自动回来重新校零。
 * - 校零：攒 [ZERO_FRAMES] 帧，总边带能量的最大最小比不超过 [STILL_RATIO] 才算静止，这时取每格、每个子带的中位数当基线；
 *   不够静止就丢掉最旧的一帧继续攒。分母用最小值而不是中位数：手一直在动时多数帧都带着回波，中位数会被抬高，
 *   而回波的间隙、手掉头的瞬间能量会掉回底噪，最小值拦得住。恒定不变的边带（转着的风扇）会被记进基线，这是想要的。
 * - 测速：子带能量超过基线 [LIT_RATIO] 倍算「亮」。上侧（听到的频率高，手在靠近）亮的超出量是下侧的 [SIDE_RATIO] 倍以上
 *   算靠近，反过来算离开，两侧都有算在动。同一个判定连续 [CONFIRM_FRAMES] 帧才确认，确认后保持到最后一次出现之后
 *   [HOLD_FRAMES] 帧。没有子带亮的帧上，子带基线以 [BASELINE_TAU_SECONDS] 的时间常数慢慢跟着走：环境慢慢变吵时不会
 *   越来越容易误报，校零那一秒取得不准的基线也会被跟准；有子带亮的帧不跟，环境一下子吵了好几倍时要用户重新校零。
 * - 速度：占优一侧亮的子带里，相对那一格基线最突出的格；声音走一个来回，换算时除以 2。18 kHz 上一格约 0.06 m/s，是粗的。
 *
 * 门限都在 companion 里，真机上只改这些。不是线程安全的。
 */
class ReflectTracker(private val carrierHz: Double) : SpectrumTracker {

    override var phase: DopplerPhase = DopplerPhase.SEARCHING
        private set

    /** 校零期间攒下的帧。 */
    private val zeroing = ArrayDeque<SideStats>()

    /** 每格的基线（下标同 [SLOT_BINS]），校零时定下，之后不动。 */
    private var binBaseline = DoubleArray(SLOT_BINS.size)

    /** 每个子带的基线（上侧 0..3、下侧 4..7），没动的帧上慢慢跟。 */
    private val bandBaseline = DoubleArray(2 * BANDS.size)

    /** 连续几帧载波不够。 */
    private var lowCarrier = 0

    /** 进校零以后等了几帧；-1 表示不在校零。 */
    private var waitingFrames = -1

    private var direction = GestureDirection.STILL
    private var candidate = GestureDirection.STILL
    private var streak = 0
    private var hold = 0
    private var velocity = 0.0
    private var shift = 0.0

    override fun push(frame: BasebandFrame): DopplerReading {
        val carrierOk = frame.carrierAmplitude >= MIN_CARRIER
        if (carrierOk) lowCarrier = 0 else lowCarrier++
        if (lowCarrier >= WEAK_FRAMES && phase != DopplerPhase.WEAK) {
            reset()
            phase = DopplerPhase.WEAK
        }
        val stats = SideStats.of(frame)
        when (phase) {
            DopplerPhase.SEARCHING, DopplerPhase.WEAK -> if (carrierOk) {
                phase = DopplerPhase.ZEROING
                waitingFrames = 0
                zero(stats)
            }
            DopplerPhase.ZEROING -> zero(stats)
            DopplerPhase.TRACKING -> track(stats, frame)
            DopplerPhase.IDLE, DopplerPhase.LOST, DopplerPhase.EMITTING -> Unit
        }
        val tracking = phase == DopplerPhase.TRACKING
        val v = if (direction == GestureDirection.STILL) 0.0 else velocity
        return DopplerReading(
            phase = phase,
            frameVelocity = v.takeIf { tracking },
            displayVelocity = v.takeIf { tracking },
            shiftHz = (if (direction == GestureDirection.STILL) 0.0 else shift).takeIf { tracking },
            peakAmplitude = frame.carrierAmplitude,
            zeroingSlow = phase == DopplerPhase.ZEROING && waitingFrames > ListenTracker.SLOW_ZEROING_FRAMES,
            direction = direction.takeIf { tracking },
        )
    }

    override fun rezero() {
        reset()
        phase = DopplerPhase.SEARCHING
        lowCarrier = 0
    }

    private fun reset() {
        zeroing.clear()
        waitingFrames = -1
        direction = GestureDirection.STILL
        candidate = GestureDirection.STILL
        streak = 0
        hold = 0
        velocity = 0.0
        shift = 0.0
    }

    private fun zero(stats: SideStats) {
        waitingFrames++
        zeroing.addLast(stats)
        if (zeroing.size < ZERO_FRAMES) return
        val most = zeroing.maxOf { it.total }
        val least = zeroing.minOf { it.total }
        if (most > STILL_RATIO * maxOf(least, POWER_FLOOR)) {
            zeroing.removeFirst()
            return
        }
        binBaseline = DoubleArray(SLOT_BINS.size) { k -> median(zeroing.map { it.bins[k] }) }
        for (i in bandBaseline.indices) bandBaseline[i] = median(zeroing.map { it.bands[i] })
        zeroing.clear()
        waitingFrames = -1
        phase = DopplerPhase.TRACKING
    }

    private fun track(stats: SideStats, frame: BasebandFrame) {
        val half = BANDS.size
        var up = 0.0
        var down = 0.0
        val lit = BooleanArray(bandBaseline.size)
        for (i in bandBaseline.indices) {
            val base = bandBaseline[i]
            if (stats.bands[i] > LIT_RATIO * maxOf(base, POWER_FLOOR)) {
                lit[i] = true
                if (i < half) up += stats.bands[i] - base else down += stats.bands[i] - base
            }
        }
        val anyLit = lit.any { it }
        if (!anyLit) {
            val alpha = followRate(frame.binHz)
            for (i in bandBaseline.indices) bandBaseline[i] += (stats.bands[i] - bandBaseline[i]) * alpha
        }
        val raw = when {
            !anyLit -> GestureDirection.STILL
            up >= SIDE_RATIO * down -> GestureDirection.APPROACH
            down >= SIDE_RATIO * up -> GestureDirection.RECEDE
            else -> GestureDirection.MOVING
        }

        if (raw == GestureDirection.STILL) {
            candidate = GestureDirection.STILL
            streak = 0
        } else if (raw == candidate) {
            streak++
        } else {
            candidate = raw
            streak = 1
        }
        when {
            raw != GestureDirection.STILL && (raw == direction || streak >= CONFIRM_FRAMES) -> {
                direction = raw
                hold = HOLD_FRAMES
                measure(stats, lit, upper = up >= down, binHz = frame.binHz)
            }
            direction != GestureDirection.STILL -> if (hold == 0) direction = GestureDirection.STILL else hold--
            else -> Unit
        }
    }

    /** 占优一侧亮的子带里，相对基线最突出的格 → 速度（靠近为正）。 */
    private fun measure(stats: SideStats, lit: BooleanArray, upper: Boolean, binHz: Double) {
        var best = -1
        var bestRatio = 0.0
        for (k in SLOT_BINS.indices) {
            val b = SLOT_BINS[k]
            if ((b > 0) != upper || !lit[SLOT_BAND[k]]) continue
            val ratio = stats.bins[k] / maxOf(binBaseline[k], TINY)
            if (ratio > bestRatio) {
                bestRatio = ratio
                best = k
            }
        }
        if (best < 0) return
        shift = SLOT_BINS[best] * binHz
        velocity = DopplerMath.velocity(shift, carrierHz, reflected = true)
    }

    /** 一帧谱里两侧各格和各子带的功率。 */
    private class SideStats(val bins: DoubleArray, val bands: DoubleArray, val total: Double) {
        companion object {
            fun of(frame: BasebandFrame): SideStats {
                val bins = DoubleArray(SLOT_BINS.size) { frame.at(SLOT_BINS[it]) }
                val bands = DoubleArray(2 * BANDS.size)
                for (k in bins.indices) bands[SLOT_BAND[k]] += bins[k]
                return SideStats(bins, bands, bands.sum())
            }
        }
    }

    companion object {
        /**
         * 只看 |b| 在这一段：再往里是手机自己轻微晃动的残留；60 格在 18 kHz 上约 3.3 m/s。格数不随载波变：6 kHz 上一格约
         * 0.17 m/s，最靠里的第 3 格已是 0.5 m/s，更慢的动作也读成它（说明卡里按载波写明）。
         */
        const val MIN_BIN = 3
        const val MAX_BIN = 60

        /** 每侧四个子带（按 |b|）。窄的回波只占几格，分开比比整段加起来比灵敏。真机上最低一档总亮就把 3 提到 5。 */
        val BANDS: List<IntRange> = listOf(MIN_BIN..8, 9..18, 19..35, 36..MAX_BIN)

        /** 自检：本机扬声器直接传到麦克风的载波至少 −60 dBFS。 */
        const val MIN_CARRIER = 1e-3

        /** 载波连续这么多帧（约 1 s）不够算「太弱」。 */
        const val WEAK_FRAMES = 47

        /** 校零攒多少帧（约 1 s）。 */
        const val ZERO_FRAMES = 47

        /** 校零时总边带能量的最大最小比不超过它才算静止。纯噪声下 47 帧最大约 2.3。 */
        const val STILL_RATIO = 4.0

        /**
         * 子带能量超过基线几倍算「亮」（约 7.8 dB）。相邻帧重叠 87.5%，不能当独立的帧估误报：按复高斯底噪仿真，
         * 4 倍时约 14 秒误报一次，6 倍加基线慢跟时 64 分钟里没有误报。
         */
        const val LIT_RATIO = 6.0

        /** 一侧的超出量是另一侧的几倍以上才判方向，否则算「在动」。 */
        const val SIDE_RATIO = 3.0

        /** 同一个判定连续几帧才确认。真机上误报多时先把它改成 6（跨过大半个窗），再考虑抬门限。 */
        const val CONFIRM_FRAMES = 2

        /** 确认后保持到最后一次出现之后几帧（约 0.3 s）。 */
        const val HOLD_FRAMES = 14

        /** 子带基线在没动的帧上跟随的时间常数（秒）。 */
        const val BASELINE_TAU_SECONDS = 3.0

        /** 功率的下限：比任何真实麦克风的底噪都低，只防合成的纯净信号里除以 0。 */
        private const val POWER_FLOOR = 1e-15
        private const val TINY = 1e-30

        /** 参与判定的格：上侧 MIN_BIN..MAX_BIN，再是下侧。 */
        private val SLOT_BINS: IntArray = ((MIN_BIN..MAX_BIN) + (MIN_BIN..MAX_BIN).map { -it }).toIntArray()

        /** 每个格属于哪个子带：上侧 0..3，下侧 4..7。 */
        private val SLOT_BAND: IntArray = IntArray(SLOT_BINS.size) { k ->
            val b = SLOT_BINS[k]
            val band = BANDS.indexOfFirst { abs(b) in it }
            if (b > 0) band else BANDS.size + band
        }

        /** 每帧的跟随比例：帧间隔按一格的宽度推（基带率 = 格宽 × 点数）。48 kHz 时约 0.0071。 */
        fun followRate(binHz: Double): Double {
            val frameSeconds = DopplerMath.HOP / (binHz * DopplerMath.SPECTRUM_SIZE)
            return 1 - exp(-frameSeconds / BASELINE_TAU_SECONDS)
        }

        private fun median(values: List<Double>): Double {
            val sorted = values.sorted()
            val n = sorted.size
            return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
        }
    }
}
