package dev.toolbox.feature.protractor

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 量角的方式：屏幕上（把东西放在屏幕上），或相机画面上（对准远处的两条线）。 */
enum class ProtractorMode { SCREEN, CAMERA }

/**
 * 量角器页面的状态。
 *
 * @property first / second 两条边的方向（度，0° 向右，逆时针为正）。半圆模式下都在 0–180°。
 * @property locked 屏幕量角：锁住读数，两条边不能拖；相机量角：画面定格（边照样能拖，对准定格画面里的线）。
 * @property cameraAvailable 本机有后置摄像头；没有时「相机量角」不能选。
 */
data class ProtractorUiState(
    val mode: ProtractorMode = ProtractorMode.SCREEN,
    val fullCircle: Boolean = false,
    val first: Float = 0f,
    val second: Float = DEFAULT_SECOND,
    val locked: Boolean = false,
    val cameraAvailable: Boolean = true,
) {
    /** 读数（度）。 */
    val angle: Float get() = ProtractorMath.angleBetween(first, second, fullCircle)

    /** 读数文字：一位小数。 */
    val angleText: String get() = if (fullCircle) ProtractorMath.format(angle) else ProtractorMath.formatHalf(angle)

    /** 两条边现在能不能拖：只有屏幕量角锁定时不能。 */
    val armsMovable: Boolean get() = !(locked && mode == ProtractorMode.SCREEN)

    fun arm(arm: Arm): Float = if (arm == Arm.FIRST) first else second

    companion object {
        /** 打开时第二条边在 60°。 */
        const val DEFAULT_SECOND = 60f
    }
}

/**
 * 量角器：纯界面状态，不用传感器。相机量角时的摄像头由页面的相机会话管。
 * 相机量角定格的画面也放在这里（和 [ProtractorUiState.locked] 一起），配置变化重建页面后定格的画面还在。
 */
class ProtractorViewModel(hasCamera: Boolean) : ViewModel() {

    private val mutableState = MutableStateFlow(ProtractorUiState(cameraAvailable = hasCamera))
    val state: StateFlow<ProtractorUiState> = mutableState.asStateFlow()

    private val mutableFrozen = MutableStateFlow<ImageBitmap?>(null)

    /** 相机量角定格的画面（预览控件的截图）；没有定格为 null。 */
    val frozenFrame: StateFlow<ImageBitmap?> = mutableFrozen.asStateFlow()

    fun selectMode(mode: ProtractorMode) {
        mutableState.update {
            if (mode == ProtractorMode.CAMERA && !it.cameraAvailable) it else it.copy(mode = mode, locked = false)
        }
        if (!mutableState.value.locked) mutableFrozen.value = null
    }

    /** 相机量角：定格在 [frame] 这一帧。 */
    fun freeze(frame: ImageBitmap) {
        mutableFrozen.value = frame
        mutableState.update { it.copy(locked = true) }
    }

    /** 半圆 ↔ 整圆。换成半圆时跑到基线下方的边贴回基线。 */
    fun toggleFullCircle() = mutableState.update {
        val full = !it.fullCircle
        it.copy(fullCircle = full, first = ProtractorMath.place(it.first, full), second = ProtractorMath.place(it.second, full))
    }

    /** 屏幕量角锁定 / 解锁；相机量角只用它解除定格（定格用 [freeze]）。解锁时丢掉定格的画面。 */
    fun setLocked(locked: Boolean) {
        mutableState.update { it.copy(locked = locked) }
        if (!locked) mutableFrozen.value = null
    }

    /** 某条边转到 [degrees]（半圆模式下夹在基线上方）。锁定时不动。 */
    fun moveArm(arm: Arm, degrees: Float) {
        if (!degrees.isFinite()) return
        mutableState.update {
            if (!it.armsMovable) return@update it
            val placed = ProtractorMath.place(degrees, it.fullCircle)
            if (arm == Arm.FIRST) it.copy(first = placed) else it.copy(second = placed)
        }
    }
}
