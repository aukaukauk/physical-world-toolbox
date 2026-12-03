package dev.toolbox.feature.magnifier

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import dev.toolbox.core.camera.ZoomInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 放大镜的界面状态（纯数据）。
 *
 * @property zoom 想要的摄像头变焦倍数（会话会再夹到设备范围里）。
 * @property maxZoom 设备最大倍数；摄像头没打开时为 null。
 * @property torch 想开补光灯。
 * @property frozenView 冻结画面上的再放大和平移。
 * @property freezeFailed 冻结时没截到画面（预览还没出图）。
 */
data class MagnifierUiState(
    val zoom: Float = 1f,
    val maxZoom: Float? = null,
    val torch: Boolean = false,
    val frozen: Boolean = false,
    val frozenView: FrozenView = FrozenView(),
    val freezeFailed: Boolean = false,
) {
    /** 步进器现在调的倍数：冻结时是画面上的再放大，否则是摄像头变焦。 */
    val shownZoom: Float get() = if (frozen) frozenView.scale else zoom

    val canZoomIn: Boolean
        get() = if (frozen) {
            MagnifierMath.stepUp(frozenView.scale, MagnifierMath.FROZEN_MAX) != null
        } else {
            maxZoom?.let { MagnifierMath.stepUp(zoom, it) } != null
        }

    val canZoomOut: Boolean
        get() = if (frozen) MagnifierMath.stepDown(frozenView.scale) != null else maxZoom != null && MagnifierMath.stepDown(zoom) != null
}

/** 放大镜：摄像头变焦（1× 到设备最大）、补光、冻结画面后再放大。 */
class MagnifierViewModel : ViewModel() {

    private val _state = MutableStateFlow(MagnifierUiState())
    val state: StateFlow<MagnifierUiState> = _state.asStateFlow()

    private val _frozenImage = MutableStateFlow<ImageBitmap?>(null)

    /** 冻结时截下的画面（不放进界面状态：位图不是纯数据）。 */
    val frozenImage: StateFlow<ImageBitmap?> = _frozenImage.asStateFlow()

    /** 摄像头报告的变焦范围（打开后才有）。 */
    fun onZoomRange(info: ZoomInfo?) {
        val max = info?.max ?: return
        _state.update { it.copy(maxZoom = max, zoom = it.zoom.coerceIn(1f, maxOf(1f, max))) }
    }

    /** 放大一档。冻结时 [width] / [height] 是取景框的像素尺寸，用来夹平移。 */
    fun zoomIn(width: Float, height: Float) = step(up = true, width, height)

    fun zoomOut(width: Float, height: Float) = step(up = false, width, height)

    private fun step(up: Boolean, width: Float, height: Float) {
        _state.update { s ->
            if (s.frozen) {
                val v = s.frozenView
                val next = if (up) MagnifierMath.stepUp(v.scale, MagnifierMath.FROZEN_MAX) else MagnifierMath.stepDown(v.scale)
                if (next == null) s else s.copy(frozenView = MagnifierMath.rescale(v, next, width, height))
            } else {
                val max = s.maxZoom ?: return@update s
                val next = if (up) MagnifierMath.stepUp(s.zoom, max) else MagnifierMath.stepDown(s.zoom)
                if (next == null) s else s.copy(zoom = next)
            }
        }
    }

    /** 实时画面上的双指缩放。 */
    fun pinch(factor: Float) {
        _state.update { s ->
            val max = s.maxZoom ?: return@update s
            if (s.frozen) s else s.copy(zoom = MagnifierMath.pinch(s.zoom, factor, max))
        }
    }

    /** 冻结画面上的双指缩放和拖动。 */
    fun transformFrozen(zoom: Float, panX: Float, panY: Float, centroidX: Float, centroidY: Float, width: Float, height: Float) {
        _state.update { s ->
            if (!s.frozen) s else s.copy(frozenView = MagnifierMath.transform(s.frozenView, zoom, panX, panY, centroidX, centroidY, width, height))
        }
    }

    fun toggleTorch() = _state.update { it.copy(torch = !it.torch) }

    /** 冻结：用截下的预览画面；没截到时提示再试。 */
    fun freeze(snapshot: Bitmap?) {
        if (snapshot == null) {
            _state.update { it.copy(freezeFailed = true) }
            return
        }
        _frozenImage.value = snapshot.asImageBitmap()
        _state.update { it.copy(frozen = true, frozenView = FrozenView(), freezeFailed = false) }
    }

    /** 继续实时画面，丢掉截图。 */
    fun unfreeze() {
        _frozenImage.value = null
        _state.update { it.copy(frozen = false, frozenView = FrozenView(), freezeFailed = false) }
    }

    /** 退到后台：关补光（回来不自动再开，免得口袋里亮着灯）。 */
    fun onBackground() = _state.update { it.copy(torch = false) }
}
