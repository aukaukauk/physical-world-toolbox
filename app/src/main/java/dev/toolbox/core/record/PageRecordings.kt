package dev.toolbox.core.record

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.toolbox.ToolboxApp
import dev.toolbox.core.AppContainer
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionAction
import dev.toolbox.core.permission.nearbyDevicesNeedLocation
import dev.toolbox.core.permission.rememberPermissionGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** 能录制的页面的 ViewModel，用 [recordingViewModel] 取：离开页面、切到后台、锁屏都接着录。 */
interface RecordingPage {
    val recorder: Recorder

    /** 往录制器里追加行的那条流，要和页面收的是同一个热流。录制中一直有人收着，页面不在时行也不断。 */
    val pipeline: Flow<*>

    /** 除了记录写明的那个数据源，录制还要用到的。 */
    val extraSources: Set<SourceKey> get() = emptySet()

    /** 「已保存」「出错」的提示看过了。 */
    fun dismissRecording() = recorder.dismiss()
}

/**
 * 在录的页面离开之后还留着 ViewModel，录完才清掉；没在录的照旧离开就清。中途回到同一个工具，拿到的是同一个 ViewModel，
 * 时长、停止按钮都接着原来的。
 *
 * [enter]、[leave]、[attach] 只在主线程上调。
 *
 * @param main 主线程的作用域（`Dispatchers.Main.immediate`）。
 * @param scope 收读数用。
 */
class PageRecordings(
    private val live: LiveRecordings,
    private val main: CoroutineScope,
    private val scope: CoroutineScope,
) {
    private class Slot {
        val store = ViewModelStore()
        var pages = 0
        var page: RecordingPage? = null
        var following: Job? = null
        var closing: Job? = null
    }

    private val slots = HashMap<String, Slot>()

    /** 打开一页，返回放它的 ViewModel 的地方。 */
    internal fun enter(key: String): ViewModelStore {
        val slot = slots.getOrPut(key, ::Slot)
        slot.pages++
        slot.closing?.cancel()
        slot.closing = null
        return slot.store
    }

    /** ViewModel 建好了。 */
    internal fun attach(key: String, page: RecordingPage) {
        val slot = slots[key] ?: return
        slot.page = page
        slot.following = scope.launch { follow(page) }
    }

    /** 离开一页。 */
    internal fun leave(key: String) {
        val slot = slots[key] ?: return
        slot.pages--
        if (slot.pages > 0) return
        val recorder = slot.page?.recorder
        if (recorder == null || !recorder.state.value.isActive) {
            clear(key, slot)
        } else {
            slot.closing = main.launch {
                recorder.state.first { !it.isActive }
                clear(key, slot)
            }
        }
    }

    private fun clear(key: String, slot: Slot) {
        slots.remove(key)
        slot.following?.cancel()
        slot.store.clear()
    }

    private suspend fun follow(page: RecordingPage) {
        page.recorder.state.map { it.isActive }.distinctUntilChanged().collectLatest { active ->
            val label = page.recorder.label
            if (!active || label == null) return@collectLatest
            val keys = SourceKeys.decode(label.sourceKey).toSet() + page.extraSources
            val recording = LiveRecording(
                name = label.name,
                startedAtEpochMillis = label.startedAtEpochMillis,
                usesMicrophone = DataSourceId.MICROPHONE.key in keys,
                usesLocation = usesLocation(keys, Build.VERSION.SDK_INT),
                onStop = { page.recorder.stop() },
            )
            live.add(recording, keys)
            try {
                coroutineScope {
                    launch {
                        live.started(recording, page.recorder.state.filterIsInstance<RecorderState.Recording>().first().recordId)
                    }
                    page.pipeline.collect {}
                    awaitCancellation()
                }
            } finally {
                live.remove(recording)
            }
        }
    }

    internal companion object {
        /** 系统当作定位的数据源。 */
        private val LOCATED = listOf(DataSourceId.GNSS, DataSourceId.GNSS_MEASUREMENTS, DataSourceId.CELLULAR)

        /**
         * 录这几个数据源，前台服务要不要报「用到定位」。Android 11 及更早扫描蓝牙也算定位：不报的话，
         * 切到后台以后重新开始的扫描一条广播都收不到，系统也不说。
         */
        fun usesLocation(keys: Set<SourceKey>, sdkInt: Int): Boolean =
            LOCATED.any { it.key in keys } || (DataSourceId.BLUETOOTH.key in keys && nearbyDevicesNeedLocation(sdkInt))
    }
}

/** 一个导航条目占着的那一份：条目没了就交还。 */
@PublishedApi
internal class PageLease(private val pages: PageRecordings, private val key: String) : ViewModel(), ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore = pages.enter(key)

    override fun onCleared() = pages.leave(key)
}

@PublishedApi
internal fun PageRecordings.attached(key: String, page: RecordingPage) = attach(key, page)

/**
 * 和 [dev.toolbox.core.appViewModel] 一样取本页的 ViewModel，另外让它的录制不随页面停：见 [PageRecordings]。
 * 第一次开始录时申请通知权限，不给也照样录。
 */
@Composable
inline fun <reified VM> recordingViewModel(
    key: String? = null,
    crossinline create: (AppContainer) -> VM,
): VM where VM : ViewModel, VM : RecordingPage {
    val container = (LocalContext.current.applicationContext as ToolboxApp).container
    val slot = VM::class.java.name + key?.let { ":$it" }.orEmpty()
    val lease = viewModel(key = "lease:$slot") { PageLease(container.pages, slot) }
    val vm = viewModel(viewModelStoreOwner = lease, key = slot) {
        create(container).also { container.pages.attached(slot, it) }
    }
    NotificationRequest(vm.recorder)
    return vm
}

/** 通知里有时长和「停止」。对话框弹出时已经在录了，不耽误。 */
@PublishedApi
@Composable
internal fun NotificationRequest(recorder: Recorder) {
    val context = LocalContext.current
    val gate = rememberPermissionGate(AppPermission.NOTIFICATIONS)
    LaunchedEffect(recorder, gate) {
        var before = recorder.state.value.isActive
        recorder.state.map { it.isActive }.distinctUntilChanged().collect { active ->
            val begun = active && !before
            before = active
            // 服务启动时通知还不让发，给了权限再挂一次
            if (begun && gate.state.nextAction == PermissionAction.REQUEST && gate.requestAndAwait().isReady) {
                RecordingService.start(context)
            }
        }
    }
}
