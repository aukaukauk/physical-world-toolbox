package dev.toolbox.ui.theme

import androidx.compose.animation.EnterExitState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PageLayersTest {
    private val left = Rect(40f, 900f, 540f, 1180f)
    private val right = Rect(580f, 900f, 1080f, 1180f)
    private val inner = Rect(40f, 700f, 540f, 900f)
    private val cards = mutableMapOf(("home" to "light") to left, ("home" to "sound") to right, ("light" to "lux") to inner)
    private var bar: Rect? = null
    private val layers = PageLayers(findBar = { bar }) { page, key -> cards[page to key]?.let { r -> PageCard().also { it.bounds = { r } } } }
        .also { it.root = Size(1120f, 2436f) }
    private val stack = mutableListOf<String>()
    private var now = 1_000_000_000L

    private fun push(id: String, key: String = id) {
        stack += id
        layers.show(id, key, reduced = false) { it in stack }
    }

    private fun pop() {
        stack.removeAt(stack.lastIndex)
        layers.show(stack.last(), stack.last(), reduced = false) { it in stack }
    }

    /** 走 [ms] 毫秒，每帧 8 毫秒，在动的页都走。 */
    private fun play(ms: Int, onFrame: () -> Unit = {}) {
        repeat(ms / 8) {
            now += 8_000_000L
            layers.all.filter { it.moving }.forEach { if (!layers.step(it, now, 1f)) layers.finish(it) }
            onFrame()
        }
    }

    private fun height(id: String) = layers.find(id)!!.frame.value.height

    @Test
    fun `opening ends with only the new page, closing ends with only the one below`() {
        push("home")
        assertEquals(listOf("home"), layers.all.map { it.id })
        push("light")
        assertEquals(EnterExitState.PostExit, layers.find("home")!!.target)
        play(700)
        assertEquals(listOf("light"), layers.all.map { it.id })
        assertEquals(EnterExitState.Visible, layers.find("light")!!.current)
        pop()
        assertEquals("home", layers.topId)
        play(700)
        assertEquals(listOf("home"), layers.all.map { it.id })
        assertEquals(EnterExitState.Visible, layers.find("home")!!.current)
    }

    @Test
    fun `a page opened while another closes leaves that one alone`() {
        // 只收回「光学」时每一帧的高度
        push("home"); push("light"); play(700); pop()
        val alone = ArrayList<Float>()
        play(160)
        play(240) { alone += height("light") }

        layers.show("reset", null, reduced = true) { true }
        stack.clear()
        layers.show("home", "home", reduced = true) { true }
        stack += "home"
        push("light"); play(700); pop()
        play(160)
        push("sound")
        val together = ArrayList<Float>()
        play(240) { together += height("light") }
        assertEquals(alone, together)
        assertTrue(height("sound") > 1500f)
        play(700)
        assertEquals(listOf("sound"), layers.all.map { it.id })
    }

    @Test
    fun `turning back half way takes as long as a normal close`() {
        // 从静止收回时，缩到离卡片不到一成要多久；不管从哪里掉头，从掉头后的最高点算都差不多
        fun closeTime(openFor: Int): Int {
            push("home")
            push("light")
            play(openFor)
            pop()
            var peak = 0f
            var peakAt = 0
            var t = 0
            var reached = -1
            play(700) {
                t += 8
                val h = layers.find("light")?.frame?.value?.height ?: left.height
                if (h >= peak) { peak = h; peakAt = t }
                if (reached < 0 && h - left.height < (peak - left.height) * 0.1f) reached = t
            }
            pop0()
            return reached - peakAt
        }
        val normal = closeTime(700)
        for (ms in listOf(48, 80, 120, 200, 320)) {
            val time = closeTime(ms)
            assertTrue("$ms: $time / $normal", abs(time - normal) <= 24)
        }
    }

    @Test
    fun `the floating bar fades only for pages from cards that lie under it`() {
        val card = cards["home" to "light"]!!
        val other = cards["home" to "sound"]!!
        bar = Rect(0f, card.center.y, layers.root.width, card.bottom + 50f).takeIf { !it.overlaps(other) }
            ?: Rect(card.left, card.top, card.right, card.bottom)
        push("home")
        assertFalse(layers.hasUnderBar("home"))
        // 不压着的卡片、横滑的页：栏不动
        for (id in listOf("sound", "settings")) {
            push(id)
            play(80) { assertFalse(layers.hasUnderBar("home")) }
            pop()
            play(700) { assertFalse(layers.hasUnderBar("home")) }
        }
        for (openFor in listOf(40, 700)) {
            push("light")
            val going = ArrayList<Float>()
            play(openFor) { if (layers.hasUnderBar("home")) going += layers.barAlpha("home") }
            assertEquals(going.sortedDescending(), going)
            if (openFor > 100) assertEquals(0f, going.last(), 0f)
            pop()
            val back = ArrayList<Float>()
            play(700) { if (layers.hasUnderBar("home")) back += layers.barAlpha("home") }
            // 收回走完的前一帧几乎全露出来了，换回原位画时看不出
            assertTrue("${back.last()}", back.last() > 0.97f)
            assertFalse(layers.hasUnderBar("home"))
        }
    }

    private fun pop0() {
        stack.clear()
        layers.show("gone", null, reduced = true) { true }
    }

    @Test
    fun `turning back never jumps`() {
        for (ms in listOf(24, 80, 160, 280)) {
            push("home"); push("light"); play(ms)
            val layer = layers.find("light")!!
            val before = layer.frame.value
            val cover = layer.cover(layers.root)
            val opacity = layer.opacity(layers.root)
            pop()
            assertEquals(before, layer.frame.value)
            assertEquals(cover, layer.cover(layers.root), 1e-4f)
            assertEquals(opacity, layer.opacity(layers.root), 1e-4f)
            var last = before
            play(600) {
                val f = layers.find("light")?.frame?.value ?: return@play
                assertTrue("$ms $last $f", abs(f.height - last.height) < 260f)
                last = f
            }
            pop0()
        }
    }

    @Test
    fun `tapping the same card again picks the closing page up`() {
        push("home"); push("light"); play(700); pop(); play(120)
        val old = layers.find("light")!!
        val frame = old.frame.value
        val cover = old.cover(layers.root)
        push("light2", key = "light")
        assertNull(layers.find("light"))
        val fresh = layers.find("light2")!!
        assertEquals(frame, fresh.frame.value)
        assertEquals(cover, fresh.cover(layers.root), 1e-3f)
        play(700)
        assertEquals(listOf("light2"), layers.all.map { it.id })
    }

    @Test
    fun `two quick backs close one page inside the other`() {
        push("home"); push("light"); play(700); push("lux"); play(700)
        pop(); play(80); pop(); play(40)
        assertEquals("home", layers.topId)
        assertTrue(layers.isRoot(layers.find("light")!!))
        assertTrue(!layers.isRoot(layers.find("lux")!!))
        assertEquals(PageMove.CARD, layers.find("light")!!.move)
        play(700)
        assertEquals(listOf("home"), layers.all.map { it.id })
    }

    @Test
    fun `after coming back from a deeper page it still shrinks into its card`() {
        push("home"); push("light"); play(700); push("lux"); play(700)
        assertEquals(listOf("lux"), layers.all.map { it.id })
        pop(); play(900)
        assertEquals(listOf("light"), layers.all.map { it.id })
        pop()
        assertEquals(PageMove.CARD, layers.find("light")!!.move)
        // 从露着内容的整页开始收，不是从一块卡片色开始
        assertEquals(0f, layers.find("light")!!.cover(layers.root), 0f)
        assertEquals(1f, layers.find("light")!!.opacity(layers.root), 0f)
        var last = Rect.Zero
        play(900) { layers.find("light")?.let { last = it.frame.value } }
        assertEquals(left.top, last.top, 3f)
        assertEquals(left.width, last.width, 3f)
    }

    @Test
    fun `without a card the page slides, and reduced motion just switches`() {
        push("home"); push("settings")
        val layer = layers.find("settings")!!
        assertEquals(PageMove.SLIDE, layer.move)
        assertEquals(1120f, layer.frame.value.left, 0f)
        play(600)
        pop()
        assertNotNull(layers.find("settings"))
        play(600)
        assertNull(layers.find("settings"))
        layers.show("light", "light", reduced = true) { true }
        assertEquals(listOf("light"), layers.all.map { it.id })
        assertTrue(!layers.find("light")!!.moving)
    }

    @Test
    fun `the page returns to where its card is now`() {
        push("home"); push("light"); play(700)
        val moved = left.translate(0f, -200f)
        cards["home" to "light"] = moved
        pop()
        var last = Rect.Zero
        play(700) { layers.find("light")?.let { last = it.frame.value } }
        assertEquals(moved.top, last.top, 3f)
    }
}
