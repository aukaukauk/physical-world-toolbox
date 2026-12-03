package dev.toolbox.feature.magnifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MagnifierMathTest {

    @Test
    fun stepsFollowTheLadderUpToTheDeviceMaximum() {
        var z = 1f
        val seen = mutableListOf(z)
        while (true) {
            z = MagnifierMath.stepUp(z, 10f) ?: break
            seen += z
        }
        assertEquals(listOf(1f, 1.5f, 2f, 3f, 4f, 5f, 6f, 8f, 10f), seen)
        // 最大倍数不在档位上：它就是最后一档
        assertEquals(7.2f, MagnifierMath.stepUp(6f, 7.2f)!!, 0f)
        assertNull(MagnifierMath.stepUp(7.2f, 7.2f))
        // 没有变焦的摄像头（最大 1×）
        assertNull(MagnifierMath.stepUp(1f, 1f))
    }

    @Test
    fun stepsFromBetweenTheRungs() {
        // 双指缩放停在两档之间：往上到下一档，往下到上一档
        assertEquals(3f, MagnifierMath.stepUp(2.4f, 10f)!!, 0f)
        assertEquals(2f, MagnifierMath.stepDown(2.4f)!!, 0f)
        // 浮点误差不算一档
        assertEquals(3f, MagnifierMath.stepUp(2.001f, 10f)!!, 0f)
        assertEquals(1.5f, MagnifierMath.stepDown(1.999f)!!, 0f)
        assertEquals(1f, MagnifierMath.stepDown(1.2f)!!, 0f)
        assertNull(MagnifierMath.stepDown(1f))
        assertNull(MagnifierMath.stepDown(1.005f))
    }

    @Test
    fun pinchIsClamped() {
        assertEquals(3f, MagnifierMath.pinch(2f, 1.5f, 10f), 1e-6f)
        assertEquals(10f, MagnifierMath.pinch(8f, 2f, 10f), 0f)
        assertEquals(1f, MagnifierMath.pinch(1.2f, 0.5f, 10f), 0f)
        assertEquals(2f, MagnifierMath.pinch(2f, Float.NaN, 10f), 0f)
        assertEquals(2f, MagnifierMath.pinch(2f, 0f, 10f), 0f)
    }

    @Test
    fun frozenZoomKeepsThePointUnderTheFingers() {
        val w = 1000f
        val h = 800f
        val start = FrozenView(scale = 2f, offsetX = 100f, offsetY = -50f)
        // 手指中点在中心右上方 (200, −100)；它下面的画面点 q = (c − 平移) / 倍数
        val cx = 200f
        val cy = -100f
        val qx = (cx - start.offsetX) / start.scale
        val qy = (cy - start.offsetY) / start.scale
        val v = MagnifierMath.transform(start, zoom = 1.5f, panX = 0f, panY = 0f, centroidX = cx, centroidY = cy, width = w, height = h)
        assertEquals(3f, v.scale, 1e-6f)
        assertEquals(cx, v.offsetX + v.scale * qx, 1e-3f)
        assertEquals(cy, v.offsetY + v.scale * qy, 1e-3f)
    }

    @Test
    fun panIsClampedToTheImageEdges() {
        val w = 1000f
        val h = 800f
        // 1× 时不能拖
        val flat = MagnifierMath.transform(FrozenView(), 1f, 300f, 300f, 0f, 0f, w, h)
        assertEquals(FrozenView(), flat)
        // 2× 时最多拖半个画面宽 / 高
        val far = MagnifierMath.transform(FrozenView(scale = 2f), 1f, 5000f, -5000f, 0f, 0f, w, h)
        assertEquals(500f, far.offsetX, 0f)
        assertEquals(-400f, far.offsetY, 0f)
        // 倍数上限
        val big = MagnifierMath.transform(FrozenView(scale = 6f), 3f, 0f, 0f, 0f, 0f, w, h)
        assertEquals(MagnifierMath.FROZEN_MAX, big.scale, 0f)
    }

    @Test
    fun rescaleAboutTheCentreThenClamp() {
        val v = MagnifierMath.rescale(FrozenView(scale = 4f, offsetX = 1200f, offsetY = 0f), 2f, 1000f, 800f)
        assertEquals(2f, v.scale, 0f)
        // 1200 × 0.5 = 600，超出 2× 时的 500
        assertEquals(500f, v.offsetX, 0f)
        assertEquals(FrozenView(), MagnifierMath.rescale(v, 1f, 1000f, 800f))
    }

    @Test
    fun formatting() {
        assertEquals("1.0", MagnifierMath.formatZoom(1f))
        assertEquals("2.5", MagnifierMath.formatZoom(2.46f))
        assertEquals("15", MagnifierMath.formatZoom(15.2f))
    }

    @Test
    fun uiStateLimits() {
        // 摄像头没打开时不知道范围，步进器不能动
        val opening = MagnifierUiState()
        assertFalse(opening.canZoomIn)
        assertFalse(opening.canZoomOut)
        val live = MagnifierUiState(zoom = 2f, maxZoom = 10f)
        assertTrue(live.canZoomIn)
        assertTrue(live.canZoomOut)
        assertFalse(MagnifierUiState(zoom = 10f, maxZoom = 10f).canZoomIn)
        val frozen = MagnifierUiState(zoom = 10f, maxZoom = 10f, frozen = true, frozenView = FrozenView(scale = 1f))
        assertTrue(frozen.canZoomIn)
        assertFalse(frozen.canZoomOut)
        assertEquals(1f, frozen.shownZoom, 0f)
    }

    @Test
    fun viewModelZoomFlow() {
        val vm = MagnifierViewModel()
        vm.zoomIn(1000f, 800f)
        assertEquals(1f, vm.state.value.zoom, 0f)
        vm.onZoomRange(dev.toolbox.core.camera.ZoomInfo(ratio = 1f, min = 0.6f, max = 10f))
        vm.zoomIn(1000f, 800f)
        assertEquals(1.5f, vm.state.value.zoom, 0f)
        vm.pinch(4f)
        assertEquals(6f, vm.state.value.zoom, 1e-5f)
        vm.freeze(null)
        assertTrue(vm.state.value.freezeFailed)
        assertFalse(vm.state.value.frozen)
        vm.toggleTorch()
        assertTrue(vm.state.value.torch)
        vm.onBackground()
        assertFalse(vm.state.value.torch)
    }
}
