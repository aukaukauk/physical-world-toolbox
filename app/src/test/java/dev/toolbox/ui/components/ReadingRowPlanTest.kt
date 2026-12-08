package dev.toolbox.ui.components

import dev.toolbox.ui.components.ReadingRowItem.Card
import dev.toolbox.ui.components.ReadingRowItem.Other
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil
import kotlin.math.roundToInt

class ReadingRowPlanTest {

    // 2 px/dp、字体 1.0 下的一张中号读数卡（28 sp，行高 1.1 em）：上下内边距 48、两处间距 16、读数行 62；标签一行 36、两行 72
    private val phone = TestFontScaling(density = 2f, fontScale = 1f)
    private val oneLine = 36
    private val twoLines = 72
    private val value = 62
    private fun emLine(px: Float, em: Float = 1.1f) = (px * em).roundToInt()
    private fun card(label: Int = oneLine, resolved: Float = 28f, caption: Int = 0): Card {
        val valueHeight = emLine(phone.spToPx(resolved))
        return Card(
            height = 48 + label + 8 + valueHeight + (if (caption > 0) 8 + caption else 0),
            labelHeight = label,
            valueHeight = valueHeight,
            value = ValueFont(styleSp = 28f, resolvedSp = resolved, lineHeightEm = 1.1f),
        )
    }

    private fun plan(vararg items: ReadingRowItem, uniform: Boolean = true, scaling: TestFontScaling = phone) =
        readingRowPlan(items.toList(), uniform, 0.6f, scaling::spToPx)

    @Test
    fun `labels of one and two lines push every value down to the same top`() {
        val tall = card(label = twoLines)
        val p = plan(card(), tall, card())
        assertEquals(twoLines, p.labelMinHeight)
        // 两行的那张本来就最高，补齐标签以后别的卡和它一样高，不额外加高
        assertEquals(tall.height, p.height)
        assertEquals(1f, p.valueScale, 0f)
    }

    @Test
    fun `one label line everywhere keeps the natural height`() {
        val p = plan(card(), card(caption = 36), card())
        assertEquals(oneLine, p.labelMinHeight)
        assertEquals(card(caption = 36).height, p.height)
        assertEquals(1f, p.valueScale, 0f)
    }

    @Test
    fun `a shrunk value sets the scale for the row and the height is recomputed`() {
        // 一格自己缩到 21 sp（0.75）；带说明的那张没缩过，读数跟着排到 21 sp 那一档（42 px，读数行 46），整排因此比它原来矮
        val captioned = card(caption = 36)
        val p = plan(card(resolved = 21f), captioned, card())
        assertEquals(0.75f, p.valueScale, 1e-6f)
        assertEquals(captioned.height - value + 46, p.height)
        assertEquals(captioned.height - 16, p.height)
    }

    @Test
    fun `a very long value does not drag the row below the floor`() {
        val p = plan(card(resolved = 11f), card(caption = 36), card())
        assertEquals(0.6f, p.valueScale, 1e-6f)
        // 11 sp 那一格自己再缩，读数行不变；带说明的那格读数排到 16.8 sp 以下的 16 sp 那一档（32 px，读数行 35）
        assertEquals(card(caption = 36).height - value + 35, p.height)
        val withTallLongValue = plan(Card(height = 400, labelHeight = oneLine, valueHeight = 300, value = ValueFont(28f, 11f, 1.1f)), card())
        assertEquals(400, withTallLongValue.height)
    }

    @Test
    fun `uniform values off keeps every value at its own size`() {
        val captioned = card(caption = 36)
        val p = plan(card(resolved = 21f), captioned, card(label = twoLines), uniform = false)
        assertEquals(1f, p.valueScale, 0f)
        assertEquals(twoLines, p.labelMinHeight)
        assertEquals(captioned.height + twoLines - oneLine, p.height)
    }

    @Test
    fun `text values only are aligned but never scaled`() {
        val text = Card(height = 48 + oneLine + 8 + 50, labelHeight = oneLine, valueHeight = 50)
        val wrapped = Card(height = 48 + twoLines + 8 + 100, labelHeight = twoLines, valueHeight = 100)
        val p = plan(text, wrapped, text)
        assertEquals(1f, p.valueScale, 0f)
        assertEquals(twoLines, p.labelMinHeight)
        assertEquals(wrapped.height, p.height)
        val single = plan(text)
        assertEquals(text.height, single.height)
        assertEquals(1f, single.valueScale, 0f)
    }

    @Test
    fun `text values keep their height next to a shrunk number`() {
        val text = Card(height = 48 + oneLine + 8 + 100, labelHeight = oneLine, valueHeight = 100)
        val p = plan(card(resolved = 21f), text)
        assertEquals(0.75f, p.valueScale, 1e-6f)
        // 两行的文字读数不缩，整排高度就是它的高度
        assertEquals(text.height, p.height)
    }

