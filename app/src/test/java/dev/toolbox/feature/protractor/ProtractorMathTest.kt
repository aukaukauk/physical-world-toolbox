package dev.toolbox.feature.protractor

import androidx.compose.ui.graphics.ImageBitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class ProtractorMathTest {

    @Test
    fun `screen offsets map to counter-clockwise degrees`() {
        // 屏幕 y 向下：手指在顶点正上方（dy < 0）是 90°
        assertEquals(0f, ProtractorMath.angleOf(100f, 0f)!!, 1e-4f)
        assertEquals(90f, ProtractorMath.angleOf(0f, -100f)!!, 1e-4f)
        assertEquals(180f, ProtractorMath.angleOf(-100f, 0f)!!, 1e-4f)
        assertEquals(270f, ProtractorMath.angleOf(0f, 100f)!!, 1e-4f)
        assertEquals(45f, ProtractorMath.angleOf(50f, -50f)!!, 1e-4f)
        assertEquals(315f, ProtractorMath.angleOf(50f, 50f)!!, 1e-4f)
    }

    @Test
    fun `touches on the vertex give no direction`() {
        assertNull(ProtractorMath.angleOf(0f, 0f))
        assertNull(ProtractorMath.angleOf(0.3f, -0.3f))
        assertNull(ProtractorMath.angleOf(Float.NaN, 10f))
    }

    @Test
    fun `normalize wraps into 0 until 360`() {
        assertEquals(350f, ProtractorMath.normalize(-10f), 1e-4f)
        assertEquals(0f, ProtractorMath.normalize(360f), 0f)
        assertEquals(30f, ProtractorMath.normalize(750f), 1e-3f)
        assertEquals(0f, ProtractorMath.normalize(-0f), 0f)
    }

    @Test
    fun `half circle keeps arms above the baseline`() {
        assertEquals(120f, ProtractorMath.constrainHalf(120f), 0f)
        assertEquals(180f, ProtractorMath.constrainHalf(200f), 0f)
        assertEquals(0f, ProtractorMath.constrainHalf(300f), 0f)
        assertEquals(0f, ProtractorMath.constrainHalf(-20f), 0f)
    }

    @Test
    fun `half circle reads the angle between the arms`() {
        assertEquals(60f, ProtractorMath.angleBetween(0f, 60f, fullCircle = false), 1e-4f)
        assertEquals(60f, ProtractorMath.angleBetween(60f, 0f, fullCircle = false), 1e-4f)
        assertEquals(37.5f, ProtractorMath.angleBetween(100f, 137.5f, fullCircle = false), 1e-4f)
        assertEquals(180f, ProtractorMath.angleBetween(0f, 180f, fullCircle = false), 0f)
    }

    @Test
    fun `full circle reads counter-clockwise from the first arm`() {
        assertEquals(60f, ProtractorMath.angleBetween(0f, 60f, fullCircle = true), 1e-4f)
        assertEquals(300f, ProtractorMath.angleBetween(60f, 0f, fullCircle = true), 1e-4f)
        assertEquals(20f, ProtractorMath.angleBetween(350f, 10f, fullCircle = true), 1e-3f)
        assertEquals(0f, ProtractorMath.angleBetween(90f, 90f, fullCircle = true), 0f)
    }

    @Test
    fun `the nearest arm is picked up`() {
        assertEquals(Arm.FIRST, ProtractorMath.nearestArm(10f, 0f, 60f))
        assertEquals(Arm.SECOND, ProtractorMath.nearestArm(50f, 0f, 60f))
        // 跨过 0°：350° 离 0° 只有 10°
        assertEquals(Arm.FIRST, ProtractorMath.nearestArm(350f, 0f, 60f))
        // 一样近拿第二条
        assertEquals(Arm.SECOND, ProtractorMath.nearestArm(30f, 0f, 60f))
        assertEquals(20f, ProtractorMath.separation(350f, 10f), 1e-3f)
        assertEquals(180f, ProtractorMath.separation(0f, 180f), 0f)
    }

    @Test
    fun `signed delta takes the short way round`() {
        assertEquals(20f, ProtractorMath.signedDelta(350f, 10f), 1e-3f)
        assertEquals(-20f, ProtractorMath.signedDelta(10f, 350f), 1e-3f)
        assertEquals(180f, ProtractorMath.signedDelta(0f, 180f), 0f)
        assertEquals(-90f, ProtractorMath.signedDelta(90f, 0f), 1e-4f)
    }

    @Test
    fun `dragging past an end of the half circle stops there`() {
        assertEquals(180f, ProtractorMath.rotate(170f, 30f, fullCircle = false), 0f)
        assertEquals(0f, ProtractorMath.rotate(10f, -30f, fullCircle = false), 0f)
        assertEquals(100f, ProtractorMath.rotate(60f, 40f, fullCircle = false), 1e-4f)
        // 整圆绕过 0°
        assertEquals(10f, ProtractorMath.rotate(350f, 20f, fullCircle = true), 1e-3f)
        assertEquals(340f, ProtractorMath.rotate(10f, -30f, fullCircle = true), 1e-3f)
    }

    @Test
    fun `sweep runs from the smaller arm in half mode`() {
        assertEquals(30f to 90f, ProtractorMath.sweep(120f, 30f, fullCircle = false))
        val (start, extent) = ProtractorMath.sweep(300f, 30f, fullCircle = true)
        assertEquals(300f, start, 1e-4f)
        assertEquals(90f, extent, 1e-4f)
    }

    @Test
    fun `readings have one decimal and never show 360`() {
        assertEquals("37.5", ProtractorMath.format(37.46f))
        assertEquals("0.0", ProtractorMath.format(359.97f))
        assertEquals("359.9", ProtractorMath.format(359.94f))
        assertEquals("180.0", ProtractorMath.formatHalf(180f))
        assertEquals("180.0", ProtractorMath.formatHalf(180.04f))
        assertEquals("0.0", ProtractorMath.formatHalf(-0.01f))
        assertEquals("—", ProtractorMath.format(Float.NaN))
        assertEquals("—", ProtractorMath.formatHalf(Float.NaN))
    }

    @Test
    fun `view model keeps arms in range and respects the lock`() {
        val vm = ProtractorViewModel(hasCamera = true)
        assertEquals("60.0", vm.state.value.angleText)

        vm.moveArm(Arm.SECOND, 250f)
        assertEquals(180f, vm.state.value.second, 0f)
        assertEquals("180.0", vm.state.value.angleText)

        vm.toggleFullCircle()
        vm.moveArm(Arm.FIRST, 300f)
        // 整圆：从 300° 逆时针转到 180° 是 240°
        assertEquals("240.0", vm.state.value.angleText)
        // 换回半圆：基线下方的边贴到近的一头
        vm.toggleFullCircle()
        assertEquals(0f, vm.state.value.first, 0f)

        vm.setLocked(true)
        assertFalse(vm.state.value.armsMovable)
        vm.moveArm(Arm.SECOND, 90f)
        assertEquals(180f, vm.state.value.second, 0f)

        // 相机量角：锁定是定格画面，边照样能拖；换方式会解锁
        vm.selectMode(ProtractorMode.CAMERA)
        assertFalse(vm.state.value.locked)
        vm.setLocked(true)
        assertTrue(vm.state.value.armsMovable)
        vm.moveArm(Arm.SECOND, 90f)
        assertEquals(90f, vm.state.value.second, 0f)
    }

    /** 定格的画面和「定格」状态都在 ViewModel 里：页面重建（配置变化）后两者一致；解除定格、换方式时一起丢掉。 */
    @Test
    fun `frozen frame lives and dies with the camera lock`() {
        val vm = ProtractorViewModel(hasCamera = true)
        vm.selectMode(ProtractorMode.CAMERA)
        val frame = fakeBitmap()
        vm.freeze(frame)
        assertTrue(vm.state.value.locked)
        assertSame(frame, vm.frozenFrame.value)

        vm.setLocked(false)
        assertFalse(vm.state.value.locked)
        assertNull(vm.frozenFrame.value)

        vm.freeze(fakeBitmap())
        vm.selectMode(ProtractorMode.SCREEN)
        assertFalse(vm.state.value.locked)
        assertNull(vm.frozenFrame.value)
    }

    /** 测试里只看引用，不画：用代理代替真的位图（JVM 上建不了 Android 的 Bitmap）。 */
    private fun fakeBitmap(): ImageBitmap =
        Proxy.newProxyInstance(ImageBitmap::class.java.classLoader, arrayOf(ImageBitmap::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "FakeBitmap"
                else -> throw UnsupportedOperationException(method.name)
            }
        } as ImageBitmap

    @Test
    fun `camera mode is unavailable without a back camera`() {
        val vm = ProtractorViewModel(hasCamera = false)
        vm.selectMode(ProtractorMode.CAMERA)
        assertEquals(ProtractorMode.SCREEN, vm.state.value.mode)
    }
}
