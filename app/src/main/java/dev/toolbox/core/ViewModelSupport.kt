package dev.toolbox.core

import androidx.compose.runtime.Composable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.toolbox.ToolboxApp
import dev.toolbox.core.source.SensorThread
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus

/**
 * 在页面里取本页的 ViewModel，构造时拿到 [AppContainer]。
 * 作用域是当前导航目的地：离开页面时 ViewModel 被清掉。
 *
 * ```
 * val vm = appViewModel { LevelViewModel(it.sources) }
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
 * [appViewModel] 的变体：构造时另外拿到本页的 [SavedStateHandle]。页面状态要在进程被回收后恢复时用
 * （例如首页记住离开时的页签）。和导航参数存在同一个 SavedStateHandle 里，键名别和路由参数重名。
 *
 * ```
 * val vm = appViewModelWithSavedState { container, saved -> HomeViewModel(container.catalog, container.sources, saved) }
 * ```
 */
@Composable
inline fun <reified VM : ViewModel> appViewModelWithSavedState(
    key: String? = null,
    crossinline create: (AppContainer, SavedStateHandle) -> VM,
): VM = viewModel(key = key) {
    create((this[APPLICATION_KEY] as ToolboxApp).container, createSavedStateHandle())
}

/**
 * 页面停止收集后，ViewModel 再保持订阅多久。短一点，离开页面后数据源尽快关闭；
 * 又要够长，让首页 → 工具页这种跳转时同一个数据源不必关了再开。
 */
const val SCREEN_STOP_TIMEOUT_MILLIS = 1_000L

/** ViewModel 里把数据源的流转成界面状态的标准写法。 */
fun <T> Flow<T>.stateInScreen(scope: CoroutineScope, initial: T): StateFlow<T> =
    stateIn(scope, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), initial)

/**
 * [stateInScreen] 的变体，给每秒来几十份的读数：在 [on] 上算，和上一份一样的就地丢掉，内容真的变了才叫醒主线程。
 * 手机放着不动时，读数照样一秒来 60 份，主线程不用跟着醒 60 次。
 *
 * @param on 默认是传感器线程，只放几十微秒的计算，见 [SensorThread]；重的传 [kotlinx.coroutines.Dispatchers.Default]。
 */
fun <T> Flow<T>.stateInScreenWhenChanged(
    scope: CoroutineScope,
    initial: T,
    on: CoroutineDispatcher = SensorThread.dispatcher,
): StateFlow<T> = distinctUntilChanged().flowOn(on).stateInScreen(scope, initial)

/**
 * 每次开始收集都先发上次留下的最后一份（第一次没有，发 [now] 或 null），再接着发新的。
 *
 * 页面被盖住、退到后台再回来时，数据源要重新打开才有新读数。先接着写旧的，新的来了再换，不清空闪一下。
 * 留下的那份记在返回的这条流里：要建一次反复用（放在 `flatMapLatest` 外面），同一时刻只有一处收集。
 *
 * @param now 不用等数据源就知道的现状（没开 Wi-Fi 之类），有就先发它。
 */
fun <T> Flow<T>.startingWithLast(now: () -> T? = { null }): Flow<T?> {
    var last: T? = null
    return flow {
        emit(now() ?: last)
        collect {
            last = it
            emit(it)
        }
    }
}

/** 一份高频结果给几路用（图形一路、文字一路）：上游和分发都在 [on] 上（见 [stateInScreenWhenChanged]），不经过主线程。 */
fun <T> Flow<T>.shareInScreen(scope: CoroutineScope, on: CoroutineDispatcher = SensorThread.dispatcher): SharedFlow<T> =
    shareIn(scope + on, SharingStarted.WhileSubscribed(SCREEN_STOP_TIMEOUT_MILLIS), replay = 1)
