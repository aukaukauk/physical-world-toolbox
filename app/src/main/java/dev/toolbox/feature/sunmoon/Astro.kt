package dev.toolbox.feature.sunmoon

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.tan

/** 视赤经、视赤纬（度）和地心距离（km）。 */
internal data class Equatorial(val raDeg: Double, val decDeg: Double, val distanceKm: Double)

/** 地平坐标：方位角（从正北顺时针量，0–360°）和高度角（度）。 */
internal data class Horizontal(val azimuthDeg: Double, val altitudeDeg: Double)

/** 太阳：视黄经（度）和视赤道坐标。 */
internal data class SunPosition(val apparentLongitudeDeg: Double, val equatorial: Equatorial)

/** 月亮：视黄经、黄纬（度），视赤道坐标，地平视差（度）。 */
internal data class MoonPosition(
    val apparentLongitudeDeg: Double,
    val latitudeDeg: Double,
    val equatorial: Equatorial,
    val parallaxDeg: Double,
)

/**
 * 月亮的照亮情况。
 *
 * @property fraction 照亮比例 0..1。
 * @property elongationDeg 月亮视黄经减太阳视黄经，0..360：0 新月、90 上弦、180 满月、270 下弦。
 */
internal data class Illumination(val fraction: Double, val elongationDeg: Double) {
    /** 盈（黄经差 0–180°）：亮的一侧朝西，北半球看是右边亮。 */
    val waxing: Boolean get() = elongationDeg < 180.0
}

/**
 * 太阳、月亮位置的纯计算。角度一律用度，时间用儒略日（世界时，UT）。
 *
 * - 太阳：Meeus《Astronomical Algorithms》第 25 章低精度算法（NOAA 太阳计算器用的同一套），约 0.01°。
 * - 月亮：Meeus 第 47 章（ELP-2000/82 截断，经度、距离、纬度各 60 项），约 10″；地平坐标按第 40 章做周日视差改正
 *   （月亮的视差将近 1°，不改正的话月出月落会差好几分钟）。
 * - 章动用第 22 章的简化式（约 0.5″），恒星时用第 12 章。
 * - 力学时和世界时之差 ΔT 取常数 [DELTA_T_SECONDS]：2020 年代约 69 秒，几秒的偏差让月亮差不到 2″。
 */
internal object Astro {
    const val J2000 = 2451545.0
    const val DELTA_T_SECONDS = 69.0
    const val EARTH_RADIUS_KM = 6378.14
    const val AU_KM = 149_597_870.7

    /** 太阳日出日落的高度角：中心在地平线下 50′（折射 34′ + 视半径 16′）。 */
    const val SUN_HORIZON_DEG = -50.0 / 60.0

    /** 月出月落：地平线上的大气折射 34′；再减去月亮的视半径（随距离变，见 [moonSemidiameterDeg]）。 */
    const val REFRACTION_AT_HORIZON_DEG = 34.0 / 60.0

    /** 朔望月平均长度（天）和月亮相对太阳每天平均走过的黄经。 */
    const val SYNODIC_MONTH_DAYS = 29.530588853
    const val MEAN_ELONGATION_RATE = 360.0 / SYNODIC_MONTH_DAYS

    fun julianDay(epochMillis: Long): Double = epochMillis / 86_400_000.0 + 2_440_587.5

    fun epochMillis(julianDay: Double): Long = ((julianDay - 2_440_587.5) * 86_400_000.0).roundToLong()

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

    // ── 章动、黄赤交角 ──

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

    // ── 太阳 ──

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

    // ── 月亮 ──

