package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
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
}
