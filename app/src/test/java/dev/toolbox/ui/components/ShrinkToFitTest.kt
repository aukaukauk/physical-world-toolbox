package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShrinkToFitTest {

    /** 常见的屏幕密度 × 字体缩放，和读数样式的字号。 */
    private val densities = listOf(1f, 1.5f, 2f, 2.625f, 2.75f, 3f, 3.5f, 4f)
    private val fontScales = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)
    private val maxSizes = listOf(11f, 14f, 16f, 18f, 24f, 28f, 30f, 36f, 44f, 64f, 72f, 104f)

    private inline fun forEachConfig(block: (min: Float, max: Float, step: Float) -> Unit) {
        for (d in densities) for (s in fontScales) for (max in maxSizes) {
            val px = d * s
            block(minOf(10f, max) * px, max * px, 1f * px)
        }
    }

    @Test
    fun `fitting text gets the same size as step based, with one layout`() {
        forEachConfig { min, max, step ->
            var calls = 0
            val fast = shrinkToFitFontSizePx(min, max, step) { calls++; true }
            val reference = stepBasedFontSizePx(min, max, step) { true }
            assertEquals("min=$min max=$max step=$step", reference, fast, 0f)
            assertEquals(1, calls)
        }
    }

    @Test
    fun `text that must shrink gets the same size as step based`() {
        forEachConfig { min, max, step ->
            // 「放得下」的门槛在最小到最大字号之间的各处（包括正好落在某一档上）
            for (k in 0..40) {
                val limit = min + (max - min) * k / 40f
                val fits = { size: Float -> size <= limit }
                assertEquals(
                    "min=$min max=$max limit=$limit",
                    stepBasedFontSizePx(min, max, step, fits),
                    shrinkToFitFontSizePx(min, max, step, fits),
                    0f,
                )
            }
        }
    }

    @Test
    fun `step based lands on whole steps and never above what fits`() {
        val px = 2.625f
        val size = stepBasedFontSizePx(10f * px, 104f * px, px) { it <= 57.3f * px }
        assertEquals(57f * px, size, 1e-3f)
        assertEquals(104f * px, stepBasedFontSizePx(10f * px, 104f * px, px) { true }, 1e-3f)
        assertEquals(10f * px, stepBasedFontSizePx(10f * px, 104f * px, px) { false }, 1e-3f)
    }

    @Test
    fun `a fitting value lands on the highest whole step, which large fonts put below the style size`() {
        // 字体 1.0：就是样式字号；比最小字号还小的样式，最小字号就是它自己
        val phone = TestFontScaling(density = 2f, fontScale = 1f)
        assertEquals(48f, numericFitFontPx(24f, phone::spToPx), 1e-3f)
        assertEquals(16f, numericFitFontPx(8f, phone::spToPx), 1e-3f)
        // 1.3 倍：24 sp 换成 52.8 px，档从 26 px（10 sp）起每档 2.6 px，落在 52 px，约 23.4 sp
        val narrow = TestFontScaling(density = 2f, fontScale = 1.3f)
        assertEquals(52f, numericFitFontPx(24f, narrow::spToPx), 1e-3f)
        assertEquals(0.976f, narrow.pxToSp(52f) / 24f, 1e-3f)
        // 1.5 倍：24 sp 换成 56 px，档从 30 px 起每档 3 px，落在 54 px，正好 22 sp
        val large = TestFontScaling(density = 2f, fontScale = 1.5f)
        assertEquals(54f, numericFitFontPx(24f, large::spToPx), 1e-3f)
        assertEquals(22f, large.pxToSp(54f), 1e-3f)
        // 各种密度和字体倍数下都和 NumericText 放得下时走的那条路逐位相同，落在样式字号以下一档之内
        for (d in densities) for (s in listOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)) for (max in maxSizes) {
            val scaling = TestFontScaling(d, s)
            val maxPx = scaling.spToPx(max)
            val stepPx = scaling.spToPx(1f)
            val expected = stepBasedFontSizePx(scaling.spToPx(minOf(10f, max)), maxPx, stepPx) { true }
            val size = numericFitFontPx(max, scaling::spToPx)
            assertEquals("$scaling max=$max", expected, size, 0f)
            assertTrue("$scaling max=$max", size <= maxPx + 1e-3f && size > maxPx - stepPx - 1e-3f)
        }
    }
}