    /** 月亮的视位置。[t] 是力学时儒略世纪数（Meeus 47.1–47.6，加章动得视黄经）。 */
    fun moonAt(t: Double): MoonPosition {
        val t2 = t * t
        val t3 = t2 * t
        val t4 = t3 * t
        val lp = normalize(218.3164477 + 481_267.88123421 * t - 0.0015786 * t2 + t3 / 538_841.0 - t4 / 65_194_000.0)
        val d = normalize(297.8501921 + 445_267.1114034 * t - 0.0018819 * t2 + t3 / 545_868.0 - t4 / 113_065_000.0)
        val m = normalize(357.5291092 + 35_999.0502909 * t - 0.0001536 * t2 + t3 / 24_490_000.0)
        val mp = normalize(134.9633964 + 477_198.8675055 * t + 0.0087414 * t2 + t3 / 69_699.0 - t4 / 14_712_000.0)
        val f = normalize(93.2720950 + 483_202.0175233 * t - 0.0036539 * t2 - t3 / 3_526_000.0 + t4 / 863_310_000.0)
        val a1 = rad(119.75 + 131.849 * t)
        val a2 = rad(53.09 + 479_264.290 * t)
        val a3 = rad(313.45 + 481_266.484 * t)
        val e = 1 - 0.002516 * t - 0.0000074 * t2

        var sl = 0.0
        var sr = 0.0
        for (i in MoonTerms.LR_ARGS.indices step 4) {
            val args = MoonTerms.LR_ARGS
            val am = args[i + 1]
            val arg = rad(args[i] * d + am * m + args[i + 2] * mp + args[i + 3] * f)
            val factor = eccentricityFactor(e, am)
            val k = i / 4
            sl += MoonTerms.L_COEF[k] * factor * sin(arg)
            sr += MoonTerms.R_COEF[k] * factor * cos(arg)
        }
        var sb = 0.0
        for (i in MoonTerms.B_ARGS.indices step 4) {
            val args = MoonTerms.B_ARGS
            val am = args[i + 1]
            val arg = rad(args[i] * d + am * m + args[i + 2] * mp + args[i + 3] * f)
            sb += MoonTerms.B_COEF[i / 4] * eccentricityFactor(e, am) * sin(arg)
        }
        sl += 3958 * sin(a1) + 1962 * sin(rad(lp - f)) + 318 * sin(a2)
        sb += -2235 * sin(rad(lp)) + 382 * sin(a3) + 175 * sin(a1 - rad(f)) + 175 * sin(a1 + rad(f)) +
            127 * sin(rad(lp - mp)) - 115 * sin(rad(lp + mp))

        val lambda = lp + sl / 1e6
        val beta = sb / 1e6
        val distance = 385_000.56 + sr / 1000.0
        val parallax = deg(asin(EARTH_RADIUS_KM / distance))
        val nut = nutation(t)
        val apparentLambda = normalize(lambda + nut.longitudeDeg)
        val eps = rad(nut.trueObliquityDeg)
        val lr = rad(apparentLambda)
        val br = rad(beta)
        val ra = normalize(deg(atan2(sin(lr) * cos(eps) - tan(br) * sin(eps), cos(lr))))
        val dec = deg(asin(sin(br) * cos(eps) + cos(br) * sin(eps) * sin(lr)))
        return MoonPosition(apparentLambda, beta, Equatorial(ra, dec, distance), parallax)
    }

    fun moon(jdUt: Double): MoonPosition = moonAt(ttCenturies(jdUt))

    private fun eccentricityFactor(e: Double, m: Int): Double = when (abs(m)) {
        0 -> 1.0
        1 -> e
        else -> e * e
    }

    /** 月亮的视半径（度）：月亮半径与地球赤道半径之比 0.272481（Meeus 第 55 章）乘地平视差。 */
    fun moonSemidiameterDeg(distanceKm: Double): Double = deg(asin(0.272481 * EARTH_RADIUS_KM / distanceKm))

    /**
     * 照亮比例和黄经差（Meeus 48.1–48.3）：先由两者的地心赤道坐标求月亮与太阳的角距 ψ，
     * 再求相位角 i（月心看日、地的夹角），照亮比例 = (1 + cos i) / 2。
     */
    fun illumination(sun: SunPosition, moon: MoonPosition): Illumination {
        val s = sun.equatorial
        val mo = moon.equatorial
        val cosPsi = sin(rad(s.decDeg)) * sin(rad(mo.decDeg)) +
            cos(rad(s.decDeg)) * cos(rad(mo.decDeg)) * cos(rad(s.raDeg - mo.raDeg))
        val psi = acos(cosPsi.coerceIn(-1.0, 1.0))
        val i = atan2(s.distanceKm * sin(psi), mo.distanceKm - s.distanceKm * cos(psi))
        return Illumination((1 + cos(i)) / 2, normalize(moon.apparentLongitudeDeg - sun.apparentLongitudeDeg))
    }

