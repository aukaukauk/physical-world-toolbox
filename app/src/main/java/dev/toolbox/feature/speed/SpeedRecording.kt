package dev.toolbox.feature.speed

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.core.tr

/**
 * 速度表录什么：每次卫星定位（约每秒一次）记一行；超过 [EMPTY_ROW_AFTER_NANOS] 没有新定位时，每秒记一行
 * 定位各格留空的行（不填 0，也不沿用上一次的定位），曲线上能看出信号断在哪里。
 *
 * 速度固定按 m/s 录，单位写在列上：页面切换显示单位不影响录下的数，录制中照常可以切换。
 * 最高、平均是派生量，不录；「清零」只影响页面上这两格，录制中照常可用。
 * 经纬度也录（速度曲线配上位置才看得出在哪一段），记录只存在本机，分享时会带上位置。
 * 垂直速度来自气压计，和卫星定位无关：没有定位的行里它照常有值，没有气压计时留空。
 */
internal object SpeedRecording {
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.GNSS).encode()

    /** 超过这么久没有新定位，每秒补一行空的定位（GNSS 每秒一次，留出到达延迟的余量）。 */
    const val EMPTY_ROW_AFTER_NANOS = 2_000_000_000L

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("speed_mps", tr("水平速度（卫星定位）", "Horizontal speed (GNSS)"), "m/s"),
        RecordColumn("speed_accuracy_mps", tr("速度精度（系统估计，68%）", "Speed accuracy (system estimate, 68%)"), "m/s"),
        RecordColumn("bearing_deg", tr("运动方向（真北起顺时针）", "Course (clockwise from true north)"), "°"),
        RecordColumn("latitude", tr("纬度（WGS84）", "Latitude (WGS84)"), "°"),
        RecordColumn("longitude", tr("经度（WGS84）", "Longitude (WGS84)"), "°"),
        RecordColumn("accuracy_m", tr("水平位置精度（系统估计，68%）", "Horizontal position accuracy (system estimate, 68%)"), "m"),
        RecordColumn("vertical_mps", tr("垂直速度（气压计，向上为正）", "Vertical speed (barometer, up is positive)"), "m/s"),
    )

    /**
     * 一行：[fix] 为 null（没有定位）时定位的六格留空；定位里系统没给的项（速度、精度、方向）留空。
     * [verticalMps] 为 null 或非有限值时垂直速度一格留空。
     */
    fun fill(fix: GnssLocation?, verticalMps: Double?, out: DoubleArray) {
        out[0] = fix?.speedMetersPerSecond.finiteOrNaN()
        out[1] = fix?.speedAccuracyMetersPerSecond.finiteOrNaN()
        out[2] = fix?.bearingDegrees.finiteOrNaN()
        out[3] = fix?.latitude?.takeIf { it.isFinite() } ?: Double.NaN
        out[4] = fix?.longitude?.takeIf { it.isFinite() } ?: Double.NaN
        out[5] = fix?.accuracyMeters.finiteOrNaN()
        out[6] = verticalMps?.takeIf { it.isFinite() } ?: Double.NaN
    }

    /** 这一秒要不要补一行空的定位：从没收到过定位，或者最近一次定位已经超过 [EMPTY_ROW_AFTER_NANOS]。 */
    fun needsEmptyRow(lastFixNanos: Long?, nowNanos: Long): Boolean =
        lastFixNanos == null || nowNanos - lastFixNanos > EMPTY_ROW_AFTER_NANOS

    private fun Float?.finiteOrNaN(): Double = this?.takeIf { it.isFinite() }?.toDouble() ?: Double.NaN
}
