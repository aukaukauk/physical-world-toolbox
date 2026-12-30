package dev.toolbox.feature.integrity

import android.location.GnssStatus
import dev.toolbox.core.fixed
import dev.toolbox.core.source.gnss.GnssAgc
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.core.source.gnss.bandOf
import dev.toolbox.core.source.gnss.primaryFrequencyHz
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * 信号环境（干扰和欺骗的提示）的纯计算：阈值、中位数、强星平均 C/N0、标准差、球面距离、L5 的 AGC 和数字格式。
 * 只用 Android 的整数常量（编译时内联），不碰对象，单元测试覆盖。
 */
object IntegrityMath {

    // ── 阈值。都是经验值，未在真机上标定，也没有拿真实干扰源验证过 ──

    /** 接收机增益（AGC）比正常值低这么多（dB）算「降了」。未在真机上标定。 */
    const val AGC_DROP_DB = 3.0

    /** 增益变化在这以内算「没变」（dB），信噪比掉了时据此判断是遮挡。未在真机上标定。 */
    const val AGC_STABLE_DB = 1.5

    /** 强星平均 C/N0 比正常值低这么多（dB）算「掉了」。未在真机上标定。 */
    const val CN0_DROP_DB = 6.0

    /** 参与定位的卫星至少这么多颗，才看信号强度是不是一样得不自然。未在真机上标定。 */
    const val UNIFORM_MIN_SATS = 8

    /** 参与定位卫星的 C/N0 标准差低于这个（dB）算「几乎一样」。未在真机上标定。 */
    const val UNIFORM_STD_DB = 1.0

    /** 而且平均 C/N0 至少这么高（dB-Hz）：都很弱时大家都差不多是正常的。未在真机上标定。 */
    const val UNIFORM_MIN_MEAN = 35.0

    /** 位置跳变的下限（米）：城市里多径造成的几十到一两百米跳动不报。未在真机上标定。 */
    const val JUMP_MIN_METERS = 300.0

    /** 两次定位的精度之和乘这个倍数，也是下限（取两者大的）。未在真机上标定。 */
    const val JUMP_ACCURACY_FACTOR = 5.0

    /** 速度项的余量倍数：允许的距离再加上 `倍数 × 速度 × 间隔`。未在真机上标定。 */
    const val JUMP_SPEED_FACTOR = 2.0

    /** 两次定位都没有速度读数时假设的速度上限（m/s），比民航飞机的地速还高。 */
    const val JUMP_UNKNOWN_SPEED_MPS = 400.0

    /** 两次定位间隔超过这个就不比位置（中间断过，走了多远都有可能）。 */
    const val JUMP_MAX_GAP_NANOS = 5_000_000_000L

    /** 卫星时间相对开机时钟的差在相邻两个历元之间变了这么多算「跳了」。未在真机上标定。 */
    const val TIME_JUMP_NANOS = 1_000_000_000L

    /** 卫星时间和手机系统时钟差这么多算「对不上」。未在真机上标定。 */
    const val TIME_VS_SYSTEM_NANOS = 5_000_000_000L

    /** 一条原因在条件消失后再保留这么久，免得提示一秒一变。 */
    const val HOLD_NANOS = 10_000_000_000L

    // ── 正常值（基线）的取法 ──

    /** 打开后先记这么多秒的正常值。 */
    const val LEARN_SECONDS = 30

    /** 每个量保留这么久的样本。 */
    const val SAMPLE_KEEP_NANOS = 180_000_000_000L

    /** 基线取「距今 10–130 秒」的样本：故意滞后 10 秒，突变才看得出来。 */
    const val BASELINE_NEWEST_NANOS = 10_000_000_000L
    const val BASELINE_OLDEST_NANOS = 130_000_000_000L

    /** 基线那一段里至少这么多个样本才更新，不够时沿用上一次的。 */
    const val BASELINE_MIN_SAMPLES = 20

    /** 「现在」取最近 5 秒样本的中位数，至少 3 个。 */
    const val NOW_WINDOW_NANOS = 5_000_000_000L
    const val NOW_MIN_SAMPLES = 3

    /** 可见卫星少于这么多颗时，强星平均不进基线（太少了没有代表性）。 */
    const val MIN_CN0_SATS = 4

    /** 强星平均取最强的几颗。 */
    const val TOP_COUNT = 5

    /** 强星平均里不足 [TOP_COUNT] 颗的空位按这个补（dB-Hz）：卫星全没了时这个量掉到底，而不是变成没有值。 */
    const val CN0_FLOOR = 10.0

    /** 卫星状态采样时，原始观测量里的 AGC 最多旧这么多还能用。 */
    const val AGC_FRESH_NANOS = 3_000_000_000L

    /** 连续这么多个正常历元都没有 AGC，认定这台手机不报告。 */
    const val NO_AGC_EPOCHS = 10

    /** 地球平均半径（米），算球面距离用。 */
    const val EARTH_RADIUS_METERS = 6_371_000.0

    private val L5_BANDS = setOf("L5", "E5a", "B2a")

