package dev.toolbox.feature.sky

import android.location.GnssStatus
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.Satellite
import dev.toolbox.core.source.location.LocationFix

/**
 * 预览用的一片室外天空：21 颗星，四大星座加两颗 QZSS，伪随机但固定（和原型同一个生成器）。
 * 只给 @Preview 用，不进正式数据流。
 */
internal fun sampleSatellites(): List<Satellite> {
    var seed = 7L
    fun rnd(): Float {
        seed = (seed * 16807) % 2147483647
        return seed / 2147483647f
    }
    val types = listOf(
        Constellation.GPS to GnssStatus.CONSTELLATION_GPS,
        Constellation.BEIDOU to GnssStatus.CONSTELLATION_BEIDOU,
        Constellation.GALILEO to GnssStatus.CONSTELLATION_GALILEO,
        Constellation.GLONASS to GnssStatus.CONSTELLATION_GLONASS,
        Constellation.OTHER to GnssStatus.CONSTELLATION_QZSS,
    )
    val plan = intArrayOf(0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 4)
    return plan.mapIndexed { i, t ->
        val el = 8 + rnd() * 78
        val cn = 16 + rnd() * 14 + el * 0.22f
        val (constellation, type) = types[t]
        Satellite(
            constellation = constellation,
            svid = 3 + i * 2,
            cn0DbHz = cn,
            elevationDegrees = el,
            azimuthDegrees = rnd() * 360,
            usedInFix = cn > 27,
            carrierFrequencyHz = 1_575_420_000f,
            constellationType = type,
        )
    }
}

internal fun sampleSkyState(): SkyViewUiState = buildSkyState(
    snapshot = GnssSnapshot(sampleSatellites(), timestampNanos = 10_000_000_000L),
    fix = LocationFix(
        latitude = 31.23, longitude = 121.47, altitudeMeters = 12.0, accuracyMeters = 3.2f,
        provider = "gps", timeMillis = 0L, timestampNanos = 9_500_000_000L,
    ),
    recordHint = false,
)
