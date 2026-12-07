package dev.toolbox.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.toolbox.ui.theme.DefaultColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ScrollEdgeTest {

    private val ramp = 36f

    @Test
    fun `nothing is drawn at rest or while stretching past the top`() {
        assertEquals(0f, ScrollEdge.strength(0f, ramp))
        assertEquals(0f, ScrollEdge.strength(-20f, ramp))
    }

    @Test
    fun `the band eases in over the ramp and then stays full`() {
        assertEquals(0.5f, ScrollEdge.strength(18f, ramp), 1e-6f)
        assertEquals(1f, ScrollEdge.strength(36f, ramp))
        assertEquals(1f, ScrollEdge.strength(500f, ramp))
        // 懒加载列表滚过第一项以后按无穷远算
        assertEquals(1f, ScrollEdge.strength(Float.POSITIVE_INFINITY, ramp))
        var last = 0f
        for (px in 0..40) {
            val s = ScrollEdge.strength(px.toFloat(), ramp)
            assertTrue("浓度随滚动距离只增不减", s >= last)
            last = s
        }
    }

    @Test
    fun `a zero ramp switches on at the first pixel`() {
        assertEquals(0f, ScrollEdge.strength(0f, 0f))
        assertEquals(1f, ScrollEdge.strength(1f, 0f))
    }

    @Test
    fun `the band is solid at the edge and clear at its far end`() {
        assertEquals(1f, ScrollEdge.opacityAt(0f))
        assertEquals(0f, ScrollEdge.opacityAt(1f))
        assertEquals(0.5f, ScrollEdge.opacityAt(0.5f), 1e-6f)
        // 两头平缓：离两端 1/8 处和端点相差不到一成
        assertTrue(ScrollEdge.opacityAt(0.125f) > 0.9f)
        assertTrue(ScrollEdge.opacityAt(0.875f) < 0.1f)
        var last = 1f
        for (i in 0..100) {
            val o = ScrollEdge.opacityAt(i / 100f)
            assertTrue("越往下越透明", o <= last)
            last = o
        }
    }

    @Test
    fun `gradient stops keep the colour and only change its opacity`() {
        val background = Color(0xFFF2F4F7)
        val stops = ScrollEdge.colorStops(background)
        assertEquals(0f, stops.first().first)
        assertEquals(1f, stops.last().first)
        assertEquals(1f, stops.first().second.alpha, 1e-3f)
        assertEquals(0f, stops.last().second.alpha, 1e-3f)
        stops.forEach { (_, c) ->
            assertEquals(background.red, c.red, 1e-3f)
            assertEquals(background.green, c.green, 1e-3f)
            assertEquals(background.blue, c.blue, 1e-3f)
        }
    }

    @Test
    fun `the blur is strongest at the top and gone at the bottom of the band`() {
        assertEquals(1f, ScrollEdge.blurAt(0f))
        assertEquals(0f, ScrollEdge.blurAt(1f))
        // 下沿起步慢：头一截只是稍稍模糊，看不出从哪一行开始
        assertTrue(ScrollEdge.blurAt(0.875f) < 0.1f)
        assertTrue(ScrollEdge.blurAt(0.875f) > 0f)
        // 带子中间已经够模糊，不会显得比下面清楚
        assertTrue(ScrollEdge.blurAt(0.5f) > 0.6f)
        // 到 BLUR_FULL_AT 变满，再往上一直是满的
        assertEquals(1f, ScrollEdge.blurAt(1f - ScrollEdge.BLUR_FULL_AT), 1e-6f)
        assertEquals(1f, ScrollEdge.blurAt(0.1f), 1e-6f)
        var last = 1f
        for (i in 0..100) {
            val b = ScrollEdge.blurAt(i / 100f)
            assertTrue("越往下越清楚", b <= last)
            last = b
        }
    }

    @Test
    fun `the blurred copy fades in over the bottom of the band`() {
        val fade = 44f
        assertEquals(0f, ScrollEdge.fadeInAt(0f, fade))
        assertEquals(0.5f, ScrollEdge.fadeInAt(22f, fade), 1e-6f)
        assertEquals(1f, ScrollEdge.fadeInAt(44f, fade))
        assertEquals(1f, ScrollEdge.fadeInAt(200f, fade))
        // 下沿起步是平的：刚进带子的几行几乎还是原图
        assertTrue(ScrollEdge.fadeInAt(4f, fade) < 0.03f)
        var last = 0f
        for (i in 0..100) {
            val w = ScrollEdge.fadeInAt(i * 0.5f, fade)
            assertTrue("越往上模糊图占得越多", w >= last)
            last = w
        }
        // 没有淡入距离时直接是模糊图
        assertEquals(1f, ScrollEdge.fadeInAt(0f, 0f))
    }

    @Test
    fun `the veil without a bar hides the edge, stays above the fade and clears at the bottom`() {
        assertEquals(1f, ScrollEdge.veilAt(0f))
        assertEquals(0f, ScrollEdge.veilAt(1f))
        // 带子中间盖得比淡出带浓，模糊过的内容淡下去
        assertEquals(0.75f, ScrollEdge.veilAt(0.5f), 1e-6f)
        assertTrue(ScrollEdge.veilAt(0.65f) > 0.4f)
        // 靠近下沿很快变淡：内容在顶栏下沿已经清楚
        assertTrue(ScrollEdge.veilAt(0.875f) < 0.1f)
        var last = 1f
        for (i in 0..100) {
            val f = i / 100f
            val v = ScrollEdge.veilAt(f)
            assertTrue("越往下越透明", v <= last)
            assertTrue("比淡出带浓", v >= ScrollEdge.opacityAt(f) - 1e-6f)
            last = v
        }
    }

    @Test
    fun `veil stops keep the colour and only change its opacity`() {
        val ink = Color(0xFF2A2E47)
        val stops = ScrollEdge.veilStops(ink)
        assertEquals(ScrollEdge.STOPS, stops.size)
        assertEquals(1f, stops.first().second.alpha, 1e-3f)
        assertEquals(0f, stops.last().second.alpha, 1e-3f)
        stops.forEach { (f, c) ->
            // sRGB 颜色的透明度按 8 位存
            assertEquals(ScrollEdge.veilAt(f), c.alpha, 1f / 255f)
            assertEquals(ink.red, c.red, 1e-3f)
            assertEquals(ink.green, c.green, 1e-3f)
            assertEquals(ink.blue, c.blue, 1e-3f)
        }
    }

    @Test
    fun `the blur band covers the top bar and a strip below it, or the fade height without one`() {
        assertEquals(187f + 33f, ScrollEdge.blurBandPx(barPx = 187f, fadePx = 66f, overhangPx = 33f))
        assertEquals(66f, ScrollEdge.blurBandPx(barPx = 0f, fadePx = 66f, overhangPx = 33f))
    }

    @Test
    fun `the covered strip is the blur band, or the bar plus the old fade`() {
        // 模糊：顶栏下面伸出的那一截以下就是清楚的
        assertEquals(187f + 33f, ScrollEdge.coveredPx(barPx = 187f, fadePx = 66f, overhangPx = 33f, blur = true))
        assertEquals(66f, ScrollEdge.coveredPx(barPx = 0f, fadePx = 66f, overhangPx = 33f, blur = true))
        // 淡出：顶栏后面不放内容，下面还有 24 dp 的淡出带
        assertEquals(253f, ScrollEdge.coveredPx(barPx = 187f, fadePx = 66f, overhangPx = 33f, blur = false))
        assertEquals(66f, ScrollEdge.coveredPx(barPx = 0f, fadePx = 66f, overhangPx = 33f, blur = false))
    }

    @Test
    fun `under a bar the veil holds behind the title and fades out below it`() {
        // 默认 68 dp 的顶栏加 12 dp
        val split = 68f / 80f
        assertEquals(1f, ScrollEdge.barVeilAt(0f, split))
        assertEquals(ScrollEdge.TITLE_VEIL, ScrollEdge.barVeilAt(split, split), 1e-6f)
        assertEquals(0f, ScrollEdge.barVeilAt(1f, split))
        // 两段在顶栏下沿接得上，没有台阶
        assertEquals(ScrollEdge.TITLE_VEIL, ScrollEdge.barVeilAt(split - 1e-4f, split), 1e-3f)
        assertEquals(ScrollEdge.TITLE_VEIL, ScrollEdge.barVeilAt(split + 1e-4f, split), 1e-3f)
        // 顶栏下沿两边都还在变：不停在 TITLE_VEIL 上（停住的那一截看着像一层雾）
        val step = 2f / 80f
        assertTrue(ScrollEdge.barVeilAt(split - step, split) > ScrollEdge.TITLE_VEIL + 0.02f)
        assertTrue(ScrollEdge.barVeilAt(split + step, split) < ScrollEdge.TITLE_VEIL - 0.02f)
        // 下沿慢慢起来
        assertTrue(ScrollEdge.barVeilAt(1f - step, split) < 0.05f)
        // 顶栏下沿两边坡度一样：坡度一变会看到一条亮线（马赫带）
        for (s in listOf(split, 80f / 92f, 104f / 116f, 140f / 152f)) {
            val e = 1e-4f
            val above = (ScrollEdge.barVeilAt(s - e, s) - ScrollEdge.barVeilAt(s, s)) / e
            val below = (ScrollEdge.barVeilAt(s, s) - ScrollEdge.barVeilAt(s + e, s)) / e
            assertEquals("split=$s", above, below, above * 0.05f)
        }
        var last = 1f
        for (i in 0..400) {
            val f = i / 400f
            val v = ScrollEdge.barVeilAt(f, split)
            assertTrue("越往下越透明 f=$f", v <= last + 1e-6f)
            if (f <= split) assertTrue("顶栏那一截不低于 TITLE_VEIL f=$f", v >= ScrollEdge.TITLE_VEIL - 1e-6f)
            last = v
        }
    }

    @Test
    fun `bar veil stops land on the bar bottom and keep the colour`() {
        val background = DefaultColors.background
        val split = 68f / 80f
        val stops = ScrollEdge.barVeilStops(background, split)
        assertEquals(0f, stops.first().first)
        assertEquals(1f, stops.last().first)
        assertTrue("顶栏下沿正好有一个色标", stops.any { it.first == split })
        var last = -1f
        stops.forEach { (f, c) ->
            assertTrue("色标位置递增", f > last)
            last = f
            assertEquals(ScrollEdge.barVeilAt(f, split), c.alpha, 1f / 255f)
            assertEquals(background.red, c.red, 1e-3f)
            assertEquals(background.green, c.green, 1e-3f)
            assertEquals(background.blue, c.blue, 1e-3f)
        }
    }

    @Test
    fun `the title keeps 3 to 1 when dark blocks scroll behind it`() {
        val colors = DefaultColors
        val fills = listOf("inkFill" to colors.inkFill, "viewfinder" to colors.viewfinder)
        // 默认 68 dp（标题 20 sp 的字大约在离上沿 35–55 dp），大字体、两行标题时顶栏变高；标题的字总在顶栏里
        for (bar in listOf(68f, 80f, 104f, 140f)) {
            val band = ScrollEdge.blurBandPx(barPx = bar, fadePx = 24f, overhangPx = 12f)
            val stops = ScrollEdge.barVeilStops(colors.background, bar / band)
            for (y in 0..bar.toInt()) {
                // 画出来的浓度：色标之间直线插值，和渐变着色器一样
                val veil = drawnAlpha(stops, y / band)
                for ((name, fill) in fills) {
                    val behind = colors.background.copy(alpha = veil).compositeOver(fill)
                    val ratio = contrast(colors.ink, behind)
                    assertTrue("bar=$bar y=$y $name: %.2f:1 < 3:1".format(ratio), ratio >= 3f)
                }
            }
        }
    }

    @Test
    fun `the edge radius grows with the band height`() {
        // 68 dp 的带子：最上沿约 12 dp
        assertEquals(17f, ScrollEdge.edgeRadiusPx(68f), 1e-3f)
        assertEquals(ScrollEdge.edgeRadiusPx(24f) * 2f, ScrollEdge.edgeRadiusPx(48f), 1e-4f)
        assertEquals(0f, ScrollEdge.edgeRadiusPx(0f))
        assertEquals(0f, ScrollEdge.edgeRadiusPx(-5f))
    }

    @Test
    fun `blur levels follow the strength in a few steps`() {
        assertEquals(0, ScrollEdge.blurLevel(0f))
        assertEquals(0, ScrollEdge.blurLevel(-1f))
        // 有一点浓度就至少一档
        assertEquals(1, ScrollEdge.blurLevel(0.01f))
        assertEquals(1, ScrollEdge.blurLevel(1f / ScrollEdge.BLUR_LEVELS))
        assertEquals(ScrollEdge.BLUR_LEVELS, ScrollEdge.blurLevel(1f))
        assertEquals(ScrollEdge.BLUR_LEVELS, ScrollEdge.blurLevel(2f))
        var last = 0
        for (i in 0..100) {
            val level = ScrollEdge.blurLevel(i / 100f)
            assertTrue("档位随浓度只增不减", level >= last)
            assertTrue(level in 0..ScrollEdge.BLUR_LEVELS)
            last = level
        }
    }

    @Test
    fun `radius at a point scales with the curve and the level`() {
        val edge = 33f
        assertEquals(edge, ScrollEdge.radiusAt(0f, edge, ScrollEdge.BLUR_LEVELS), 1e-4f)
        assertEquals(0f, ScrollEdge.radiusAt(1f, edge, ScrollEdge.BLUR_LEVELS), 1e-6f)
        assertEquals(0f, ScrollEdge.radiusAt(0f, edge, 0))
        assertEquals(edge / ScrollEdge.BLUR_LEVELS, ScrollEdge.radiusAt(0f, edge, 1), 1e-4f)
        assertEquals(edge * ScrollEdge.blurAt(0.3f) / 2f, ScrollEdge.radiusAt(0.3f, edge, ScrollEdge.BLUR_LEVELS / 2), 1e-4f)
        for (i in 0 until ScrollEdge.STOPS) {
            assertTrue("半径不为负（模糊点的要求）", ScrollEdge.radiusAt(i / (ScrollEdge.STOPS - 1f), edge, ScrollEdge.BLUR_LEVELS) >= 0f)
        }
    }

    @Test
    fun `layer weights add up to one and hand over between neighbours`() {
        for (layers in 1..3) {
            for (i in 0..100) {
                val f = i / 100f
                var sum = 0f
                var nonZero = 0
                for (layer in 0..layers) {
                    val w = ScrollEdge.layerWeight(layer, f, layers)
                    assertTrue(w in 0f..1f)
                    if (w > 0f) nonZero++
                    sum += w
                }
                assertEquals("layers=$layers f=$f", 1f, sum, 1e-5f)
                assertTrue("同一行最多两张在交叉", nonZero <= 2)
            }
            // 下沿全是原图，上沿全是最模糊的一张
            assertEquals(1f, ScrollEdge.layerWeight(0, 1f, layers))
            assertEquals(1f, ScrollEdge.layerWeight(layers, 0f, layers))
        }
    }

    @Test
    fun `platform radius gives the same sigma as the progressive blur`() {
        for (radius in listOf(4f, 12f, 33f, 60f)) {
            val platform = ScrollEdge.platformRadius(radius)
            assertTrue(abs(0.57735f * platform + 0.5f - radius / 2f) < 1e-3f)
        }
        // 小到不模糊的半径不会变成负数
        assertEquals(0f, ScrollEdge.platformRadius(0f))
        assertEquals(0f, ScrollEdge.platformRadius(0.5f))
    }

    /** 竖向渐变在 [fraction] 处的不透明度：色标之间直线插值。 */
    private fun drawnAlpha(stops: Array<Pair<Float, Color>>, fraction: Float): Float {
        for (i in 1 until stops.size) {
            val (f0, c0) = stops[i - 1]
            val (f1, c1) = stops[i]
            if (fraction <= f1) {
                val t = if (f1 > f0) ((fraction - f0) / (f1 - f0)).coerceIn(0f, 1f) else 1f
                return c0.alpha + (c1.alpha - c0.alpha) * t
            }
        }
        return stops.last().second.alpha
    }

    /** WCAG 对比度。 */
    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }
}
