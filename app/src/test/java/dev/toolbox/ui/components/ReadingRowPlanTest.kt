package dev.toolbox.ui.components

import dev.toolbox.ui.components.ReadingRowItem.Card
import dev.toolbox.ui.components.ReadingRowItem.Other
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.ceil

class ReadingRowPlanTest {

    // 2 px/dp 下的一张中号读数卡：上下内边距 48、两处间距 16、读数行 62；标签一行 36、两行 72
    private val oneLine = 36
    private val twoLines = 72
    private val value = 62
    private fun card(label: Int = oneLine, ratio: Float = 1f, caption: Int = 0) =
        Card(height = 48 + label + 8 + value + (if (caption > 0) 8 + caption else 0), labelHeight = label, valueHeight = value, valueRatio = ratio)

    private fun plan(vararg items: ReadingRowItem, uniform: Boolean = true) = readingRowPlan(items.toList(), uniform, 0.6f)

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
        // 带说明的那张没缩过，读数跟着缩到 0.7 以后读数行变矮，整排因此比它原来的高度矮
        val captioned = card(caption = 36)
        val p = plan(card(ratio = 0.7f), captioned, card())
        assertEquals(0.7f, p.valueScale, 1e-6f)
        val expected = ceil(captioned.height - value + value * 0.7f - 1f / 64).toInt()
        assertEquals(expected, p.height)
        assertEquals(captioned.height - 18, p.height)
    }

    @Test
    fun `a very long value does not drag the row below the floor`() {
        val p = plan(card(ratio = 0.4f), card(caption = 36), card())
        assertEquals(0.6f, p.valueScale, 1e-6f)
        // 0.4 那一格自己再缩，读数行不变；带说明的那格读数行按 0.6 算
        val shrunk = card(caption = 36).height - value + ceil(value * 0.6f).toInt()
        assertEquals(maxOf(card().height, shrunk), p.height)
        val withTallLongValue = plan(Card(height = 400, labelHeight = oneLine, valueHeight = 300, valueRatio = 0.4f), card())
        assertEquals(400, withTallLongValue.height)
    }

    @Test
    fun `uniform values off keeps every value at its own size`() {
        val captioned = card(caption = 36)
        val p = plan(card(ratio = 0.7f), captioned, card(label = twoLines), uniform = false)
        assertEquals(1f, p.valueScale, 0f)
        assertEquals(twoLines, p.labelMinHeight)
        assertEquals(captioned.height + twoLines - oneLine, p.height)
    }

    @Test
    fun `text values only are aligned but never scaled`() {
        val text = Card(height = 48 + oneLine + 8 + 50, labelHeight = oneLine, valueHeight = 50, valueRatio = Float.NaN)
        val wrapped = Card(height = 48 + twoLines + 8 + 100, labelHeight = twoLines, valueHeight = 100, valueRatio = Float.NaN)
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
        val text = Card(height = 48 + oneLine + 8 + 100, labelHeight = oneLine, valueHeight = 100, valueRatio = Float.NaN)
        val p = plan(card(ratio = 0.7f), text)
        assertEquals(0.7f, p.valueScale, 1e-6f)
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
    fun `ratios that only differ from one by rounding count as one`() {
        val p = plan(card(ratio = 0.9999999f), card(ratio = 1.0000001f), card())
        assertEquals(1f, p.valueScale, 0f)
        assertEquals(card().height, p.height)
    }

    @Test
    fun `broken ratios are ignored`() {
        val p = plan(card(ratio = 0f), card(ratio = -1f), card(ratio = Float.POSITIVE_INFINITY))
        assertEquals(1f, p.valueScale, 0f)
        assertEquals(card().height, p.height)
        assertEquals(0, plan().height)
    }
}
