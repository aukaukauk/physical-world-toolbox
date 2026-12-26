package dev.toolbox.core.measure

import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** 视赤经、视赤纬（度）和地心距离（km）。 */
internal data class Equatorial(val raDeg: Double, val decDeg: Double, val distanceKm: Double)

/** 地平坐标：方位角（从正北顺时针量，0–360°）和高度角（度）。 */
internal data class Horizontal(val azimuthDeg: Double, val altitudeDeg: Double)

/** 太阳：视黄经（度）和视赤道坐标。 */
internal data class SunPosition(val apparentLongitudeDeg: Double, val equatorial: Equatorial)

/**
 * 太阳位置的纯计算（空间站过境判断天黑和地影、六分仪取太阳赤纬）。角度一律用度，时间用儒略日（世界时，UT）。
 *
 * - 太阳：Meeus《Astronomical Algorithms》第 25 章低精度算法（NOAA 太阳计算器用的同一套），约 0.01°；
 *   地平坐标按第 40 章做周日视差改正。
 * - 章动用第 22 章的简化式（约 0.5″），恒星时用第 12 章。
 * - 力学时和世界时之差 ΔT 取常数 [DELTA_T_SECONDS]：2020 年代约 69 秒，几秒的偏差看不出来。
 */
internal object SunMath {
    const val J2000 = 2451545.0
    const val DELTA_T_SECONDS = 69.0
    const val EARTH_RADIUS_KM = 6378.14
    const val AU_KM = 149_597_870.7

    fun julianDay(epochMillis: Long): Double = epochMillis / 86_400_000.0 + 2_440_587.5

    /** 从 J2000.0 起的儒略世纪数（力学时）。 */
    fun ttCenturies(jdUt: Double): Double = (jdUt + DELTA_T_SECONDS / 86_400.0 - J2000) / 36_525.0

    fun normalize(deg: Double): Double {
        val r = deg % 360.0
        return if (r < 0) r + 360.0 else r
    }

    /** 归到 (−180, 180]。 */
    fun normalize180(deg: Double): Double {
        val r = normalize(deg)
        return if (r > 180.0) r - 360.0 else r
    }

    /** 黄经章动 Δψ、交角章动 Δε 和平黄赤交角 ε0（度）。[t] 是力学时儒略世纪数。 */
    data class Nutation(val longitudeDeg: Double, val obliquityDeg: Double, val meanObliquityDeg: Double) {
        val trueObliquityDeg: Double get() = meanObliquityDeg + obliquityDeg
    }

    fun nutation(t: Double): Nutation {
        val omega = rad(125.04452 - 1934.136261 * t + 0.0020708 * t * t + t * t * t / 450_000.0)
        val lSun = rad(280.4665 + 36_000.7698 * t)
        val lMoon = rad(218.3165 + 481_267.8813 * t)
        val dPsi = (-17.20 * sin(omega) - 1.32 * sin(2 * lSun) - 0.23 * sin(2 * lMoon) + 0.21 * sin(2 * omega)) / 3600.0
        val dEps = (9.20 * cos(omega) + 0.57 * cos(2 * lSun) + 0.10 * cos(2 * lMoon) - 0.09 * cos(2 * omega)) / 3600.0
        return Nutation(dPsi, dEps, meanObliquity(t))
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

    /** 格林尼治平恒星时（度，Meeus 12.4）。 */
    fun meanSiderealDeg(jdUt: Double): Double {
        val t = (jdUt - J2000) / 36_525.0
        return normalize(280.46061837 + 360.98564736629 * (jdUt - J2000) + 0.000387933 * t * t - t * t * t / 38_710_000.0)
    }

    /** 格林尼治视恒星时：平恒星时加赤经章动 Δψ·cos ε。 */
    fun apparentSiderealDeg(jdUt: Double): Double {
        val nut = nutation(ttCenturies(jdUt))
        return normalize(meanSiderealDeg(jdUt) + nut.longitudeDeg * cos(rad(nut.trueObliquityDeg)))
    }

    /** 地心时角（度，−180..180）：观测点的地方视恒星时减赤经，经度东正西负。 */
    fun hourAngleDeg(eq: Equatorial, jdUt: Double, longitudeDeg: Double): Double =
        normalize180(apparentSiderealDeg(jdUt) + longitudeDeg - eq.raDeg)

    /**
     * 观测点（海拔 0）看到的地平坐标，**不含**大气折射。先做周日视差改正（Meeus 40.2、40.3，地球按 WGS84 扁率），
     * 太阳最多差 9″。方位从正北顺时针量。
     */
    fun toHorizontal(eq: Equatorial, jdUt: Double, latitudeDeg: Double, longitudeDeg: Double): Horizontal {
        val h = rad(hourAngleDeg(eq, jdUt, longitudeDeg))
        val phi = rad(latitudeDeg)
        val dec = rad(eq.decDeg)
        val sinPi = EARTH_RADIUS_KM / eq.distanceKm
        val u = atan(POLAR_RATIO * tan(phi))
        val rhoSin = POLAR_RATIO * sin(u)
        val rhoCos = cos(u)
        val denom = cos(dec) - rhoCos * sinPi * cos(h)
        val dRa = atan2(-rhoCos * sinPi * sin(h), denom)
        val decTopo = atan2((sin(dec) - rhoSin * sinPi) * cos(dRa), denom)
        val hTopo = h - dRa
        val alt = deg(asin((sin(phi) * sin(decTopo) + cos(phi) * cos(decTopo) * cos(hTopo)).coerceIn(-1.0, 1.0)))
        val az = normalize(
            deg(atan2(-cos(decTopo) * sin(hTopo), sin(decTopo) * cos(phi) - cos(decTopo) * sin(phi) * cos(hTopo))),
        )
        return Horizontal(az, alt)
    }

    /** 地球极半径与赤道半径之比（Meeus 第 11 章 b/a）。 */
    private const val POLAR_RATIO = 0.99664719

    /** 某一时刻太阳在观测点的地平坐标，不含大气折射。 */
    fun sunHorizontal(epochMillis: Long, latitudeDeg: Double, longitudeDeg: Double): Horizontal {
        val jd = julianDay(epochMillis)
        return toHorizontal(sun(jd).equatorial, jd, latitudeDeg, longitudeDeg)
    }

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
}
