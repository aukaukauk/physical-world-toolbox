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

/**
 * 颜色发生器的界面状态（纯数据）。
 *
 * @property brightness 本窗口的屏幕亮度（10–100 %）；null 表示跟随系统，不改亮度。
 * @property fullscreen 全屏纯色显示中（隐藏系统栏，点任意处退出）。
 * @property copied 刚复制了 HEX：按钮文字暂时换成「已复制」。
 */
data class ColorGenUiState(
    val color: Rgb = ColorGenMath.PRESETS.first(),
    val channel: Channel = Channel.R,
    val brightness: Int? = null,
    val fullscreen: Boolean = false,
    val copied: Boolean = false,
) {
    val presetIndex: Int get() = ColorGenMath.presetIndex(color)
    val channelValue: Int get() = ColorGenMath.channel(color, channel)
    val textOnInk: Boolean get() = ColorGenMath.textOnInk(color)
}

class ColorGenViewModel : ViewModel() {

    private val _state = MutableStateFlow(ColorGenUiState())
    val state: StateFlow<ColorGenUiState> = _state.asStateFlow()

    private var copiedJob: Job? = null

    fun selectPreset(index: Int) = _state.update { it.copy(color = ColorGenMath.PRESETS[index]) }

    fun setColor(color: Rgb) = _state.update { it.copy(color = color) }

    fun selectChannel(channel: Channel) = _state.update { it.copy(channel = channel) }

    fun stepChannel(delta: Int) = _state.update {
        it.copy(color = ColorGenMath.withChannel(it.color, it.channel, it.channelValue + delta))
    }

    /** 从「跟随系统」第一次调整时先到 [ColorGenMath.BRIGHTNESS_START]。 */
    fun stepBrightness(up: Boolean) = _state.update {
        it.copy(brightness = ColorGenMath.stepBrightness(it.brightness, up))
    }

    fun setFullscreen(on: Boolean) = _state.update { it.copy(fullscreen = on) }

    /** 复制后按钮显示「已复制」两秒。 */
    fun onCopied() {
        copiedJob?.cancel()
        _state.update { it.copy(copied = true) }
        copiedJob = viewModelScope.launch {
            delay(COPIED_MILLIS)
            _state.update { it.copy(copied = false) }
        }
    }

    companion object {
        const val COPIED_MILLIS = 2_000L
    }
}
