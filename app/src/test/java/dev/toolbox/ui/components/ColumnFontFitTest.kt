package dev.toolbox.ui.components

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min

class ColumnFontFitTest {

    private val floor = ColumnFontFit.DefaultFloor

    @Test
    fun `the scale only goes down`() {
        val fit = ColumnFontFit()
        assertEquals(1f, fit.scale(0), 0f)
        fit.report(0, 0.8f)
        assertEquals(0.8f, fit.scale(0), 0f)
        fit.report(0, 0.9f)
        assertEquals(0.8f, fit.scale(0), 0f)
        fit.report(0, 0.75f)
        assertEquals(0.75f, fit.scale(0), 0f)
        // 各列互不影响
        assertEquals(1f, fit.scale(1), 0f)
    }

    @Test
    fun `the scale never goes below the floor`() {
        val fit = ColumnFontFit()
        fit.report(2, 0.3f)
        assertEquals(floor, fit.scale(2), 0f)
        assertEquals(10f / 14f, floor, 0f)
        assertEquals(floor, ColumnFontFit.next(1f, 0.1f, floor), 0f)
        assertEquals(floor, ColumnFontFit.next(floor, 0.5f, floor), 0f)
    }

    @Test
    fun `reporting one keeps a shrunk scale`() {
        val fit = ColumnFontFit()
        fit.report(0, 0.8f)
        fit.report(0, 1f)
        assertEquals(0.8f, fit.scale(0), 0f)
        assertEquals(0.8f, ColumnFontFit.next(0.8f, 1f, floor), 0f)
    }

    @Test
    fun `nonsense reports are ignored`() {
        assertEquals(0.8f, ColumnFontFit.next(0.8f, Float.NaN, floor), 0f)
        assertEquals(0.8f, ColumnFontFit.next(0.8f, 0f, floor), 0f)
        assertEquals(0.8f, ColumnFontFit.next(0.8f, -1f, floor), 0f)
        assertEquals(0.8f, ColumnFontFit.next(0.8f, Float.POSITIVE_INFINITY, floor), 0f)
    }

    @Test
    fun `reset goes back to full size`() {
        val fit = ColumnFontFit()
        fit.report(0, 0.8f)
        fit.report(3, 0.9f)
        fit.reset()
        assertEquals(1f, fit.scale(0), 0f)
        assertEquals(1f, fit.scale(3), 0f)
    }

    @Test
    fun `a new table width starts over, the same width keeps the scale`() {
        val fit = ColumnFontFit()
        fit.onWidth(600)
        fit.report(0, 0.8f)
        fit.onWidth(600)
        assertEquals(0.8f, fit.scale(0), 0f)
        fit.onWidth(640)
        assertEquals(1f, fit.scale(0), 0f)
    }

    @Test
    fun `an unshrunk column uses the base style itself`() {
        val fit = ColumnFontFit()
        val base = TextStyle(fontSize = 14.sp)
        assertSame(base, fit.style(base, 0))
        fit.report(0, 0.75f)
        assertEquals(14f * 0.75f, fit.style(base, 0).fontSize.value, 0.02f)
        // 比按比例算的多一点点，按整档取字号时不会因为换算误差掉到下一档
        assertTrue(fit.style(base, 0).fontSize.value > 14f * 0.75f)
    }

    @Test
    fun `a cell at the top step of its style does not pull the column down`() {
        // 放得下：实际字号就是放得下时那一档（差不到半档）
        assertEquals(1f, ColumnFontFit.reportedRatio(36.4f, 36.4f, 1.3f, 14f, 14f), 0f)
        assertEquals(1f, ColumnFontFit.reportedRatio(36.4f, 36.401f, 1.3f, 14f, 14f), 0f)
        // 缩了一档
        assertEquals(13f / 14f, ColumnFontFit.reportedRatio(33.8f, 36.4f, 1.3f, 13f, 14f), 1e-6f)
    }

    /**
     * 整列走一遍：每格按这一列现在的样式排（照 [NumericText] 的自动缩小选字号），排完报上来，直到比例不再变。
     * 各种屏幕密度、字体倍数（大字体下 sp 换像素不是线性的）下，两轮以内稳定，最后整列字号一样，
     * 而且就是最挤的那一格自己缩到的那一档（不低于 10 sp）；谁都放得下时不缩。
     */
    @Test
    fun `a column settles on the size of its tightest cell within one extra pass`() {
        val base = TextStyle(fontSize = 14.sp)
        for (d in listOf(1f, 2f, 2.625f, 2.75f, 3f, 3.5f)) for (s in listOf(1f, 1.15f, 1.3f, 1.5f, 2f)) {
            val scaling = TestFontScaling(d, s)
            val density = ScaledDensity(d, scaling)
            val fullPx = numericFitFontPx(14f) { scaling.spToPx(it) }
            // 每格最大放得下的字号（像素）：有的放得下，有的要缩一点，有的要缩到最小字号以下
            val cases = listOf(
                listOf(Float.MAX_VALUE, Float.MAX_VALUE),
                listOf(Float.MAX_VALUE, fullPx * 0.93f, Float.MAX_VALUE),
                listOf(fullPx * 0.85f, fullPx * 0.97f, Float.MAX_VALUE),
                listOf(Float.MAX_VALUE, scaling.spToPx(11.5f)),
                listOf(scaling.spToPx(8f), Float.MAX_VALUE),
            )
            for (limits in cases) {
                val label = "$scaling limits=$limits"
                val fit = ColumnFontFit()
                var resolved = layoutColumn(fit, base, limits, scaling, density)
                val firstPass = resolved.min()
                var passes = 1
                while (true) {
                    val before = fit.scale(0)
                    resolved = layoutColumn(fit, base, limits, scaling, density)
                    passes++
                    if (fit.scale(0) == before) break
                    assertTrue(label, passes < 5)
                }
                assertTrue("$label passes=$passes", passes <= 2)
                // 整列一样大：都等于最挤的那一格第一次自己缩到的字号
                resolved.forEach { assertEquals(label, firstPass, it, 1e-3f) }
                if (limits.all { it == Float.MAX_VALUE }) assertEquals(label, 1f, fit.scale(0), 0f)
            }
        }
    }

    /** 整列每格排一次（照 [NumericText] 的自动缩小），把字号报给 [fit]，返回各格实际字号（像素）。 */
    private fun layoutColumn(fit: ColumnFontFit, base: TextStyle, limits: List<Float>, scaling: TestFontScaling, density: Density): List<Float> {
        val applied = fit.style(base, 0)
        val styleSp = applied.fontSize.value
        return limits.map { limit ->
            val px = shrinkToFitFontSizePx(
                minPx = scaling.spToPx(min(10f, styleSp)),
                maxPx = scaling.spToPx(styleSp),
                stepPx = scaling.spToPx(1f),
            ) { it <= limit }
            fit.report(0, base, applied, scaling.pxToSp(px).sp, density)
            px
        }
    }

    /** 和 [TestFontScaling] 同样换算的 Density：sp 和 dp 之间按表走。 */
    private class ScaledDensity(override val density: Float, private val scaling: TestFontScaling) : Density {
        override val fontScale: Float get() = scaling.fontScale
        override fun TextUnit.toDp(): Dp = Dp(scaling.spToDp(value))
        override fun Dp.toSp(): TextUnit = scaling.dpToSp(value).sp
    }
}
