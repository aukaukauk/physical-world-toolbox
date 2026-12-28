package dev.toolbox.core.source

import dev.toolbox.core.catalog.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * 每个数据源能不能开着硬件：app 在前台都可以；退到后台、锁屏时，只有正在后台录制的那几个可以，其余的照旧关掉。
 */
class SourceGate(private val foreground: StateFlow<Boolean>, private val scope: CoroutineScope) {

    private val held = MutableStateFlow<Set<SourceKey>>(emptySet())

    /** 后台录制要用的数据源；录完传空集。 */
    fun hold(keys: Set<SourceKey>) {
        held.value = keys
    }

    /** [key] 这个数据源的开关，交给它的共享流（[shareWhileForeground]、[RateSharedFlow]）。 */
    fun of(key: SourceKey): StateFlow<Boolean> =
        combine(foreground, held) { front, keys -> front || key in keys }
            .stateIn(scope, SharingStarted.Eagerly, foreground.value || key in held.value)
}
