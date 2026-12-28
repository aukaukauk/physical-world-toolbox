package dev.toolbox.feature.records

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.record.LiveRecordings
import dev.toolbox.core.record.RecordMeta
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.core.record.RecordStore
import dev.toolbox.core.record.attachmentShareIntent
import dev.toolbox.core.record.copyAttachmentTo
import dev.toolbox.core.record.copyTo
import dev.toolbox.core.record.shareIntent
import dev.toolbox.core.record.status
import dev.toolbox.core.record.suggestedAttachmentName
import dev.toolbox.core.record.suggestedFileName
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 详情页里这条记录在不在。 */
sealed interface DetailMeta {
    data object Loading : DetailMeta

    /** 找不到（被删了，或存储读不了）。 */
    data object Missing : DetailMeta

    data class Present(val meta: RecordMeta) : DetailMeta
}

/** 曲线预览。 */
sealed interface PreviewState {
    /** 还不知道这条记录（正在读元数据）。 */
    data object Idle : PreviewState

    /** 正在录制：结束后再读。 */
    data object Waiting : PreviewState

    data object Loading : PreviewState

    data class Ready(val preview: RecordPreview) : PreviewState

    data object Failed : PreviewState
}

/** 操作之后的一句提示，几秒后消失。 */
enum class DetailMessage { SAVED, SAVE_FAILED, SHARE_FAILED, RENAME_FAILED, DELETE_FAILED }

