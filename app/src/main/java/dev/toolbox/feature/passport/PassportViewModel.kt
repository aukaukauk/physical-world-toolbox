package dev.toolbox.feature.passport

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.nfc.passport.PassportData
import dev.toolbox.core.nfc.passport.PassportFailure
import dev.toolbox.core.nfc.passport.PassportResult
import dev.toolbox.core.nfc.passport.PassportStage
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 电子护照页的逻辑（不依赖 Android 框架，便于单元测试）。
 *
 * 照 NFC 写入的「上膛」写法：读卡模式在这一页一直开着，点「开始读取」时定下钥匙，之后贴上来的护照才读；
 * 改输入框、点「取消」都会撤掉。[onTag] 在系统的读卡线程上被调用，一次只读一本，读取在 [io] 上跑。
 * 读到的文件每多一个就把部分结果写进 [state]，读取结束时再补上照片和核对。
 */
class PassportController(private val scope: CoroutineScope, private val io: CoroutineDispatcher) {
    private val _state = MutableStateFlow(PassportUiState())
    val state: StateFlow<PassportUiState> = _state.asStateFlow()

    private val busy = AtomicBoolean(false)

    /** 点「开始读取」时定下的钥匙串；之后改输入会撤掉，不会用半改的三项去试。 */
    @Volatile private var armedKey: String? = null

    @Volatile private var job: Job? = null

    fun setNumber(text: String) = edit { it.copy(number = sanitizeNumber(text)) }

    fun setBirth(text: String) = edit { it.copy(birth = sanitizeDate(text)) }

    fun setExpiry(text: String) = edit { it.copy(expiry = sanitizeDate(text)) }

    private fun edit(change: (PassportUiState) -> PassportUiState) {
        _state.update { s ->
            val next = change(s)
            if (next == s) return@update s
            armedKey = null
            next.copy(armed = false, unarmedTap = false)
        }
    }

    /** 主按钮：开始等护照。三项不合法或正在读时什么也不做。 */
    fun arm() {
        if (busy.get()) return
        val input = _state.value.input as? MrzInputCheck.Ok ?: return
        armedKey = input.keyInput
        _state.update { it.copy(armed = true, unarmedTap = false) }
    }

    /** 主按钮：不等了；正在读的那一本也停下（在下一条命令之前）。 */
    fun cancel() {
        armedKey = null
        job?.cancel()
        _state.update { it.copy(armed = false) }
    }

    /** 清掉结果（三项保留在内存里，方便改一项再读）。正在读时不清：读到的部分和最后的结果照样会写回来。 */
    fun clear() {
        _state.update { if (it.busy) it else it.copy(result = null) }
    }

    /** 读卡线程上的回调。 */
    fun onTag(handle: PassportHandle) {
        if (busy.get()) return
        val key = armedKey
        if (key == null || !_state.value.armed) {
            _state.update { it.copy(unarmedTap = true) }
            return
        }
        if (!busy.compareAndSet(false, true)) return
        // 上一次的结果（连同「移开了」那句）不留到这一次：读到文字前显示的是正在用的三项
        _state.update { it.copy(busy = true, stage = PassportStage.AUTH, percent = null, unarmedTap = false, result = null) }
        job = scope.launch(io) {
            var outcome: PassportOutcome? = null
            try {
                outcome = read(handle, key)
            } finally {
                busy.set(false)
                val done = outcome
                val keep = done?.keepsArmed() ?: true
                if (!keep && armedKey === key) armedKey = null
                _state.update {
                    val idle = it.copy(busy = false, stage = null, percent = null)
                    if (done == null) idle else idle.copy(result = done, finished = it.finished + 1, armed = it.armed && keep)
                }
            }
        }
    }

    private suspend fun read(handle: PassportHandle, key: String): PassportOutcome {
        if (!handle.hasIsoDep) return PassportOutcome.Failed(PassportFailure.NO_ISODEP)
        val running = currentCoroutineContext()[Job]
        var lastData: PassportData? = null
        var lastStage = PassportStage.AUTH
        val result = try {
            handle.read(key) { progress ->
                running?.ensureActive()
                lastStage = progress.stage
                val percent = if (progress.total > 0) (progress.done * 100 / progress.total).coerceIn(0, 100) else null
                val data = progress.data
                if (data != null && data !== lastData) {
                    lastData = data
                    // 读取中先把读完的部分放上去：文字先出来，照片和核对等读完再补
                    val partial = PassportOutcome.Read(PassportReport(data.dg1, PhotoView.NotRead), stoppedAt = progress.stage)
                    _state.update { it.copy(stage = progress.stage, percent = percent, result = partial) }
                } else {
                    _state.update { it.copy(stage = progress.stage, percent = percent) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        // 取消时回调里抛出的 CancellationException 是 IllegalStateException 的子类，
        // 连接那一层会把它当成「连不上」吞掉、返回 null；这里重新抛出，不能当成移开或连不上来计数
        running?.ensureActive()
        return when (result) {
            null -> lastData?.let { finish(handle, it, lastStage, PassportFailure.LOST, null) } ?: PassportOutcome.ConnectFailed
            is PassportResult.Failed -> PassportOutcome.Failed(result.reason, result.sw, result.paceAdvertised)
            is PassportResult.Read -> finish(handle, result.data, result.stoppedAt, result.stopReason, result.stopSw)
        }
    }

    /** 读取结束：解照片、核对哈希和签名。这两样出了意外不影响已经读到的文字。 */
    private fun finish(handle: PassportHandle, data: PassportData, stoppedAt: PassportStage?, reason: PassportFailure?, sw: Int?): PassportOutcome {
        val photo = guarded(PhotoView.Unreadable) { buildPhoto(data.dg2, handle::decodeJpeg) }
        val check = guarded(null) { buildCheck(data, handle::certificate) }
        return PassportOutcome.Read(PassportReport(data.dg1, photo, check), stoppedAt, reason, sw)
    }

    private inline fun <T> guarded(fallback: T, block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fallback
    }
}

/** 电子护照页的 ViewModel：只是把 [PassportController] 放进 viewModelScope。三项和读到的资料随 ViewModel 一起清掉。 */
class PassportViewModel : ViewModel() {
    private val controller = PassportController(viewModelScope, Dispatchers.IO)
    val state: StateFlow<PassportUiState> = controller.state

    fun setNumber(text: String) = controller.setNumber(text)
    fun setBirth(text: String) = controller.setBirth(text)
    fun setExpiry(text: String) = controller.setExpiry(text)
    fun arm() = controller.arm()
    fun cancel() = controller.cancel()
    fun clear() = controller.clear()
    fun onTag(handle: PassportHandle) = controller.onTag(handle)
}