    /** 月亮与太阳的视黄经差（0..360），朔望弦的判据。 */
    fun elongation(jdUt: Double): Double {
        val t = ttCenturies(jdUt)
        return normalize(moonAt(t).apparentLongitudeDeg - sunAt(t).apparentLongitudeDeg)
    }

    /**
     * [fromJd] 之后（含）黄经差第一次等于 [targetDeg] 的时刻（0 新月、90 上弦、180 满月、270 下弦）。
     * 先按平均速度估计，再用平均速度当斜率迭代：真实速度在平均值 ±25% 内变化，每次误差缩到四分之一以下，十次后远小于一秒。
     */
    fun nextPhase(fromJd: Double, targetDeg: Double): Double {
        var jd = fromJd + normalize(targetDeg - elongation(fromJd)) / MEAN_ELONGATION_RATE
        repeat(PHASE_ITERATIONS) { jd += normalize180(targetDeg - elongation(jd)) / MEAN_ELONGATION_RATE }
        return jd
    }

    /** [fromJd] 之前（含）最近一次黄经差等于 [targetDeg] 的时刻。 */
    fun previousPhase(fromJd: Double, targetDeg: Double): Double {
        var jd = fromJd - normalize(elongation(fromJd) - targetDeg) / MEAN_ELONGATION_RATE
        repeat(PHASE_ITERATIONS) { jd += normalize180(targetDeg - elongation(jd)) / MEAN_ELONGATION_RATE }
        return jd
    }

    private const val PHASE_ITERATIONS = 10

    // ── 恒星时、地平坐标 ──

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
     * 太阳只差 9″，月亮将近 1°。方位从正北顺时针量。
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

    /**
     * 标准大气（1010 hPa、10 °C）下的折射（度），[trueAltitudeDeg] 是不含折射的高度角。
     * 用 NOAA 太阳计算器的分段式：5° 以上用 Smart 的级数，近地平线用多项式，地平线以下用渐近式，三段首尾相接。
     */
    fun refractionDeg(trueAltitudeDeg: Double): Double {
        val e = trueAltitudeDeg
        if (e > 85.0) return 0.0
        val te = tan(rad(e))
        val arcsec = when {
            e > 5.0 -> 58.1 / te - 0.07 / te.pow(3) + 0.000086 / te.pow(5)
            e > -0.575 -> 1735.0 + e * (-518.2 + e * (103.4 + e * (-12.79 + e * 0.711)))
            else -> -20.772 / te
        }
        return arcsec / 3600.0
    }

    /** 看到的高度角：几何高度加大气折射。 */
    fun apparentAltitude(trueAltitudeDeg: Double): Double = trueAltitudeDeg + refractionDeg(trueAltitudeDeg)

    private fun rad(d: Double) = Math.toRadians(d)
    private fun deg(r: Double) = Math.toDegrees(r)
}

/**
 * Meeus 表 47.A、47.B：月亮黄经（10⁻⁶ 度）、距离（10⁻³ km）、黄纬（10⁻⁶ 度）的周期项。
 * 每项的四个整数是 D、M、M′、F 的系数；含 M 的项还要乘 E 或 E²。
 */
