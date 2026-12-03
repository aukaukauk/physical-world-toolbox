package dev.toolbox.core.source.gnss

import android.content.Context
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.source.DataSource
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.SourceInfo
import dev.toolbox.core.source.shareWhileForeground
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** 星座。天空图的形状按它画；QZSS、NavIC、SBAS 等归为 [OTHER]。 */
enum class Constellation { GPS, BEIDOU, GALILEO, GLONASS, OTHER }

/** 一颗卫星在某一时刻的状态（来自 `GnssStatus`）。 */
data class Satellite(
    val constellation: Constellation,
    val svid: Int,
    /** 载噪比 C/N0，dB-Hz。 */
    val cn0DbHz: Float,
    val elevationDegrees: Float,
    val azimuthDegrees: Float,
    val usedInFix: Boolean,
    /** 载波频率（Hz），用来区分 L1 / L5；系统不报告时为 null。 */
    val carrierFrequencyHz: Float?,
)

/** 一次 `GnssStatus` 回调：当前可见的全部卫星。 */
data class GnssSnapshot(
    val satellites: List<Satellite>,
    override val timestampNanos: Long,
) : Reading

data class GnssInfo(
    override val name: String,
    override val vendor: String,
    /** `LocationManager.gnssYearOfHardware`；不报告为 null。 */
    val yearOfHardware: Int?,
) : SourceInfo

/**
 * GNSS 状态数据源（卫星列表）。**v0.0.1 第 2 步只留了接口位置，还没有实现**：[readings] 不发出任何数据。
 *
 * 实现要点：`LocationManager.registerGnssStatusCallback(executor, callback)`，回调里把 `GnssStatus`
 * 转成 [GnssSnapshot]；必须同时订阅一次 GPS 定位（[dev.toolbox.core.source.location.LocationSource.gnssFixes]
 * 或自己 requestLocationUpdates），否则很多机型不开 GNSS 引擎、收不到卫星。需要精确位置权限；
 * 没有权限时 `close()` 而不是抛异常。最后 `.shareWhileForeground(foreground, scope)`。
 *
 * 这个文件归做卫星天空图的人所有。
 */
class GnssStatusSource(
    @Suppress("unused") private val context: Context,
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
) : DataSource<GnssSnapshot> {
    override val id = DataSourceId.GNSS

    override val info: GnssInfo = GnssInfo(name = "", vendor = "", yearOfHardware = null)

    // TODO(卫星天空图)：换成真正的 GnssStatus 回调
    override val readings: SharedFlow<GnssSnapshot> =
        emptyFlow<GnssSnapshot>().shareWhileForeground(foreground, scope)
}
