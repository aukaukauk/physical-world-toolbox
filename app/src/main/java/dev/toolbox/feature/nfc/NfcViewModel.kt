package dev.toolbox.feature.nfc

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.NdefRecordData
import dev.toolbox.core.nfc.NdefWriteResult
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.NfcTagSummary
import dev.toolbox.core.nfc.transit.TransitResult
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * NFC 页的逻辑（不依赖 Android 框架，便于单元测试）。
 *
 * [onTag] 在系统的读卡线程上被调用：一次只处理一张卡，处理中再贴上来的卡直接忽略；
 * 读、写都在 [io] 上跑，结果写回 [state]。
 */
class NfcController(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    initialAvailability: NfcAvailability = NfcAvailability.READY,
) {
    private val _state = MutableStateFlow(NfcUiState(availability = initialAvailability))
    val state: StateFlow<NfcUiState> = _state.asStateFlow()

    private val busy = AtomicBoolean(false)

    /** 点「写入标签」时定下的记录。之后改输入框会取消这次写入，不会写进半改的内容。 */
    @Volatile private var armedRecords: List<NdefRecordData>? = null

    fun setAvailability(availability: NfcAvailability) {
        _state.update { it.copy(availability = availability) }
    }

    fun selectMode(mode: NfcMode) {
        if (mode != NfcMode.WRITE) armedRecords = null
        _state.update {
            it.copy(
                mode = mode,
                writeArmed = if (mode == NfcMode.WRITE) it.writeArmed else false,
                unarmedTap = false,
            )
        }
    }

    fun toggleListening() {
        _state.update { it.copy(listening = !it.listening) }
    }

    fun selectWriteKind(kind: WriteKind) {
        _state.update { s ->
            if (s.writeKind == kind) return@update s
            disarm(s.copy(writeKind = kind, draft = writeDraft(kind, s.inputFor(kind))))
        }
    }

    fun setWriteInput(text: String) {
        _state.update { s ->
            if (s.inputFor(s.writeKind) == text) return@update s
            val next = when (s.writeKind) {
                WriteKind.TEXT -> s.copy(textInput = text)
                WriteKind.URI -> s.copy(uriInput = text)
            }
            disarm(next.copy(draft = writeDraft(s.writeKind, text)))
        }
    }

    /** 主按钮：开始等待要写入的标签。内容不能写时什么也不做。 */
    fun armWrite() {
        if (_state.value.busy != null) return
        val draft = _state.value.draft as? WriteDraft.Ready ?: return
        armedRecords = draft.records
        _state.update { it.copy(writeArmed = true, unarmedTap = false, write = null) }
    }

    fun cancelWrite() {
        _state.update { disarm(it) }
    }

    private fun disarm(s: NfcUiState): NfcUiState {
        armedRecords = null
        return s.copy(writeArmed = false)
    }

    /** 读卡线程上的回调。 */
    fun onTag(tag: NfcTagHandle) {
        val snapshot = _state.value
        val mode = snapshot.mode
        val records = armedRecords
        if (mode == NfcMode.WRITE && (!snapshot.writeArmed || records == null)) {
            _state.update { it.copy(unarmedTap = true) }
            return
        }
        if (!busy.compareAndSet(false, true)) return
        _state.update { it.copy(busy = mode, unarmedTap = false) }
        scope.launch(io) {
            try {
                when (mode) {
                    NfcMode.READ -> {
                        // 两步上屏：摘要先出来，体检做完再把结果补进同一次读取
                        val summary = summarizeTag(tag)
                        val outcome = summary?.let(::readOutcome) ?: ReadOutcome.Failed
                        val capacity = (outcome as? ReadOutcome.Read)?.facts?.capacity
                        _state.update { it.copy(read = outcome, lastCapacity = capacity ?: it.lastCapacity) }
                        if (summary != null && outcome is ReadOutcome.Read) {
                            val chip = inspectChip(tag, summary)?.let(::chipFacts)
                            if (chip != null) {
                                _state.update { if (it.read === outcome) it.copy(read = outcome.copy(chip = chip)) else it }
                            }
                        }
                    }
                    NfcMode.WRITE -> {
                        val outcome = writeTag(tag, records!!)
                        if (armedRecords === records) armedRecords = null
                        _state.update { it.copy(write = outcome, writeArmed = false) }
                    }
                    NfcMode.TRANSIT -> {
                        val outcome = readTransit(tag)
                        _state.update { it.copy(transit = outcome) }
                    }
                }
            } finally {
                busy.set(false)
                _state.update { it.copy(busy = null) }
            }
        }
    }

    /** summarize 自己吞掉了通信错误；这里兜住系统在标签失效时抛出的其他异常，返回 null 表示没读成。 */
    private fun summarizeTag(tag: NfcTagHandle): NfcTagSummary? = try {
        tag.summarize()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun readOutcome(summary: NfcTagSummary): ReadOutcome = try {
        ReadOutcome.Read(tagFacts(summary))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        ReadOutcome.Failed
    }

    /** 体检失败不影响已经上屏的摘要：任何异常都当没有结果。 */
    private fun inspectChip(tag: NfcTagHandle, summary: NfcTagSummary): ChipInspection? = try {
        tag.inspectChip(summary)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun writeTag(tag: NfcTagHandle, records: List<NdefRecordData>): WriteOutcome {
        val result = try {
            tag.write(records)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            NdefWriteResult.Failed("标签通信中断，请重新贴卡")
        }
        if (result != NdefWriteResult.Written) return WriteOutcome(result)
        val back = try {
            tag.readBack()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return WriteOutcome(result, verified = back?.let { it == records })
    }

    private fun readTransit(tag: NfcTagHandle): TransitOutcome {
        val result = try {
            tag.readTransit()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return when (result) {
            null -> TransitOutcome.ConnectFailed
            is TransitResult.Success -> TransitOutcome.Cards(result.cards)
            is TransitResult.Unread -> TransitOutcome.Unread(result.cards)
            TransitResult.NotTransitCard -> TransitOutcome.NotTransit
            TransitResult.NoSupportedTech -> TransitOutcome.NoTech
            is TransitResult.Lost -> TransitOutcome.Interrupted(result.scheme)
            is TransitResult.Failed -> TransitOutcome.Failed(result.scheme, result.gap)
        }
    }
}

private fun NfcUiState.inputFor(kind: WriteKind): String = when (kind) {
    WriteKind.TEXT -> textInput
    WriteKind.URI -> uriInput
}

/** NFC 页的 ViewModel：只是把 [NfcController] 放进 viewModelScope。读到的卡号等随 ViewModel 一起清掉。 */
class NfcViewModel(initialAvailability: NfcAvailability) : ViewModel() {
    private val controller = NfcController(viewModelScope, Dispatchers.IO, initialAvailability)
    val state: StateFlow<NfcUiState> = controller.state

    fun setAvailability(availability: NfcAvailability) = controller.setAvailability(availability)
    fun selectMode(mode: NfcMode) = controller.selectMode(mode)
    fun toggleListening() = controller.toggleListening()
    fun selectWriteKind(kind: WriteKind) = controller.selectWriteKind(kind)
    fun setWriteInput(text: String) = controller.setWriteInput(text)
    fun armWrite() = controller.armWrite()
    fun cancelWrite() = controller.cancelWrite()
    fun onTag(tag: NfcTagHandle) = controller.onTag(tag)
}
