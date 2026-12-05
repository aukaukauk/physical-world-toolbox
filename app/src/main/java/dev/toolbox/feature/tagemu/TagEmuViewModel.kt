package dev.toolbox.feature.tagemu

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.nfc.hce.HceHub
import dev.toolbox.core.nfc.hce.HcePort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 标签模拟页的逻辑（不依赖 Android 框架，便于单元测试）。全部方法在主线程上调用。
 *
 * 「点了开始」（[TagEmuUiState.emulating]）和「真的在应答」分开：后者要页面在前台、NFC 已开，由页面在合适的时机调
 * [engage]、[release]。改内容、换种类会自动停下并立刻撤掉应答，不会发出改到一半的内容。
 */
class TagEmuController(private val hub: HceHub, scope: CoroutineScope) {
    private val _state = MutableStateFlow(TagEmuUiState())
    val state: StateFlow<TagEmuUiState> = _state.asStateFlow()

    /** 点开始时定下的 NDEF 文件。 */
    private var file: ByteArray? = null

    /** 正在应答时用的端口；没在应答时为 null。 */
    private var engaged: HcePort? = null

    init {
        hub.disarm()
        hub.resetReads()
        scope.launch { hub.reads.collect { n -> _state.update { it.copy(reads = n) } } }
    }

    /** 现在是否真的在应答。 */
    val isEngaged: Boolean get() = engaged != null

    fun selectKind(kind: EmuKind) {
        if (_state.value.kind == kind) return
        stop()
        _state.update { it.copy(kind = kind, draft = emuDraft(kind, it.inputs)) }
    }

    fun setInput(input: EmuInput, value: String) {
        if (_state.value.inputs[input] == value) return
        changeInputs(_state.value.inputs.with(input, value))
    }

    fun setSecurity(security: WifiSecurity) {
        if (_state.value.inputs.security == security) return
        changeInputs(_state.value.inputs.copy(security = security))
    }

    private fun changeInputs(inputs: EmuInputs) {
        stop()
        _state.update { it.copy(inputs = inputs, draft = emuDraft(it.kind, inputs)) }
    }

    /** 主按钮：开始或停止模拟。内容不合法时开始不了。 */
    fun toggle() {
        val s = _state.value
        if (s.emulating) {
            stop()
            return
        }
        val draft = s.draft as? EmuDraft.Ready ?: return
        file = ndefFile(draft.records)
        hub.resetReads()
        _state.update { it.copy(emulating = true, preferred = null) }
    }

    /**
     * 页面在前台、转场走完、NFC 已开、点了开始时调：把文件交给服务并设成前台首选。已经在应答时什么也不做。
     * 设首选要求界面处于 resumed，所以只能在这个时机调。
     */
    fun engage(port: HcePort) {
        if (engaged != null || !_state.value.emulating) return
        val f = file ?: return
        hub.arm(f)
        engaged = port
        val ok = port.prefer()
        _state.update { it.copy(preferred = ok) }
        port.setListenOnly(true)
    }

    /** 页面暂停、离开、NFC 关掉、停止模拟时调：撤掉首选、恢复轮询、不再应答。没在应答时什么也不做。 */
    fun release() {
        val port = engaged ?: return
        engaged = null
        port.setListenOnly(false)
        port.unprefer()
        hub.disarm()
    }

    private fun stop() {
        release()
        file = null
        if (_state.value.emulating) _state.update { it.copy(emulating = false) }
    }

    /** ViewModel 清掉时。 */
    fun close() {
        release()
        file = null
        hub.disarm()
    }
}

/** 标签模拟页的 ViewModel：把 [TagEmuController] 放进 viewModelScope。输入的内容随 ViewModel 一起清掉。 */
class TagEmuViewModel(hub: HceHub) : ViewModel() {
    private val controller = TagEmuController(hub, viewModelScope)
    val state: StateFlow<TagEmuUiState> = controller.state

    fun selectKind(kind: EmuKind) = controller.selectKind(kind)
    fun setInput(input: EmuInput, value: String) = controller.setInput(input, value)
    fun setSecurity(security: WifiSecurity) = controller.setSecurity(security)
    fun toggle() = controller.toggle()
    fun engage(port: HcePort) = controller.engage(port)
    fun release() = controller.release()

    override fun onCleared() {
        controller.close()
    }
}
