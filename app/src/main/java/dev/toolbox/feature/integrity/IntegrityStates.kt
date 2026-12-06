package dev.toolbox.feature.integrity

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf

/**
 * 「信号环境」卡的状态流。[active] 为 true 时换上一个新的 [IntegrityMonitor]，把 [events] 逐条喂给它；
 * [reset] 每变一次（点「重新记录正常值」）也换一个新的：开始时刻取那一刻，共享流重放的旧读数早于它，都丢掉，
 * 正常值从头记。重置换上的那个一开始就说「记录中」，不先闪一下「还没有卫星数据」。
 *
 * 不碰 android.*：时钟由 [nanos]（开机时钟）和 [wallMillis]（系统墙上时钟）给，单元测试覆盖。
 *
 * @param rawSupported 本机有原始观测量数据源。
 * @param events 三路输入合成的事件流，每换一个监视器重新订一次。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun integrityStates(
    active: Flow<Boolean>,
    reset: Flow<Int>,
    rawSupported: Boolean,
    nanos: () -> Long,
    wallMillis: () -> Long,
    events: () -> Flow<IntegrityEvent>,
): Flow<IntegrityUiState> = flow {
    // 上一次换监视器时的重置次数：只有它变了才算重置，离开页面再回来是从头开始
    var lastReset: Int? = null
    emitAll(
        combine(active, reset) { on, count -> on to count }.flatMapLatest { (on, count) ->
            val restarted = lastReset != null && count != lastReset
            lastReset = count
            if (!on) {
                flowOf(IntegrityUiState())
            } else {
                flow {
                    val monitor = IntegrityMonitor(startNanos = nanos(), rawSupported = rawSupported, restarted = restarted)
                    emit(monitor.state())
                    events().collect { event ->
                        emit(monitor.accept(event, wallMillis = wallMillis(), nowNanos = nanos()))
                    }
                }
            }
        },
    )
}
