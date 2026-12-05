package dev.toolbox.feature.satpass

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** TEME 坐标系里的位置（km）和速度（km/s）。 */
internal data class TemeState(
    val x: Double,
    val y: Double,
    val z: Double,
    val vx: Double,
    val vy: Double,
    val vz: Double,
)

/**
 * SGP4 的近地部分（周期 225 分钟以内），照 Hoots & Roehrich《Spacetrack Report No. 3》（1980）的公式，
 * 另加 Vallado 等 2006 年修订里 `eo > 1e-4` 的两处保护。常量用 WGS-72：发布两行根数的一方就是按它拟合的，
 * 换成 WGS-84 反而对不上。纯计算，不碰 Android。
 *
 * 用 [create] 构造：初始化每份根数只算一次，之后 [at] 可以反复调用。
 */
internal class Sgp4 private constructor(tle: Tle) {

    private val xmo = Math.toRadians(tle.meanAnomalyDeg)
    private val xnodeo = Math.toRadians(tle.raanDeg)
    private val omegao = Math.toRadians(tle.argPerigeeDeg)
    private val eo = tle.eccentricity
    private val xincl = Math.toRadians(tle.inclinationDeg)
    private val bstar = tle.bstar
    private val xno = tle.meanMotionRevPerDay * TWO_PI / MINUTES_PER_DAY

    private val cosio: Double
    private val sinio: Double
    private val x3thm1: Double
    private val x1mth2: Double
    private val x7thm1: Double
    private val xnodp: Double
    private val aodp: Double
    private val isimp: Boolean
    private val eta: Double
    private val c1: Double
    private val c4: Double
    private val c5: Double
    private val xmdot: Double
    private val omgdot: Double
    private val xnodot: Double
    private val omgcof: Double
    private val xmcof: Double
    private val xnodcf: Double
    private val t2cof: Double
    private val xlcof: Double
    private val aycof: Double
    private val delmo: Double
    private val sinmo: Double
    private var d2 = 0.0
    private var d3 = 0.0
    private var d4 = 0.0
    private var t3cof = 0.0
    private var t4cof = 0.0
    private var t5cof = 0.0

    /** 「Brouwer 平均运动」对应的轨道周期（分钟）。 */
    val periodMinutes: Double

