package dev.toolbox.core.source

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update

/**
 * 每个订阅者各要一个采样间隔、硬件只开一份的热流：按所有订阅者里最快（间隔最短）的那个打开硬件。
 *
 * - 订阅者用 [at] 订阅，说明自己要多快的读数。收到的读数可能比要的快（别人要得更快），不会更慢。
 * - 最快的要求变了（工具页关了、只剩列表页；或者列表页上又打开了详情页），按新间隔重新打开硬件：
 *   先关旧的、再开新的，共享的流不中断，订阅者照常收，replay 的最近一条也还在。
 * - 其余约定和 [shareWhileForeground] 一样：没有订阅者立即关闭，不在前台关闭，新订阅者先拿到最近一条。
 *
 * 纯 Kotlin，不碰 Android：[open] 在测试里换成假的。
 *
 * @param open 按给定间隔（微秒）打开硬件的冷流：订阅时注册、取消时注销。
 * @param onStop 所有订阅者都走了、或者 app 退到后台、硬件关掉之后调用（换间隔时不调用）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RateSharedFlow<T>(
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
    onStop: () -> Unit = {},
    open: (periodMicros: Int) -> Flow<T>,
) {
    /** 当前每个订阅者要的间隔（可以重复）。 */
    private val requests = MutableStateFlow<List<Int>>(emptyList())

    /** 现在应该按多快打开硬件：所有要求里最短的间隔；没人要时为 null。 */
    val fastestPeriodMicros: Flow<Int?> = requests.map { it.minOrNull() }.distinctUntilChanged()

    private val shared: SharedFlow<T> = fastestPeriodMicros
        .flatMapLatest { period -> if (period == null) emptyFlow() else open(period) }
        .onCompletion { onStop() }
        .shareWhileForeground(foreground, scope)

    /** 按 [periodMicros]（微秒）订阅：收集期间算一个要求，取消后撤掉。 */
    fun at(periodMicros: Int): Flow<T> {
        require(periodMicros >= 0) { "采样间隔不能为负" }
        return flow {
            // 先登记再订阅：共享流启动时就按包括自己在内的最快要求打开硬件，不会先按慢的开一下
            requests.update { it + periodMicros }
            try {
                emitAll(shared)
            } finally {
                requests.update { it - periodMicros }
            }
        }
    }
}
