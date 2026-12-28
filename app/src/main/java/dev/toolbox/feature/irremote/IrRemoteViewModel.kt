package dev.toolbox.feature.irremote

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import dev.toolbox.core.ir.IrTransmitter
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.feature.irlibrary.LibrarySignal
import dev.toolbox.feature.irlibrary.SignalBody
import dev.toolbox.feature.irlibrary.cleanSignalName
import dev.toolbox.feature.irlibrary.toSignalBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 码从哪来：自己填的码（按协议填地址和命令，或者粘贴 Pronto 码），或者导入的遥控器文件。
 * 「文件」这一来源的状态和发射在 `feature/irlibrary` 的 ViewModel 里，这里只记住选的是它。
 */
enum class IrMode { CUSTOM, LIBRARY }

/**
 * 「保存」卡片里正在填的东西（原文）。
 *
 * @property name 键名；空着时用页面给的建议名。
 * @property target 存进哪个文件（编号）；为 null 时新建一个文件。
 * @property title 新文件的名字；空着时用「遥控器 n」。
 * @property epoch 存好一次加一：键名、文件名输入框跟着清空重建。
 */
data class SaveDraft(
    val name: String = "",
    val target: String? = null,
    val title: String = "",
    val epoch: Int = 0,
)

/**
 * 红外发射的界面状态（纯数据，预览里直接构造）。派生的东西（能不能发、解析结果）都由这些字段算出来。
 *
 * @property hasEmitter 本机有没有红外发射头。
 * @property carrierRanges 发射头公布的载波频段（Hz）；没有发射头或系统没公布时为空。
 * @property pronto 自定义码选的是 Pronto 格式（否则是 [CustomCodeInput.protocol] 那种协议）。
 * @property sending 正在发射。
 * @property failure 上一次发射失败时系统给的原因。
 * @property save 「保存」卡片展开时正在填的东西；收起时为 null。
 */