    /** 中位数；空列表为 null。偶数个时取中间两个的平均。 */
    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    /**
     * 强星平均 C/N0：[visible]（已经按卫星合并过的可见卫星）里最强 [TOP_COUNT] 颗的平均，
     * 不足 [TOP_COUNT] 颗的空位按 [CN0_FLOOR] 补。
     */
    fun cn0Top(visible: List<Satellite>): Double = strongest(visible).forDetection

    internal class Strongest(private val sum: Double, private val count: Int) {
        val forDetection: Double get() = (sum + (TOP_COUNT - count) * CN0_FLOOR) / TOP_COUNT
        val forDisplay: Double? get() = if (count > 0) sum / count else null
    }

    /** 同一批卫星的判定和显示共用前五名，保持原来从强到弱的求和顺序。 */
    internal fun strongest(visible: List<Satellite>): Strongest {
        val top = DoubleArray(TOP_COUNT)
        var n = 0
        for (sat in visible) {
            val x = sat.cn0DbHz.toDouble()
            if (n == TOP_COUNT && x.compareTo(top[n - 1]) <= 0) continue
            if (n < TOP_COUNT) n++
            var i = n - 1
            while (i > 0 && x.compareTo(top[i - 1]) > 0) {
                top[i] = top[i - 1]
                i--
            }
            top[i] = x
        }
        var sum = 0.0
        for (i in 0 until n) sum += top[i]
        return Strongest(sum, n)
    }

    /**
     * 给人看的强星平均 C/N0：[visible] 里最强至多 [TOP_COUNT] 颗的真实平均，不补底；一颗都没有为 null。
     * 判定用的是 [cn0Top]（补底，卫星全没了时掉到底），这个只上卡片。
     */
    fun cn0TopShown(visible: List<Satellite>): Double? = strongest(visible).forDisplay

    /** 总体标准差；空列表为 null。 */
    fun standardDeviation(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val mean = values.average()
        return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
    }

    /** 两点间的球面距离（米，haversine）。 */
    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /**
     * 两次定位之间允许的最大距离（米）：`max(300, 5 × 精度之和) + 2 × 速度 × 间隔`。
     * 速度取两次自报的大的那个（多普勒测的，比位置可靠），都没有时按 [JUMP_UNKNOWN_SPEED_MPS]。
     */
    fun allowedJumpMeters(accuracySum: Double, speedMps: Double?, seconds: Double): Double =
        maxOf(JUMP_MIN_METERS, JUMP_ACCURACY_FACTOR * accuracySum) +
            JUMP_SPEED_FACTOR * (speedMps ?: JUMP_UNKNOWN_SPEED_MPS) * seconds

    /**
     * L5 这一档（GPS L5、Galileo E5a、北斗 B2a）的 AGC（dB）：Android 13 起用整个历元的列表 [agc]，
     * 以前用各条观测量自己带的；先取 GPS 的，没有 GPS 时取这一档上任何星座的，几条取平均；都没有为 null。
     * 和数据源页录制里的同名函数一样，抄在这里是为了不跨到那个页面的包里引用。
     */
    fun agcL5Db(agc: List<GnssAgc>, observations: List<GnssObservation>): Double? {
        val levels = agc.ifEmpty {
            observations.mapNotNull { o ->
                o.agcDb?.let { GnssAgc(o.constellationType, o.carrierFrequencyHz ?: primaryFrequencyHz(o.constellationType), it) }
            }
        }.filter { it.levelDb.isFinite() && bandOf(it.constellationType, it.carrierFrequencyHz) in L5_BANDS }
        val gps = levels.filter { it.constellationType == GnssStatus.CONSTELLATION_GPS }
        val pick = gps.ifEmpty { levels }
        return if (pick.isEmpty()) null else pick.map { it.levelDb }.average()
    }

    // ── 格式。Locale.ROOT，负号用 U+2212 ──

    private fun oneDecimal(v: Double): String {
        val text = fixed(v, 1)
        // 四舍五入后是 0 的负数不带负号
        return if (text == "-0.0") "0.0" else text.replace('-', '−')
    }

    /** AGC 读数：一位小数，「−2.1」。 */
    fun formatDb(v: Double): String = oneDecimal(v)

    /** 相对正常值的变化：一位小数，带正负号，「+0.3」「−0.3」「0.0」。 */
    fun formatDelta(v: Double): String {
        val text = oneDecimal(v)
        return if (text == "0.0" || text.startsWith('−')) text else "+$text"
    }

    /** 「降了 / 掉了多少」：一位小数的正数。 */
    fun formatDrop(v: Double): String = oneDecimal(abs(v))

    /** 强星平均 C/N0：取整。 */
    fun formatCn0(v: Double): String = fixed(v, 0)

    /** 秒数：10 秒以下一位小数，以上取整。 */
    fun formatSeconds(v: Double): String =
        if (abs(v) < 10.0) oneDecimal(abs(v)) else fixed(abs(v), 0)

    /** 千米：10 千米以下一位小数，以上取整。 */
    fun formatKilometers(v: Double): String =
        if (abs(v) < 10.0) oneDecimal(abs(v)) else fixed(abs(v), 0)
}
