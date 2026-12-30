package dev.toolbox.core.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class YuvSamplingTest {

    /** 按函数填一个平面，带行尾填充（rowStride > width × pixelStride），像真实相机缓冲区那样。 */
    private fun plane(width: Int, height: Int, pixelStride: Int = 1, padding: Int = 16, value: (Int, Int) -> Int): PlaneView {
        val rowStride = width * pixelStride + padding
        val bytes = ByteArray(rowStride * height) { 0x55 }
        for (y in 0 until height) for (x in 0 until width) bytes[y * rowStride + x * pixelStride] = value(x, y).toByte()
        return PlaneView(ByteBuffer.wrap(bytes), rowStride, pixelStride, width, height)
    }

    @Test
    fun samplingMatchesPixelDefinitionForOddOriginsClippingAndStrides() {
        val y = plane(53, 47, 1, 9) { x, row -> x * 13 + row }
        val u = plane(27, 24, 2, 3) { x, row -> x + row * 17 }
        val v = plane(27, 24, 3, 4) { x, row -> x * 29 + row * 5 }
        for (step in 1..9) for (left in -1..3) for (top in -1..3) {
            val rect = PixelRect(left, top, 57, 47)
            var sy = 0L
            var su = 0L
            var sv = 0L
            var n = 0
            for (j in maxOf(0, top) until y.height step step) for (i in maxOf(0, left) until y.width step step) {
                sy += y.at(i, j)
                su += u.at(i / 2, j / 2)
                sv += v.at(i / 2, j / 2)
                n++
            }
            val expected = YuvMean(sy.toDouble() / n, su.toDouble() / n, sv.toDouble() / n, n)
            assertEquals(expected, YuvSampling.mean(y, u, v, rect, step))
        }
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
    fun packedReadsStopAtTheFinalSampleAndHonorEachBuffersByteOrder() {
        fun tight(w: Int, h: Int, stride: Int, order: ByteOrder, seed: Int): PlaneView {
            val size = (w * h - 1) * stride + 1
            val b = ByteBuffer.allocateDirect(size).order(order)
            for (i in 0 until size) b.put(i, (i * 79 + seed).toByte())
            b.position(3)
            return PlaneView(b, w * stride, stride, w, h)
        }
        for (step in listOf(2, 4, 8)) for (start in 0..5) {
            val y = tight(45, 5, 1, ByteOrder.BIG_ENDIAN, 34)
            val u = tight(23, 3, 2, ByteOrder.LITTLE_ENDIAN, 114)
            val v = tight(23, 3, 2, ByteOrder.BIG_ENDIAN, 209)
            val mean = YuvSampling.mean(y, u, v, PixelRect(start, 0, 45, 5), step)
            val points = (0..4 step step).flatMap { j -> (start..44 step step).map { i -> i to j } }
            assertEquals(points.size, mean.count)
            assertEquals(points.map { (i, j) -> y.at(i, j) }.average(), mean.y, 0.0)
            assertEquals(points.map { (i, j) -> u.at(i / 2, j / 2) }.average(), mean.u, 0.0)
            assertEquals(points.map { (i, j) -> v.at(i / 2, j / 2) }.average(), mean.v, 0.0)
            for (plane in listOf(y, u, v)) assertEquals(3, plane.buffer.position())
            assertEquals(ByteOrder.LITTLE_ENDIAN, u.buffer.order())
        }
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

    @Test
    fun rowMeansAverageSelectedColumns() {
        val p = plane(10, 4) { x, row -> row * 10 + x }
        val all = YuvSampling.rowMeans(p)
        assertArrayEquals(floatArrayOf(4.5f, 14.5f, 24.5f, 34.5f), all, 1e-5f)
        // 列 2, 5, 8
        val stepped = YuvSampling.rowMeans(p, colFrom = 2, colTo = 10, colStep = 3)
        assertArrayEquals(floatArrayOf(5f, 15f, 25f, 35f), stepped, 1e-5f)
    }

    @Test
    fun rowMeansApplyLookupBeforeAveraging() {
        // 一行一半 0、一半 255：先换成线性再平均是 0.5；先平均再换算会得到约 0.21
        val p = plane(4, 1) { x, _ -> if (x < 2) 0 else 255 }
        val linear = YuvSampling.rowMeans(p, lut = YuvSampling.SRGB_TO_LINEAR)
        assertEquals(0.5f, linear[0], 1e-6f)
        val identity = YuvSampling.rowMeans(p, lut = YuvSampling.IDENTITY)
        assertEquals(0.5f, identity[0], 1e-6f)
    }

    @Test
    fun rowMeansReuseOutputArray() {
        val p = plane(4, 3) { _, _ -> 7 }
        val out = FloatArray(8) { -1f }
        val r = YuvSampling.rowMeans(p, out = out)
        assertTrue(r === out)
        assertEquals(7f, out[2], 0f)
        assertEquals(-1f, out[3], 0f)
    }

    @Test
    fun srgbTableEndpoints() {
        assertEquals(0f, YuvSampling.SRGB_TO_LINEAR[0], 0f)
        assertEquals(1f, YuvSampling.SRGB_TO_LINEAR[255], 1e-6f)
        // 中灰 118 ≈ 18% 反射率
        assertEquals(0.181f, YuvSampling.SRGB_TO_LINEAR[118], 0.002f)
    }
}
