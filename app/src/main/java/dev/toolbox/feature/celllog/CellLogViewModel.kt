package dev.toolbox.feature.celllog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.export.exportFileName
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.core.stateInScreen
import java.io.File
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 基站收集簿。只在这一页开着、权限就绪、没有暂停时收：订阅各卡的小区信息（约 3 秒一份）和卫星定位，
 * 卫星定位 [GNSS_STALE_NANOS] 没有新结果时每 [APPROXIMATE_POLL_MILLIS] 问一次大致位置兜底。
 * 收集簿变了以后 [SAVE_DELAY_MILLIS] 合并写一次盘；暂停、退到后台、离开页面时立即写。
 *
 * 构造参数都是流和函数，JVM 上能测。
 *
 * @param simCells 各卡的小区信息；本机没有蜂窝模块时为 null。
 * @param fixes 卫星定位结果。
 * @param approximate 问一次大致位置；拿不到返回 null。
 * @param finishScope 离开页面后还要做完的写盘用它（那时 `viewModelScope` 已经取消）。
 * @param wallClock 墙上时间（毫秒）。
 * @param clockNanos 和读数时间戳同一基准的单调时钟（`elapsedRealtimeNanos`）。
 * @param compute 收进小区、拼界面状态在这个调度器上做（收集簿可能有几千条）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CellLogViewModel(
    private val simCells: Flow<SimCellsSnapshot>?,
    private val fixes: Flow<LocationFix>,
    private val approximate: suspend () -> LocationFix?,
    private val store: CellLogStore,
    private val io: CoroutineDispatcher,
    private val finishScope: CoroutineScope,
    private val wallClock: () -> Long,
    private val clockNanos: () -> Long,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val permissionReady = MutableStateFlow(false)
    private val session = MutableStateFlow(CellLogSession())
    private val controls = MutableStateFlow(CellLogControls())

    /** 有还没写盘的改动。 */
    private val dirty = AtomicBoolean(false)

    /** 已经排了一次延迟写盘。 */
    private val saveScheduled = AtomicBoolean(false)
    private val saveLock = Mutex()

    // 下面几个 Job 只在主线程读写
    private var clearJob: Job? = null
    private var deleteJob: Job? = null
    private var exportJob: Job? = null
    private var exportNoticeJob: Job? = null

    private val exportFiles = Channel<File>(Channel.BUFFERED)

    /** 写好的 CSV 文件，页面收到后交给系统分享面板。 */
    val exports: Flow<File> = exportFiles.receiveAsFlow()

    init {
        viewModelScope.launch {
            val result = try {
                withContext(io) { store.load() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                LoadResult.Unreadable
            }
            session.update { s ->
                when (result) {
                    is LoadResult.Loaded -> s.copy(phase = LoadPhase.READY, book = result.book)
                    LoadResult.TooNew -> s.copy(phase = LoadPhase.TOO_NEW)
                    LoadResult.Unreadable -> s.copy(phase = LoadPhase.UNREADABLE)
                }
            }
        }
    }

    /** 精确位置权限和定位开关都到位了。 */
    fun setActive(ready: Boolean) {
        permissionReady.value = ready
    }

    /** 暂停 / 继续收集。暂停时立即写盘。 */
    fun toggleCollecting() {
        controls.update { it.copy(collecting = !it.collecting) }
        if (!controls.value.collecting) viewModelScope.launch { flush() }
    }

    fun setSort(sort: CellLogSort) = controls.update { it.copy(sort = sort) }

    fun setScope(scope: MapScope) = controls.update { it.copy(scope = scope) }

    /** 进入某个小区的详情；null 回到列表。 */
    fun select(key: String?) {
        deleteJob?.cancel()
        controls.update { it.copy(selected = key, deleteArmed = false) }
    }

    /** 退到后台：数据源这时自己停了，先把改动写下去。 */
    fun onBackground() {
        viewModelScope.launch { flush() }
    }

    /**
     * 清空要点两次：第一次按钮变成「再点一次清空」，[CONFIRM_MILLIS] 内再点才清。
     * 文件读不出来时清空是唯一的出路：旧文件改名留底，另起一本。更新版本写的文件不让清，留给新版读。
     */
    fun clear() {
        val phase = session.value.phase
        if (phase != LoadPhase.READY && phase != LoadPhase.UNREADABLE) return
        clearJob?.cancel()
        if (controls.value.clearArmed) {
            controls.update { it.copy(clearArmed = false, selected = null, deleteArmed = false) }
            if (phase == LoadPhase.UNREADABLE) {
                viewModelScope.launch { startOver() }
                return
            }
            session.update { it.copy(book = CellLogBook(), sessionNew = 0, unidentified = emptySet()) }
            dirty.set(true)
            viewModelScope.launch { flush() }
        } else {
            controls.update { it.copy(clearArmed = true) }
            clearJob = viewModelScope.launch {
                delay(CONFIRM_MILLIS)
                controls.update { it.copy(clearArmed = false) }
            }
        }
    }

    /** 删掉详情里的这个小区，同样要点两次。 */
    fun deleteSelected() {
        val key = controls.value.selected ?: return
        if (session.value.phase != LoadPhase.READY) return
        deleteJob?.cancel()
        if (controls.value.deleteArmed) {
            controls.update { it.copy(deleteArmed = false, selected = null) }
            session.update { it.copy(book = it.book.remove(key)) }
            dirty.set(true)
            viewModelScope.launch { flush() }
        } else {
            controls.update { it.copy(deleteArmed = true) }
            deleteJob = viewModelScope.launch {
                delay(CONFIRM_MILLIS)
                controls.update { it.copy(deleteArmed = false) }
            }
        }
    }

    /**
     * 导出 CSV：把收集簿（按最近见到排）在 IO 线程上写进 [newFile] 给的文件，写好后从 [exports] 发出。
     *
     * @param newFile 按文件名拿到要写的位置（页面传 `Exports.newFile`）。
     * @param title 文件名里的标题（工具名）。
     */
    fun export(newFile: (String) -> File, title: String) {
        if (exportJob?.isActive == true) return
        val cells = CellLogStats.sorted(session.value.book.cells.values, CellLogSort.RECENT)
        if (cells.isEmpty()) return
        val now = wallClock()
        val tz = zone()
        exportNoticeJob?.cancel()
        controls.update { it.copy(export = ExportStatus.WRITING) }
        exportJob = viewModelScope.launch {
            val file = try {
                withContext(io) {
                    newFile(exportFileName(title, CellLogCsv.EXTENSION, now, tz)).also { f ->
                        f.bufferedWriter(Charsets.UTF_8).use { CellLogCsv.write(it, cells, tz) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (file == null) {
                showExportProblem(ExportStatus.WRITE_FAILED)
            } else {
                controls.update { it.copy(export = ExportStatus.IDLE) }
                exportFiles.send(file)
            }
        }
    }

    /** 文件写好了，但页面打不开分享面板。 */
    fun onShareFailed() = showExportProblem(ExportStatus.SHARE_FAILED)

    private fun showExportProblem(status: ExportStatus) {
        exportNoticeJob?.cancel()
        controls.update { it.copy(export = status) }
        exportNoticeJob = viewModelScope.launch {
            delay(EXPORT_NOTICE_MILLIS)
            controls.update { if (it.export == status) it.copy(export = ExportStatus.IDLE) else it }
        }
    }

    // ── 收集 ──

    private val running: Flow<Boolean> = combine(permissionReady, controls, session) { ready, c, s ->
        simCells != null && ready && c.collecting && s.phase == LoadPhase.READY
    }.distinctUntilChanged()

    /** 收集中订阅小区信息和位置；发出的值没有意义，只为让它跟着界面状态的订阅启停。 */
    private val collecting: Flow<Unit> = running.flatMapLatest { on ->
        val cells = simCells
        if (!on || cells == null) {
            flowOf(Unit)
        } else {
            channelFlow {
                send(Unit)
                val lastGnss = AtomicLong(NEVER)
                launch {
                    fixes.collect { fix ->
                        lastGnss.set(fix.timestampNanos)
                        session.update { it.copy(fix = fix) }
                    }
                }
                launch {
                    while (true) {
                        delay(APPROXIMATE_POLL_MILLIS)
                        val last = lastGnss.get()
                        if (last != NEVER && clockNanos() - last <= GNSS_STALE_NANOS) continue
                        val fix = approximate() ?: continue
                        session.update { s ->
                            if (s.fix == null || fix.timestampNanos > s.fix.timestampNanos) s.copy(fix = fix) else s
                        }
                    }
                }
                cells.collect { onSnapshot(it) }
            }
        }
    }

    private fun onSnapshot(snapshot: SimCellsSnapshot) {
        val nowNanos = clockNanos()
        val nowMillis = wallClock()
        var changed = false
        session.update { s ->
            val location = s.fix?.let {
                LogLocation(it.latitude, it.longitude, it.accuracyMeters, (nowNanos - it.timestampNanos) / 1_000_000)
            }
            val update = s.book.observe(CellLogState.sightings(snapshot, nowNanos), location, nowMillis)
            changed = update.dirty
            s.copy(
                book = update.book,
                snapshot = snapshot,
                sessionNew = s.sessionNew + update.added,
                unidentified = if (update.unidentified.isEmpty()) s.unidentified else s.unidentified + update.unidentified,
            )
        }
        if (changed) {
            dirty.set(true)
            scheduleSave()
        }
    }

    private fun scheduleSave() {
        if (!saveScheduled.compareAndSet(false, true)) return
        viewModelScope.launch {
            delay(SAVE_DELAY_MILLIS)
            saveScheduled.set(false)
            flush()
        }
    }

    /** 把读不出来的文件挪开，用空簿重新开始；挪不开就还停在读不出来，可以再试。 */
    private suspend fun startOver() {
        saveLock.withLock {
            if (session.value.phase != LoadPhase.UNREADABLE) return
            try {
                withContext(io) { store.discard() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
            dirty.set(false)
            session.update {
                it.copy(phase = LoadPhase.READY, book = CellLogBook(), sessionNew = 0, unidentified = emptySet(), writeFailed = false)
            }
        }
    }

    /** 有改动就写盘。读盘没成功（更新版本写的、读不出来）时从不写，免得把原文件盖掉。 */
    private suspend fun flush() {
        saveLock.withLock {
            if (session.value.phase != LoadPhase.READY) return
            if (!dirty.getAndSet(false)) return
            val book = session.value.book
            try {
                withContext(io) { store.save(book) }
                session.update { it.copy(writeFailed = false) }
            } catch (e: CancellationException) {
                dirty.set(true)
                throw e
            } catch (_: Exception) {
                dirty.set(true)
                session.update { it.copy(writeFailed = true) }
            }
        }
    }

    val state: StateFlow<CellLogUiState> =
        combine(session, controls, permissionReady, collecting) { s, c, ready, _ ->
            CellLogState.build(
                session = s,
                controls = c,
                present = simCells != null,
                permissionReady = ready,
                nowMillis = wallClock(),
                nowNanos = clockNanos(),
                zone = zone(),
            )
        }
            .flowOn(compute)
            .stateInScreen(viewModelScope, CellLogUiState(present = simCells != null))

    override fun onCleared() {
        if (!dirty.get() || session.value.phase != LoadPhase.READY) return
        val book = session.value.book
        // viewModelScope 这时已经取消，最后一次写盘交给应用的作用域
        finishScope.launch(io) {
            saveLock.withLock {
                try {
                    store.save(book)
                    dirty.set(false)
                } catch (_: Exception) {
                    // 页面已经关了，没有地方提示；下次打开时还是上一次写下的那份
                }
            }
        }
    }

    companion object {
        /** 收集簿变了以后多久合并写一次盘。 */
        const val SAVE_DELAY_MILLIS = 10_000L

        /** 卫星定位这么久没有新结果，就开始问大致位置。 */
        const val GNSS_STALE_NANOS = 15_000_000_000L

        /** 问大致位置的间隔。 */
        const val APPROXIMATE_POLL_MILLIS = 20_000L

        /** 清空、删除的第二下要在这么久内点。 */
        const val CONFIRM_MILLIS = 3_000L

        /** 导出失败的提示显示多久。 */
        const val EXPORT_NOTICE_MILLIS = 4_000L

        private const val NEVER = Long.MIN_VALUE
    }
}
