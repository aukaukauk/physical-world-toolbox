package dev.toolbox.feature.satpass

import dev.toolbox.core.measure.AngleMath
import dev.toolbox.feature.sunmoon.Astro
import dev.toolbox.feature.sunmoon.SkyDays
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 三维向量（km 或无量纲）。 */
internal data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    val norm: Double get() = sqrt(x * x + y * y + z * z)
}

/** 站心看到的方向：方位从正北顺时针量（0–360），仰角 −90–90，距离 km。 */
internal data class LookAngle(val azimuthDeg: Double, val elevationDeg: Double, val rangeKm: Double)

/** 观测点（WGS84 椭球面上，高度取 0：差几百米对 400 km 外的目标没有影响）。 */
internal class Observer(val latitudeDeg: Double, val longitudeDeg: Double) {
    private val phi = Math.toRadians(latitudeDeg)
    private val lambda = Math.toRadians(longitudeDeg)
    val sinPhi = sin(phi)
    val cosPhi = cos(phi)
    val sinLambda = sin(lambda)
    val cosLambda = cos(lambda)

    /** 地固系坐标（km）。 */
    val ecef: Vec3 = run {
        val n = WGS84_A / sqrt(1 - WGS84_E2 * sinPhi * sinPhi)
        Vec3(n * cosPhi * cosLambda, n * cosPhi * sinLambda, n * (1 - WGS84_E2) * sinPhi)
    }

    private companion object {
        const val WGS84_A = 6378.137
        const val WGS84_F = 1 / 298.257223563
        const val WGS84_E2 = WGS84_F * (2 - WGS84_F)
    }
}

/** 一次过境怎么样。 */
internal enum class PassKind {
    /** 有一段仰角 10° 以上、被太阳照着、天也够黑：肉眼看得见。 */
    VISIBLE,

    /** 高过 10° 的那一段天还亮着。 */
    DAYLIGHT,

    /** 天够黑，但它一直在地球的影子里，不反光。 */
    SHADOW,

    /** 最高不到 10°，贴着地平线，基本看不见。 */
    LOW,
}

/** 天空图上的一个轨迹点；[visible] 表示这一刻在可见窗口里。 */
internal data class TrackPoint(val azimuthDeg: Double, val elevationDeg: Double, val visible: Boolean)

/**
 * 一次过境（升起到落下，地平线以上）。时刻都是 UTC 毫秒。
 *
 * @property visibleStartMillis 可见窗口（见 [PassKind.VISIBLE]）的开始；没有窗口时为 null。
 * @property endsInShadow 可见窗口结束时它还在 10° 以上，是因为进了地影；这时第三格显示「进入地影」。
 */
internal data class SatPass(
    val riseMillis: Long,
    val riseAzimuthDeg: Double,
    val peakMillis: Long,
    val peakElevationDeg: Double,
    val peakAzimuthDeg: Double,
    val setMillis: Long,
    val setAzimuthDeg: Double,
    val kind: PassKind,
    val visibleStartMillis: Long?,
    val visibleEndMillis: Long?,
    val visibleEndAzimuthDeg: Double?,
    val endsInShadow: Boolean,
    val track: List<TrackPoint>,
) {
    val durationMillis: Long get() = setMillis - riseMillis
}

/**
 * 指引：手机顶边指着（方位、仰角）时，要怎么转才对准目标。
 *
 * @property turnDeg 水平转多少，正 = 向右（顺时针）。
 * @property raiseDeg 抬多少，正 = 抬高。
 * @property separationDeg 指向和目标之间的夹角。
 */
internal data class Aim(val turnDeg: Double, val raiseDeg: Double, val separationDeg: Double) {
    val aligned: Boolean get() = separationDeg <= PassMath.ALIGNED_DEG
    val farOff: Boolean get() = separationDeg > PassMath.ALIGN_EXIT_DEG
}

