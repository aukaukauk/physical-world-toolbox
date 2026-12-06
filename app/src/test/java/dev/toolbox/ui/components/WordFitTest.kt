package dev.toolbox.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class WordFitTest {

    /** 常见的屏幕密度 × 字体缩放，和会用到整词缩小的文字样式字号。 */
    private val densities = listOf(1f, 2f, 2.625f, 2.75f, 3f, 3.5f)
    private val fontScales = listOf(0.85f, 1f, 1.3f, 1.5f, 2f)
    private val maxSizes = listOf(11f, 12f, 12.5f, 13f, 14f)

    private inline fun forEachConfig(block: (min: Float, max: Float, step: Float) -> Unit) {
        for (d in densities) for (s in fontScales) for (max in maxSizes) {
            val px = d * s
            block(10f * px, max * px, 1f * px)
        }
    }

    @Test
    fun `a longest run that fits keeps the largest size, measured once`() {
        forEachConfig { min, max, step ->
            // 最长段的宽度和字号成正比：按最大字号正好放得下、或者还有富余
            for (slack in listOf(1f, 1.2f, 3f)) {
                var calls = 0
                val size = wordFitFontSizePx(min, max, step, { calls++; it * 4f }, maxWidthPx = max * 4f * slack)
                assertEquals("min=$min max=$max slack=$slack", max, size, 0f)
                assertEquals(1, calls)
            }
        }
    }

    @Test
    fun `a longest run that does not fit gets the largest whole step that fits`() {
        forEachConfig { min, max, step ->
            // 门槛落在最小到最大字号之间各处（包括正好落在某一档上）
            for (k in 0 until 40) {
                val limit = min + (max - min) * k / 40f
                val run = { size: Float -> size * 5f }
                val width = limit * 5f
                val size = wordFitFontSizePx(min, max, step, run, width)
                assertEquals(
                    "min=$min max=$max limit=$limit",
                    stepBasedFontSizePx(min, max, step) { run(it) <= width },
                    size,
                    0f,
                )
            }
        }
    }

    @Test
    fun `shrinks by whole steps and stops at the minimum`() {
        val px = 2.6f
        // 12 sp 的标签，最长段按 11.4 sp 才放得下：缩到 11 sp
        assertEquals(11f * px, wordFitFontSizePx(10f * px, 12f * px, px, { it * 6f }, maxWidthPx = 11.4f * px * 6f), 1e-3f)
        // 到 10 sp 还放不下：停在 10 sp，照旧硬断
        assertEquals(10f * px, wordFitFontSizePx(10f * px, 12f * px, px, { it * 6f }, maxWidthPx = 9f * px * 6f), 0f)
        assertEquals(10f * px, wordFitFontSizePx(10f * px, 12f * px, px, { it * 6f }, maxWidthPx = 0f), 0f)
    }
}