    @Test
    fun `other children only take part in the tallest height`() {
        val p = plan(card(), Other(height = 300), card(label = twoLines))
        assertEquals(twoLines, p.labelMinHeight)
        assertEquals(300, p.height)
        val short = plan(card(), Other(height = 20))
        assertEquals(oneLine, short.labelMinHeight)
        assertEquals(card().height, short.height)
        val none = plan(Other(height = 120), Other(height = 90))
        assertEquals(0, none.labelMinHeight)
        assertEquals(1f, none.valueScale, 0f)
        assertEquals(120, none.height)
    }

    @Test
    fun `values that fit count as one even when large fonts put them below the style size`() {
        // 大字体下放得下的读数落在比样式字号小一点的整档上（24 sp：1.3 倍约 0.976、1.5 倍约 0.917），
        // 加上 sp 和像素来回换算的误差，都按 1 算：谁都不用缩的一排不缩，大小不同的卡也不互相拖小
        for (scaling in listOf(TestFontScaling(2f, 1.3f), TestFontScaling(2f, 1.5f), TestFontScaling(2.75f, 1.8f))) {
            val small = Model(scaling, styleSp = 24f, lineHeightEm = Float.NaN, Metrics.Rounded)
            val medium = Model(scaling, styleSp = 28f, lineHeightEm = 1.1f, Metrics.Rounded)
            assertTrue("$scaling", small.fitSp < 24f - 0.1f)
            for (nudge in listOf(0f, 1e-4f, -1e-4f)) {
                val cards = listOf(
                    small.card(small.fitSp + nudge, label = oneLine),
                    medium.card(medium.fitSp + nudge, label = twoLines),
                    small.card(small.fitSp, label = oneLine, caption = 36),
                )
                val p = readingRowPlan(cards, true, 0.6f, scaling::spToPx)
                assertEquals("$scaling nudge=$nudge", 1f, p.valueScale, 0f)
                assertEquals("$scaling nudge=$nudge", cards.maxOf { it.height - it.labelHeight + twoLines }, p.height)
            }
        }
    }

    @Test
    fun `a scaled value under a large font scale gets the height it really needs`() {
        // 360 dp、1.5 倍下三格读数的一排：三格都是 24 sp、行高跟字体走；「105.2 Hz」自己缩到 11 sp，低于 0.6，整排按 0.6；
        // 另外两格放得下（22 sp 那一档，54 px，读数行 69），要排到 14.41 sp 以下那一档：42 px，读数行 53。
        // 按 sp 的比例缩（69 × 0.6 ÷ 0.917 ≈ 45）会估矮 8 像素，读数只好再缩两档
        val scaling = TestFontScaling(2f, 1.5f)
        val model = Model(scaling, styleSp = 24f, lineHeightEm = Float.NaN, Metrics.Rounded)
        assertEquals(54f, scaling.spToPx(model.fitSp), 1e-3f)
        assertEquals(69, model.line(54f))
        val cards = listOf(model.card(11f, label = oneLine), model.card(model.fitSp, label = oneLine), model.card(model.fitSp, label = twoLines))
        val p = readingRowPlan(cards, true, 0.6f, scaling::spToPx)
        assertEquals(0.6f, p.valueScale, 1e-6f)
        assertEquals(42f, model.placedPx(p.valueScale), 1e-3f)
        assertEquals(53, model.placedLine(p.valueScale))
        val needed = 48 + twoLines + 8 + 53
        assertTrue("计划 ${p.height}，至少要 $needed", p.height >= needed)
        assertTrue("计划 ${p.height}，最多该多出 2 像素", p.height <= needed + 2)
    }

