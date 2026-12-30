package dev.toolbox.core.camera

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 8 位 sRGB 颜色，每个分量 0..255。 */
data class Rgb(val r: Int, val g: Int, val b: Int) {
    init {
        require(r in 0..255 && g in 0..255 && b in 0..255) { "分量超出 0..255：$r $g $b" }
    }

    /** 「#RRGGBB」，大写。 */
    val hex: String get() = ColorMath.toHex(this)

    /** 不透明的 ARGB 整数，给 `Color(argb)` 用。 */
    val argb: Int get() = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

/** HSL：色相 0..360（度）、饱和度和明度 0..1。 */
data class Hsl(val h: Double, val s: Double, val l: Double)

/** CIELAB（D65 白点）。 */
data class Lab(val l: Double, val a: Double, val b: Double)

/**
 * 颜色换算，纯函数。相机工具（取色、色温）和颜色发生器共用。
 * 约定：sRGB 编码值 0..1 或 0..255，线性值 0..1，XYZ 以白色 Y = 1 归一。
 */
object ColorMath {

    /**
     * JFIF（全范围 BT.601）的 YCbCr → 8 位 RGB，超出范围的夹到 0..255。
     * 相机的 YUV_420_888 输出按 Android 文档就是 JFIF 全范围。
     */
    fun yuvToRgb(y: Double, u: Double, v: Double): Rgb {
        val cb = u - 128.0
        val cr = v - 128.0
        return Rgb(
            channel(y + 1.402 * cr),
            channel(y - 0.344136 * cb - 0.714136 * cr),
            channel(y + 1.772 * cb),
        )
    }

    private fun channel(x: Double): Int = if (x.isNaN()) 0 else x.roundToInt().coerceIn(0, 255)

    private const val HEX = "0123456789ABCDEF"

    fun toHex(c: Rgb): String = charArrayOf(
        '#', HEX[c.r ushr 4], HEX[c.r and 15], HEX[c.g ushr 4], HEX[c.g and 15], HEX[c.b ushr 4], HEX[c.b and 15],
    ).concatToString()

    /** 解析「#RGB」「#RRGGBB」（# 可省，大小写不限，两端空白忽略）；不合法返回 null。 */
    fun parseHex(text: String): Rgb? {
        val s = text.trim()
        val start = if (s.startsWith('#')) 1 else 0
        val count = s.length - start
        if (count != 3 && count != 6) return null
        // 直接累积 3 或 6 个半字节，拖动调色板时无需为每个通道切子串再解析。
        var value = 0
        for (i in start until s.length) {
            val digit = s[i].digitToIntOrNull(16) ?: return null
            value = (value shl 4) or digit
        }
        return if (count == 3) {
            Rgb((value ushr 8) * 17, ((value ushr 4) and 15) * 17, (value and 15) * 17)
        } else {
            Rgb(value ushr 16, (value ushr 8) and 255, value and 255)
        }
    }

    fun rgbToHsl(c: Rgb): Hsl {
        val r = c.r / 255.0
        val g = c.g / 255.0
        val b = c.b / 255.0
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2
        val d = mx - mn
        if (d == 0.0) return Hsl(0.0, 0.0, l)
        val s = d / (1 - abs(2 * l - 1))
        val h = when (mx) {
            r -> 60 * (((g - b) / d).mod(6.0))
            g -> 60 * ((b - r) / d + 2)
            else -> 60 * ((r - g) / d + 4)
        }
        return Hsl(h.mod(360.0), s.coerceIn(0.0, 1.0), l)
    }

