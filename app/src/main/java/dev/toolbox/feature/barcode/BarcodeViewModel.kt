package dev.toolbox.feature.barcode

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * 条码生成的界面状态（纯数据）。
 *
 * @property inputs 用户填的内容，输入框和用量提示用。
 * @property shown 实际编码的内容：当前类型没填时是示例内容（[BarcodeMath.withSample]），摘要用。
 * @property result 和 [shown] 对应的编码结果（同一次计算出来的，不会错位）。
 * @property fullscreen 全屏显示中。只有结果有效时才可能为 true。
 */
data class BarcodeUiState(
    val inputs: BarcodeInputs = BarcodeInputs(),
    val shown: BarcodeInputs = BarcodeMath.withSample(inputs),
    val result: CodeResult = BarcodeEncoder.build(shown),
    val fullscreen: Boolean = false,
) {
    val valid: Boolean get() = result !is CodeResult.Invalid
}

/**
 * 没有上游数据源：输入存在 [MutableStateFlow] 里，每变一次在 [compute] 上重新编码（一次几毫秒，不防抖）。
 * 填的内容离开页面即丢，只记码的种类和容错级别。
 */
class BarcodeViewModel(
    compute: CoroutineDispatcher = Dispatchers.Default,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val inputs = MutableStateFlow(
        BarcodeInputs(
            kind = options.choice(OptionKey.KIND, CodeKind.TEXT),
            level = options.choice(OptionKey.LEVEL, QrLevel.M),
        ),
    )
    private val fullscreenRequested = MutableStateFlow<BarcodeInputs?>(null)

    /**
     * 刚打开时的码：第一帧就要画，等不到 [compute]。内容没改过时一直用它：再编一遍的结果是另一个对象，
     * 页面会当成换了码，在打开的动画中间多重组一次。
     */
    private val first = BarcodeUiState(inputs.value)

    private val encoded = inputs
        .map {
            if (it == first.inputs) return@map first
            val shown = BarcodeMath.withSample(it)
            BarcodeUiState(it, shown, BarcodeEncoder.build(shown))
        }
        .flowOn(compute)

    val state: StateFlow<BarcodeUiState> = combine(encoded, fullscreenRequested) { s, full ->
        s.copy(fullscreen = full == s.inputs && s.valid)
    }.stateInScreen(viewModelScope, first)

    fun selectKind(kind: CodeKind) {
        options.put(OptionKey.KIND, kind)
        edit { it.copy(kind = kind) }
    }

    fun setSsid(value: String) = edit { it.copy(ssid = value) }
    fun setPassword(value: String) = edit { it.copy(password = value) }
    fun selectSecurity(value: WifiSecurity) = edit { it.copy(security = value) }
    fun setHidden(value: Boolean) = edit { it.copy(hidden = value) }
    fun setText(value: String) = edit { it.copy(text = value) }
    fun setEan(value: String) = edit { it.copy(ean = BarcodeMath.sanitizeDigits(value)) }
    fun setCode128(value: String) = edit { it.copy(code128 = value) }

    fun selectLevel(value: QrLevel) {
        options.put(OptionKey.LEVEL, value)
        edit { it.copy(level = value) }
    }

    /** 点击时编码可能还在队列里。只为此刻的输入打开全屏，等到对应的码有效才显示。 */
    fun setFullscreen(on: Boolean) {
        fullscreenRequested.value = if (on) inputs.value else null
    }

    /**
     * 只在主线程调用（界面回调）。内容真的变了才退出全屏：输入框重建时会把原值再推一遍，那不算改。
     */
    private inline fun edit(change: (BarcodeInputs) -> BarcodeInputs) {
        val old = inputs.value
        val new = change(old)
        if (new == old) return
        fullscreenRequested.value = null
        inputs.value = new
    }
}
