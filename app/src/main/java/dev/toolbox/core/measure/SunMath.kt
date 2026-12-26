package dev.toolbox.core.measure

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** 视赤经、视赤纬（度）和地心距离（km）。 */
internal data class Equatorial(val raDeg: Double, val decDeg: Double, val distanceKm: Double)

/** 太阳：视黄经（度）和视赤道坐标。 */
internal data class SunPosition(val apparentLongitudeDeg: Double, val equatorial: Equatorial)

/**
 * 太阳位置的纯计算（六分仪取太阳赤纬）。角度一律用度，时间用儒略日（世界时，UT）。
 *
 * - Meeus《Astronomical Algorithms》第 25 章低精度算法（NOAA 太阳计算器用的同一套），约 0.01°。
 * - 力学时和世界时之差 ΔT 取常数 [DELTA_T_SECONDS]：2020 年代约 69 秒，几秒的偏差看不出来。
 */
internal object SunMath {
    const val J2000 = 2451545.0
    const val DELTA_T_SECONDS = 69.0
    const val AU_KM = 149_597_870.7

    fun julianDay(epochMillis: Long): Double = epochMillis / 86_400_000.0 + 2_440_587.5

    /** 从 J2000.0 起的儒略世纪数（力学时）。 */
    fun ttCenturies(jdUt: Double): Double = (jdUt + DELTA_T_SECONDS / 86_400.0 - J2000) / 36_525.0

    fun normalize(deg: Double): Double {
        val r = deg % 360.0
        return if (r < 0) r + 360.0 else r
    }

    /** 平黄赤交角（Meeus 22.2）。 */
    fun meanObliquity(t: Double): Double =
        23.0 + 26.0 / 60.0 + (21.448 - t * (46.8150 + t * (0.00059 - t * 0.001813))) / 3600.0

    /** 太阳的视位置。[t] 是力学时儒略世纪数（Meeus 25.2–25.8）。 */
    fun sunAt(t: Double): SunPosition {
        val l0 = 280.46646 + t * (36_000.76983 + t * 0.0003032)
        val m = 357.52911 + t * (35_999.05029 - 0.0001537 * t)
        val e = 0.016708634 - t * (0.000042037 + 0.0000001267 * t)
        val c = sin(rad(m)) * (1.914602 - t * (0.004817 + 0.000014 * t)) +
            sin(rad(2 * m)) * (0.019993 - 0.000101 * t) +
            sin(rad(3 * m)) * 0.000289
        val trueLongitude = l0 + c
        val trueAnomaly = m + c
        val radiusAu = 1.000001018 * (1 - e * e) / (1 + e * cos(rad(trueAnomaly)))
        val omega = 125.04 - 1934.136 * t
        val lambda = normalize(trueLongitude - 0.00569 - 0.00478 * sin(rad(omega)))
        val epsilon = meanObliquity(t) + 0.00256 * cos(rad(omega))
        val ra = normalize(deg(atan2(cos(rad(epsilon)) * sin(rad(lambda)), cos(rad(lambda)))))
        val dec = deg(asin(sin(rad(epsilon)) * sin(rad(lambda))))
        return SunPosition(lambda, Equatorial(ra, dec, radiusAu * AU_KM))
    }

    fun sun(jdUt: Double): SunPosition = sunAt(ttCenturies(jdUt))

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
}