data class IrRemoteUiState(
    val hasEmitter: Boolean = true,
    val carrierRanges: List<IntRange> = emptyList(),
    val mode: IrMode = IrMode.CUSTOM,
    val custom: CustomCodeInput = CustomCodeInput(),
    val pronto: Boolean = false,
    val prontoText: String = "",
    val sending: Boolean = false,
    val failure: String? = null,
    val save: SaveDraft? = null,
) {
    val format: CustomFormat get() = if (pronto) CustomFormat.Pronto else CustomFormat.Protocol(custom.protocol)

    /** 六块里选中的是哪一块。 */
    val source: CodeSource get() = if (mode == IrMode.LIBRARY) CodeSource.FILE else CodeSource.of(format)

    val customPattern: IrPattern? by lazy { custom.code?.let { encodeOrNull(it) } }

    val prontoResult: ProntoResult by lazy { checkPronto(prontoText) }

    /** 当前格式下要发的波形和能不能发；还没填好时为 null。 */
    val plan: Pair<SendPlan?, SendBlock?>? by lazy {
        val pattern = if (pronto) (prontoResult as? ProntoResult.Ok)?.pattern else customPattern
        pattern?.let { planSend(it, hasEmitter, carrierRanges) }
    }

    /** 「发送」能不能点。 */
    val canSend: Boolean get() = mode == IrMode.CUSTOM && plan?.first != null

    /** 存进文件时这个键的内容；还没填好、Pronto 码太长存不了时为 null。 */
    val saveBody: SignalBody? by lazy {
        if (pronto) (prontoResult as? ProntoResult.Ok)?.pattern?.toSignalBody() else custom.code?.toSignalBody()
    }

    /** 要存的键：名字用填的，空着时用 [suggestedName]。还不能存时为 null。 */
    fun saveSignal(suggestedName: String): LibrarySignal? {
        val body = saveBody ?: return null
        val name = cleanSignalName(save?.name.orEmpty()) ?: cleanSignalName(suggestedName) ?: return null
        return LibrarySignal(name, body)
    }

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
 * 红外发射的「手动」来源。发射走 [IrTransmitter]（`TRANSMIT_IR` 是普通权限，不用运行时申请），
 * 排进一个串行队列（[SerialQueue]），一次只发一个。页面离开、退到后台时页面调用 [stopAll]。
 */
class IrRemoteViewModel(
    context: Context,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val transmitter = IrTransmitter(context.applicationContext)

    private val _state = MutableStateFlow(
        IrRemoteUiState(
            hasEmitter = transmitter.hasEmitter,
            carrierRanges = transmitter.carrierRanges,
            mode = if (savedSource() == CodeSource.FILE) IrMode.LIBRARY else IrMode.CUSTOM,
            pronto = savedSource() == CodeSource.PRONTO,
            custom = CustomCodeInput(
                protocol = options.choice(OptionKey.PROTOCOL, IrProtocol.NEC),
                base = options.choice(OptionKey.BASE, NumberBase.HEX),
            ),
        ),
    )
    val state: StateFlow<IrRemoteUiState> = _state.asStateFlow()

    /** RC5 / RC6 的翻转位，每发一次翻转。 */
    private var toggle = false

    private val queue = SerialQueue<IrPattern>(viewModelScope) { run(it) }

    /** 每一块上次用的细分（索尼 15 位、RC6）：换出去再换回来还是它。 */
    private val lastFormats = CustomFormat.Protocol(_state.value.custom.protocol).let { mutableMapOf<CodeSource, CustomFormat>(CodeSource.of(it) to it) }

    private fun savedSource(): CodeSource = options.choice(OptionKey.SOURCE, CodeSource.NEC)

    private fun saveOptions() {
        val s = _state.value
        options.put(OptionKey.SOURCE, s.source)
        options.put(OptionKey.PROTOCOL, s.custom.protocol)
        options.put(OptionKey.BASE, s.custom.base)
    }

    /** 点了六块里的一块。 */
    fun selectSource(source: CodeSource) {
        if (source == _state.value.source) return
        selectMode(if (source == CodeSource.FILE) IrMode.LIBRARY else IrMode.CUSTOM)
        val format = lastFormats[source] ?: source.formats.firstOrNull()
        if (format != null) selectFormat(format)
        saveOptions()
    }

    private fun selectMode(mode: IrMode) {
        if (mode == _state.value.mode) return
        stopAll()
        _state.update { it.copy(mode = mode, failure = null) }
    }

    fun selectFormat(format: CustomFormat) {
        lastFormats[CodeSource.of(format)] = format
        _state.update {
            when (format) {
                CustomFormat.Pronto -> it.copy(pronto = true)
                is CustomFormat.Protocol -> it.copy(pronto = false, custom = it.custom.copy(protocol = format.protocol))
            }
        }
        saveOptions()
    }

    fun selectBase(base: NumberBase) {
        _state.update { it.copy(custom = it.custom.withBase(base)) }
        saveOptions()
    }

    fun setAddress(text: String) = _state.update { it.copy(custom = it.custom.copy(address = text)) }

    fun setCommand(text: String) = _state.update { it.copy(custom = it.custom.copy(command = text)) }

    fun setProntoText(text: String) = _state.update { it.copy(prontoText = text) }

    // ── 存进文件 ──

    /** 上一次存进的文件：再展开「保存」时默认还存进它。 */
    private var lastTarget: String? = null

    /** 展开「保存」卡片。 */
    fun openSave() = _state.update { if (it.save != null) it else it.copy(save = SaveDraft(target = lastTarget)) }

    fun closeSave() = _state.update { it.copy(save = null) }

    fun setSaveName(text: String) = _state.update { s -> s.copy(save = s.save?.copy(name = text)) }

    fun setSaveTitle(text: String) = _state.update { s -> s.copy(save = s.save?.copy(title = text)) }

    /** 选存进哪个文件；null 是新建。 */
    fun selectSaveTarget(id: String?) {
        lastTarget = id
        _state.update { s -> s.copy(save = s.save?.copy(target = id)) }
    }

    /** 存好了：键名、文件名清空；新建的文件成了下一次默认存进的那个，接着存就是往里加键。 */
    fun onSaved(remoteId: String) {
        lastTarget = remoteId
        _state.update { s ->
            s.copy(save = s.save?.let { SaveDraft(target = remoteId, epoch = it.epoch + 1) })
        }
    }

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
