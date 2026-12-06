package dev.toolbox.ui.components

import kotlin.math.abs

/**
 * 测试用的 sp 和像素换算，和 Compose 在手机上排文字时一样（`Density(context)` 用的 FontScaleConverterFactory）：
 * 字体倍数不到 1.03 时线性；1.15、1.3、1.5、1.8、2 倍查下面的表，表里两点之间线性插值，
 * 比表里最小的字号还小时从 0 插值，比最大的还大时按最后一点的倍数。大字号放大得少，所以不是线性的。
 */
internal class TestFontScaling(private val density: Float, val fontScale: Float) {
    private val table: Pair<FloatArray, FloatArray>? = if (fontScale < 1.03f) {
        null
    } else {
        Tables.entries.firstOrNull { abs(it.key - fontScale) < 1e-3f }?.let { CommonSp to it.value }
            ?: error("没有 $fontScale 倍的表")
    }

    fun spToDp(sp: Float): Float = table?.let { (from, to) -> lookup(sp, from, to) } ?: (sp * fontScale)

    fun dpToSp(dp: Float): Float = table?.let { (from, to) -> lookup(dp, to, from) } ?: (dp / fontScale)

    fun spToPx(sp: Float): Float = spToDp(sp) * density

    fun pxToSp(px: Float): Float = dpToSp(px / density)

    override fun toString(): String = "density=$density fontScale=$fontScale"

    private companion object {
        val CommonSp = floatArrayOf(8f, 10f, 12f, 14f, 18f, 20f, 24f, 30f, 100f)
        val Tables = mapOf(
            1.15f to floatArrayOf(9.2f, 11.5f, 13.8f, 16.4f, 19.8f, 21.8f, 25.2f, 30f, 100f),
            1.3f to floatArrayOf(10.4f, 13f, 15.6f, 18.8f, 21.6f, 23.6f, 26.4f, 30f, 100f),
            1.5f to floatArrayOf(12f, 15f, 18f, 22f, 24f, 26f, 28f, 30f, 100f),
            1.8f to floatArrayOf(14.4f, 18f, 21.6f, 24.4f, 27.6f, 30.8f, 32.8f, 34.8f, 100f),
            2f to floatArrayOf(16f, 20f, 24f, 26f, 30f, 34f, 36f, 38f, 100f),
        )

        fun lookup(value: Float, from: FloatArray, to: FloatArray): Float {
            val index = from.indexOfFirst { it >= value }
            if (index >= 0 && from[index] == value) return to[index]
            if (index < 0) return value * (to.last() / from.last())
            val (startFrom, startTo) = if (index == 0) 0f to 0f else from[index - 1] to to[index - 1]
            val t = ((value - startFrom) / (from[index] - startFrom)).coerceIn(0f, 1f)
            return startTo + (to[index] - startTo) * t
        }
    }
}
