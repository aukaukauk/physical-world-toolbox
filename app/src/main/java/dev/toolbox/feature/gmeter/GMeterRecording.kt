package dev.toolbox.feature.gmeter

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.tr

/**
 * G 值仪表录什么：加速度计的读数，每秒最多 100 行。
 *
 * 录的是原始读数换成 g（不平滑），不是页面上平滑过、带回差的文字：曲线要看到磕碰的尖峰。
 * 读数含重力，和页面一致。
 */
internal object GMeterRecording {
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.ACCELEROMETER).encode()

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("longitudinal_g", tr("纵向加速度（手机 y 轴，朝顶边为正，含重力）", "Longitudinal acceleration (phone y axis, toward the top edge is positive, gravity included)"), "g"),
        RecordColumn("lateral_g", tr("横向加速度（手机 x 轴，向右为正，含重力）", "Lateral acceleration (phone x axis, right is positive, gravity included)"), "g"),
        RecordColumn("vertical_g", tr("垂直加速度（手机 z 轴，垂直屏幕向外为正，含重力）", "Vertical acceleration (phone z axis, out of the screen is positive, gravity included)"), "g"),
        RecordColumn("total_g", tr("合成加速度（三轴，含重力）", "Total acceleration (three axes, gravity included)"), "g"),
        RecordColumn("saturated", tr("顶到量程（1 是，0 否；量程未知时留空）", "At range limit (1 yes, 0 no; blank if the range is unknown)"), null),
    )

    /** 合成加速度在第几列。 */
    const val TOTAL = 3

    /**
     * 一条加速度计读数（m/s²）→ 一行，写进 [out]（长度 = [COLUMNS] 的列数）。
     * 分量不足三个或含非有限值时整行是 NaN（CSV 里留空）；量程未知（≤ 0）时「顶到量程」一格留空。
     */
    fun fill(values: FloatArray, maximumRange: Float, out: DoubleArray) {
        val g = GMeterMath.axesInG(values)
        if (g == null) {
            out.fill(Double.NaN)
            return
        }
        out[0] = g.y.toDouble()
        out[1] = g.x.toDouble()
        out[2] = g.z.toDouble()
        out[3] = g.total.toDouble()
        out[4] = when {
            maximumRange <= 0f || !maximumRange.isFinite() -> Double.NaN
            GMeterMath.isSaturated(values, maximumRange) -> 1.0
            else -> 0.0
        }
    }
}
