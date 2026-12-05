package dev.toolbox.feature.bankcard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.nfc.emv.EmvResult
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
 * 银行卡页的逻辑（不依赖 Android 框架，便于单元测试）。
 *
 * [onTag] 在系统的读卡线程上被调用：暂停时、正在读一张时贴上来的卡直接忽略；读卡在 [io] 上跑，结果写回 [state]。
 */
class BankCardController(private val scope: CoroutineScope, private val io: CoroutineDispatcher) {
    private val _state = MutableStateFlow(BankCardUiState())
    val state: StateFlow<BankCardUiState> = _state.asStateFlow()

    private val busy = AtomicBoolean(false)

    fun toggleListening() {
        _state.update { it.copy(listening = !it.listening) }
    }

    /** 清掉上一次的结果（正在读的那一张读完照样上屏）。 */
    fun clear() {
        _state.update { it.copy(result = null) }
    }

    /** 读卡线程上的回调。 */
    fun onTag(handle: BankCardHandle) {
        if (!_state.value.listening) return
        if (!busy.compareAndSet(false, true)) return
        _state.update { it.copy(busy = true) }
        scope.launch(io) {
            var outcome: BankCardOutcome? = null
            try {
                outcome = read(handle)
            } finally {
                busy.set(false)
                val done = outcome
                _state.update {
                    if (done == null) it.copy(busy = false) else it.copy(busy = false, result = done, finished = it.finished + 1)
                }
            }
        }
    }

    private fun read(handle: BankCardHandle): BankCardOutcome {
        if (!handle.hasIsoDep) return BankCardOutcome.NotCpuCard
        val result = try {
            handle.read()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return when (result) {
            null -> BankCardOutcome.ConnectFailed
            is EmvResult.Card -> BankCardOutcome.Read(result.card)
            EmvResult.NotPaymentCard -> BankCardOutcome.NotPaymentCard
            is EmvResult.Failed -> BankCardOutcome.Failed(result.problem)
        }
    }
}

/** 银行卡页的 ViewModel：只是把 [BankCardController] 放进 viewModelScope。读到的内容随 ViewModel 一起清掉。 */
class BankCardViewModel : ViewModel() {
    private val controller = BankCardController(viewModelScope, Dispatchers.IO)
    val state: StateFlow<BankCardUiState> = controller.state

    fun toggleListening() = controller.toggleListening()
    fun clear() = controller.clear()
    fun onTag(handle: BankCardHandle) = controller.onTag(handle)
}
