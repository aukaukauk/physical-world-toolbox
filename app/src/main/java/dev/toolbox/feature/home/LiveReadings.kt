package dev.toolbox.feature.home

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.source.DataSources
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** 读数刷新间隔：传感器每秒约 50 条，界面每秒 4 次足够看清，也不会频繁重组。首页和分类页共用。 */
internal const val LIVE_REFRESH_MILLIS = 250L

/**
 * 不需要权限的三种实时读数（[LiveTile]）怎么从传感器算出来。首页「常用 · 实时读数」和分类页的深色实时卡共用，
 * 和水平仪、指南针用同一套计算（core/measure），卡片上的数字和工具页对得上。
 *
 * 返回的都是冷流：收集时才订阅对应的传感器，停止收集即注销（数据源的共享规则）。
 */
object LiveReadings {

    /** 本机实际能订阅的数据层数据源。 */
    fun present(sources: DataSources): Set<DataSourceId> =
        sources.available.filterTo(mutableSetOf()) { sources.get(it) != null }

    /** 某一格的读数流，先发一个 null；本机没有对应传感器时一直是 null。 */
    fun of(tile: LiveTile, sources: DataSources, present: Set<DataSourceId>): Flow<Float?> = when (tile) {
        LiveTile.LIGHT -> valuesOf(sources, DataSourceId.LIGHT) { it.firstOrNull() }
        LiveTile.LEVEL -> LiveTile.levelSource(present)
            ?.let { id -> valuesOf(sources, id) { TiltMath.fromGravity(it)?.total } }
            ?: flowOf(null)
        LiveTile.COMPASS -> valuesOf(sources, DataSourceId.ROTATION_VECTOR) { HeadingMath.fromRotationVector(it) }
    }

    /** 某个传感器的读数换算成一个数；本机没有这个传感器时一直是 null。 */
    private fun valuesOf(sources: DataSources, id: DataSourceId, transform: (FloatArray) -> Float?): Flow<Float?> {
        val sensor = sources.sensor(id) ?: return flowOf(null)
        return sensor.readings.map { transform(it.values) }.onStart { emit(null) }
    }
}