/**
 * 记录详情页。元数据跟着 [RecordStore.records] 变（改名、录制中的进度）；曲线在 IO 线程上流式读 CSV 降采样
 * （[CsvPreviewReader]），文件多大都不会一次读进内存，页面离开时停下。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordDetailViewModel(
    private val recordId: String,
    store: () -> RecordStore,
    private val hardware: HardwareInventory? = null,
    private val live: LiveRecordings? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    /** 数据源录的记录：这台手机上有没有这个数据源（有才给「打开…」按钮）。不知道硬件时当作没有。 */
    fun sourceAvailable(key: SourceKey): Boolean = hardware?.let { RecordOrigins.sourceAvailable(key, it) } == true

    /** 这一条正在录：底部是「停止」。 */
    val stoppable: StateFlow<Boolean> = (live?.state?.map { all -> all.any { it.recordId == recordId } } ?: flowOf(false)).stateInScreen(viewModelScope, false)

    fun stop() {
        live?.stop(recordId)
    }

    private val loaded = MutableStateFlow<RecordStore?>(null)
    private val storeFailed = MutableStateFlow(false)
    private val deleted = MutableStateFlow(false)
    private val messages = MutableStateFlow<DetailMessage?>(null)

    /** 删掉了：页面收到后返回。 */
    val isDeleted: StateFlow<Boolean> = deleted.asStateFlow()

    val message: StateFlow<DetailMessage?> = messages.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                loaded.value = withContext(io) { store() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                storeFailed.value = true
            }
        }
    }

    // 删掉以后存储的清单里没有这一条了，页面这时正在返回：继续显示删之前的样子，不闪一下「找不到」
    private var lastPresent: DetailMeta.Present? = null

    val meta: StateFlow<DetailMeta> = combine(
        loaded.flatMapLatest { it?.records ?: flowOf(null) },
        storeFailed,
        deleted,
    ) { list, failed, gone ->
        val found = list?.firstOrNull { it.id == recordId }
        when {
            found != null -> DetailMeta.Present(found).also { lastPresent = it }
            gone -> lastPresent ?: DetailMeta.Missing
            failed -> DetailMeta.Missing
            list == null -> DetailMeta.Loading
            else -> DetailMeta.Missing
        }
    }.stateInScreen(viewModelScope, DetailMeta.Loading)

    /** 上次读出来的曲线，前面是读的时候文件的状态和大小。 */
    private var curveRead: Pair<Pair<RecordStatus, Long>, RecordPreview>? = null

    val preview: StateFlow<PreviewState> = combine(meta, loaded.filterNotNull()) { m, s -> (m as? DetailMeta.Present)?.meta to s }
        // 只有这几样变了才重读：改名不重读；录制中的进度不读（等结束）
        .distinctUntilChanged { a, b ->
            a.first?.id == b.first?.id && a.first?.status == b.first?.status && a.first?.fileBytes == b.first?.fileBytes
        }
        .transformLatest { (m, s) ->
            when {
                m == null -> emit(PreviewState.Idle)
                m.status == RecordStatus.RECORDING -> emit(PreviewState.Waiting)
                else -> {
                    val version = m.status to m.fileBytes
                    // 切到别的应用、分享完再回来时会重新订阅：文件没变就用上次读出来的，不把几十兆的 CSV 从头再读一遍，
                    // 正在横屏放大看的那一段也还在
                    curveRead?.takeIf { it.first == version }?.let {
                        emit(PreviewState.Ready(it.second))
                        return@transformLatest
                    }
                    emit(PreviewState.Loading)
                    val result = try {
                        withContext(io) {
                            val file = s.csvFile(m.id)
                            CsvPreviewReader.read(file, m.columns) { ensureActive() }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (result != null) curveRead = version to result
                    emit(result?.let { PreviewState.Ready(it) } ?: PreviewState.Failed)
                }
            }
        }
        .stateInScreen(viewModelScope, PreviewState.Idle)

    fun rename(input: String) {
        val title = RecordDetails.cleanTitle(input) ?: return
        val s = loaded.value ?: return
        viewModelScope.launch {
            val ok = runCatching { withContext(io) { s.rename(recordId, title) } }.isSuccess
            if (!ok) show(DetailMessage.RENAME_FAILED)
        }
    }

    fun delete() {
        val s = loaded.value ?: return
        viewModelScope.launch {
            val ok = runCatching { withContext(io) { s.delete(recordId) } }.isSuccess
            if (ok) deleted.value = true else show(DetailMessage.DELETE_FAILED)
        }
    }

    /** 「保存到…」的建议文件名；还没读到存储或记录没了时为 null。 */
    fun suggestedFileName(): String? = runCatching { loaded.value?.suggestedFileName(recordId) }.getOrNull()

    /** 分享 CSV 的 Intent（系统分享面板用 `Intent.createChooser` 包一层）。 */
    fun shareIntent(context: Context): Intent? = runCatching { loaded.value?.shareIntent(context, recordId) }.getOrNull()

    fun onShareFailed() = show(DetailMessage.SHARE_FAILED)

    /** 文档选择器选好了位置：在 IO 线程上复制过去。 */
    fun saveTo(resolver: ContentResolver, target: Uri) {
        val s = loaded.value ?: return
        viewModelScope.launch {
            val ok = runCatching { withContext(io) { s.copyTo(resolver, recordId, target) } }.isSuccess
            show(if (ok) DetailMessage.SAVED else DetailMessage.SAVE_FAILED)
        }
    }

    /** 附件「保存到…」的建议文件名（和 CSV 同一个「标题_日期时间」，后缀用附件的）；没有附件时为 null。 */
    fun suggestedAttachmentName(): String? = runCatching { loaded.value?.suggestedAttachmentName(recordId) }.getOrNull()

    /** 分享附件的 Intent；没有附件、读不到时为 null。 */
    fun shareAttachmentIntent(context: Context): Intent? =
        runCatching { loaded.value?.attachmentShareIntent(context, recordId) }.getOrNull()

    /** 附件：文档选择器选好了位置，在 IO 线程上复制过去。 */
    fun saveAttachmentTo(resolver: ContentResolver, target: Uri) {
        val s = loaded.value ?: return
        viewModelScope.launch {
            val ok = runCatching { withContext(io) { s.copyAttachmentTo(resolver, recordId, target) } }.isSuccess
            show(if (ok) DetailMessage.SAVED else DetailMessage.SAVE_FAILED)
        }
    }

    private var messageJob: kotlinx.coroutines.Job? = null

    private fun show(m: DetailMessage) {
        messageJob?.cancel()
        messages.value = m
        messageJob = viewModelScope.launch {
            delay(MESSAGE_MILLIS)
            messages.value = null
        }
    }

    private companion object {
        const val MESSAGE_MILLIS = 4_000L
    }
}