/** 坐标变换、受照、指引角度。纯函数，不碰 Android。公式见各函数。 */
internal object PassMath {

    /** 地球赤道半径（km），算地影用（圆柱影，不分本影半影）。 */
    const val EARTH_RADIUS_KM = 6378.137

    /** 仰角到这么高才算「看得见」：再低会被树、楼和大气挡住。 */
    const val VISIBLE_MIN_ELEVATION_DEG = 10.0

    /** 太阳在地平线下这么多度以下天才够黑（民用晨昏蒙影结束）。 */
    const val DARK_SUN_ALTITUDE_DEG = -6.0

    /** 指向和目标夹角不超过这么多算对准。 */
    const val ALIGNED_DEG = 5.0

    /** 对准以后要偏出这么多才重新算「没对准」，免得在边上来回振。 */
    const val ALIGN_EXIT_DEG = 8.0

    /** TEME → 地固系：只绕 Z 轴转格林尼治平恒星时，不做极移（差几米）。 */
    fun temeToEcef(teme: TemeState, julianDay: Double): Vec3 {
        val theta = Math.toRadians(Astro.meanSiderealDeg(julianDay))
        val c = cos(theta)
        val s = sin(theta)
        return Vec3(teme.x * c + teme.y * s, -teme.x * s + teme.y * c, teme.z)
    }

    /** 站心东北天 → 方位、仰角、距离。 */
    fun look(satEcef: Vec3, observer: Observer): LookAngle {
        val d = satEcef - observer.ecef
        val east = -observer.sinLambda * d.x + observer.cosLambda * d.y
        val north = -observer.sinPhi * observer.cosLambda * d.x - observer.sinPhi * observer.sinLambda * d.y + observer.cosPhi * d.z
        val up = observer.cosPhi * observer.cosLambda * d.x + observer.cosPhi * observer.sinLambda * d.y + observer.sinPhi * d.z
        val range = d.norm
        val az = Math.toDegrees(atan2(east, north)).let { if (it < 0) it + 360.0 else it }
        val el = Math.toDegrees(asin((up / range).coerceIn(-1.0, 1.0)))
        return LookAngle(az, el, range)
    }

    /** 太阳方向的单位向量（赤道坐标，和 TEME 的差别可以忽略）。 */
    fun sunDirection(julianDay: Double): Vec3 {
        val eq = Astro.sun(julianDay).equatorial
        val ra = Math.toRadians(eq.raDeg)
        val dec = Math.toRadians(eq.decDeg)
        return Vec3(cos(dec) * cos(ra), cos(dec) * sin(ra), sin(dec))
    }

    /** 卫星（地心位置 [r]，km）在背向太阳一侧、而且离日地连线不到一个地球半径：在地影里。 */
    fun isSunlit(r: Vec3, sun: Vec3): Boolean {
        val along = r dot sun
        if (along >= 0) return true
        val perpendicular = (r - sun * along).norm
        return perpendicular >= EARTH_RADIUS_KM
    }

    /**
     * 从指向（[pointAzDeg]、[pointElDeg]）转到目标（[targetAzDeg]、[targetElDeg]）：
     * 水平走最短的那一边，夹角用球面余弦公式。
     */
    fun aim(pointAzDeg: Double, pointElDeg: Double, targetAzDeg: Double, targetElDeg: Double): Aim {
        val turn = AngleMath.difference(pointAzDeg.toFloat(), targetAzDeg.toFloat()).toDouble()
        val raise = targetElDeg - pointElDeg
        val e1 = Math.toRadians(pointElDeg)
        val e2 = Math.toRadians(targetElDeg)
        val cosSep = sin(e1) * sin(e2) + cos(e1) * cos(e2) * cos(Math.toRadians(turn))
        val separation = Math.toDegrees(acos(cosSep.coerceIn(-1.0, 1.0)))
        return Aim(turn, raise, separation)
    }
}

