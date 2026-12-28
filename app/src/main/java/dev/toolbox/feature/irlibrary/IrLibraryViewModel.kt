package dev.toolbox.feature.irlibrary

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrTransmitter
import dev.toolbox.feature.irremote.SerialQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** 页面用到的红外发射头。真机上是 [IrTransmitter]，测试里传假的。 */
interface LibraryEmitter {
    val hasEmitter: Boolean
    val carrierRanges: List<IntRange>

    /** 阻塞到这一段发完；系统拒绝时抛 [RuntimeException]。 */
    suspend fun transmit(pattern: IrPattern)
}

/** 系统的消费红外：有没有发射头、频段只在构造时读一次，「本机不支持」第一帧就是真的。 */
class SystemLibraryEmitter(private val transmitter: IrTransmitter) : LibraryEmitter {
    override val hasEmitter: Boolean = transmitter.hasEmitter
    override val carrierRanges: List<IntRange> = transmitter.carrierRanges
    override suspend fun transmit(pattern: IrPattern) = transmitter.transmit(pattern)
}

/** 删除要点两次：第一次进入待确认，这么久之内再点才删。 */
const val DELETE_CONFIRM_MILLIS = 3_000L

/** 改键名时停手这么久才写存储；离开编辑、回到列表、退到后台时立即写。 */
const val RENAME_SETTLE_MILLIS = 600L

/** 读一个用户选的文件的结果。 */
sealed interface ImportRead {
    data class Ok(val displayName: String?, val text: String, val remote: ParsedRemote) : ImportRead
    data class Failed(val reason: ImportFailure) : ImportRead
}

/** 读文件并解析（后台线程调用）：超过 [MAX_IMPORT_BYTES] 算太大，读不了算读不了，按 UTF-8 解码。 */
fun readImport(document: ImportDocument): ImportRead = try {
    val name = document.displayName()
    val bytes = document.readBytes(MAX_IMPORT_BYTES)
    if (bytes == null) {
        ImportRead.Failed(ImportFailure.TOO_LARGE)
    } else {
        val text = String(bytes, Charsets.UTF_8)
        when (val parsed = parseRemoteFile(text)) {
            is ParseResult.Failed -> ImportRead.Failed(parsed.error.toFailure())
            is ParseResult.Ok -> ImportRead.Ok(name, text, parsed.remote)
        }
    }
} catch (_: IOException) {
    ImportRead.Failed(ImportFailure.UNREADABLE)
} catch (_: RuntimeException) {
    // 没有读权限（SecurityException）、文件提供方出错
    ImportRead.Failed(ImportFailure.UNREADABLE)
}

/**
 * 红外发射的「文件」来源：已导入的遥控器列表，打开一个以后点键发送。
 * 点键排进一个串行队列，同一时刻只发一段（`ConsumerIrManager.transmit` 一次只能发一段）。
 * 页面离开、退到后台时页面调用 [stopAll]。只在主线程调用。
 *
 * @param wallMillis 墙上时钟，只用来给新遥控器编号。
 * @param untitled 取不到文件名时的标题，参数是第几个遥控器。
 * @param io 读写文件的线程。
 */
