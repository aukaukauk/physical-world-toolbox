package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.ClockReference
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.RawConstellation
import dev.toolbox.core.source.gnss.RawState
import dev.toolbox.core.source.gnss.Satellite
import kotlin.math.cos
import kotlin.math.sin

/** 只看一个历元配出来的双频对，没有记忆。 */
internal fun dualPairs(observations: List<GnssObservation>): List<FreqPair> = DualPairer().pairs(observations)

/** 测试用的合成观测量。 */
internal object Fx {
    const val L1_HZ = 1575.42e6
    const val L5_HZ = 1176.45e6
    const val SECOND = 1_000_000_000L

    fun obs(
        type: Int,
        svid: Int,
        hz: Double,
        adr: Double,
        pr: Double? = 2.1e7,
        adrState: Int = RawState.ADR_VALID,
        cn0: Double = 40.0,
        codeType: String? = null,
    ) = GnssObservation(
        constellationType = type,
        svid = svid,
        carrierFrequencyHz = hz,
        cn0DbHz = cn0,
        pseudorangeRateMps = 0.0,
        adrState = adrState,
        adrMeters = adr,
        codeType = codeType,
        pseudorangeMeters = pr,
    )

    fun snapshot(
        nanos: Long,
        observations: List<GnssObservation>,
        serial: Int = 0,
        status: GnssRawStatus = GnssRawStatus.RUNNING,
    ) = GnssMeasurementSnapshot(
        status = status,
        observations = observations,
        agc = emptyList(),
        timestampNanos = nanos,
        reference = if (status == GnssRawStatus.RUNNING) ClockReference(0L, 0.0, 0, serial) else null,
    )

    /** 没有观测量、只报状态的一份（「不支持」「正在开始」）。 */
    fun status(nanos: Long, status: GnssRawStatus) = GnssMeasurementSnapshot(status, emptyList(), emptyList(), nanos)

    private fun constellationOf(type: Int) = when (type) {
        RawConstellation.GPS -> Constellation.GPS
        RawConstellation.GALILEO -> Constellation.GALILEO
        RawConstellation.BEIDOU -> Constellation.BEIDOU
        RawConstellation.GLONASS -> Constellation.GLONASS
        else -> Constellation.OTHER
    }

    fun satellites(nanos: Long, sats: List<SceneSat>) = GnssSnapshot(
        satellites = sats.map {
            Satellite(
                constellation = constellationOf(it.type),
                svid = it.svid,
                cn0DbHz = 40f,
                elevationDegrees = it.direction.elevationDeg.toFloat(),
                azimuthDegrees = it.direction.azimuthDeg.toFloat(),
                usedInFix = true,
                carrierFrequencyHz = L1_HZ.toFloat(),
                constellationType = it.type,
            )
        },
        timestampNanos = nanos,
    )
}

/**
 * 一颗合成卫星：距离 = 2e7 + a t + b t² + c t³（三十几秒里卫星运动的样子），方向固定。
 */
internal data class SceneSat(
    val type: Int,
    val svid: Int,
    val direction: SatDirection,
    val a: Double,
    val b: Double,
    val c: Double,
) {
    val key: Int get() = satelliteKey(type, svid)

    fun range(t: Double): Double = 2e7 + a * t + b * t * t + c * t * t * t
}

/**
 * 位移实验的场景：手机在 0 ≤ t ≤ 4 秒里匀速平移 [d]（东、北、天，米），接收机钟乱跳（所有星共同）。
 * [stepError] 给某颗星的台阶额外加一截（模拟这颗星出错）。
 */
internal class ShiftScene(
    val sats: List<SceneSat>,
    val d: DoubleArray,
    private val stepError: Map<Int, Double> = emptyMap(),
) {
    fun clock(t: Double): Double = 3_000.0 + 150.0 * sin(0.7 * t) + 40.0 * cos(2.3 * t)

    fun adr(sat: SceneSat, t: Double): Double {
        val e = PhaseShift.lineOfSight(sat.direction)
        val frac = (t / PhaseShift.MOVING_SECONDS).coerceIn(0.0, 1.0)
        val step = -(e[0] * d[0] + e[1] * d[1] + e[2] * d[2]) + (stepError[sat.key] ?: 0.0)
        return sat.range(t) + clock(t) + step * frac
    }

    val directions: Map<Int, SatDirection> get() = sats.associate { it.key to it.direction }

    /** 一个历元的观测量：每颗星一条 L1，载波相位有效。 */
    fun observations(t: Double, noise: (SceneSat) -> Double = { 0.0 }, state: (SceneSat) -> Int = { RawState.ADR_VALID }) =
        sats.map { Fx.obs(it.type, it.svid, Fx.L1_HZ, adr(it, t) + noise(it), adrState = state(it)) }

    /** 直接给 [PhaseShift.solve] 的历元：t = −20 … 13 秒，每秒一个。 */
    fun epochs(
        noise: (SceneSat) -> Double = { 0.0 },
        usable: (SceneSat, Double) -> Boolean = { _, _ -> true },
        serial: (Double) -> Int = { 0 },
    ): List<ShiftEpoch> = (-20..13).map { i ->
        val t = i.toDouble()
        ShiftEpoch(t, serial(t), sats.associate { it.key to PhaseObs(adr(it, t) + noise(it), usable(it, t)) })
    }

    companion object {
        /** 七颗星，方向分散。 */
        val SEVEN: List<SceneSat> = listOf(
            SceneSat(RawConstellation.GPS, 12, SatDirection(70.0, 30.0), 120.0, 0.08, 2e-4),
            SceneSat(RawConstellation.GPS, 5, SatDirection(45.0, 120.0), -640.0, 0.11, -1e-4),
            SceneSat(RawConstellation.GALILEO, 11, SatDirection(30.0, 210.0), 410.0, 0.05, 3e-4),
            SceneSat(RawConstellation.GPS, 25, SatDirection(25.0, 300.0), -220.0, 0.09, 1e-4),
            SceneSat(RawConstellation.BEIDOU, 23, SatDirection(50.0, 0.0), 780.0, 0.07, -2e-4),
            SceneSat(RawConstellation.GALILEO, 4, SatDirection(15.0, 80.0), -810.0, 0.12, 1.5e-4),
            SceneSat(RawConstellation.GPS, 19, SatDirection(35.0, 250.0), 330.0, 0.06, -3e-4),
        )
    }
}
