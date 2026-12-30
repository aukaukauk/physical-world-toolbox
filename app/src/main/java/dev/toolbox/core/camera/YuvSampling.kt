package dev.toolbox.core.camera

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 亮度平面上的一个矩形，左闭右开。 */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * 一块区域的平均 Y、U、V（0..255，U / V 以 128 为零点）。
 * 平均值是对编码后的值求的（和一般取色工具一样），不是线性光。
 */
data class YuvMean(val y: Double, val u: Double, val v: Double, val count: Int) {
    /** 换成 8 位 sRGB（JFIF 全范围的 BT.601 公式）。 */
    fun toRgb(): Rgb = ColorMath.yuvToRgb(y, u, v)
}

/**
 * 从 YUV 平面直接取样，不做整帧 RGB 转换：只读需要的那些字节，逐帧做也不费电。
 * 纯函数，单元测试覆盖。
 */
object YuvSampling {

    /** 画面中心的正方形，边长是短边的 [fraction]（至少 2 个像素）。 */
    fun centerSquare(width: Int, height: Int, fraction: Float): PixelRect {
        val side = (min(width, height) * fraction).roundToInt().coerceIn(2, min(width, height))
        val left = (width - side) / 2
        val top = (height - side) / 2
        return PixelRect(left, top, left + side, top + side)
    }

    /** 一帧里某块区域的平均颜色。 */
    fun mean(frame: CameraFrame, rect: PixelRect, step: Int = 2): YuvMean = mean(frame.y, frame.u, frame.v, rect, step)

    /**
     * 区域内每隔 [step] 个像素取一个点，平均 Y 和对应位置的 U、V（4:2:0，色度在 2 × 2 下采样的平面上取 (x/2, y/2)）。
     * 区域超出画面的部分被裁掉；裁完是空的返回 count = 0、值为 NaN。
     */
    fun mean(y: PlaneView, u: PlaneView, v: PlaneView, rect: PixelRect, step: Int = 2): YuvMean {
        require(step >= 1)
        val left = max(rect.left, 0)
        val top = max(rect.top, 0)
        val right = min(rect.right, y.width)
        val bottom = min(rect.bottom, y.height)
        var sy = 0L
        var su = 0L
        var sv = 0L
        var n = 0
        var row = top
        while (row < bottom) {
            val cy = min(row shr 1, u.height - 1)
            var col = left
            while (col < right) {
                val cx = min(col shr 1, u.width - 1)
                sy += y.at(col, row)
                su += u.at(cx, cy)
                sv += v.at(cx, cy)
                n++
                col += step
            }
            row += step
        }
        if (n == 0) return YuvMean(Double.NaN, Double.NaN, Double.NaN, 0)
        return YuvMean(sy.toDouble() / n, su.toDouble() / n, sv.toDouble() / n, n)
    }
}
