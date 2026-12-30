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
        // 取色和色温的步长均为偶数，每一行最后取到的列和色度平面上的步长都是固定的。
        // 非常规平面（边缘需要夹取）和奇数步长仍按逐点定义取样。
        if (step % 2 == 0 && right > left && bottom > top &&
            (right - 1) shr 1 < u.width && (bottom - 1) shr 1 < u.height
        ) {
            val columns = (right - left - 1) / step + 1
            val rows = (bottom - top - 1) / step + 1
            val count = rows * columns
            val cx = left shr 1
            val cy = top shr 1
            return YuvMean(
                y.sampleSum(left, top, columns, rows, step).toDouble() / count,
                u.sampleSum(cx, cy, columns, rows, step / 2).toDouble() / count,
                v.sampleSum(cx, cy, columns, rows, step / 2).toDouble() / count,
                count,
            )
        }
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

    private fun PlaneView.sampleSum(left: Int, top: Int, columns: Int, rows: Int, step: Int): Long {
        val dx = pixelStride * step
        val dy = rowStride * step
        val row = top * rowStride + left * pixelStride
        if (dx == 2 || dx == 4) return groupSum(row, dx, dy, columns, rows)
        return byteSum(row, dx, dy, columns, rows)
    }

    private fun PlaneView.byteSum(first: Int, dx: Int, dy: Int, columns: Int, rows: Int): Long {
        var row = first
        val pixels = buffer
        var sum = 0L
        repeat(rows) {
            var at = row
            repeat(columns) {
                sum += pixels.get(at).toInt() and 0xff
                at += dx
            }
            row += dy
        }
        return sum
    }

    /**
     * 一次读八字节，步长 2 取第 0、2、4、6 个，步长 4 取第 0、4 个。
     * 端序只影响移位方向对应的位置。每对的和最大 510，不会向相邻的 16 位进位。
     * 绝对下标读取，不改相机的 position 和端序。
     */
    private fun PlaneView.groupSum(first: Int, dx: Int, dy: Int, columns: Int, rows: Int): Long {
        var row = first
        val pixels = buffer
        val shift = if (pixels.order() == java.nio.ByteOrder.BIG_ENDIAN) (dx - 1) * 8 else 0
        val mask = if (dx == 4) 0x000000ff000000ffL else 0x00ff00ff00ff00ffL
        val group = 8 / dx
        // 每行保留最后一个取样点，不跨越没有填充的行尾。
        val blocks = (columns - 1) / group
        val tail = columns - blocks * group
        var sum = 0L
        repeat(rows) {
            var at = row
            repeat(blocks) {
                val lanes = (pixels.getLong(at) ushr shift) and mask
                val pair = lanes + (lanes ushr 16)
                sum += (pair and 0xffff) + ((pair ushr 32) and 0xffff)
                at += 8
            }
            repeat(tail) {
                sum += pixels.get(at).toInt() and 0xff
                at += dx
            }
            row += dy
        }
        return sum
    }

    /**
     * 每一行的平均值（卷帘快门的条纹分析用）：只看 [colFrom, colTo) 这些列，每 [colStep] 列取一个。
     * 给了 [lut]（256 项）时先查表再平均，例如把编码值换成线性亮度——非线性的换算必须在平均之前做。
     *
     * @param out 可复用的输出数组，长度至少是行数；为 null 时新建。
     */
    fun rowMeans(
        plane: PlaneView,
        colFrom: Int = 0,
        colTo: Int = plane.width,
        colStep: Int = 1,
        lut: FloatArray? = null,
        out: FloatArray? = null,
    ): FloatArray {
        require(colStep >= 1)
        require(lut == null || lut.size >= 256)
        val from = colFrom.coerceIn(0, plane.width)
        val to = colTo.coerceIn(from, plane.width)
        val result = if (out != null && out.size >= plane.height) out else FloatArray(plane.height)
        val count = if (to > from) (to - from + colStep - 1) / colStep else 0
        for (row in 0 until plane.height) {
            if (count == 0) {
                result[row] = Float.NaN
                continue
            }
            val base = row * plane.rowStride
            var sum = 0.0
            var col = from
            while (col < to) {
                val value = plane.buffer.get(base + col * plane.pixelStride).toInt() and 0xFF
                sum += if (lut != null) lut[value].toDouble() else value.toDouble()
                col += colStep
            }
            result[row] = (sum / count).toFloat()
        }
        return result
    }

    /** 把 8 位编码值按 sRGB 曲线换成 0..1 的线性亮度的查找表（色调曲线关不掉时的近似）。 */
    val SRGB_TO_LINEAR: FloatArray = FloatArray(256) { ColorMath.srgbToLinear(it / 255.0).toFloat() }

    /** 直接把 8 位值换成 0..1（输出本来就是线性时用）。 */
    val IDENTITY: FloatArray = FloatArray(256) { it / 255f }
}
