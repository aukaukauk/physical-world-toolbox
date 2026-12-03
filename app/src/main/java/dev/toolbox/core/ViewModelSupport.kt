package dev.toolbox.core

import androidx.compose.runtime.Composable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.toolbox.ToolboxApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/**
 * 在页面里取本页的 ViewModel，构造时拿到 [AppContainer]。
 * 作用域是当前导航目的地：离开页面时 ViewModel 被清掉。
 *
 * ```
 * val vm = appViewModel { LightMeterViewModel(it.sources) }
 * ```
 */
@Composable
inline fun <reified VM : ViewModel> appViewModel(
    key: String? = null,
    crossinline create: (AppContainer) -> VM,
): VM = viewModel(key = key) {
    create((this[APPLICATION_KEY] as ToolboxApp).container)
}

/**
 * 页面停止收集后，ViewModel 再保持订阅多久。短一点，离开页面后数据源尽快关闭；
 * 又要够长，让首页 → 工具页这种跳转时同一个数据源不必关了再开。
 */
const val SCREEN_STOP_TIMEOUT_MILLIS = 1_000L

/** ViewModel 里把数据源的流转成界面状态的标准写法。 */
fun <T> Flow<T>.stateInScreen(scope: CoroutineScope, initial: T): StateFlow<T> =
    stateIn(scope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), initial)