/**
 * 一颗卫星对一个观测点的过境预报。
 *
 * @param epochMillis 根数历元（UTC 毫秒），SGP4 按距它的分钟数传播。
 */
internal class PassPredictor(
    private val sgp4: Sgp4,
    private val epochMillis: Long,
    private val observer: Observer,
) {
    /** 地心 TEME 位置和地固位置；这一刻无解时为 null。 */
    private fun positions(millis: Long): Pair<Vec3, Vec3>? {
        val s = sgp4.at((millis - epochMillis) / MILLIS_PER_MINUTE) ?: return null
        val jd = Astro.julianDay(millis)
        return Vec3(s.x, s.y, s.z) to PassMath.temeToEcef(s, jd)
    }

    /** [millis] 时刻从观测点看它在哪；这一刻无解时为 null。 */
    fun look(millis: Long): LookAngle? = positions(millis)?.let { PassMath.look(it.second, observer) }

    /** 仰角；无解时当作在地平线下很远。 */
    fun elevation(millis: Long): Double = look(millis)?.elevationDeg ?: BELOW

    /** [millis] 时刻它被太阳照着；无解时为 false。 */
    fun isSunlit(millis: Long): Boolean {
        val (teme, _) = positions(millis) ?: return false
        return PassMath.isSunlit(teme, PassMath.sunDirection(Astro.julianDay(millis)))
    }

    /**
     * 从 [startMillis] 起 [spanMillis] 内的全部过境：每 [STEP_MILLIS] 算一次仰角，跨过 0° 的用二分细化到 1 秒，
     * 两者之间逐秒找最高点、判可见。开始时已经在地平线上的，往回找它真正升起的时刻（[riseBefore]），
     * 这样每 10 分钟重算、从后台回来重算时，正看着的那次过境还是完整的升起、最高点和可见段；
     * 结束时还在地平线上的，往后最多再找 [OVERRUN_MILLIS] 等它落下，找不到就不要这一次。
     */
    fun find(startMillis: Long, spanMillis: Long): List<SatPass> {
        val end = startMillis + spanMillis
        val result = ArrayList<SatPass>()
        var t = startMillis
        var el = elevation(t)
        var riseAt: Long? = if (el > 0) riseBefore(startMillis) else null
        while (true) {
            val limit = if (riseAt != null) end + OVERRUN_MILLIS else end
            if (t >= limit) break
            val next = t + STEP_MILLIS
            val nextEl = elevation(next)
            if (riseAt == null && el <= 0 && nextEl > 0) {
                riseAt = refine(t, next, rising = true)
            } else if (riseAt != null && el > 0 && nextEl <= 0) {
                val setAt = refine(t, next, rising = false)
                result += describe(riseAt, setAt)
                riseAt = null
            }
            t = next
            el = nextEl
        }
        return result
    }

    /**
     * [startMillis] 时已经在地平线上：每 [STEP_MILLIS] 往回退一步，最多退 [OVERRUN_MILLIS]，找到地平线下的那一步
     * 就二分出升起的秒；一直找不到（总在天上的那种）就记为 [startMillis]。
     */
    private fun riseBefore(startMillis: Long): Long {
        var t = startMillis
        while (startMillis - t < OVERRUN_MILLIS) {
            val earlier = t - STEP_MILLIS
            if (elevation(earlier) <= 0) return refine(earlier, t, rising = true)
            t = earlier
        }
        return startMillis
    }

    /**
     * 在 [below]（或 [above]）之间二分，按整秒收敛：升起返回第一个在地平线上的秒，落下返回最后一个。
     */
    private fun refine(from: Long, to: Long, rising: Boolean): Long {
        var lo = from
        var hi = to
        while (hi - lo > SECOND) {
            val mid = lo + (hi - lo) / (2 * SECOND) * SECOND
            val up = elevation(mid) > 0
            if (up == rising) hi = mid else lo = mid
        }
        return if (rising) hi else lo
    }

    private fun describe(rise: Long, set: Long): SatPass {
        var peakT = rise
        var peakEl = Double.NEGATIVE_INFINITY
        var peakAz = 0.0
        var riseAz = 0.0
        var setAz = 0.0
        var runStart = -1L
        var bestStart = -1L
        var bestEnd = -1L
        var anyHigh = false
        var highAllBright = true
        val samples = ArrayList<Pair<Long, LookAngle>>()
        var t = rise
        while (t <= set) {
            val p = positions(t)
            if (p != null) {
                val look = PassMath.look(p.second, observer)
                if (t == rise) riseAz = look.azimuthDeg
                setAz = look.azimuthDeg
                if (look.elevationDeg > peakEl) {
                    peakEl = look.elevationDeg
                    peakT = t
                    peakAz = look.azimuthDeg
                }
                if ((t - rise) % TRACK_STEP_MILLIS == 0L) samples += t to look
                var good = false
                if (look.elevationDeg >= PassMath.VISIBLE_MIN_ELEVATION_DEG) {
                    anyHigh = true
                    val jd = Astro.julianDay(t)
                    val dark = SkyDays.sunHorizontal(t, observer.latitudeDeg, observer.longitudeDeg).altitudeDeg <=
                        PassMath.DARK_SUN_ALTITUDE_DEG
                    if (dark) highAllBright = false
                    good = dark && PassMath.isSunlit(p.first, PassMath.sunDirection(jd))
                }
                if (good) {
                    if (runStart < 0) runStart = t
                    if (t - runStart > bestEnd - bestStart || bestStart < 0) {
                        bestStart = runStart
                        bestEnd = t
                    }
                } else {
                    runStart = -1L
                }
            } else {
                runStart = -1L
            }
            t += SECOND
        }
        set.takeIf { (it - rise) % TRACK_STEP_MILLIS != 0L }?.let { last -> look(last)?.let { samples += last to it } }

        val hasWindow = bestStart >= 0
        val visibleEndAz = if (hasWindow) look(bestEnd)?.azimuthDeg else null
        val endsInShadow = hasWindow && bestEnd < set && run {
            val after = bestEnd + SECOND
            elevation(after) >= PassMath.VISIBLE_MIN_ELEVATION_DEG && !isSunlit(after)
        }
        val kind = when {
            hasWindow -> PassKind.VISIBLE
            peakEl < PassMath.VISIBLE_MIN_ELEVATION_DEG -> PassKind.LOW
            anyHigh && highAllBright -> PassKind.DAYLIGHT
            else -> PassKind.SHADOW
        }
        val track = samples.map { (time, look) ->
            TrackPoint(look.azimuthDeg, look.elevationDeg, hasWindow && time in bestStart..bestEnd)
        }
        return SatPass(
            riseMillis = rise,
            riseAzimuthDeg = riseAz,
            peakMillis = peakT,
            peakElevationDeg = peakEl,
            peakAzimuthDeg = peakAz,
            setMillis = set,
            setAzimuthDeg = setAz,
            kind = kind,
            visibleStartMillis = bestStart.takeIf { hasWindow },
            visibleEndMillis = bestEnd.takeIf { hasWindow },
            visibleEndAzimuthDeg = visibleEndAz,
            endsInShadow = endsInShadow,
            track = track,
        )
    }

    companion object {
        /** 粗搜的步长：空间站最短的过境也有一两分钟，30 秒不会漏掉看得见的那种。 */
        const val STEP_MILLIS = 30_000L

        /** 窗口结束时正在过境的，最多再往后找这么久等它落下。 */
        const val OVERRUN_MILLIS = 30 * 60_000L

        /** 天空图轨迹的取点间隔。 */
        const val TRACK_STEP_MILLIS = 10_000L

        private const val SECOND = 1_000L
        private const val MILLIS_PER_MINUTE = 60_000.0
        private const val BELOW = -90.0
    }
}
