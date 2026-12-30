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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 详情页里这条记录在不在。 */
sealed interface DetailMeta {
    data object Loading : DetailMeta

    /** 找不到（被删了，或存储读不了）。 */
    data object Missing : DetailMeta

    /** @property seenAtMillis 读到它的时刻（系统时间）：正在录的按它算录了多久。 */
    data class Present(val meta: RecordMeta, val seenAtMillis: Long = System.currentTimeMillis()) : DetailMeta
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

/** 操作之后的一句提示，几秒后消失。[SAVING] 是文件大、一时存不完时的，存完换成结果。 */
enum class DetailMessage { SAVING, SAVED, SAVE_FAILED, ATTACHMENT_SAVE_FAILED, SHARE_FAILED, RENAME_FAILED, DELETE_FAILED }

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
    private val now: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    /** 是不是变了才报的数据源：曲线上隔很久没有新读数的地方画平。 */
    fun reportsOnChange(key: SourceKey): Boolean = RecordChart.reportsOnChange(key, hardware?.sensorEntry(key))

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

    /** 等着说的结果，第一句正写在页面上，看够了再说下一句。 */
    private val notices = MutableStateFlow(emptyList<Notice>())

    /** 存了一会儿还没存完的有几个。 */
    private val slowSaves = MutableStateFlow(0)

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
        viewModelScope.launch {
            notices.map { it.firstOrNull() }.distinctUntilChanged().collectLatest { notice ->
                // 没有结果要说：还有没存完的就写着正在存
                if (notice == null) slowSaves.collect { messages.value = if (it > 0) DetailMessage.SAVING else null }
                messages.value = notice.text
                // 页面看得见的时候才计时：存大文件时锁了屏、切走了，回来还看得到结果
                messages.subscriptionCount.map { it > 0 }.distinctUntilChanged().mapLatest { seen ->
                    if (seen) delay(MESSAGE_MILLIS)
                    seen
                }.first { it }
                notices.update { it - notice }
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
            found != null -> DetailMeta.Present(found, now()).also { lastPresent = it }
            gone -> lastPresent ?: DetailMeta.Missing
            failed -> DetailMeta.Missing
            list == null -> DetailMeta.Loading
            else -> DetailMeta.Missing
        }
    }.distinctUntilChangedBy {
        // 别的还在录时，清单每秒都换新：这一条没变就不往下传，页面不用跟着重算。
        // 切走再回来会重新算一次，过了夜「今天」要变成「昨天」
        if (it is DetailMeta.Present) it.meta else it
    }.transformLatest { current ->
        emit(current)
        // 正在录的每秒再来一次，时长接着走：隔一分钟记一次的，元数据很久才变
        while (current is DetailMeta.Present && current.meta.status == RecordStatus.RECORDING) {
            delay(1_000)
            emit(DetailMeta.Present(current.meta, now()))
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
                    // 切到别的应用、分享完再回来时会重新订阅：文件没变就用上次读出来的，不把整个 CSV 从头再读一遍，
                    // 正在横屏放大看的那一段也还在
                    curveRead?.takeIf { it.first == version }?.let {
                        emit(PreviewState.Ready(it.second))
                        return@transformLatest
                    }
                    emit(PreviewState.Loading)
                    val result = try {
                        withContext(io) { RecentPreview.read(s.csvFile(m.id), m) }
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
            if (!ok) say(DetailMessage.RENAME_FAILED)
        }
    }

    fun delete() {
        val s = loaded.value ?: return
        viewModelScope.launch {
            val ok = runCatching { withContext(io) { s.delete(recordId) } }.isSuccess
            if (ok) {
                RecentPreview.forget(recordId)
                deleted.value = true
            } else say(DetailMessage.DELETE_FAILED)
        }
    }

    /** 「保存到…」的建议文件名；还没读到存储或记录没了时为 null。 */
    fun suggestedFileName(): String? = runCatching { loaded.value?.suggestedFileName(recordId) }.getOrNull()

    /** 分享 CSV 的 Intent（系统分享面板用 `Intent.createChooser` 包一层）。 */
    fun shareIntent(context: Context): Intent? = runCatching { loaded.value?.shareIntent(context, recordId) }.getOrNull()

    fun onShareFailed() = say(DetailMessage.SHARE_FAILED)

    /** 文档选择器选好了位置：在 IO 线程上复制过去。 */
    fun saveTo(resolver: ContentResolver, target: Uri) = save { it.copyTo(resolver, recordId, target) }

    /** 附件「保存到…」的建议文件名（和 CSV 同一个「标题_日期时间」，后缀用附件的）；没有附件时为 null。 */
    fun suggestedAttachmentName(): String? = runCatching { loaded.value?.suggestedAttachmentName(recordId) }.getOrNull()

    /** 分享附件的 Intent；没有附件、读不到时为 null。 */
    fun shareAttachmentIntent(context: Context): Intent? =
        runCatching { loaded.value?.attachmentShareIntent(context, recordId) }.getOrNull()

    /** 附件：文档选择器选好了位置，在 IO 线程上复制过去。 */
    fun saveAttachmentTo(resolver: ContentResolver, target: Uri) =
        save(DetailMessage.ATTACHMENT_SAVE_FAILED) { it.copyAttachmentTo(resolver, recordId, target) }

    /** @param failure 没存成时说哪句。CSV 和附件可以一起存，也靠它分出是哪一个。 */
    internal fun save(failure: DetailMessage = DetailMessage.SAVE_FAILED, copy: suspend (RecordStore) -> Unit) {
        viewModelScope.launch {
            // 大文件要复制好几秒：先说一声正在存。很快就存完的不闪这一下
            var slow = false
            val timer = launch {
                delay(SAVING_AFTER_MILLIS)
                slow = true
                slowSaves.value++
                notices.update { it.notHiddenBy(failure) }
            }
            // 选位置的时候应用可能被系统收走过，回来时存储还没打开：等它
            val s = combine(loaded, storeFailed) { s, failed -> s to failed }.first { (s, failed) -> s != null || failed }.first
            val ok = s != null && runCatching { withContext(io) { copy(s) } }.isSuccess
            timer.cancel()
            say(if (ok) DetailMessage.SAVED else failure, about = failure)
            if (slow) slowSaves.value--
        }
    }

    /** 要说的一句结果。[about] 是哪件事，用它没成时的那句代表。 */
    private class Notice(val text: DetailMessage, val about: DetailMessage)

    private fun say(text: DetailMessage, about: DetailMessage = text) = notices.update { it.notHiddenBy(about) + Notice(text, about) }

    /** [about] 这件事有了新进展，前面的还留哪些：另一个文件没存成的那句要让人看够，别的都换掉。 */
    private fun List<Notice>.notHiddenBy(about: DetailMessage): List<Notice> =
        filter { it.about != about && (it.text == DetailMessage.SAVE_FAILED || it.text == DetailMessage.ATTACHMENT_SAVE_FAILED) }

    private companion object {
        const val MESSAGE_MILLIS = 4_000L
        const val SAVING_AFTER_MILLIS = 500L
    }
}
