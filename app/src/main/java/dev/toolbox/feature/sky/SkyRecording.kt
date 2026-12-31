package dev.toolbox.feature.sky

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.core.tr

/**
 * 天空图录什么：每次卫星状态回调（约每秒一次）记一行摘要，不录每颗卫星。
 * 卫星的整理（多频点合并、C/N0 ≤ 0 的不算可见）和页面一样，用 [SkyMath.visibleSatellites]。
 *
 * 超过 [EMPTY_ROW_AFTER_NANOS] 没有新的卫星状态时，每秒补一行全空的（不知道有几颗，不是 0 颗）。
 * 收到了卫星状态、但一颗也没有时，颗数是 0，C/N0 两格留空。
 */
internal object SkyRecording {
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.GNSS).encode()

    /** 超过这么久没有新的卫星状态，每秒补一行空的（回调约每秒一次，留出余量）。 */
    const val EMPTY_ROW_AFTER_NANOS = 2_000_000_000L

    /** 按星座分的可见数，顺序和列一致（和页面图例的星座一样）。 */
    private val CONSTELLATIONS = listOf(
        Constellation.GPS,
        Constellation.BEIDOU,
        Constellation.GALILEO,
        Constellation.GLONASS,
        Constellation.OTHER,
    )

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("visible", tr("可见卫星数（收到信号的，多频点算一颗）", "Satellites in view (signal received, multi-frequency counts as one)"), tr("颗", "satellites")),
        RecordColumn("used", tr("参与定位的卫星数", "Satellites used in fix"), tr("颗", "satellites")),
        RecordColumn("cn0_mean", tr("可见卫星的平均载噪比 C/N0", "Mean C/N0 of satellites in view"), "dB-Hz"),
        RecordColumn("cn0_max", tr("最强载噪比 C/N0", "Highest C/N0"), "dB-Hz"),
        RecordColumn("gps", tr("GPS 可见数", "GPS in view"), tr("颗", "satellites")),
        RecordColumn("beidou", tr("北斗可见数", "BeiDou in view"), tr("颗", "satellites")),
        RecordColumn("galileo", tr("Galileo 可见数", "Galileo in view"), tr("颗", "satellites")),
        RecordColumn("glonass", tr("GLONASS 可见数", "GLONASS in view"), tr("颗", "satellites")),
        RecordColumn("other", tr("其他星座可见数（QZSS、NavIC、SBAS 等）", "Other constellations in view (QZSS, NavIC, SBAS etc.)"), tr("颗", "satellites")),
        RecordColumn("accuracy_m", tr("水平精度（系统估计，68%；没有新鲜定位时留空）", "Horizontal accuracy (system estimate, 68%; blank without a fresh fix)"), "m"),
    )

    /**
     * 一行：[snapshot] 为 null（没有卫星状态）时整行留空。水平精度只在 [fix] 相对这次快照还新鲜时记
     * （[SkyMath.isFixFresh]，和页面一样）。
     */
    fun fill(snapshot: GnssSnapshot?, fix: LocationFix?, out: DoubleArray) {
        if (snapshot == null) {
            out.fill(Double.NaN)
            return
        }
        val visible = SkyMath.visibleSatellites(snapshot.satellites)
        out[0] = visible.size.toDouble()
        out[1] = SkyMath.usedCount(visible).toDouble()
        out[2] = if (visible.isEmpty()) Double.NaN else visible.sumOf { it.cn0DbHz.toDouble() } / visible.size
        out[3] = visible.maxOfOrNull { it.cn0DbHz.toDouble() } ?: Double.NaN
        val counts = visible.groupingBy { it.constellation }.eachCount()
        CONSTELLATIONS.forEachIndexed { i, c -> out[4 + i] = (counts[c] ?: 0).toDouble() }
        val fresh = fix != null && SkyMath.isFixFresh(fix.timestampNanos, snapshot.timestampNanos)
        out[9] = fix?.accuracyMeters?.takeIf { fresh && it.isFinite() }?.toDouble() ?: Double.NaN
    }

    /** 这一秒要不要补一行空的：从没收到过卫星状态，或者最近一次已经超过 [EMPTY_ROW_AFTER_NANOS]。 */
    fun needsEmptyRow(lastSnapshotNanos: Long?, nowNanos: Long): Boolean =
        lastSnapshotNanos == null || nowNanos - lastSnapshotNanos > EMPTY_ROW_AFTER_NANOS
}