    @Test
    fun `the planned height covers every scaled card at any density and font scale`() {
        val densities = listOf(1f, 2f, 2.625f, 2.75f, 3f, 3.5f)
        val fontScales = listOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)
        // 读数卡的四种字号：Compact、Small 的行高跟字体走，Medium、Large 收紧成 1.1 em
        val styles = listOf(18f to Float.NaN, 24f to Float.NaN, 28f to 1.1f, 30f to 1.1f)
        var checked = 0
        for (d in densities) for (s in fontScales) for ((styleSp, em) in styles) for (metrics in Metrics.entries) {
            val scaling = TestFontScaling(d, s)
            val model = Model(scaling, styleSp, em, metrics)
            val minPx = scaling.spToPx(minOf(10f, styleSp))
            val stepPx = scaling.spToPx(1f)
            // 长读数那一格自己缩了 1 到 12 档（12 档时已经到最小字号附近，低于下限）
            for (steps in 1..12) {
                val longPx = scaling.spToPx(model.fitSp) - steps * stepPx
                if (longPx < minPx - 1e-3f) break
                val longSp = scaling.pxToSp(longPx)
                val label = (12 * 1.5f * d * s).roundToInt()
                val caption = label
                val cards = listOf(
                    model.card(longSp, label = label),
                    model.card(model.fitSp, label = label, caption = caption),
                    model.card(model.fitSp, label = label * 2),
                )
                val p = readingRowPlan(cards, true, 0.6f, scaling::spToPx)
                val where = "$scaling style=$styleSp em=$em $metrics steps=$steps"
                assertEquals(where, (longSp / styleSp).coerceIn(0.6f, 1f), p.valueScale, 1e-5f)
                // 放置时：长读数那格还是自己的字号，另外两格排到「样式字号 × 比例」以下最高的那一档
                val placed = model.placedLine(p.valueScale)
                val real = listOf(
                    48 + label * 2 + 8 + cards[0].valueHeight,
                    48 + label * 2 + 8 + placed + 8 + caption,
                    48 + label * 2 + 8 + placed,
                ).max()
                assertTrue("$where：计划 ${p.height}，实际要 $real", p.height >= real)
                // 只会多估一点：跟字体走的行高上下两头各自取整，最多多 3 像素；收紧的行高最多多 1 像素（正好落在 .5 附近时往上取）
                val slack = if (em.isNaN()) 3 else 1
                assertTrue("$where：计划 ${p.height}，实际要 $real", p.height <= real + slack)
                checked++
            }
        }
        assertTrue(checked > 1000)
    }

    @Test
    fun `broken font sizes are ignored`() {
        val broken = listOf(0f, -1f, Float.POSITIVE_INFINITY, Float.NaN).map { resolved ->
            card().copy(value = ValueFont(28f, resolved, 1.1f))
        }
        val p = readingRowPlan(broken, true, 0.6f, phone::spToPx)
        assertEquals(1f, p.valueScale, 0f)
        assertEquals(card().height, p.height)
        val badStyle = plan(card().copy(value = ValueFont(Float.NaN, 28f, 1.1f)), card().copy(value = ValueFont(0f, 28f, 1.1f)))
        assertEquals(1f, badStyle.valueScale, 0f)
        assertEquals(card().height, badStyle.height)
        assertEquals(0, plan().height)
    }

    /** 字体自带的行高怎么取整到像素：上下两头各自四舍五入，或者各自往外取整。两种都要估得住。 */
    private enum class Metrics { Rounded, Outward }

    /**
     * 一种读数样式在某个密度、字体倍数下怎么排：放得下时的字号、放置时缩到的字号、读数行多高。
     * 字号照 NumericText 自动缩小的算法（[stepBasedFontSizePx]，最小 10 sp、每档 1 sp）在像素上取；
     * 读数行：行高是 em 时 NumericText 收紧成「字号像素 × 倍数」四舍五入；否则按 Space Grotesk 的上下边距（0.984 / 0.292 em）取整。
     */
    private class Model(val scaling: TestFontScaling, val styleSp: Float, val lineHeightEm: Float, val metrics: Metrics) {
        /** 放得下时自动缩小停在的那一档（不超过样式字号的最高一档），换回 sp，和 NumericText 报的一样。 */
        val fitSp: Float = scaling.pxToSp(topStep(styleSp))

        /** 整排比例 [scale] 下，没自己缩过的读数排到的字号，像素。 */
        fun placedPx(scale: Float): Float = topStep(styleSp * scale + 0.01f)

        /** 整排比例 [scale] 下，没自己缩过的读数那一行多高：排版拿到的字号是像素换成 sp 再换回来的。 */
        fun placedLine(scale: Float): Int = line(scaling.spToPx(scaling.pxToSp(placedPx(scale))))

        fun line(px: Float): Int = when {
            !lineHeightEm.isNaN() -> (px * lineHeightEm).roundToInt()
            metrics == Metrics.Rounded -> (0.984f * px).roundToInt() + (0.292f * px).roundToInt()
            else -> ceil(0.984f * px).toInt() + ceil(0.292f * px).toInt()
        }

        fun card(resolvedSp: Float, label: Int, caption: Int = 0): Card {
            val valueHeight = line(scaling.spToPx(resolvedSp))
            return Card(
                height = 48 + label + 8 + valueHeight + (if (caption > 0) 8 + caption else 0),
                labelHeight = label,
                valueHeight = valueHeight,
                value = ValueFont(styleSp, resolvedSp, lineHeightEm),
            )
        }

        /** 样式字号是 [maxSp] 时，放得下的读数自动缩小停在的那一档，像素。 */
        private fun topStep(maxSp: Float): Float =
            stepBasedFontSizePx(scaling.spToPx(minOf(10f, maxSp)), scaling.spToPx(maxSp), scaling.spToPx(1f)) { true }
    }
}
