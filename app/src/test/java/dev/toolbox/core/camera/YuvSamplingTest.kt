package dev.toolbox.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class YuvSamplingTest {

    /** 按函数填一个平面，带行尾填充（rowStride > width × pixelStride），像真实相机缓冲区那样。 */
    private fun plane(width: Int, height: Int, pixelStride: Int = 1, padding: Int = 16, value: (Int, Int) -> Int): PlaneView {
        val rowStride = width * pixelStride + padding
        val bytes = ByteArray(rowStride * height) { 0x55 }
        for (y in 0 until height) for (x in 0 until width) bytes[y * rowStride + x * pixelStride] = value(x, y).toByte()
        return PlaneView(ByteBuffer.wrap(bytes), rowStride, pixelStride, width, height)
    }

    @Test
    fun centerSquareIsCenteredAndSizedByShortSide() {
        val r = YuvSampling.centerSquare(640, 480, 0.1f)
        assertEquals(48, r.width)
        assertEquals(48, r.height)
        assertEquals(296, r.left)
        assertEquals(216, r.top)
        // 太小时至少 2 像素，太大时不超过短边
        assertEquals(2, YuvSampling.centerSquare(10, 10, 0f).width)
        assertEquals(10, YuvSampling.centerSquare(20, 10, 5f).width)
    }

    @Test
    fun meanOfUniformPatchConvertsToRgb() {
        // 交错的 UV（pixelStride 2）：真机常见的 NV21 / NV12 布局
        val y = plane(64, 48) { _, _ -> 120 }
        val u = plane(32, 24, pixelStride = 2) { _, _ -> 100 }
        val v = plane(32, 24, pixelStride = 2) { _, _ -> 170 }
        val m = YuvSampling.mean(y, u, v, PixelRect(10, 10, 30, 30), step = 1)
        assertEquals(400, m.count)
        assertEquals(120.0, m.y, 1e-9)
        assertEquals(100.0, m.u, 1e-9)
        assertEquals(170.0, m.v, 1e-9)
        val rgb = m.toRgb()
        assertEquals(ColorMath.yuvToRgb(120.0, 100.0, 170.0), rgb)
    }

    @Test
    fun meanUsesSubsampledChromaAtHalfCoordinates() {
        // 左半边色度 50，右半边 200；区域只覆盖右半边时只能读到 200
        val y = plane(64, 48) { x, _ -> x }
        val u = plane(32, 24) { cx, _ -> if (cx < 16) 50 else 200 }
        val v = plane(32, 24) { _, _ -> 128 }
        val m = YuvSampling.mean(y, u, v, PixelRect(32, 0, 64, 48), step = 2)
        assertEquals(200.0, m.u, 1e-9)
        // 取样列 32, 34, …, 62 的平均
        assertEquals(47.0, m.y, 1e-9)
    }

    @Test
    fun meanClipsToFrameAndReportsEmpty() {
        val y = plane(8, 8) { _, _ -> 10 }
        val u = plane(4, 4) { _, _ -> 128 }
        val v = plane(4, 4) { _, _ -> 128 }
        val clipped = YuvSampling.mean(y, u, v, PixelRect(-4, -4, 4, 4), step = 1)
        assertEquals(16, clipped.count)
        val empty = YuvSampling.mean(y, u, v, PixelRect(10, 10, 20, 20), step = 1)
        assertEquals(0, empty.count)
        assertTrue(empty.y.isNaN())
    }

    @Test
    fun oddSizedFrameDoesNotReadPastChromaPlane() {
        // 奇数尺寸：色度平面是 (w+1)/2，最后一列 / 行不能越界
        val y = plane(7, 5) { _, _ -> 90 }
        val u = plane(4, 3) { _, _ -> 128 }
        val v = plane(4, 3) { _, _ -> 128 }
        val m = YuvSampling.mean(y, u, v, PixelRect(0, 0, 7, 5), step = 1)
        assertEquals(35, m.count)
        assertEquals(90.0, m.y, 1e-9)
    }
}
