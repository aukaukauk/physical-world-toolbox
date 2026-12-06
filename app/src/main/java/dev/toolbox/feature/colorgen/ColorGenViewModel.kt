package dev.toolbox.feature.colorgen

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.camera.Rgb
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 「粘贴 HEX」没换成颜色的原因。 */
enum class PasteProblem {
    /** 剪贴板里没有文字。 */
    EMPTY,

    /** 有文字，但认不出颜色（[ColorGenMath.parseColorText]）。 */
    NOT_COLOR,
}

/**
 * 颜色发生器的界面状态（纯数据）。
 *
 * @property brightness 本窗口的屏幕亮度（10–100 %）；null 表示跟随系统，不改亮度。
 * @property fullscreen 全屏纯色显示中（隐藏系统栏，点任意处退出）。
 * @property copied 刚复制了 HEX：主读数区 HEX 下面那一行暂时换成「已复制」。
 * @property pasteProblem 刚才的粘贴没换成颜色：「粘贴 HEX」按钮暂时显示原因。
 */
data class ColorGenUiState(
    val color: Rgb,
    val brightness: Int? = null,
    val fullscreen: Boolean = false,
    val copied: Boolean = false,
    val pasteProblem: PasteProblem? = null,
) {
    val presetIndex: Int get() = ColorGenMath.presetIndex(color)
    val textOnInk: Boolean get() = ColorGenMath.textOnInk(color)
}

/**
 * @param initial 进页面时的颜色（「光与色」分类的主题色，由页面从主题里取）。颜色只存在这个 ViewModel 里，
 *   离开页面就不记了，下次进来还是它。
 */
class ColorGenViewModel(initial: Rgb) : ViewModel() {

    private val _state = MutableStateFlow(ColorGenUiState(color = initial))
    val state: StateFlow<ColorGenUiState> = _state.asStateFlow()

    private var copiedJob: Job? = null
    private var pasteJob: Job? = null

    fun selectPreset(index: Int) = setColor(ColorGenMath.PRESETS[index])

    fun setColor(color: Rgb) = _state.update { it.copy(color = color) }

    /** 从「跟随系统」第一次调整时先到 [ColorGenMath.BRIGHTNESS_START]。 */
    fun stepBrightness(up: Boolean) = _state.update {
        it.copy(brightness = ColorGenMath.stepBrightness(it.brightness, up))
    }

    fun setFullscreen(on: Boolean) = _state.update { it.copy(fullscreen = on) }

    /** 复制后 HEX 下面那一行显示「已复制」两秒。 */
    fun onCopied() {
        copiedJob?.cancel()
        _state.update { it.copy(copied = true) }
        copiedJob = viewModelScope.launch {
            delay(NOTICE_MILLIS)
            _state.update { it.copy(copied = false) }
        }
    }

    /**
     * 粘贴：[text] 是剪贴板里的文字，没有文字时为 null。认出颜色就换上（按钮上之前的提示一起收掉），
     * 认不出时颜色不变，按钮显示原因两秒。
     */
    fun paste(text: String?) {
        pasteJob?.cancel()
        val color = text?.let(ColorGenMath::parseColorText)
        if (color != null) {
            _state.update { it.copy(color = color, pasteProblem = null) }
            return
        }
        val problem = if (text.isNullOrBlank()) PasteProblem.EMPTY else PasteProblem.NOT_COLOR
        _state.update { it.copy(pasteProblem = problem) }
        pasteJob = viewModelScope.launch {
            delay(NOTICE_MILLIS)
            _state.update { it.copy(pasteProblem = null) }
        }
    }

    companion object {
        /** 「已复制」和粘贴失败的提示显示多久。 */
        const val NOTICE_MILLIS = 2_000L
    }
}
