package dev.toolbox.feature.nfc

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.PasswordResult
import dev.toolbox.core.nfc.emv.EmvResult
import dev.toolbox.core.nfc.hce.HceHub
import dev.toolbox.core.nfc.hce.HcePort
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 定下来的一件事，连同做它要用的东西。 */
private class Armed(
    val job: TagJob,
    val records: List<NdefRecordData> = emptyList(),
    val password: ByteArray = ByteArray(0),
    /** 刚才读的那张标签：擦除、锁定、密码只对它做，复制时跳过它。 */
    val uid: String? = null,
)

/**
 * 读取和写入的逻辑（不依赖 Android 框架，便于单元测试）。
 *
 * [onTag] 在系统的读卡线程上被调用：一次只处理一张卡，处理中再贴上来的卡直接忽略；
 * 读、写都在 [io] 上跑，结果写回 [state]。
 */
class NfcController(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val _state = MutableStateFlow(NfcUiState())
    val state: StateFlow<NfcUiState> = _state.asStateFlow()

    /** 要等卡来做的事。点的那一刻就定下写什么，之后改输入框会取消，不会写进改到一半的内容。 */
    private var armed: Armed? = null

    /** 上次读完的银行卡。卡没拿稳会被重复发现，同一张不再重新认，免得把刚读到的结果换掉。 */
    @Volatile private var bankUid: String? = null

    @Synchronized
    fun selectMode(mode: NfcMode) {
        if (_state.value.mode == mode) return
        armed = null
        _state.update { it.copy(mode = mode, armed = null, done = null) }
    }

    /** 把 [records] 写进下一张贴上来的标签。 */
    @Synchronized
    fun armWrite(records: List<NdefRecordData>) {
        if (_state.value.mode == NfcMode.WRITE) arm(Armed(TagJob.WRITE, records))
    }

    /** 读取刚认出来的银行卡。 */
    @Synchronized
    fun armBankRead() {
        if (_state.value.mode == NfcMode.READ && _state.value.read.offersBankRead) arm(Armed(TagJob.BANK))
    }

    /**
     * 只为打开管理页时的那次读取准备操作。核对 [uid] 和 [expectedRead]，重新读到同一编号也要重新确认。
     * [password] 只有设密码、取消密码时用。
     */
    @Synchronized
    fun armManage(uid: String, job: TagJob, password: ByteArray = ByteArray(0), expectedRead: Int = _state.value.finished) {
        val current = _state.value
        if (current.mode != NfcMode.READ || current.finished != expectedRead) return
        val tag = current.read as? ReadOutcome.Tag ?: return
        if (tag.facts.uid != uid) return
        arm(Armed(job, tag.records, password, tag.facts.uid))
    }

    private fun arm(next: Armed) {
        if (_state.value.busy != null) return
        armed = next
        _state.update { it.copy(armed = next.job, done = null, round = it.round + 1) }
    }

    /** 不等了。已经贴上、正在做的那一件拦不住。 */
    @Synchronized
    fun disarm() {
        armed = null
        _state.update { it.copy(armed = null) }
    }

    /** 读卡线程上的回调。 */
    fun onTag(tag: NfcTagHandle) {
        // 同一把锁保护界面选定的任务和读卡回调的接收。上一个任务结束时，已在途的回调不能再领一次。
        // 只看发现时已有的编号，不拿锁做标签通信。
        val job = synchronized(this) {
            val current = _state.value
            val next = armed
            if (current.busy != null || current.mode == NfcMode.EMULATE) return
            if (current.mode == NfcMode.WRITE && next == null) return
            if (next?.job == TagJob.COPY && tag.uidHex == next.uid) return
            if (next == null && current.read is ReadOutcome.Bank && tag.uidHex == bankUid) return
            val reads = next == null || next.job == TagJob.BANK
            _state.update { it.copy(busy = if (reads) NfcBusy.READING else NfcBusy.WRITING) }
            next
        }
        scope.launch(io) {
            try {
                when {
                    job == null -> identify(tag)
                    job.job == TagJob.BANK -> readBank(tag, job)
                    else -> manage(tag, job)
                }
            } finally {
                _state.update { it.copy(busy = null) }
            }
        }
    }

    // ── 认卡 ──

    /**
     * 认出贴上来的是什么：有内容的标签直接当标签；CPU 卡和 FeliCa 先按交通卡读，再看是不是银行卡，都不是才当标签。
     * 只上屏一次最后的结果，中间不闪别的。
     */
    private fun identify(tag: NfcTagHandle) {
        val summary = attempt { tag.summarize() } ?: return publish(ReadOutcome.Failed)
        val facts = attempt { tagFacts(summary) } ?: return publish(ReadOutcome.Failed)
        val hasContent = !facts.records.isNullOrEmpty()
        if (!hasContent && (tag.hasIsoDep || TECH_FELICA in facts.techs)) {
            val card = identifyCard(tag)
            if (card != null) return publish(card)
        }
        val read = ReadOutcome.Tag(facts, summary.ndef?.message.orEmpty())
        _state.update { it.copy(lastCapacity = facts.capacity ?: it.lastCapacity) }
        publish(read)
        inspect(tag, summary, read)
    }

    private fun identifyCard(tag: NfcTagHandle): ReadOutcome? {
        val transit = attempt { tag.readTransit() }.outcome()
        // 选应用那一步就被拒绝的，其实还不知道是不是这种卡，先看是不是银行卡
        val sure = transit != null && (transit !is TransitOutcome.Failed || transit.gap.cardRecognised())
        if (transit != null && sure && transit !is TransitOutcome.Cards) return ReadOutcome.Transit(transit)
        val payment = tag.hasIsoDep && attempt { tag.hasPaymentApp() } == true
        return when {
            transit != null && sure -> ReadOutcome.Transit(transit, payment)
            payment -> ReadOutcome.BankFound
            else -> transit?.let { ReadOutcome.Transit(it) }
        }
    }

    /** 芯片体检比摘要慢，做完再把结果补进同一次读取；失败不影响已经上屏的摘要。 */
    private fun inspect(tag: NfcTagHandle, summary: NfcTagSummary, read: ReadOutcome.Tag) {
        val inspection: ChipInspection? = attempt { tag.inspectChip(summary) }
        val chip = inspection?.let(::chipFacts) ?: return
        _state.update { if (it.read === read) it.copy(read = read.copy(chip = chip)) else it }
    }

    private fun publish(read: ReadOutcome) {
        _state.update { it.copy(read = read, done = null, finished = it.finished + 1, haptic = read.haptic()) }
    }

    // ── 银行卡 ──

    private fun readBank(tag: NfcTagHandle, job: Armed) {
        val outcome = if (!tag.hasIsoDep) {
            BankCardOutcome.NotCpuCard
        } else {
            when (val result = attempt { tag.readBank() }) {
                null -> BankCardOutcome.ConnectFailed
                is EmvResult.Card -> BankCardOutcome.Read(result.card)
                EmvResult.NotPaymentCard -> BankCardOutcome.NotPaymentCard
                is EmvResult.Failed -> BankCardOutcome.Failed(result.problem)
            }
        }
        // 没读全的卡再贴一次时重新认，好补全
        bankUid = tag.uidHex.takeIf { outcome is BankCardOutcome.Read && outcome.card.problem == null }
        finish(job)
        publish(ReadOutcome.Bank(outcome))
    }

    // ── 写入和管理 ──

    private fun manage(tag: NfcTagHandle, job: Armed) {
        val sameTagOnly = job.job != TagJob.WRITE && job.job != TagJob.COPY
        val problem = if (sameTagOnly && tag.uidHex != job.uid) {
            JobProblem.OtherTag
        } else {
            when (job.job) {
                TagJob.WRITE, TagJob.COPY -> write(tag, job.records)
                TagJob.ERASE -> (attempt { tag.erase() } ?: LOST).problem()
                TagJob.LOCK -> (attempt { tag.lock() } ?: LOST).problem()
                TagJob.SET_PASSWORD -> (attempt { tag.setPassword(job.password) } ?: PasswordResult.FAILED).problem()
                TagJob.CLEAR_PASSWORD -> (attempt { tag.clearPassword(job.password) } ?: PasswordResult.FAILED).problem()
                TagJob.BANK -> null
            }
        }
        val done = JobOutcome(job.job, problem)
        // 「写入」也可能改的是刚读过的同一张。写入成功后，即使读回失败或内容不一致，也不能再复制旧摘要。
        val written = job.job == TagJob.WRITE && (problem == null || problem == JobProblem.Unverified || problem == JobProblem.Mismatch)
        val changedUid = if (written) tag.uidHex else null
        synchronized(this) {
            // 离开后又回到原页签也属于新的一次，旧任务只保留完成计数和实际触感。
            val current = armed === job
            if (current) armed = null
            _state.update {
                val same = changedUid != null && (it.read as? ReadOutcome.Tag)?.facts?.uid == changedUid
                it.copy(
                    armed = if (current) null else it.armed,
                    done = if (current) done else it.done,
                    read = if (same || (sameTagOnly && problem == null)) null else it.read,
                    finished = it.finished + 1,
                    haptic = done.haptic(),
                )
            }
        }
    }

    private fun write(tag: NfcTagHandle, records: List<NdefRecordData>): JobProblem? {
        val result = attempt { tag.write(records) } ?: LOST
        val back = if (result == NdefWriteResult.Written) attempt { tag.readBack() } else null
        return writeProblem(result, verified = back?.let { it == records })
    }

    /** 这件事做完了；期间用户又定了别的事就不动它。 */
    @Synchronized
    private fun finish(job: Armed) {
        if (armed !== job) return
        armed = null
        _state.update { it.copy(armed = null) }
    }

    /** 系统在标签失效时会抛各种异常，都当成没做成，返回 null。 */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val TECH_FELICA = "NfcF"
        val LOST = NdefWriteResult.Failed("标签通信中断，请重新贴卡")
    }
}

