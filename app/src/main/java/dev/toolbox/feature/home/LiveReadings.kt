package dev.toolbox.feature.home

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.LIST_SENSOR_PERIOD_MICROS
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.SensorMath
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.feature.datasource.ReadingSlot
import dev.toolbox.feature.datasource.latestReadings
import dev.toolbox.feature.gmeter.GMeterMath
import kotlinx.coroutines.flow.Flow

/**
 * 不需要权限的实时读数（[LiveTile]）怎么从传感器算出来。首页的三格常用读数和设置里挑读数的那一页共用，
 * 和水平仪、指南针、G 值仪表用同一套计算（core/measure），卡片上的数字和工具页对得上。
 *
 * 返回的都是冷流：收集时才订阅对应的传感器，停止收集即注销（数据源的共享规则）。
 * 这两处一屏有好几个数，按列表页的节奏：传感器按 [LIST_SENSOR_PERIOD_MICROS]（约 15 Hz）订阅（没有工具页同时在看时
 * 就按这个注册），每秒最多发 [LIST_REFRESH_HZ]（10）次；换算在合并之后做，倾角、方向角也每次只算一次。
 * 不平滑：工具页才平滑，这里的数字每秒只换 10 次，本来就不闪。
 */
object LiveReadings {

    /** 本机实际能订阅的数据源。 */
    fun present(sources: DataSources): Set<DataSourceId> =
        candidates(sources.hardware).filterTo(mutableSetOf()) { sources.get(it) != null }

    /** 本机有硬件、读数可能用得上的数据源：数据层的全部，加上没有详情页、不在数据层里的电池。 */
    internal fun candidates(hardware: HardwareInventory): List<DataSourceId> =
        hardware.dataLayer + listOf(DataSourceId.BATTERY).filter { hardware.has(it) }

    /**
     * 几格的读数，还没有读数的不在里面。合起来每秒最多刷新 [LIST_REFRESH_HZ]（10）次：几个传感器错开到来时也不会多刷新。
     * 写成字还和上一份一样的（[HomeFormat.looksSame]）不发，留着上一份的数：手机放着不动时，读数只在末几位上晃。
     */
    fun of(tiles: List<LiveTile>, sources: DataSources, present: Set<DataSourceId>): Flow<Map<LiveTile, Float>> =
        latestReadings(tiles.mapNotNull { slotOf(it, sources, present) }) { tile, old, new -> HomeFormat.looksSame(tile, old, new) }

    /** 某一格读什么；本机没有对应的传感器时为 null。 */
    private fun slotOf(tile: LiveTile, sources: DataSources, present: Set<DataSourceId>): ReadingSlot<LiveTile, *, Float>? = when (tile) {
        LiveTile.LIGHT -> sensorSlot(tile, sources, DataSourceId.LIGHT) { it.firstOrNull() }
        LiveTile.LEVEL -> LiveTile.levelSource(present)?.let { id -> sensorSlot(tile, sources, id) { TiltMath.fromGravity(it)?.total } }
        LiveTile.COMPASS -> sensorSlot(tile, sources, DataSourceId.ROTATION_VECTOR) { HeadingMath.fromRotationVector(it) }
        LiveTile.G_FORCE -> primarySlot(tile, sources, DataSourceId.ACCELEROMETER, GMeterMath::toG)
        LiveTile.PRESSURE -> primarySlot(tile, sources, DataSourceId.PRESSURE)
        LiveTile.MAGNETIC -> primarySlot(tile, sources, DataSourceId.MAGNETIC_FIELD)
        LiveTile.BATTERY_LEVEL -> batterySlot(tile, sources) { it.levelPercent?.toFloat() }
        LiveTile.BATTERY_TEMPERATURE -> batterySlot(tile, sources) { it.temperatureCelsius }
    }

    /** 传感器的主读数，和数据源页上半部分同一个数；[unit] 换成别的单位。 */
    private fun primarySlot(tile: LiveTile, sources: DataSources, id: DataSourceId, unit: (Float) -> Float = { it }) =
        sensorSlot(tile, sources, id) { SensorMath.primaryValue(id, it)?.let(unit) }

    /** 电池的一项。 */
    private fun batterySlot(tile: LiveTile, sources: DataSources, value: (BatteryState) -> Float?): ReadingSlot<LiveTile, *, Float>? =
        sources.battery?.let { battery -> ReadingSlot(tile, battery.states, value) }

    /** 某个传感器的读数换算成一个数。 */
    private fun sensorSlot(
        tile: LiveTile,
        sources: DataSources,
        id: DataSourceId,
        value: (FloatArray) -> Float?,
    ): ReadingSlot<LiveTile, *, Float>? =
        sources.sensor(id)?.let { sensor -> ReadingSlot(tile, sensor.readings(LIST_SENSOR_PERIOD_MICROS)) { value(it.values) } }
}
