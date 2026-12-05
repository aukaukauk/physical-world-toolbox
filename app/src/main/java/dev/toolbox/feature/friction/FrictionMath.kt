package dev.toolbox.feature.friction

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 摩擦系数的换算、统计和格式化。
 *
 * 原理：手机平躺在斜面上时，加速度计读的是比力 =（支撑力 + 摩擦力）/ 质量。法向分量 n = |az|，面内分量 p = hypot(ax, ay)。
 * 静止时 p / n = tan θ（θ 是板的倾角）；滑动时面内只剩动摩擦，p / n = μk。所以「视在倾角」atan2(p, n)
 * 静止时跟着板走，开始滑的一刻掉到 atan(μk)，整个过程里的最大值就是开始滑时的倾角，μs = tan θ。
 * 和手机在板上朝哪边摆、屏幕朝上朝下都无关。
 */
object FrictionMath {
    /** 标准重力加速度（m/s²）。 */
    const val G = 9.80665

    private const val MINUS = '−'

    /** 视在倾角（度）：面内分量和法向分量之比的反正切。 */
    fun apparentAngleDeg(x: Float, y: Float, z: Float): Double =
        Math.toDegrees(atan2(planar(x, y), abs(z.toDouble())))

    /** 面内分量和法向分量之比 p / n；法向分量为 0 时是正无穷。 */
    fun ratio(x: Float, y: Float, z: Float): Double = planar(x, y) / abs(z.toDouble())

    /** 法向分量 |az|（m/s²）。 */
    fun normal(z: Float): Double = abs(z.toDouble())

    /** 合加速度，单位 g。 */
    fun magnitudeG(x: Float, y: Float, z: Float): Double {
        val xd = x.toDouble()
        val yd = y.toDouble()
        val zd = z.toDouble()
        return sqrt(xd * xd + yd * yd + zd * zd) / G
    }

    /** 倾角 [angleDeg]（度）时刚好要滑的摩擦系数 μ = tan θ。 */
    fun mu(angleDeg: Double): Double = tan(Math.toRadians(angleDeg))

    /** 中位数；偶数个时取中间两个的平均。空列表没有中位数。 */
    fun median(values: List<Double>): Double {
        require(values.isNotEmpty()) { "空列表没有中位数" }
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    /** 平均值；空列表时为 null。 */
    fun mean(values: List<Double>): Double? = if (values.isEmpty()) null else values.sum() / values.size

    /** μ 两位小数：「0.47」。 */
    fun formatMu(value: Double): String = signed(String.format(Locale.ROOT, "%.2f", value))

    /** 倾角一位小数带度号：「25.3°」。 */
    fun formatAngle(value: Double): String = signed(String.format(Locale.ROOT, "%.1f°", value))

    /** 抬升速度一位小数（往回放时是负的）：「2.1」「−0.8」。 */
    fun formatRate(value: Double): String = signed(String.format(Locale.ROOT, "%.1f", value))

    private fun planar(x: Float, y: Float): Double = hypot(x.toDouble(), y.toDouble())

    /** 负号换成 U+2212；四舍五入成 0 的负数（「-0.0」）去掉负号。 */
    private fun signed(text: String): String {
        if (!text.startsWith('-')) return text
        val body = text.substring(1)
        return if (body.any { it in '1'..'9' }) MINUS + body else body
    }
}

/** 灵敏度：视在倾角比参考角低多少（度）算「掉下来了」。三档的值都未实测。 */
enum class Sensitivity(val dropDeg: Double) {
    LOW(2.5),
    MEDIUM(1.5),
    HIGH(1.0),
}

/** 检测器报的事。 */
sealed interface SlipEvent {
    /** 开始时板子不平（多半是拿在手里）。 */
    data object NotFlat : SlipEvent

    /** 超过 [SlipDetector.MAX_ANGLE_DEG] 还没滑。 */
    data object TooSteep : SlipEvent

