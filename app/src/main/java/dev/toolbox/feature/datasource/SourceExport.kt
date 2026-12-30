package dev.toolbox.feature.datasource

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.export.Exports
import dev.toolbox.core.export.exportFileName
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.Recorder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 数据源页的录制器：和工具页的一样，只是时钟换成 `elapsedRealtimeNanos`（传感器、麦克风、电池、Wi-Fi、蜂窝的读数
 * 都带这个时钟的时间戳），追加时传读数自带的时间戳。开始时 `tool = null`，带上数据源的键。
 */
internal fun sourceRecorder(records: () -> RecordStore, scope: CoroutineScope, appScope: CoroutineScope) =
    Recorder(store = records, scope = scope, finishScope = appScope, clock = SystemClock::elapsedRealtimeNanos)

/** 「导出 CSV」的状态。 */
sealed interface SourceExportState {
    data object Idle : SourceExportState

    /** 正在写文件。 */
    data object Working : SourceExportState

    /** 文件写好了，等页面交给系统分享面板（交出去后调 [SourceCsvExporter.onShown]）。 */
    data class Ready(val file: File, val rows: Int) : SourceExportState

    /** 分享面板已经弹出来了：按钮上面短暂写一句导出了什么（最近 10 秒、几行）。 */
    data class Done(val rows: Int) : SourceExportState

    /** 还没有任何读数，没有可导出的。 */
    data object Empty : SourceExportState

    /** 写文件失败，或者没有能接收文件的应用。 */
    data object Failed : SourceExportState
}

/**
 * 数据源页的「导出 CSV」：把最近 10 秒的行（[RecentRows]）写成 CSV（[SourceCsv]），放进缓存目录的 `exports/`
 * （[Exports.newFile]），交给系统分享面板。每个页面的 ViewModel 一份，作用域是 `viewModelScope`。
 *
 * 写文件在 IO 线程上；正在写时再点不重复写。提示（导出了几行、失败、没有读数）几秒后自己消失。
 * 导出不碰录制器，录制中照样可以导出。
 */
class SourceCsvExporter(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutable = MutableStateFlow<SourceExportState>(SourceExportState.Idle)
    val state: StateFlow<SourceExportState> = mutable.asStateFlow()
    private var job: Job? = null

    /**
     * @param name 数据源名（页面标题），做文件名的开头。
     * @param columns 各列，和 [rows] 里的值一一对应（和录制的列一样）。
     * @param rows 要导出的行；空时不写文件，提示没有读数。
     */
    fun export(context: Context, name: String, columns: List<RecordColumn>, rows: List<TimedRow>) {
        if (mutable.value == SourceExportState.Working) return
        job?.cancel()
        if (rows.isEmpty()) {
            notice(SourceExportState.Empty)
            return
        }
        export(context, name, rows.size) { SourceCsv.build(columns, rows) }
    }

    /** 同上，内容由 [csv] 现做（在 IO 线程上），一共 [rows] 行。「导出清单」用。 */
    fun export(context: Context, name: String, rows: Int, csv: () -> String) {
        if (mutable.value == SourceExportState.Working) return
        job?.cancel()
        val appContext = context.applicationContext
        mutable.value = SourceExportState.Working
        job = scope.launch {
            val file = try {
                withContext(io) {
                    val text = csv()
                    val fileName = exportFileName(name, "csv", System.currentTimeMillis())
                    Exports.newFile(appContext, fileName).also { it.writeText(text, Charsets.UTF_8) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "export failed", e)
                null
            }
            if (file == null) notice(SourceExportState.Failed) else mutable.value = SourceExportState.Ready(file, rows)
        }
    }

    /** 分享面板弹出来了。 */
    fun onShown() {
        val ready = mutable.value as? SourceExportState.Ready ?: return
        notice(SourceExportState.Done(ready.rows))
    }

    /** 没有能接收文件的应用（分享面板打不开）。 */
    fun onShareFailed() = notice(SourceExportState.Failed)

    /** 点了提示（或者页面要它消失）。 */
    fun dismiss() {
        val s = mutable.value
        if (s is SourceExportState.Done || s == SourceExportState.Empty || s == SourceExportState.Failed) {
            job?.cancel()
            mutable.value = SourceExportState.Idle
        }
    }

    /** 提示由页面计时消失（[rememberSourceExport]：只在页面看得见时计时，分享面板盖着时不算）。 */
    private fun notice(state: SourceExportState) {
        job?.cancel()
        mutable.value = state
    }

    companion object {
        private const val TAG = "SourceExport"

        /** 提示在页面看得见时显示多久。 */
        const val NOTICE_MILLIS = 5_000L
    }
}

/**
 * 页面这一侧的导出：收集 [exporter] 的状态，文件写好了就交给系统分享面板。返回当前状态，交给底部按钮行画提示。
 *
 * @param chooserTitle 分享面板的标题。
 */
@Composable
internal fun rememberSourceExport(
    exporter: SourceCsvExporter,
    chooserTitle: String = stringResource(R.string.datasource_export_chooser),
): SourceExportState {
    val state by exporter.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(state) {
        val ready = state as? SourceExportState.Ready ?: return@LaunchedEffect
        if (shareCsv(context, ready.file, chooserTitle)) exporter.onShown() else exporter.onShareFailed()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val notice = state is SourceExportState.Done || state == SourceExportState.Empty ||
        state == SourceExportState.Failed
    LaunchedEffect(state, lifecycle) {
        if (!notice) return@LaunchedEffect
        // 只在页面看得见时计时：分享面板盖着页面时不算，回到页面后从头再给几秒
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(SourceCsvExporter.NOTICE_MILLIS)
            exporter.dismiss()
        }
    }
    return state
}

/** 把写好的 CSV 交给系统分享面板。返回面板弹出来了没有。 */
internal fun shareCsv(context: Context, file: File, chooserTitle: String): Boolean = try {
    context.startActivity(Intent.createChooser(Exports.shareIntent(context, file, "text/csv"), chooserTitle))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: IllegalArgumentException) {
    false // FileProvider 不认这个位置
}
