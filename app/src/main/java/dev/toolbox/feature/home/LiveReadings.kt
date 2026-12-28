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
import dev.toolbox.core.source.perFrame
import dev.toolbox.feature.gmeter.GMeterMath
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * 不需要权限的实时读数（[LiveTile]）怎么从传感器算出来。首页的三格常用读数、设置里挑读数的那一页和分类页的深色实时卡共用，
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

    /** 某一格的读数流，先发一个 null；本机没有对应传感器时一直是 null。 */
    fun of(tile: LiveTile, sources: DataSources, present: Set<DataSourceId>): Flow<Float?> = when (tile) {
        LiveTile.LIGHT -> valuesOf(sources, DataSourceId.LIGHT) { it.firstOrNull() }
        LiveTile.LEVEL -> LiveTile.levelSource(present)
            ?.let { id -> valuesOf(sources, id) { TiltMath.fromGravity(it)?.total } }
            ?: flowOf(null)
        LiveTile.COMPASS -> valuesOf(sources, DataSourceId.ROTATION_VECTOR) { HeadingMath.fromRotationVector(it) }
        LiveTile.G_FORCE -> primaryOf(sources, DataSourceId.ACCELEROMETER).map { it?.let(GMeterMath::toG) }
        LiveTile.PRESSURE -> primaryOf(sources, DataSourceId.PRESSURE)
        LiveTile.MAGNETIC -> primaryOf(sources, DataSourceId.MAGNETIC_FIELD)
        LiveTile.BATTERY_LEVEL -> batteryOf(sources) { it.levelPercent?.toFloat() }
        LiveTile.BATTERY_TEMPERATURE -> batteryOf(sources) { it.temperatureCelsius }
    }

    /** 几格一起的读数，合起来每秒最多刷新 [LIST_REFRESH_HZ]（10）次：几个传感器错开到来时也不会多刷新。 */
    fun of(tiles: List<LiveTile>, sources: DataSources, present: Set<DataSourceId>): Flow<Map<LiveTile, Float>> {
        if (tiles.isEmpty()) return flowOf(emptyMap())
        val flows = tiles.map { tile -> of(tile, sources, present).map { tile to it } }
        return combine(flows) { pairs ->
            buildMap { pairs.forEach { (tile, v) -> if (v != null) put(tile, v) } }
        }.perFrame(maxHz = LIST_REFRESH_HZ)
    }

    /** 传感器的主读数，和数据源页上半部分同一个数。 */
    private fun primaryOf(sources: DataSources, id: DataSourceId): Flow<Float?> =
        valuesOf(sources, id) { SensorMath.primaryValue(id, it) }

    /** 电池的一项。广播来了才变，不用再限节奏。 */
    private fun batteryOf(sources: DataSources, value: (BatteryState) -> Float?): Flow<Float?> {
        val battery = sources.battery ?: return flowOf(null)
        return battery.readings.map { value(it.state) }.distinctUntilChanged().onStart { emit(null) }
    }

    /** 某个传感器的读数换算成一个数；本机没有这个传感器时一直是 null。 */
    private fun valuesOf(sources: DataSources, id: DataSourceId, transform: (FloatArray) -> Float?): Flow<Float?> {
        val sensor = sources.sensor(id) ?: return flowOf(null)
        return sensor.readings(LIST_SENSOR_PERIOD_MICROS)
            .perFrame(maxHz = LIST_REFRESH_HZ)
            .map { transform(it.values) }
            .onStart { emit(null) }
    }
}