    /**
     * 锁定了一次结果。
     *
     * @property angleDeg 开始滑时的倾角（度）。
     * @property mu 静摩擦系数 tan θ。
     * @property kineticMu 滑动中测得的动摩擦系数；滑得太短或不合理时为 null。
     * @property fast 判到滑动前抬得偏快（结果可能偏大）。
     * @property manual 用户手动锁定的。
     */
    data class Locked(
        val angleDeg: Double,
        val mu: Double,
        val kineticMu: Double?,
        val fast: Boolean,
        val manual: Boolean = false,
    ) : SlipEvent
}

/**
 * 抬高中给界面的快照。
 *
 * @property angleDeg 当前的视在倾角；判到滑动以后定在开始滑时的倾角。
 * @property liftRate 抬升速度（度/秒）；时间窗还不够长时为 null。
 * @property sliding 已经判到滑动，正在等它停下来算动摩擦。
 */
data class SlipLive(val angleDeg: Double, val liftRate: Double?, val sliding: Boolean)

/**
 * 逐条吃加速度计读数，判「开始滑了」「太陡了」「开始时不平」。不是线程安全的：只在读数那个协程里调用。
 * 报过一次事件以后不再报。时间一律用读数自带的时间戳。
 *
 * @param sensitivity 每条读数读一次，抬高中途改灵敏度立刻生效。
 */
class SlipDetector(private val sensitivity: () -> Sensitivity = { Sensitivity.MEDIUM }) {

    private class Entry(val t: Long, val theta: Double, val ratio: Double, val m: Double)

    private val entries = ArrayDeque<Entry>()
    private val rawAngles = ArrayDeque<Double>()

    private var lastT: Long? = null
    private var startT: Long? = null
    private var startChecked = false
    private val startAngles = ArrayList<Double>()

    private var steepSince: Long? = null
    private var settledPeak = Double.NEGATIVE_INFINITY
    private var peakCursor = Long.MIN_VALUE

    private var theta: Double? = null
    private var rate: Double? = null

    private var dropSince: Long? = null
    private var candidate = 0.0
    private var candidateRate: Double? = null

    private var onset: Long? = null
    private var slipAngle = 0.0
    private var fast = false
    private val ratios = ArrayList<Double>()

    private var finished = false

    /** 喂一条读数（m/s²）；有事件时返回它。 */
    fun add(t: Long, x: Float, y: Float, z: Float): SlipEvent? {
        if (finished) return null
        val last = lastT
        if (last != null && t == last) return null
        if (last != null && (t < last || t - last > GAP_NANOS)) resetWindow()
        lastT = t
        if (startT == null) startT = t

        if (FrictionMath.normal(z) < MIN_NORMAL_G * FrictionMath.G) {
            // 法向分量太小（立起来了，或者离开了板子）：读数不可信，不进时间窗，只算进「太陡」的计时
            if (onset != null) return finishSlide()
            // 开始检查期间还没抬，这多半是竖着拿在手里：按「不平」算，不按「太陡」
            if (!startChecked) return checkStart(t, UPRIGHT_DEG)
            return steep(t, over = true)
        }

        rawAngles.addLast(FrictionMath.apparentAngleDeg(x, y, z))
        if (rawAngles.size > MEDIAN_SAMPLES) rawAngles.removeFirst()
        val th = FrictionMath.median(rawAngles.toList())
        val m = FrictionMath.magnitudeG(x, y, z)
        val previousRate = rate
        entries.addLast(Entry(t, th, FrictionMath.ratio(x, y, z), m))
        while (t - entries.first().t > WINDOW_NANOS) entries.removeFirst()
        theta = th
        rate = liftRate(t, th)
        updatePeak(t)

        if (!startChecked) {
            checkStart(t, th)?.let { return it }
            if (!startChecked) return null
        }

        val slideStart = onset
        if (slideStart != null) {
            val stopped = m > IMPACT_G || th >= slipAngle - STOP_MARGIN_DEG || t - slideStart >= SLIDE_MAX_NANOS
            if (stopped) return finishSlide()
            ratios += FrictionMath.ratio(x, y, z)
            return null
        }

        steep(t, over = th > MAX_ANGLE_DEG)?.let { return it }

        val ref = reference(t)
        if (ref != null && ref >= MIN_ANGLE_DEG && th < ref - sensitivity().dropDeg) {
            val since = dropSince ?: t.also {
                dropSince = it
                candidate = ref
                // 掉下来的这一条已经拉低了速度，取它前一条的
                candidateRate = previousRate
            }
            if (t - since >= HOLD_NANOS) {
                onset = since
                slipAngle = candidate
                fast = (candidateRate ?: 0.0) > FAST_LIFT_DEG_S
                ratios.clear()
                // 判定前那几十毫秒已经在滑，也算进去
                entries.filter { it.t >= since + SLIDE_SKIP_NANOS }.forEach { ratios += it.ratio }
            }
        } else {
            dropSince = null
        }
        return null
    }

