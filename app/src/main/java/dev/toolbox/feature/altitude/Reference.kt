package dev.toolbox.feature.altitude

import dev.toolbox.core.measure.median
import kotlin.math.sqrt

/** 参考气压从哪来。 */
enum class ReferenceKind { STANDARD, MANUAL, KNOWN_ALTITUDE, GNSS }

/**
 * 海平面参考气压。
 *
 * @property altitudeMeters 按海拔校准时用的海拔（已知海拔或卫星海拔）。
 * @property accuracyMeters 卫星海拔的精度（系统给的估计）；没有时为 null。
 * @property setAtMillis 定下来的墙上时间；标准大气为 null。
 */
data class Reference(
    val qnhHpa: Double = BaroMath.STANDARD_HPA,
    val kind: ReferenceKind = ReferenceKind.STANDARD,
    val altitudeMeters: Double? = null,
    val accuracyMeters: Float? = null,
    val setAtMillis: Long? = null,
) {
    /**
     * 到 [nowMillis] 为止，按它换算的海拔大约会差多少米：校准时的误差，加上之后天气变化带来的
     * （海平面气压隔一天通常变 4–5 hPa，约 [DRIFT_METERS_PER_DAY] 米，按时间的平方根增长）。
     * 标准大气是个固定值，天气好坏能差一百米上下。
     */
    fun errorMeters(nowMillis: Long): Double {
        val initial = when (kind) {
            ReferenceKind.STANDARD -> return STANDARD_ERROR_METERS
            ReferenceKind.MANUAL -> MANUAL_ERROR_METERS
            ReferenceKind.KNOWN_ALTITUDE -> KNOWN_ERROR_METERS
            ReferenceKind.GNSS -> accuracyMeters?.toDouble()?.takeIf { it.isFinite() && it > 0 } ?: UNKNOWN_GNSS_ERROR_METERS
        }
        val days = (nowMillis - (setAtMillis ?: nowMillis)).coerceAtLeast(0) / DAY_MILLIS
        return sqrt(initial * initial + DRIFT_METERS_PER_DAY * DRIFT_METERS_PER_DAY * days)
    }

    /** 放得太久，已经不比标准大气准（约 8 天）。 */
    fun isOutdated(nowMillis: Long): Boolean = kind != ReferenceKind.STANDARD && errorMeters(nowMillis) >= STANDARD_ERROR_METERS

    companion object {
        const val STANDARD_ERROR_METERS = 100.0
        const val DRIFT_METERS_PER_DAY = 35.0
        private const val MANUAL_ERROR_METERS = 5.0
        private const val KNOWN_ERROR_METERS = 1.0
        private const val UNKNOWN_GNSS_ERROR_METERS = 30.0
        private const val DAY_MILLIS = 86_400_000.0
    }
}

/**
 * 由一次次卫星定位估海平面气压：每次用「当时的气压 + 卫星海拔」反推一个，所以边走边上下楼也能算；
 * 取其中精度较好的几次的中位数，偶尔跳一下的定位不影响结果。纯计算，单元测试覆盖。
 */
class GnssReferenceEstimator {
    private val qnhs = ArrayList<Double>()
    private val accuracies = ArrayList<Float>()

    /** 收进来的定位里最好的精度（米）；还没有时为正无穷。 */
    private var best = Float.POSITIVE_INFINITY

    /** 精度够好、次数也够多，不用再听了。 */
    val isDone: Boolean get() = best <= GOOD_ACCURACY_METERS && qnhs.size >= DONE_SAMPLES

    /**
     * 加一次定位。返回按目前的定位估出的参考气压和精度；次数还不够时为 null。
     * 没有精度、精度太差、算出的气压不合理的定位不用。
     */
    fun add(pressureHpa: Double, mslAltitudeMeters: Double, accuracyMeters: Float?): Pair<Double, Float>? {
        if (accuracyMeters != null && accuracyMeters > 0f && accuracyMeters <= MAX_ACCURACY_METERS) {
            val qnh = BaroMath.seaLevelPressure(pressureHpa, mslAltitudeMeters)
            if (qnh != null && BaroMath.isPlausibleQnh(qnh)) {
                if (qnhs.size == MAX_SAMPLES) {
                    qnhs.removeAt(0)
                    accuracies.removeAt(0)
                }
                qnhs += qnh
                accuracies += accuracyMeters
                best = accuracies.min()
            }
        }
        val good = qnhs.filterIndexed { i, _ -> accuracies[i] <= best * GOOD_RATIO }
        if (good.size < MIN_SAMPLES) return null
        return median(good)?.let { it to best }
    }

    companion object {
        const val MIN_SAMPLES = 5
        const val DONE_SAMPLES = 30
        const val MAX_ACCURACY_METERS = 50f
        private const val MAX_SAMPLES = 120
        private const val GOOD_ACCURACY_METERS = 10f
        private const val GOOD_RATIO = 1.5f
    }
}