    fun hslToRgb(hsl: Hsl): Rgb {
        val h = hsl.h.mod(360.0)
        val s = hsl.s.coerceIn(0.0, 1.0)
        val l = hsl.l.coerceIn(0.0, 1.0)
        val c = (1 - abs(2 * l - 1)) * s
        val x = c * (1 - abs((h / 60).mod(2.0) - 1))
        val m = l - c / 2
        val (r, g, b) = when {
            h < 60 -> Triple(c, x, 0.0)
            h < 120 -> Triple(x, c, 0.0)
            h < 180 -> Triple(0.0, c, x)
            h < 240 -> Triple(0.0, x, c)
            h < 300 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        return Rgb(channel((r + m) * 255), channel((g + m) * 255), channel((b + m) * 255))
    }

    /** sRGB 编码值（0..1）→ 线性（IEC 61966-2-1）。 */
    fun srgbToLinear(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    /** 线性 → sRGB 编码值（0..1）。 */
    fun linearToSrgb(c: Double): Double =
        if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055

    /** 只有 8 位整数通道才能查表。连续的校准数据仍由 srgbToLinear 直接换算。 */
    private object ByteChannels {
        val linear = DoubleArray(256) { srgbToLinear(it / 255.0) }
    }

    /** WCAG 的相对亮度，0（黑）..1（白）。 */
    fun relativeLuminance(c: Rgb): Double {
        val rgb = ByteChannels.linear
        val r = rgb[c.r]
        val g = rgb[c.g]
        val b = rgb[c.b]
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** WCAG 对比度，1..21。 */
    fun contrastRatio(luminanceA: Double, luminanceB: Double): Double {
        val hi = max(luminanceA, luminanceB)
        val lo = min(luminanceA, luminanceB)
        return (hi + 0.05) / (lo + 0.05)
    }

    /** 线性 sRGB（D65）→ CIE XYZ。白色 (1, 1, 1) → Y = 1。 */
    fun linearRgbToXyz(r: Double, g: Double, b: Double): DoubleArray = doubleArrayOf(
        0.4124564 * r + 0.3575761 * g + 0.1804375 * b,
        0.2126729 * r + 0.7151522 * g + 0.0721750 * b,
        0.0193339 * r + 0.1191920 * g + 0.9503041 * b,
    )

    /** D65 白点的 XYZ（Y = 1）。 */
    private const val XN = 0.95047
    private const val YN = 1.0
    private const val ZN = 1.08883

    fun xyzToLab(x: Double, y: Double, z: Double): Lab {
        fun f(t: Double): Double {
            val d = 6.0 / 29.0
            return if (t > d * d * d) cbrt(t) else t / (3 * d * d) + 4.0 / 29.0
        }
        val fx = f(x / XN)
        val fy = f(y / YN)
        val fz = f(z / ZN)
        return Lab(116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz))
    }

    fun rgbToLab(c: Rgb): Lab {
        val rgb = ByteChannels.linear
        val xyz = linearRgbToXyz(rgb[c.r], rgb[c.g], rgb[c.b])
        return xyzToLab(xyz[0], xyz[1], xyz[2])
    }

    /**
     * CIEDE2000 色差（Sharma、Wu、Dalal 2005 的写法），kL = kC = kH = 1。
     * 找「最接近的颜色名」用：比直接算 Lab 距离更接近人眼，蓝紫一带尤其明显。
     */
    fun deltaE2000(p: Lab, q: Lab): Double = deltaE2000(p, q, hypot(p.a, p.b), hypot(q.a, q.b))

    /** 与一整张色表比较时，原始彩度可以各算一次。 */
    internal fun deltaE2000(p: Lab, q: Lab, c1: Double, c2: Double): Double {
        val cMean = (c1 + c2) / 2
        val c7 = cMean.pow(7)
        val g = 0.5 * (1 - sqrt(c7 / (c7 + 25.0.pow(7))))
        val a1 = (1 + g) * p.a
        val a2 = (1 + g) * q.a
        val c1p = hypot(a1, p.b)
        val c2p = hypot(a2, q.b)
        fun hue(b: Double, a: Double): Double =
            if (b == 0.0 && a == 0.0) 0.0 else Math.toDegrees(atan2(b, a)).mod(360.0)
        val h1 = hue(p.b, a1)
        val h2 = hue(q.b, a2)

        val dL = q.l - p.l
        val dC = c2p - c1p
        val dhRaw = when {
            c1p * c2p == 0.0 -> 0.0
            abs(h2 - h1) <= 180 -> h2 - h1
            h2 - h1 > 180 -> h2 - h1 - 360
            else -> h2 - h1 + 360
        }
        val dH = 2 * sqrt(c1p * c2p) * sin(Math.toRadians(dhRaw / 2))

        val lMean = (p.l + q.l) / 2
        val cpMean = (c1p + c2p) / 2
        val hMean = when {
            c1p * c2p == 0.0 -> h1 + h2
            abs(h1 - h2) <= 180 -> (h1 + h2) / 2
            h1 + h2 < 360 -> (h1 + h2 + 360) / 2
            else -> (h1 + h2 - 360) / 2
        }
        val t = 1 - 0.17 * cos(Math.toRadians(hMean - 30)) +
            0.24 * cos(Math.toRadians(2 * hMean)) +
            0.32 * cos(Math.toRadians(3 * hMean + 6)) -
            0.20 * cos(Math.toRadians(4 * hMean - 63))
        val dTheta = 30 * exp(-((hMean - 275) / 25).pow(2))
        val cp7 = cpMean.pow(7)
        val rc = 2 * sqrt(cp7 / (cp7 + 25.0.pow(7)))
        val sl = 1 + 0.015 * (lMean - 50).pow(2) / sqrt(20 + (lMean - 50).pow(2))
        val sc = 1 + 0.045 * cpMean
        val sh = 1 + 0.015 * cpMean * t
        val rt = -sin(Math.toRadians(2 * dTheta)) * rc
        val l = dL / sl
        val c = dC / sc
        val h = dH / sh
        return sqrt(l * l + c * c + h * h + rt * c * h)
    }
}