    /**
     * 手动锁定：取 [TAP_EXCLUDE_NANOS] 以前见过的最大视在倾角（点屏幕的手指会按动手机，最后那一段不看）。
     * 静止时视在倾角到不了比开始滑时更大的值，滑动中更小，所以晚点一会儿也不要紧。还没抬到 [MIN_ANGLE_DEG] 时为 null。
     */
    fun lockManual(): SlipEvent? {
        if (finished || settledPeak < MIN_ANGLE_DEG) return null
        return finish(SlipEvent.Locked(settledPeak, FrictionMath.mu(settledPeak), kineticMu = null, fast = false, manual = true))
    }

    /** 当前快照；还没有可用的读数时为 null。 */
    fun live(): SlipLive? {
        val th = theta ?: return null
        val sliding = onset != null
        return SlipLive(angleDeg = if (sliding) slipAngle else th, liftRate = rate, sliding = sliding)
    }

    /** 开始检查：收一条倾角；到 [START_CHECK_NANOS] 时判一次，不平返回 [SlipEvent.NotFlat]。 */
    private fun checkStart(t: Long, angleDeg: Double): SlipEvent? {
        startAngles += angleDeg
        if (t - (startT ?: t) < START_CHECK_NANOS) return null
        startChecked = true
        return if (FrictionMath.median(startAngles) > START_MAX_DEG) finish(SlipEvent.NotFlat) else null
    }

    private fun steep(t: Long, over: Boolean): SlipEvent? {
        if (!over) {
            steepSince = null
            return null
        }
        val since = steepSince ?: t.also { steepSince = it }
        return if (t - since >= STEEP_HOLD_NANOS) finish(SlipEvent.TooSteep) else null
    }

    private fun finishSlide(): SlipEvent {
        // 中位数有滞后：最后几条时手机已经停了
        val usable = ratios.dropLast(MEDIAN_LAG_SAMPLES)
        val tanSlip = FrictionMath.mu(slipAngle)
        val kinetic = if (usable.size >= SLIDE_MIN_SAMPLES) FrictionMath.median(usable).takeIf { it < tanSlip } else null
        return finish(SlipEvent.Locked(slipAngle, tanSlip, kinetic, fast))
    }

    private fun finish(event: SlipEvent): SlipEvent {
        finished = true
        return event
    }

    /** 参考角：[REF_FROM_NANOS] 到 [REF_TO_NANOS] 以前那段里的最大倾角；那段没有读数时为 null。 */
    private fun reference(t: Long): Double? {
        var best: Double? = null
        for (e in entries) {
            if (e.t < t - REF_FROM_NANOS || e.t > t - REF_TO_NANOS) continue
            if (best == null || e.theta > best) best = e.theta
        }
        return best
    }

    /** 抬升速度：和最接近 [RATE_SPAN_NANOS] 以前的那条比。时间窗跨度不够 [RATE_MIN_SPAN_NANOS] 时为 null。 */
    private fun liftRate(t: Long, th: Double): Double? {
        val first = entries.firstOrNull() ?: return null
        if (t - first.t < RATE_MIN_SPAN_NANOS) return null
        val target = t - RATE_SPAN_NANOS
        val then = entries.minBy { abs(it.t - target) }
        val dt = t - then.t
        if (dt <= 0) return null
        return (th - then.theta) / (dt / NANOS_PER_SECOND)
    }

