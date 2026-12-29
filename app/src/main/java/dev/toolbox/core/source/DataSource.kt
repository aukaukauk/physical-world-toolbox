package dev.toolbox.core.source

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.shareIn

/** 数据源发出的一条读数。时间戳统一用 `SystemClock.elapsedRealtimeNanos()` 的时间基准。 */
interface Reading {
    val timestampNanos: Long
}

/** 系统报告的硬件信息（型号、厂商、量程……）。每种数据源有自己的实现。 */
interface SourceInfo {
    /** 型号或名称，如「Goldfish Light sensor」。 */
    val name: String

    /** 厂商；系统不报告时为空字符串。 */
    val vendor: String
}

/**
 * 一个可订阅的读数流，附带硬件信息。
 *
 * 约定（所有实现都要遵守）：
 * - [readings] 是热流：多个订阅者共享同一次硬件注册（传感器只注册一次，麦克风只开一个 AudioRecord）。
 *   传感器还可以按订阅者要的速度订阅（[SensorSource.readings]），仍然只注册一次，按最快的要求注册；
 *   换快慢时先注册新的、来了读数再注销旧的，读数不断。
 * - 没有订阅者时立即关闭硬件；app 不在前台时也关闭，回到前台且仍有订阅者时自动重新打开。
 * - 新订阅者会先拿到最近一条读数（replay = 1），之后是实时读数。
 * - 需要权限的数据源，在没有权限时不发出任何读数，也不抛异常；页面应先用权限闸门拿到权限再订阅。
 *
 * 读数类型 [R] 由数据源决定：传感器是 [SensorReading]，麦克风是一帧 48 kHz 的采样
 * （[dev.toolbox.core.source.audio.AudioFrame]），GNSS 状态是一组卫星（[dev.toolbox.core.source.gnss.GnssSnapshot]）。
 */
interface DataSource<out R : Reading> {
    /** 这个数据源的键；导航到数据源页用它。 */
    val key: SourceKey

    /** 枚举里有的数据源对应的 id；系统传感器列表里的其余传感器为 null。 */
    val id: DataSourceId? get() = key.builtinId

    val info: SourceInfo
    val readings: Flow<R>
}

/**
 * 把一个「订阅即打开硬件、取消即关闭」的冷流，变成符合 [DataSource] 约定的热流：
 * 多订阅者共享、无订阅者立即停止、不在前台时停止。
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun <R> Flow<R>.shareWhileForeground(
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
): SharedFlow<R> {
    val upstream = this
    return foreground
        .flatMapLatest { inForeground -> if (inForeground) upstream else emptyFlow() }
        .shareIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 0, replayExpirationMillis = 0),
            replay = 1,
        )
}