    init {
        val a1 = (XKE / xno).pow(TOTHRD)
        cosio = cos(xincl)
        val theta2 = cosio * cosio
        x3thm1 = 3 * theta2 - 1
        val eosq = eo * eo
        val betao2 = 1 - eosq
        val betao = sqrt(betao2)
        val del1 = 1.5 * CK2 * x3thm1 / (a1 * a1 * betao * betao2)
        val ao = a1 * (1 - del1 * (0.5 * TOTHRD + del1 * (1 + 134.0 / 81.0 * del1)))
        val delo = 1.5 * CK2 * x3thm1 / (ao * ao * betao * betao2)
        xnodp = xno / (1 + delo)
        aodp = ao / (1 - delo)
        periodMinutes = TWO_PI / xnodp

        // 近地点低于 220 km：轨道很快衰减，用简化式（不要高阶阻力项）
        isimp = aodp * (1 - eo) / AE < 220.0 / XKMPER + AE
        var s4 = S
        var qoms24 = QOMS2T
        val perige = (aodp * (1 - eo) - AE) * XKMPER
        if (perige < 156.0) {
            s4 = if (perige <= 98.0) 20.0 else perige - 78.0
            qoms24 = ((120.0 - s4) * AE / XKMPER).pow(4)
            s4 = s4 / XKMPER + AE
        }
        val pinvsq = 1 / (aodp * aodp * betao2 * betao2)
        val tsi = 1 / (aodp - s4)
        eta = aodp * eo * tsi
        val etasq = eta * eta
        val eeta = eo * eta
        val psisq = abs(1 - etasq)
        val coef = qoms24 * tsi.pow(4)
        val coef1 = coef / psisq.pow(3.5)
        val c2 = coef1 * xnodp * (
            aodp * (1 + 1.5 * etasq + eeta * (4 + etasq)) +
                0.75 * CK2 * tsi / psisq * x3thm1 * (8 + 3 * etasq * (8 + etasq))
            )
        c1 = bstar * c2
        sinio = sin(xincl)
        val a3ovk2 = -XJ3 / CK2 * AE * AE * AE
        val c3 = if (eo > ECC_GUARD) coef * tsi * a3ovk2 * xnodp * AE * sinio / eo else 0.0
        x1mth2 = 1 - theta2
        c4 = 2 * xnodp * coef1 * aodp * betao2 * (
            eta * (2 + 0.5 * etasq) + eo * (0.5 + 2 * etasq) -
                2 * CK2 * tsi / (aodp * psisq) * (
                    -3 * x3thm1 * (1 - 2 * eeta + etasq * (1.5 - 0.5 * eeta)) +
                        0.75 * x1mth2 * (2 * etasq - eeta * (1 + etasq)) * cos(2 * omegao)
                    )
            )
        c5 = 2 * coef1 * aodp * betao2 * (1 + 2.75 * (etasq + eeta) + eeta * etasq)
        val theta4 = theta2 * theta2
        val temp1 = 3 * CK2 * pinvsq * xnodp
        val temp2 = temp1 * CK2 * pinvsq
        val temp3 = 1.25 * CK4 * pinvsq * pinvsq * xnodp
        xmdot = xnodp + 0.5 * temp1 * betao * x3thm1 + 0.0625 * temp2 * betao * (13 - 78 * theta2 + 137 * theta4)
        omgdot = -0.5 * temp1 * (1 - 5 * theta2) + 0.0625 * temp2 * (7 - 114 * theta2 + 395 * theta4) +
            temp3 * (3 - 36 * theta2 + 49 * theta4)
        val xhdot1 = -temp1 * cosio
        xnodot = xhdot1 + (0.5 * temp2 * (4 - 19 * theta2) + 2 * temp3 * (3 - 7 * theta2)) * cosio
        omgcof = bstar * c3 * cos(omegao)
        xmcof = if (eo > ECC_GUARD) -TOTHRD * coef * bstar * AE / eeta else 0.0
        xnodcf = 3.5 * betao2 * xhdot1 * c1
        t2cof = 1.5 * c1
        xlcof = 0.125 * a3ovk2 * sinio * (3 + 5 * cosio) / (1 + cosio)
        aycof = 0.25 * a3ovk2 * sinio
        val d = 1 + eta * cos(xmo)
        delmo = d * d * d
        sinmo = sin(xmo)
        x7thm1 = 7 * theta2 - 1
        if (!isimp) {
            val c1sq = c1 * c1
            d2 = 4 * aodp * tsi * c1sq
            val temp = d2 * tsi * c1 / 3
            d3 = (17 * aodp + s4) * temp
            d4 = 0.5 * temp * aodp * tsi * (221 * aodp + 31 * s4) * c1
            t3cof = d2 + 2 * c1sq
            t4cof = 0.25 * (3 * d3 + c1 * (12 * d2 + 10 * c1sq))
            t5cof = 0.2 * (3 * d4 + 12 * c1 * d3 + 6 * d2 * d2 + 15 * c1sq * (2 * d2 + c1sq))
        }
    }

