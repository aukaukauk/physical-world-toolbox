package dev.toolbox.feature.qrtransfer

import dev.toolbox.core.camera.CameraFrame
import dev.toolbox.core.camera.PlaneView
import dev.toolbox.feature.barcode.BarcodeLayout
import dev.toolbox.feature.barcode.ModuleGrid
import java.nio.ByteBuffer

/** 测试用：把模块阵画成灰度图（白底、四周静区），或放进一帧相机画面的 Y 平面。 */
internal object QrTestImages {

    /** 每个模块 [scale] 像素、带 4 个模块静区的正方形灰度图；返回像素和边长。 */
    fun render(grid: ModuleGrid, scale: Int): Pair<ByteArray, Int> {
        val quiet = BarcodeLayout.QR_QUIET
        val side = (grid.width + 2 * quiet) * scale
        val pixels = ByteArray(side * side) { 0xFF.toByte() }
        for (y in 0 until grid.height) for (x in 0 until grid.width) {
            if (!grid[x, y]) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                pixels[((y + quiet) * scale + dy) * side + (x + quiet) * scale + dx] = 0
            }
        }
        return pixels to side
    }

    /**
     * 一帧 [width] × [height] 的相机画面：浅灰底，码居中；Y 平面每行多留 [padding] 字节（模拟 rowStride > width）。
     * [grid] 为 null 时画面里没有码。
     */
    fun cameraFrame(grid: ModuleGrid?, width: Int = 640, height: Int = 480, scale: Int = 5, padding: Int = 32): CameraFrame {
        val stride = width + padding
        val y = ByteArray(stride * height) { 0xC8.toByte() }
        if (grid != null) {
            val (pixels, side) = render(grid, scale)
            val left = (width - side) / 2
            val top = (height - side) / 2
            for (row in 0 until side) pixels.copyInto(y, (top + row) * stride + left, row * side, (row + 1) * side)
        }
        val chroma = PlaneView(ByteBuffer.wrap(ByteArray(width * height / 2)), width, 2, width / 2, height / 2)
        return CameraFrame(
            width = width,
            height = height,
            y = PlaneView(ByteBuffer.wrap(y), stride, 1, width, height),
            u = chroma,
            v = chroma,
            rotationDegrees = 90,
            timestampNanos = 0,
            metadata = null,
        )
    }
}