    private fun updatePeak(t: Long) {
        val limit = t - TAP_EXCLUDE_NANOS
        for (e in entries) {
            if (e.t <= peakCursor || e.t > limit) continue
            if (e.theta > settledPeak) settledPeak = e.theta
            peakCursor = e.t
        }
    }

    /** 时间戳倒退或断档：时间窗、中位数和正在进行的判定都作废；开始检查和已见过的最大倾角保留。 */
    private fun resetWindow() {
        entries.clear()
        rawAngles.clear()
        theta = null
        rate = null
        steepSince = null
        dropSince = null
        onset = null
        ratios.clear()
    }

    companion object {
        /** 视在倾角取最近这么多条的中位数（100 Hz 时约 50 ms），去掉单条毛刺。 */
        const val MEDIAN_SAMPLES = 5

        /** 中位数滤波的滞后（条）：滑动结束时去掉最后这几条。 */
        private const val MEDIAN_LAG_SAMPLES = 3

        /** 法向分量小于这么多 g（倾角约 75° 以上，或在失重）的读数不进时间窗。70° 时 n = 0.34 g，仍然可用。 */
        const val MIN_NORMAL_G = 0.25

        /** 开始后这么久内的中位倾角超过 [START_MAX_DEG] 就判「不是从放平开始」。 */
        const val START_CHECK_NANOS = 300_000_000L
        const val START_MAX_DEG = 10.0

        /** 开始检查期间法向分量太小的读数，按这个倾角记。 */
        private const val UPRIGHT_DEG = 90.0

        /** [MIN_ANGLE_DEG] 以下不判滑动；连续 [STEEP_HOLD_NANOS] 超过 [MAX_ANGLE_DEG] 判太陡。 */
        const val MIN_ANGLE_DEG = 3.0
        const val MAX_ANGLE_DEG = 70.0
        const val STEEP_HOLD_NANOS = 300_000_000L

        /** 参考角取这段时间窗（往前数）里的最大倾角。 */
        const val REF_FROM_NANOS = 500_000_000L
        const val REF_TO_NANOS = 100_000_000L

        /** 落差要持续这么久才算开始滑：手抖是来回的，滑动是持续的。未实测。 */
        const val HOLD_NANOS = 80_000_000L

        /** 抬升速度按这么长的间隔算；判到滑动前比 [FAST_LIFT_DEG_S] 快就提示偏快。 */
        const val RATE_SPAN_NANOS = 500_000_000L
        private const val RATE_MIN_SPAN_NANOS = 400_000_000L
        const val FAST_LIFT_DEG_S = 5.0

        /** 动摩擦取滑动开始 [SLIDE_SKIP_NANOS] 以后的 p / n，最多 [SLIDE_MAX_NANOS]，少于 [SLIDE_MIN_SAMPLES] 条不给。 */
        const val SLIDE_SKIP_NANOS = 30_000_000L
        const val SLIDE_MAX_NANOS = 1_000_000_000L
        const val SLIDE_MIN_SAMPLES = 8

        /** 滑动结束：合加速度超过 [IMPACT_G]（撞到挡板），或倾角回到开始滑时的倾角减 [STOP_MARGIN_DEG] 以上（停住了）。未实测。 */
        const val IMPACT_G = 1.3
        const val STOP_MARGIN_DEG = 0.5

        /** 手动锁定不看点屏幕前这么久。 */
        const val TAP_EXCLUDE_NANOS = 300_000_000L

        /** 相邻两条读数隔这么久（或时间倒退）就清空时间窗。 */
        const val GAP_NANOS = 200_000_000L

        /** 时间窗保留这么久的读数。 */
        private const val WINDOW_NANOS = 1_000_000_000L

        private const val NANOS_PER_SECOND = 1e9
    }
}
