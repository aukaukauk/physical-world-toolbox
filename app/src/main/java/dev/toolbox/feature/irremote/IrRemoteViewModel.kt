package dev.toolbox.feature.irremote

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrTransmitter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 码从哪来：导入的遥控器文件，或者自己填的码（按协议填地址和命令，或者粘贴 Pronto 码）。顺序就是页面上切换条的顺序。
 * 「导入」这一来源的状态和发射在 `feature/irlibrary` 的 ViewModel 里，这里只记住选的是它。
 */
enum class IrMode { LIBRARY, CUSTOM }

/**
 * 红外遥控的界面状态（纯数据，预览里直接构造）。派生的东西（能不能发、解析结果）都由这些字段算出来。
 *
 * @property hasEmitter 本机有没有红外发射头。
 * @property carrierRanges 发射头公布的载波频段（Hz）；没有发射头或系统没公布时为空。
 * @property pronto 自定义码选的是 Pronto 格式（否则是 [CustomCodeInput.protocol] 那种协议）。
 * @property sending 正在发射。
 * @property failure 上一次发射失败时系统给的原因。
 */
data class IrRemoteUiState(
    val hasEmitter: Boolean = true,
    val carrierRanges: List<IntRange> = emptyList(),
    val mode: IrMode = IrMode.LIBRARY,
    val custom: CustomCodeInput = CustomCodeInput(),
    val pronto: Boolean = false,
    val prontoText: String = "",
    val sending: Boolean = false,
    val failure: String? = null,
) {
    val format: CustomFormat get() = if (pronto) CustomFormat.Pronto else CustomFormat.Protocol(custom.protocol)

    val customPattern: IrPattern? by lazy { custom.code?.let { encodeOrNull(it) } }

    val prontoResult: ProntoResult by lazy { checkPronto(prontoText) }

    /** 当前格式下要发的波形和能不能发；还没填好时为 null。 */
    val plan: Pair<SendPlan?, SendBlock?>? by lazy {
        val pattern = if (pronto) (prontoResult as? ProntoResult.Ok)?.pattern else customPattern
        pattern?.let { planSend(it, hasEmitter, carrierRanges) }
    }

    /** 「发送」能不能点。 */
    val canSend: Boolean get() = mode == IrMode.CUSTOM && plan?.first != null

    /** 主读数区画的信号：协议码按协议分段，Pronto 只画波形；还没填好时为 null。 */
    val signal: SignalView? by lazy {
        if (pronto) {
            (prontoResult as? ProntoResult.Ok)?.let { signalView(it.pattern) }
        } else {
            val code = custom.code
            val pattern = customPattern
            if (code != null && pattern != null) codeView(code, pattern) else null
        }
    }
}

/**
 * 红外遥控的「自定义」来源。发射走 [IrTransmitter]（`TRANSMIT_IR` 是普通权限，不用运行时申请），
 * 排进一个串行队列（[SerialQueue]），一次只发一个。页面离开、退到后台时页面调用 [stopAll]。
 */
class IrRemoteViewModel(context: Context) : ViewModel() {

    private val transmitter = IrTransmitter(context.applicationContext)

    private val _state = MutableStateFlow(
        IrRemoteUiState(hasEmitter = transmitter.hasEmitter, carrierRanges = transmitter.carrierRanges),
    )
    val state: StateFlow<IrRemoteUiState> = _state.asStateFlow()

    /** RC5 / RC6 的翻转位，每发一次翻转。 */
    private var toggle = false

    private val queue = SerialQueue<IrPattern>(viewModelScope) { run(it) }

    fun selectMode(mode: IrMode) {
        if (mode == _state.value.mode) return
        stopAll()
        _state.update { it.copy(mode = mode, failure = null) }
    }

    fun selectFormat(format: CustomFormat) = _state.update {
        when (format) {
            CustomFormat.Pronto -> it.copy(pronto = true)
            is CustomFormat.Protocol -> it.copy(pronto = false, custom = it.custom.copy(protocol = format.protocol))
        }
    }

    fun selectBase(base: NumberBase) = _state.update { it.copy(custom = it.custom.withBase(base)) }

    fun setAddress(text: String) = _state.update { it.copy(custom = it.custom.copy(address = text)) }

    fun setCommand(text: String) = _state.update { it.copy(custom = it.custom.copy(command = text)) }

    fun setProntoText(text: String) = _state.update { it.copy(prontoText = text) }

    /** 「发送」：按当前格式发一次。 */
    fun send() {
        val s = _state.value
        if (!s.canSend) return
        val pattern = if (s.pronto) {
            s.plan?.first?.pattern
        } else {
            val code = s.custom.code ?: return
            if (code.protocol.usesToggle()) toggle = !toggle
            encodeOrNull(code, toggle)?.let { planSend(it, s.hasEmitter, s.carrierRanges).first?.pattern }
        } ?: return
        queue.offer(pattern)
    }

    private suspend fun run(pattern: IrPattern) {
        _state.update { it.copy(sending = true, failure = null) }
        try {
            transmitter.transmit(pattern)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // 系统拒绝（载波不支持、发射头忙、厂商实现抛错）：记下原因，后面排队的照常发
            Log.w(TAG, "transmit failed", e)
            _state.update { it.copy(failure = e.message ?: e.javaClass.simpleName) }
        } finally {
            _state.update { it.copy(sending = false) }
        }
    }

    /** 停掉正在发的、清空排队的。离开页面、退到后台、换来源时调用。 */
    fun stopAll() {
        queue.cancelAll()
        _state.update { it.copy(sending = false) }
    }

    private companion object {
        const val TAG = "IrRemote"
    }
}
