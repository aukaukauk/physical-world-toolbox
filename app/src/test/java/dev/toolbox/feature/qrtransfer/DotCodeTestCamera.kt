package dev.toolbox.feature.qrtransfer

import dev.toolbox.core.camera.CameraFrame
import dev.toolbox.core.camera.PlaneView
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * 测试用的假相机：把一部显示着彩点码的手机拍成一帧 YUV 画面。光的混合都在线性空间里算。
 *
 * @property fill 码的边长占画面短边的多少。
 * @property roll 画面内转多少度；[tiltX]、[tiltY] 是绕横轴、竖轴歪多少度。
 * @property blur 模糊的标准差，像素。
 * @property noise 噪声；[exposure] 大于 1 时亮处会过曝。
 * @property gains 红绿蓝三路的偏色。
 * @property shade 从左到右暗下去多少；[glare] 是一团反光的亮度。
 * @property overlap 混进下一帧多少；[tear] 是画面从上往下多少处开始换成下一帧，1 为不撕裂。
 * @property cover 码的左下角被挡住多少（占边长）。
 * @property bend 镜头畸变，画面角上偏多少。
 */
internal data class DotCodeTestCamera(
    val width: Int = 1280,
    val height: Int = 960,
    val fill: Float = 0.8f,
    val roll: Float = 0f,
    val tiltX: Float = 0f,
    val tiltY: Float = 0f,
    val shiftX: Float = 0f,
    val shiftY: Float = 0f,
    val blur: Float = 1.5f,
    val noise: Float = 0.015f,
    val exposure: Float = 0.9f,
    val gains: List<Float> = listOf(1f, 1f, 1f),
    val shade: Float = 0.1f,
    val glare: Float = 0f,
    val overlap: Float = 0f,
    val tear: Float = 1f,
    val cover: Float = 0f,
    val bend: Float = 0f,
) {
    /** 只有页面、没有码的画面。 */
    fun shootEmpty(seed: Int = 1): CameraFrame = shoot(ByteArray(0), seed = seed)

    fun shoot(colors: ByteArray, next: ByteArray = colors, seed: Int = 1): CameraFrame {
        val inverse = inverseMap()
        val rgb = Array(3) { FloatArray(width * height) }
        val a = FloatArray(3)
        val b = FloatArray(3)
        val scale = width.coerceAtMost(height) * fill / (2 * DotCodeLayout.HALF)
        val diagonal = hypot(width / 2f, height / 2f)
        for (y in 0 until height) for (x in 0 until width) {
            val px = x + 0.5 - width / 2.0
            val py = y + 0.5 - height / 2.0
            val r = hypot(px, py) / diagonal
            val k = 1 + bend * r * r
            val dx = px * k
            val dy = py * k
            val w = inverse[6] * dx + inverse[7] * dy + inverse[8]
            val u = ((inverse[0] * dx + inverse[1] * dy + inverse[2]) / w).toFloat()
            val v = ((inverse[3] * dx + inverse[4] * dy + inverse[5]) / w).toFloat()
            val torn = y > tear * height
            scene(if (torn) next else colors, u, v, scale, a)
            if (overlap > 0) {
                scene(next, u, v, scale, b)
                for (c in 0..2) a[c] += (b[c] - a[c]) * overlap
            }
            for (c in 0..2) rgb[c][y * width + x] = a[c]
        }
        val random = Random(seed)
        for (c in 0..2) {
            soften(rgb[c])
            for (y in 0 until height) for (x in 0 until width) {
                val at = y * width + x
                val light = 1 - shade * x / width
                val spot = glare * exp(-(sq((x - width * 0.42f) / (height * 0.16f)) + sq((y - height * 0.4f) / (height * 0.16f))) / 2)
                val value = rgb[c][at] * light * exposure * gains[c] + spot
                rgb[c][at] = encode(value + noise * gauss(random) * kotlin.math.sqrt(value.coerceAtLeast(0.02f)))
            }
        }
        return yuv(rgb)
    }

    /** 页面：点阵 → 黄卡片 → 米白页面 → 深色按钮、黑边框 → 桌面。 */
    private fun scene(colors: ByteArray, u: Float, v: Float, scale: Float, out: FloatArray) {
        val half = DotCodeLayout.HALF
        val blob = half * (2 * cover)
        if (cover > 0 && u < -half + blob && v > half - blob) return SKIN.copyInto(out).let { }
        if (abs(u) < CARD && abs(v) < CARD && !outsideCorner(u, v)) {
            GROUND.copyInto(out)
            if (colors.isNotEmpty()) dot(colors, u, v, scale, out)
            return
        }
        val color = when {
            abs(u) > 48 || v > 110 || v < -70 -> DESK
            abs(u) > 45.5f -> INK
            v in 72f..86f && abs(u) < 41 -> BUTTON
            else -> PAGE
        }
        color.copyInto(out)
    }

    private fun outsideCorner(u: Float, v: Float): Boolean {
        val dx = abs(u) - (CARD - CARD_CORNER)
        val dy = abs(v) - (CARD - CARD_CORNER)
        return dx > 0 && dy > 0 && hypot(dx, dy) > CARD_CORNER
    }

    private fun dot(colors: ByteArray, u: Float, v: Float, scale: Float, out: FloatArray) {
        val gx = floor(u + DotCodeLayout.GRID / 2f).toInt()
        val gy = floor(v + DotCodeLayout.GRID / 2f).toInt()
        val cell = DotCodeLayout.cellAt(gx, gy)
        if (cell >= 0) {
            val d = hypot(u - DotCodeLayout.centerX(cell), v - DotCodeLayout.centerY(cell))
            blend(out, PALETTE[colors[cell].toInt()], ((DotCodeLayout.DOT_RADIUS - d) * scale + 0.5f).coerceIn(0f, 1f))
        }
        if (maxOf(abs(u), abs(v)) < 24) return
        for (i in DotCodeLayout.borderX.indices) {
            val dx = u - DotCodeLayout.borderX[i]
            val dy = v - DotCodeLayout.borderY[i]
            if (abs(dx) > 0.6f || abs(dy) > 0.6f) continue
            val color = if (DotCodeLayout.borderDark[i]) PALETTE[DotCodeLayout.INK] else PALETTE[DotCodeLayout.WHITE]
            blend(out, color, ((DotCodeLayout.BORDER_DOT_RADIUS - hypot(dx, dy)) * scale + 0.5f).coerceIn(0f, 1f))
        }
    }

    private fun blend(out: FloatArray, color: FloatArray, amount: Float) {
        for (c in 0..2) out[c] += (color[c] - out[c]) * amount
    }

    private fun forwardMap(): DoubleArray {
        val s = minOf(width, height) * fill / (2.0 * DotCodeLayout.HALF)
        val a = Math.toRadians(roll.toDouble())
        val p = Math.toRadians(tiltX.toDouble())
        val q = Math.toRadians(tiltY.toDouble())
        // 先绕竖轴、横轴歪，再在画面里转
        val x = doubleArrayOf(cos(q), 0.0, -sin(q))
        val y = doubleArrayOf(sin(p) * sin(q), cos(p), sin(p) * cos(q))
        fun spin(t: DoubleArray) = doubleArrayOf(t[0] * cos(a) - t[1] * sin(a), t[0] * sin(a) + t[1] * cos(a), t[2])
        val ex = spin(x)
        val ey = spin(y)
        val focal = 1100.0
        return doubleArrayOf(
            ex[0] * s, ey[0] * s, shiftX * width.toDouble(),
            ex[1] * s, ey[1] * s, shiftY * height.toDouble(),
            ex[2] * s / focal, ey[2] * s / focal, 1.0,
        )
    }

    private fun inverseMap(): DoubleArray {
        val h = forwardMap()
        return doubleArrayOf(
            h[4] * h[8] - h[5] * h[7], h[2] * h[7] - h[1] * h[8], h[1] * h[5] - h[2] * h[4],
            h[5] * h[6] - h[3] * h[8], h[0] * h[8] - h[2] * h[6], h[2] * h[3] - h[0] * h[5],
            h[3] * h[7] - h[4] * h[6], h[1] * h[6] - h[0] * h[7], h[0] * h[4] - h[1] * h[3],
        )
    }

    private fun soften(p: FloatArray) {
        if (blur <= 0) return
        val n = (blur * 3).roundToInt().coerceAtLeast(1)
        val w = FloatArray(2 * n + 1) { exp(-sq((it - n) / blur) / 2) }
        val total = w.sum()
        val line = FloatArray(maxOf(width, height))
        for (pass in 0..1) {
            val count = if (pass == 0) height else width
            val length = if (pass == 0) width else height
            val step = if (pass == 0) 1 else width
            for (row in 0 until count) {
                val base = if (pass == 0) row * width else row
                for (i in 0 until length) line[i] = p[base + i * step]
                for (i in 0 until length) {
                    var s = 0f
                    for (j in -n..n) s += w[j + n] * line[(i + j).coerceIn(0, length - 1)]
                    p[base + i * step] = s / total
                }
            }
        }
    }

    private fun yuv(rgb: Array<FloatArray>): CameraFrame {
        val stride = width + 32
        val luma = ByteArray(stride * height)
        val chroma = ByteArray(width * height / 2 + 2)
        for (y in 0 until height) for (x in 0 until width) {
            val at = y * width + x
            luma[y * stride + x] = byte(0.299f * rgb[0][at] + 0.587f * rgb[1][at] + 0.114f * rgb[2][at])
        }
        for (y in 0 until height / 2) for (x in 0 until width / 2) {
            val m = FloatArray(3) { c ->
                val at = 2 * y * width + 2 * x
                (rgb[c][at] + rgb[c][at + 1] + rgb[c][at + width] + rgb[c][at + width + 1]) / 4
            }
            chroma[y * width + 2 * x] = byte(0.502f - 0.1687f * m[0] - 0.3313f * m[1] + 0.5f * m[2])
            chroma[y * width + 2 * x + 1] = byte(0.502f + 0.5f * m[0] - 0.4187f * m[1] - 0.0813f * m[2])
        }
        return CameraFrame(
            width, height,
            PlaneView(ByteBuffer.wrap(luma), stride, 1, width, height),
            PlaneView(ByteBuffer.wrap(chroma), width, 2, width / 2, height / 2),
            PlaneView(ByteBuffer.wrap(chroma, 1, chroma.size - 1).slice(), width, 2, width / 2, height / 2),
            rotationDegrees = 90, timestampNanos = 0, metadata = null,
        )
    }

    private fun byte(v: Float): Byte = (v * 255).roundToInt().coerceIn(0, 255).toByte()

    private fun sq(v: Float) = v * v

    private fun gauss(r: Random): Float = (r.nextFloat() + r.nextFloat() + r.nextFloat() + r.nextFloat() - 2) * 1.732f

    companion object {
        private const val CARD = DotCodeLayout.HALF + 3.6f
        private const val CARD_CORNER = 16f

        private fun linear(rgb: Int) = FloatArray(3) { decode((rgb shr (16 - 8 * it) and 0xFF) / 255f) }
        private fun decode(v: Float) = if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
        private fun encode(v: Float): Float {
            val x = v.coerceIn(0f, 1f)
            return if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1 / 2.4f) - 0.055f
        }

        private val PALETTE = Array(DotCodeLayout.COLORS) { linear(DotCodeLayout.palette[it]) }
        private val GROUND = linear(DotCodeLayout.GROUND)
        private val PAGE = linear(0xF3F1ED)
        private val BUTTON = linear(0x43507A)
        private val INK = linear(0x101010)
        private val DESK = linear(0x8A7660)
        private val SKIN = linear(0xD9A98A)
    }
}
