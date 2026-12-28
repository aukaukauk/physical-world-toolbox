package dev.toolbox.core.source

import dev.toolbox.core.catalog.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

/**
 * 每个数据源能不能开着硬件：app 在前台都可以；退到后台、锁屏时，只有正在后台录制的那几个可以，其余的照旧关掉。
 */
class SourceGate(private val foreground: StateFlow<Boolean>, private val scope: CoroutineScope) {

    /** 哪一条录制（随便什么对象）→ 它要用的数据源。 */
    private val held = MutableStateFlow<Map<Any, Set<SourceKey>>>(emptyMap())

    /** [owner] 这条录制要用的数据源；录完传空集。 */
    fun hold(owner: Any, keys: Set<SourceKey>) = held.update { if (keys.isEmpty()) it - owner else it + (owner to keys) }

    /** [key] 这个数据源的开关，交给它的共享流（[shareWhileForeground]、[RateSharedFlow]）。 */
    fun of(key: SourceKey): StateFlow<Boolean> =
        combine(foreground, held) { front, all -> front || key.isHeld(all) }
            .stateIn(scope, SharingStarted.Eagerly, foreground.value || key.isHeld(held.value))

    private fun SourceKey.isHeld(all: Map<Any, Set<SourceKey>>) = all.values.any { this in it }
}