/** NFC 页的 ViewModel：读写和内容各一个控制器。读到的卡号、填的密码等随 ViewModel 一起清掉。 */
class NfcViewModel(
    hub: HceHub,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {
    private val tags = NfcController(viewModelScope, Dispatchers.IO)
    private val content = TagContentController(hub, viewModelScope)
    val state: StateFlow<NfcUiState> = tags.state
    val contentState: StateFlow<TagContentState> = content.state

    init {
        // 只换到上次的页签和内容种类；写入、模拟都要再点一次才开始
        tags.selectMode(options.choice(OptionKey.MODE, NfcMode.READ))
        content.selectKind(options.choice(OptionKey.KIND, ContentKind.URI))
    }

    fun selectMode(mode: NfcMode) {
        if (mode != NfcMode.EMULATE) content.stop()
        tags.selectMode(mode)
        options.put(OptionKey.MODE, mode)
    }

    fun onTag(tag: NfcTagHandle) = tags.onTag(tag)
    fun armBankRead() = tags.armBankRead()
    fun armManage(uid: String, job: TagJob, password: ByteArray, openedAt: Int) = tags.armManage(uid, job, password, openedAt)
    fun cancel() = tags.disarm()

    fun armWrite() {
        val draft = content.state.value.draft as? ContentDraft.Ready ?: return
        tags.armWrite(draft.records)
    }

    // 内容真的变了才取消等着的写入：输入框重建时会把同样的内容再推一次
    fun selectKind(kind: ContentKind) {
        edit { content.selectKind(kind) }
        options.put(OptionKey.KIND, kind)
    }

    fun setInput(input: ContentInput, value: String) = edit { content.setInput(input, value) }

    private inline fun edit(change: () -> Unit) {
        val before = content.state.value.draft
        change()
        if (content.state.value.draft != before && state.value.armed == TagJob.WRITE) tags.disarm()
    }

    fun toggleEmulation() = content.toggle()
    fun engage(port: HcePort) = content.engage(port)
    fun release() = content.release()

    override fun onCleared() {
        content.close()
    }
}