class IrLibraryViewModel(
    private val emitter: LibraryEmitter,
    private val store: IrLibraryStore,
    private val wallMillis: () -> Long,
    private val untitled: (Int) -> String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(
        IrLibraryUiState(hasEmitter = emitter.hasEmitter, carrierRanges = emitter.carrierRanges),
    )
    val state: StateFlow<IrLibraryUiState> = _state.asStateFlow()

    private val saveLock = Mutex()

    /** RC5 / RC6 的翻转位，每发一次翻一次。 */
    private var toggle = false

    private val queue = SerialQueue<Int>(viewModelScope) { sendSignal(it) }
    private var armJob: Job? = null
    private var openJob: Job? = null

    /** 读索引。导入要等它读完，才知道满没满、新遥控器排在哪些后面。 */
    private val loadJob: Job = viewModelScope.launch {
        val index = withContext(io) {
            try {
                store.loadIndex()
            } catch (_: RuntimeException) {
                LibraryIndex()
            }
        }
        _state.update { it.copy(loaded = true, index = index) }
    }

    // ── 列表这一层 ──

    /**
     * 导入用户选的文件。满了给一句提示；正在导入时不做事。
     * 索引还没读完时也收下，等读完再导入：页面重建后，系统选择器的结果可能比索引先到，而且只送这一次。
     */
    fun import(document: ImportDocument) {
        val s = _state.value
        if (s.loaded && s.full) {
            _state.update { it.withNotice(LibraryNotice.ImportFailed(ImportFailure.FULL)) }
            return
        }
        if (s.importing) return
        // 导入期间先收起上一条结果
        _state.update { it.copy(importing = true, notice = null) }
        viewModelScope.launch {
            loadJob.join()
            val notice = if (_state.value.full) {
                LibraryNotice.ImportFailed(ImportFailure.FULL)
            } else {
                when (val read = withContext(io) { readImport(document) }) {
                    is ImportRead.Failed -> LibraryNotice.ImportFailed(read.reason)
                    is ImportRead.Ok -> save(read)
                }
            }
            _state.update { it.copy(importing = false).withNotice(notice) }
        }
    }

    private suspend fun save(read: ImportRead.Ok): LibraryNotice {
        val index = _state.value.index
        if (index.remotes.size >= MAX_REMOTES) return LibraryNotice.ImportFailed(ImportFailure.FULL)
        val id = newRemoteId(wallMillis(), index.remotes.map { it.id }.toSet())
        val signals = read.remote.signals
        val entry = RemoteEntry(
            id = id,
            title = titleFromFileName(read.displayName) ?: untitled(index.remotes.size + 1),
            fileName = read.displayName.orEmpty(),
            count = signals.size,
            protocol = dominantProtocol(signals),
        )
        val written = withContext(io) {
            try {
                store.writeRemote(id, read.text)
                true
            } catch (_: IOException) {
                false
            }
        }
        if (!written) return LibraryNotice.ImportFailed(ImportFailure.SAVE_FAILED)
        _state.update { it.copy(index = it.index.withRemote(entry)) }
        persist()
        val s = _state.value
        val unsendable = signals.count { prepareSignal(it, s.hasEmitter, s.carrierRanges).block != null }
        return LibraryNotice.Imported(entry.title, signals.size, unsendable, read.remote.skippedAt, read.remote.truncated)
    }

    /** 系统里没有能选文件的应用。 */
    fun onPickerMissing() {
        _state.update { it.withNotice(LibraryNotice.ImportFailed(ImportFailure.NO_PICKER)) }
    }

    /** 打开一个遥控器：重新解析它的原文。读不出来时照样打开，页面说明文件丢了，可以删掉。 */
    fun openRemote(id: String) {
        val s = _state.value
        if (s.open != null || openJob?.isActive == true) return
        val entry = s.index.remote(id) ?: return
        openJob = viewModelScope.launch {
            val text = withContext(io) {
                try {
                    store.readRemote(id)
                } catch (_: RuntimeException) {
                    null
                }
            }
            val signals = text?.let { (parseRemoteFile(it) as? ParseResult.Ok)?.remote?.signals }
            _state.update {
                it.copy(
                    open = buildOpenRemote(entry, signals, it.hasEmitter, it.carrierRanges),
                    failure = null,
                    deleteArmed = false,
                    notice = null,
                    editing = false,
                    selectedKey = null,
                    writeFailed = false,
                )
            }
        }
    }

    /** 回到列表这一层：正在发的停掉，没写的改动写掉。 */
    fun closeRemote() {
        stopAll()
        armJob?.cancel()
        _state.update {
            it.copy(open = null, failure = null, deleteArmed = false, editing = false, selectedKey = null, keyDeleteArmed = false)
        }
    }

    // ── 遥控器这一层 ──

    /** 点了第 [index] 个键：编辑时选中它；平时发得出去就排进队列发一次。 */
    fun tapSignal(index: Int) {
        val s = _state.value
        val open = s.open ?: return
        val info = open.signals.getOrNull(index) ?: return
        if (s.editing) {
            armJob?.cancel()
            _state.update { it.copy(selectedKey = index, keyDeleteArmed = false, deleteArmed = false) }
        } else if (info.block == null) {
            queue.offer(index)
        }
    }

    /** 下一发的波形：RC5 / RC6 每发一次翻转一次。发不了时为 null。 */
    private fun nextPattern(index: Int): IrPattern? {
        val s = _state.value
        val info = s.open?.signals?.getOrNull(index) ?: return null
        if (info.block != null) return null
        if (info.wire?.usesToggle() == true) toggle = !toggle
        return info.sendPattern(toggle, s.hasEmitter, s.carrierRanges)
    }

    private suspend fun sendSignal(index: Int) {
        val pattern = nextPattern(index) ?: return
        _state.update { s ->
            val open = s.open
            val info = open?.signals?.getOrNull(index)
            s.copy(
                sendingSignal = index,
                lastSent = if (open != null && info != null) LastSent(open.id, open.title, info) else s.lastSent,
                failure = null,
            )
        }
        try {
            emitter.transmit(pattern)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // 阻塞中的发射在取消后才失败时，异常会原样传回已取消的协程；这时 stopAll 已经收尾，不能再写失败
            currentCoroutineContext().ensureActive()
            _state.update { it.copy(failure = e.message ?: e.javaClass.simpleName) }
        } finally {
            if (currentCoroutineContext().isActive) _state.update { it.copy(sendingSignal = null) }
        }
    }

    // ── 删除遥控器 ──

    /** 删除打开的遥控器：点一次进入待确认，[DELETE_CONFIRM_MILLIS] 内再点才删。 */
    fun deleteRemote() {
        val s = _state.value
        val open = s.open ?: return
        if (!s.deleteArmed) {
            armJob?.cancel()
            _state.update { it.copy(deleteArmed = true, keyDeleteArmed = false) }
            armJob = viewModelScope.launch {
                delay(DELETE_CONFIRM_MILLIS)
                _state.update { it.copy(deleteArmed = false) }
            }
            return
        }
        armJob?.cancel()
        stopAll()
        if (pending?.first == open.id) pending = null
        _state.update {
            it.copy(
                index = it.index.withoutRemote(open.id),
                open = null,
                editing = false,
                selectedKey = null,
                lastSent = it.lastSent?.takeIf { last -> last.remoteId != open.id },
                failure = null,
                deleteArmed = false,
            )
                .withNotice(LibraryNotice.Deleted(open.title))
        }
        persist()
        viewModelScope.launch(io) {
            try {
                store.deleteRemote(open.id)
            } catch (_: RuntimeException) {
                // 删不掉的原文只占一点空间，索引里已经没有它了
            }
        }
    }

    /** 页面离开前台、换来源、回到列表：停掉正在发的，清空排队的，没写的改动写掉。打开的遥控器留着。 */
    fun stopAll() {
        queue.cancelAll()
        flushWrite()
        _state.update { it.copy(sendingSignal = null) }
    }

    // ── 编辑打开的文件 ──

    /** 进入编辑：停掉正在发的，先选中第一个键。文件读不出来时不能编辑。 */
    fun startEditing() {
        val open = _state.value.open ?: return
        if (open.lost || _state.value.editing) return
        queue.cancelAll()
        armJob?.cancel()
        _state.update {
            it.copy(
                editing = true,
                selectedKey = if (open.signals.isEmpty()) null else 0,
                keyDeleteArmed = false,
                deleteArmed = false,
                sendingSignal = null,
            )
        }
    }

    /** 离开编辑：没写的改动立即写掉。 */
    fun finishEditing() {
        if (!_state.value.editing) return
        armJob?.cancel()
        flushWrite()
        _state.update { it.copy(editing = false, selectedKey = null, keyDeleteArmed = false, deleteArmed = false) }
    }

    /** 改文件名。去掉换行和首尾空白后是空的就不改（输入框里可以暂时清空）。 */
    fun renameRemote(text: String) {
        val title = cleanTitle(text) ?: return
        val open = _state.value.open ?: return
        if (title == open.title) return
        _state.update { s ->
            val entry = open.entry.copy(title = title)
            s.copy(
                index = s.index.updated(open.id) { it.copy(title = title) },
                open = s.open?.copy(entry = entry),
                lastSent = s.lastSent?.let { if (it.remoteId == open.id) it.copy(remoteTitle = title) else it },
            )
        }
        persist()
    }

    /** 改选中的键的名字。空的不改；停手 [RENAME_SETTLE_MILLIS] 后写存储。 */
    fun renameSignal(index: Int, text: String) {
        val name = cleanSignalName(text) ?: return
        val open = _state.value.open ?: return
        val info = open.signals.getOrNull(index) ?: return
        if (info.name == name) return
        val renamed = info.copy(signal = info.signal.copy(name = name))
        val signals = open.signals.toMutableList().also { it[index] = renamed }
        _state.update { it.copy(open = open.copy(signals = signals)) }
        scheduleWrite(open.id, signals.map { it.signal }, RENAME_SETTLE_MILLIS)
    }

    /** 删除选中的键：点一次进入待确认，[DELETE_CONFIRM_MILLIS] 内再点才删。只剩一个键时不能删（删文件用「删除文件」）。 */
    fun deleteSelectedKey() {
        val s = _state.value
        val open = s.open ?: return
        val index = s.selectedKey ?: return
        if (!s.editing || open.signals.size <= 1 || index !in open.signals.indices) return
        armJob?.cancel()
        if (!s.keyDeleteArmed) {
            _state.update { it.copy(keyDeleteArmed = true, deleteArmed = false) }
            armJob = viewModelScope.launch {
                delay(DELETE_CONFIRM_MILLIS)
                _state.update { it.copy(keyDeleteArmed = false) }
            }
            return
        }
        val signals = open.signals.toMutableList().also { it.removeAt(index) }
        val entry = open.entry.copy(count = signals.size, protocol = dominantProtocol(signals.map { it.signal }))
        _state.update {
            it.copy(
                open = OpenRemote(entry, signals),
                index = it.index.updated(open.id) { _ -> entry },
                selectedKey = index.coerceAtMost(signals.size - 1),
                keyDeleteArmed = false,
            )
        }
        persist()
        scheduleWrite(open.id, signals.map { it.signal }, 0)
    }

    /** 等着写进存储的一份遥控器（编号和全部键）；写完或者被更新的一份取代时清掉。 */
    private var pending: Pair<String, List<LibrarySignal>>? = null
    private var writeJob: Job? = null

    /** 过 [delayMillis] 把这一份写进存储；期间再改就重新计时，只写最新的一份。 */
    private fun scheduleWrite(id: String, signals: List<LibrarySignal>, delayMillis: Long) {
        pending = id to signals
        writeJob?.cancel()
        writeJob = viewModelScope.launch {
            delay(delayMillis)
            writePending()
        }
    }

    /**
     * 有等着写的就立即写。离开页面时 ViewModel 随后就会被清掉，所以这一次写不跟着页面取消（[NonCancellable]）：
     * 只写一个几 KB 的文件，很快结束。
     */
    private fun flushWrite() {
        if (pending == null) return
        writeJob?.cancel()
        writeJob = viewModelScope.launch(NonCancellable) { writePending() }
    }

    private suspend fun writePending() {
        val (id, signals) = pending ?: return
        pending = null
        val ok = writeSignals(id, signals)
        _state.update { it.copy(writeFailed = !ok) }
    }

    /** 把 [signals] 写成编号是 [id] 的原文。写不进去时返回 false。 */
    private suspend fun writeSignals(id: String, signals: List<LibrarySignal>): Boolean = withContext(io) {
        saveLock.withLock {
            try {
                store.writeRemote(id, encodeRemoteFile(signals))
                true
            } catch (_: IOException) {
                false
            }
        }
    }

    // ── 把自己填的码存成一个键 ──

    /**
     * 把 [signal] 存进 [target]。正在存时不做事；结果放在 [IrLibraryUiState.saveNotice]，
     * 存好了再回调 [onSaved]（参数是存进的文件编号）。
     */
    fun saveSignal(signal: LibrarySignal, target: SaveTarget, onSaved: (String) -> Unit = {}) {
        if (_state.value.saving) return
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            loadJob.join()
            val notice = trySave(signal, target)
            _state.update { it.copy(saving = false, saveNotice = notice, saveSeq = it.saveSeq + 1) }
            if (notice is SaveNotice.Saved) onSaved(notice.remoteId)
        }
    }

    private suspend fun trySave(signal: LibrarySignal, target: SaveTarget): SaveNotice = when (target) {
        is SaveTarget.New -> {
            val index = _state.value.index
            if (index.remotes.size >= MAX_REMOTES) {
                SaveNotice.Failed(SaveFailure.FULL)
            } else {
                val id = newRemoteId(wallMillis(), index.remotes.map { it.id }.toSet())
                val title = cleanTitle(target.title) ?: untitled(index.remotes.size + 1)
                if (!writeSignals(id, listOf(signal))) {
                    SaveNotice.Failed(SaveFailure.SAVE_FAILED)
                } else {
                    val entry = RemoteEntry(id, title, fileName = "", count = 1, protocol = dominantProtocol(listOf(signal)))
                    _state.update { it.copy(index = it.index.withRemote(entry)) }
                    persist()
                    SaveNotice.Saved(id, title, signal.name)
                }
            }
        }
        is SaveTarget.Existing -> appendSignal(target.id, signal)
    }

    private suspend fun appendSignal(id: String, signal: LibrarySignal): SaveNotice {
        val entry = _state.value.index.remote(id) ?: return SaveNotice.Failed(SaveFailure.LOST)
        // 打开着的就用内存里的（可能有还没写的改名）；否则读存着的原文
        val open = _state.value.open?.takeIf { it.id == id && !it.lost }
        val current = open?.signals?.map { it.signal } ?: withContext(io) {
            try {
                store.readRemote(id)
            } catch (_: RuntimeException) {
                null
            }
        }?.let { (parseRemoteFile(it) as? ParseResult.Ok)?.remote?.signals }
        if (current == null) return SaveNotice.Failed(SaveFailure.LOST)
        if (current.size >= MAX_SIGNALS) return SaveNotice.Failed(SaveFailure.TOO_MANY_KEYS)
        val signals = current + signal
        if (pending?.first == id) pending = null
        if (!writeSignals(id, signals)) return SaveNotice.Failed(SaveFailure.SAVE_FAILED)
        val updated = entry.copy(count = signals.size, protocol = dominantProtocol(signals))
        _state.update { s ->
            s.copy(
                index = s.index.updated(id) { _ -> updated },
                open = s.open?.takeIf { it.id == id }?.let { buildOpenRemote(updated, signals, s.hasEmitter, s.carrierRanges) } ?: s.open,
            )
        }
        persist()
        return SaveNotice.Saved(id, updated.title, signal.name)
    }

    /** 把内存里最新的索引写盘。每次都写当时最新的，先后乱了也不会把旧的写回去。 */
    private fun persist() {
        viewModelScope.launch(io) {
            saveLock.withLock {
                try {
                    store.saveIndex(_state.value.index)
                } catch (_: IOException) {
                    // 写不进去（存储满了）：内存里的照常用，下次改动再试
                }
            }
        }
    }
}