    /**
     * 距历元 [minutesSinceEpoch] 分钟时的位置、速度（TEME）。
     * 阻力把轨道算「掉」了（偏心率出了 [0, 1) 或半长轴小于地球半径）时这一刻无解，返回 null。
     */
    fun at(minutesSinceEpoch: Double): TemeState? {
        val t = minutesSinceEpoch
        val xmdf = xmo + xmdot * t
        val omgadf = omegao + omgdot * t
        val xnoddf = xnodeo + xnodot * t
        var omega = omgadf
        var xmp = xmdf
        val tsq = t * t
        val xnode = xnoddf + xnodcf * tsq
        var tempa = 1 - c1 * t
        var tempe = bstar * c4 * t
        var templ = t2cof * tsq
        if (!isimp) {
            val delomg = omgcof * t
            val dd = 1 + eta * cos(xmdf)
            val delm = xmcof * (dd * dd * dd - delmo)
            val temp = delomg + delm
            xmp = xmdf + temp
            omega = omgadf - temp
            val tcube = tsq * t
            val tfour = t * tcube
            tempa -= d2 * tsq + d3 * tcube + d4 * tfour
            tempe += bstar * c5 * (sin(xmp) - sinmo)
            templ += t3cof * tcube + tfour * (t4cof + t * t5cof)
        }
        val a = aodp * tempa * tempa
        val e = eo - tempe
        if (!(e >= 0.0 && e < 1.0) || !(a >= 1.0)) return null
        val xl = xmp + omega + xnode + xnodp * templ
        val beta = sqrt(1 - e * e)
        val xn = XKE / a.pow(1.5)

        // 长周期项
        val axn = e * cos(omega)
        var temp = 1 / (a * beta * beta)
        val xll = temp * xlcof * axn
        val aynl = temp * aycof
        val xlt = xl + xll
        val ayn = e * sin(omega) + aynl

        // 开普勒方程（牛顿法）；后面用的是最后一次迭代时算的 sin、cos，和原报告一致
        val capu = positiveMod(xlt - xnode, TWO_PI)
        var epw = capu
        var sinepw = 0.0
        var cosepw = 0.0
        for (i in 0 until KEPLER_ITERATIONS) {
            sinepw = sin(epw)
            cosepw = cos(epw)
            val next = (capu - ayn * cosepw + axn * sinepw - epw) / (1 - axn * cosepw - ayn * sinepw) + epw
            if (abs(next - epw) <= KEPLER_TOLERANCE) break
            epw = next
        }

        // 短周期项之前的量
        val ecose = axn * cosepw + ayn * sinepw
        val esine = axn * sinepw - ayn * cosepw
        val elsq = axn * axn + ayn * ayn
        temp = 1 - elsq
        val pl = a * temp
        if (pl <= 0.0) return null
        val r = a * (1 - ecose)
        val rdot = XKE * sqrt(a) * esine / r
        val rfdot = XKE * sqrt(pl) / r
        val betal = sqrt(temp)
        val temp3 = 1 / (1 + betal)
        val cosu = a / r * (cosepw - axn + ayn * esine * temp3)
        val sinu = a / r * (sinepw - ayn - axn * esine * temp3)
        val u = atan2(sinu, cosu)
        val sin2u = 2 * sinu * cosu
        val cos2u = 2 * cosu * cosu - 1
        val temp1 = CK2 / pl
        val temp2 = temp1 / pl

        // 短周期项
        val rk = r * (1 - 1.5 * temp2 * betal * x3thm1) + 0.5 * temp1 * x1mth2 * cos2u
        val uk = u - 0.25 * temp2 * x7thm1 * sin2u
        val xnodek = xnode + 1.5 * temp2 * cosio * sin2u
        val xinck = xincl + 1.5 * temp2 * cosio * sinio * cos2u
        val rdotk = rdot - xn * temp1 * x1mth2 * sin2u
        val rfdotk = rfdot + xn * temp1 * (x1mth2 * cos2u + 1.5 * x3thm1)

        // 单位方向向量
        val sinuk = sin(uk)
        val cosuk = cos(uk)
        val sinik = sin(xinck)
        val cosik = cos(xinck)
        val sinnok = sin(xnodek)
        val cosnok = cos(xnodek)
        val xmx = -sinnok * cosik
        val xmy = cosnok * cosik
        val ux = xmx * sinuk + cosnok * cosuk
        val uy = xmy * sinuk + sinnok * cosuk
        val uz = sinik * sinuk
        val vx = xmx * cosuk - cosnok * sinuk
        val vy = xmy * cosuk - sinnok * sinuk
        val vz = sinik * cosuk

        val pos = rk * XKMPER
        val vel = XKMPER / SECONDS_PER_MINUTE
        return TemeState(
            x = pos * ux,
            y = pos * uy,
            z = pos * uz,
            vx = (rdotk * ux + rfdotk * vx) * vel,
            vy = (rdotk * uy + rfdotk * vy) * vel,
            vz = (rdotk * uz + rfdotk * vz) * vel,
        )
    }

    companion object {
        /** 近地 / 深空的分界：周期 225 分钟（Spacetrack Report #3 的约定）。 */
        const val MAX_PERIOD_MINUTES = 225.0

        /** 按 [tle] 初始化；周期不短于 [MAX_PERIOD_MINUTES]（要深空摄动，没有实现）或根数本身不合理时返回 null。 */
        fun create(tle: Tle): Sgp4? {
            if (!(tle.meanMotionRevPerDay > 0.0) || !(tle.eccentricity >= 0.0 && tle.eccentricity < 1.0)) return null
            val model = Sgp4(tle)
            if (!(model.periodMinutes > 0.0 && model.periodMinutes < MAX_PERIOD_MINUTES)) return null
            return model
        }

        // WGS-72 常量（Spacetrack Report #3）
        private const val XKE = 0.0743669161
        private const val CK2 = 5.413080e-4
        private const val CK4 = 0.62098875e-6
        private const val XJ3 = -0.253881e-5
        private const val XKMPER = 6378.135
        private const val AE = 1.0
        private const val QOMS2T = 1.88027916e-9
        private const val S = 1.01222928
        private const val TOTHRD = 2.0 / 3.0

        private const val TWO_PI = 2 * PI
        private const val MINUTES_PER_DAY = 1440.0
        private const val SECONDS_PER_MINUTE = 60.0
        private const val ECC_GUARD = 1e-4
        private const val KEPLER_ITERATIONS = 10
        private const val KEPLER_TOLERANCE = 1e-12

        private fun positiveMod(x: Double, m: Double): Double {
            val r = x % m
            return if (r < 0) r + m else r
        }
    }
}