private object MoonTerms {
    val LR_ARGS = intArrayOf(
        0, 0, 1, 0, 2, 0, -1, 0, 2, 0, 0, 0, 0, 0, 2, 0, 0, 1, 0, 0,
        0, 0, 0, 2, 2, 0, -2, 0, 2, -1, -1, 0, 2, 0, 1, 0, 2, -1, 0, 0,
        0, 1, -1, 0, 1, 0, 0, 0, 0, 1, 1, 0, 2, 0, 0, -2, 0, 0, 1, 2,
        0, 0, 1, -2, 4, 0, -1, 0, 0, 0, 3, 0, 4, 0, -2, 0, 2, 1, -1, 0,
        2, 1, 0, 0, 1, 0, -1, 0, 1, 1, 0, 0, 2, -1, 1, 0, 2, 0, 2, 0,
        4, 0, 0, 0, 2, 0, -3, 0, 0, 1, -2, 0, 2, 0, -1, 2, 2, -1, -2, 0,
        1, 0, 1, 0, 2, -2, 0, 0, 0, 1, 2, 0, 0, 2, 0, 0, 2, -2, -1, 0,
        2, 0, 1, -2, 2, 0, 0, 2, 4, -1, -1, 0, 0, 0, 2, 2, 3, 0, -1, 0,
        2, 1, 1, 0, 4, -1, -2, 0, 0, 2, -1, 0, 2, 2, -1, 0, 2, 1, -2, 0,
        2, -1, 0, -2, 4, 0, 1, 0, 0, 0, 4, 0, 4, -1, 0, 0, 1, 0, -2, 0,
        2, 1, 0, -2, 0, 0, 2, -2, 1, 1, 1, 0, 3, 0, -2, 0, 4, 0, -3, 0,
        2, -1, 2, 0, 0, 2, 1, 0, 1, 1, -1, 0, 2, 0, 3, 0, 2, 0, -1, -2,
    )
    val L_COEF = intArrayOf(
        6288774, 1274027, 658314, 213618, -185116, -114332, 58793, 57066, 53322, 45758,
        -40923, -34720, -30383, 15327, -12528, 10980, 10675, 10034, 8548, -7888,
        -6766, -5163, 4987, 4036, 3994, 3861, 3665, -2689, -2602, 2390,
        -2348, 2236, -2120, -2069, 2048, -1773, -1595, 1215, -1110, -892,
        -810, 759, -713, -700, 691, 596, 549, 537, 520, -487,
        -399, -381, 351, -340, 330, 327, -323, 299, 294, 0,
    )
    val R_COEF = intArrayOf(
        -20905355, -3699111, -2955968, -569925, 48888, -3149, 246158, -152138, -170733, -204586,
        -129620, 108743, 104755, 10321, 0, 79661, -34782, -23210, -21636, 24208,
        30824, -8379, -16675, -12831, -10445, -11650, 14403, -7003, 0, 10056,
        6322, -9884, 5751, 0, -4950, 4130, 0, -3958, 0, 3258,
        2616, -1897, -2117, 2354, 0, 0, -1423, -1117, -1571, -1739,
        0, -4421, 0, 0, 0, 0, 1165, 0, 0, 8752,
    )
    val B_ARGS = intArrayOf(
        0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, -1, 2, 0, 0, -1, 2, 0, -1, 1,
        2, 0, -1, -1, 2, 0, 0, 1, 0, 0, 2, 1, 2, 0, 1, -1, 0, 0, 2, -1,
        2, -1, 0, -1, 2, 0, -2, -1, 2, 0, 1, 1, 2, 1, 0, -1, 2, -1, -1, 1,
        2, -1, 0, 1, 2, -1, -1, -1, 0, 1, -1, -1, 4, 0, -1, -1, 0, 1, 0, 1,
        0, 0, 0, 3, 0, 1, -1, 1, 1, 0, 0, 1, 0, 1, 1, 1, 0, 1, 1, -1,
        0, 1, 0, -1, 1, 0, 0, -1, 0, 0, 3, 1, 4, 0, 0, -1, 4, 0, -1, 1,
        0, 0, 1, -3, 4, 0, -2, 1, 2, 0, 0, -3, 2, 0, 2, -1, 2, -1, 1, -1,
        2, 0, -2, 1, 0, 0, 3, -1, 2, 0, 2, 1, 2, 0, -3, -1, 2, 1, -1, 1,
        2, 1, 0, 1, 4, 0, 0, 1, 2, -1, 1, 1, 2, -2, 0, -1, 0, 0, 1, 3,
        2, 1, 1, -1, 1, 1, 0, -1, 1, 1, 0, 1, 0, 1, -2, -1, 2, 1, -1, -1,
        1, 0, 1, 1, 2, -1, -2, -1, 0, 1, 2, 1, 4, 0, -2, -1, 4, -1, -1, -1,
        1, 0, 1, -1, 4, 0, 1, -1, 1, 0, -1, -1, 4, -1, 0, -1, 2, -2, 0, 1,
    )
    val B_COEF = intArrayOf(
        5128122, 280602, 277693, 173237, 55413, 46271, 32573, 17198, 9266, 8822,
        8216, 4324, 4200, -3359, 2463, 2211, 2065, -1870, 1828, -1794,
        -1749, -1565, -1491, -1475, -1410, -1344, -1335, 1107, 1021, 833,
        777, 671, 607, 596, 491, -451, 439, 422, 421, -366,
        -351, 331, 315, 302, -283, -229, 223, 223, -220, -220,
        -185, 181, -177, 176, 166, -164, 132, -119, 115, 107,
    )
}
