package dev.toolbox.feature.gmeter

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.RecordColumn

/**
 * G 值仪表录什么：加速度计每来一条读数（约 60 Hz）记一行。
 *
 * 录的是原始读数换成 g（和峰值一样不平滑），不是页面上平滑过、带回差的文字：曲线要看到磕碰的尖峰。
 * 读数含重力，和页面一致。峰值是派生量，不录；「峰值清零」只影响页面上的峰值，不改变录下的数，录制中照常可用。
 */
internal object GMeterRecording {
    val SOURCE_KEY: String = SourceKey.Builtin(DataSourceId.ACCELEROMETER).encode()

    val COLUMNS = listOf(
        RecordColumn("longitudinal_g", "纵向加速度（手机 y 轴，朝顶边为正，含重力）", "g"),
        RecordColumn("lateral_g", "横向加速度（手机 x 轴，向右为正，含重力）", "g"),
        RecordColumn("vertical_g", "垂直加速度（手机 z 轴，垂直屏幕向外为正，含重力）", "g"),
        RecordColumn("total_g", "合成加速度（三轴，含重力）", "g"),
        RecordColumn("saturated", "顶到量程（1 是，0 否；量程未知时留空）", null),
    )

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
