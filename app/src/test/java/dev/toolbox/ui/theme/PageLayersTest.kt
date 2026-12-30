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
    private val directories = mutableSetOf<String>()
    private val layers = PageLayers(findBar = { bar }, keepUnderChild = directories::contains) { page, key ->
        cards[page to key]?.let { r -> PageCard().also { it.bounds = { r } } }
    }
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

    @Test
    fun onlyOneSettledCategoryIsRetainedAndItComesBackInPlace() {
        directories += "light"
        push("home")
        push("light")
        play(800)
        val original = layers.find("light")!!
        push("lux")
        assertFalse(original.covered)
        play(800)
        assertEquals(listOf("light", "lux"), layers.all.map { it.id })
        assertTrue(original.covered)
        assertFalse(original.moving)
        assertEquals(original.target, original.current)
        pop()
        assertTrue(original === layers.find("light"))
        assertFalse(original.covered)
        assertEquals(EnterExitState.PreEnter, original.current)
        play(800)
        assertEquals(EnterExitState.Visible, original.current)
        assertEquals(listOf("light"), layers.all.map { it.id })
        push("lux")
        play(800)
        push("options")
        play(800)
        assertEquals(listOf("options"), layers.all.map { it.id })
    }

    @Test
    fun toolHomeCanBeReusedBelowTheDirectoryButNotBelowAnotherTool() {
        directories += "light"
        push("home")
        val home = layers.find("home")!!
        home.parkedRootAllowed = true
        push("light")
        play(800)
        assertTrue(home.covered)
        val directory = layers.find("light")!!
        push("lux")
        play(800)
        assertEquals(listOf("home", "light", "lux"), layers.all.map { it.id })
        assertTrue(home.covered)
        assertTrue(directory.covered)
        pop()
        play(800)
        assertTrue(home.covered)
        assertFalse(directory.covered)
        pop()
        play(800)
        assertTrue(layers.find("home") === home)
        assertFalse(home.covered)
        push("light")
        play(800)
        push("lux")
        play(800)
        push("details")
        play(800)
        assertEquals(listOf("details"), layers.all.map { it.id })
    }

    @Test
    fun retainedHomeAndCategoryAreBothDroppedIfTheStackWasReplaced() {
        directories += "light"
        push("home")
        layers.find("home")!!.parkedRootAllowed = true
        push("light")
        play(800)
        push("lux")
        play(800)
        stack.clear()
        stack += "lux"
        layers.show("lux", "lux", reduced = false) { it in stack }
        assertEquals(listOf("lux"), layers.all.map { it.id })
    }

    @Test
    fun retainedHomeComesBackWhenReturningBeforeTheCardWasFullyOpened() {
        push("home")
        val home = layers.find("home")!!
        home.parkedRootAllowed = true
        repeat(20) { i ->
            push("light")
            play(i * 37 + 16)
            pop()
            play(900)
            assertEquals(listOf(home), layers.all.toList())
            assertFalse(home.covered)
            assertEquals(EnterExitState.Visible, home.current)
        }
        home.parkedRootAllowed = false
        push("light")
        play(800)
        assertNull(layers.find("home"))
    }

    @Test
    fun retainedPageIsDroppedOnMultiplePopsAndRapidReversals() {
        directories += "light"
        push("home")
        push("light")
        play(800)
        push("lux")
        play(800)
        stack.remove("light")
        pop()
        assertNull(layers.find("light"))
        play(800)
        assertEquals(listOf("home"), layers.all.map { it.id })
        push("light")
        play(800)
        push("lux")
        play(100)
        pop()
        play(900)
        assertEquals(listOf("light"), layers.all.map { it.id })
        assertFalse(layers.find("light")!!.covered)
    }

    @Test
    fun retainedAndRecreatedPagesFollowTheSameReturnSpring() {
        fun frames(retain: Boolean, scale: Float): List<Float> {
            val pages = PageLayers(findBar = { null }, keepUnderChild = { retain }) { _, _ ->
                PageCard().apply { bounds = { left } }
            }
            pages.root = layers.root
            pages.show("home", "home", reduced = false) { true }
            val home = pages.find("home")!!
            pages.show("light", "light", reduced = false) { true }
            val light = pages.find("light")!!
            var clock = now
            fun step() {
                clock += 8_000_000L
                if (light.moving && !pages.step(light, clock, scale)) pages.finish(light)
            }
            repeat(280) { step() }
            assertEquals(retain, pages.find("home") === home)
            pages.show("home", "home", reduced = false) { it == "home" }
            val below = pages.find("home")!!
            val values = buildList {
                repeat(280) {
                    add(below.depth.value)
                    add(light.frame.value.top)
                    add(light.frame.value.width)
                    step()
                }
            }
            assertFalse(below.depth.active)
            assertEquals(EnterExitState.Visible, below.current)
            return values
        }
        for (scale in listOf(0.5f, 1f, 1.5f, 2f)) assertEquals(frames(false, scale), frames(true, scale))
    }

    @Test
    fun multiPopToRetainedParentResetsTheCardScaleForASlide() {
        push("home")
        val home = layers.find("home")!!
        home.parkedRootAllowed = true
        directories += "light"
        push("light")
        play(1200)
        push("lux")
        play(1200)
        assertTrue(home.covered)
        stack.remove("light")
        pop()
        assertTrue(home === layers.find("home"))
        play(1000) {
            assertEquals(1f, home.depth.scale, 0f)
            assertFalse(home.depth.active)
        }
        assertEquals(EnterExitState.Visible, home.current)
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
    fun `the page below is held still until everything on it has landed`() {
        push("home")
        assertFalse(layers.anyMovingOn("home"))
        push("light"); play(700)
        assertFalse(layers.anyMovingOn("light"))
        pop()
        assertTrue(layers.anyMovingOn("home"))
        play(160)
        assertTrue(layers.anyMovingOn("home"))
        play(700)
        assertFalse(layers.anyMovingOn("home"))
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
        assertEquals(0, layers.countUnderBar("home"))
        // 不压着的卡片、横滑的页：栏不动
        for (id in listOf("sound", "settings")) {
            push(id)
            play(80) { assertEquals(0, layers.countUnderBar("home")) }
            pop()
            play(700) { assertEquals(0, layers.countUnderBar("home")) }
        }
        for (openFor in listOf(40, 700)) {
            push("light")
            val going = ArrayList<Float>()
            play(openFor) { if (layers.countUnderBar("home") == 1) going += layers.barAlpha(layers.find("light")!!) }
            assertEquals(going.sortedDescending(), going)
            if (openFor > 100) assertEquals(0f, going.last(), 0f)
            pop()
            val back = ArrayList<Float>()
            play(700) { if (layers.countUnderBar("home") == 1) back += layers.barAlpha(layers.find("light")!!) }
            // 收回走完的前一帧几乎全露出来了，换回原位画时看不出
            assertTrue("${back.last()}", back.last() > 0.97f)
            assertEquals(0, layers.countUnderBar("home"))
        }
    }

    /** 一张压在栏下的卡片还在收，又点开另一张也压着的：刚起步的那页要盖着全浓的栏，不跟着另一页变淡。 */
    @Test
    fun `two pages under the floating bar fade it separately`() {
        bar = Rect(0f, 1000f, layers.root.width, 1300f)
        push("home"); push("light"); play(700); pop(); play(80)
        push("sound"); play(8)
        assertEquals(2, layers.countUnderBar("home"))
        assertTrue(layers.barAlpha(layers.find("light")!!) < 0.5f)
        assertTrue(layers.barAlpha(layers.find("sound")!!) > 0.9f)
    }

    /** 一页还在收，又从同一页点开另一个：下面那页压暗多少，收着的那页也压暗多少，落回去才接得上。 */
    @Test
    fun `a page closing beside a new one is as dark as the page it lands on`() {
        push("home"); push("light"); play(700); pop()
        play(200)
        push("sound")
        var last = 0f
        play(400) {
            val light = layers.find("light") ?: return@play
            val sound = layers.find("sound")!!
            last = layers.dimOn(light)
            // 越贴近卡片，越和下面那页一样暗、一样往后退
            assertEquals(layers.dim("home") * light.resting(layers.root), last, 1e-4f)
            assertTrue(layers.dimOn(sound) <= layers.dim("home") + 1e-4f)
            if (sound.openness(layers.root) > 0.7f) assertTrue(layers.dimOn(sound) < 0.1f)
        }
        assertTrue("$last", last > 0.3f)
    }

    /** 两下返回挤在一帧里：和分开退一样，两页各自收回自己的卡片，框不跳，也没有谁留下来占着画面。 */
    @Test
    fun `two backs in one frame leave nothing behind`() {
        for (openFor in listOf(40, 440, 480, 700)) {
            stack.clear()
            layers.show("start", null, reduced = true) { true }
            stack += "home"
            layers.show("home", "home", reduced = true) { it in stack }
            push("light"); play(openFor); push("lux"); play(24)
            val before = height("lux")
            stack.removeAt(stack.lastIndex)
            pop()
            assertEquals(listOf("home", "light", "lux"), layers.all.map { it.id })
            assertEquals(listOf("light", "lux"), layers.all.filter { it.goal == PageGoal.CLOSING }.map { it.id })
            assertTrue(layers.all.all { it.move == PageMove.CARD || it.id == "home" })
            assertEquals(before, height("lux"), 0f)
            play(700)
            assertEquals(listOf("home"), layers.all.map { it.id })
        }
    }

    /** 两张卡片打开同一页（首页的电量和电池温度）：点哪张就从哪张展开、收回到哪张，下面那页重建过也记得。 */
    @Test
    fun `the second card for the same page opens and closes from its own place`() {
        cards["home" to "light#1"] = right
        push("home")
        layers.pick("light", "light#1")
        push("light"); play(8)
        assertEquals(right, layers.find("light")!!.cardRect)
        play(700); push("lux"); play(700)
        assertEquals(listOf("lux"), layers.all.map { it.id })
        pop(); play(700)
        pop(); play(8)
        assertEquals("light#1", layers.find("light")!!.key)
        assertNotNull(layers.movingFrom("home", "light#1"))
        play(700)
        // 说过的只管一次
        push("light"); play(8)
        assertEquals(left, layers.find("light")!!.cardRect)
    }

    /** 点了要打开的页面、但没有从那一页打开（别的页上没有这张卡片）：照常按页面自己的键找。 */
    @Test
    fun `a picked card that is not on this page is ignored`() {
        push("home")
        layers.pick("light", "light#7")
        push("light"); play(8)
        assertEquals(left, layers.find("light")!!.cardRect)
    }

    /** 横滑的页把下面那页带着错开；从卡片来的页不会。 */
    @Test
    fun `only sliding pages push the page below aside`() {
        push("home"); push("light"); play(80)
        assertEquals(0f, layers.aside("home"), 0f)
        play(700); pop(); play(80)
        push("settings"); play(120)
        // 「光学」还在收，这时首页已经错开了：它也要跟着走，见 PageLayer.kt 的 moving
        assertNotNull(layers.find("light"))
        assertTrue(layers.aside("home") < -10f)
        play(700)
        assertEquals(0f, layers.aside("home"), 0f)
    }

    /** 展开时下面那页退后，收回时回来得比页面慢；停下以后不留一点。 */
    @Test
    fun `the page below steps back and returns after the page has landed`() {
        push("home"); push("light")
        val home = layers.find("home")!!
        assertFalse(home.depth.active)
        play(400)
        assertTrue(home.depth.active)
        assertTrue("${home.depth.value}", home.depth.value > 0.95f)
        play(700); pop()
        // 被收掉、重新建出来的那一页，从退后的样子开始
        val back = layers.find("home")!!
        assertEquals(1f, back.depth.value, 0f)
        play(240)
        assertTrue(layers.find("light")!!.openness(layers.root) < 0.12f)
        assertTrue("${back.depth.value}", back.depth.value in 0.1f..0.3f)
        play(700)
        assertFalse(back.depth.active)
        assertEquals(1f, back.depth.scale, 0f)
        // 横滑的页不让它退后
        push("settings"); play(80)
        assertFalse(back.depth.active)
    }

    /** 收回到最后一帧，页的框和退后的那页上的卡片重合，换回卡片自己画时不跳。 */
    @Test
    fun `the last frame of a close sits on its card`() {
        push("home"); push("light"); play(700); pop(); play(100)
        push("sound")
        var gap = 1f
        play(900) {
            layers.find("light")?.let { gap = abs(layers.scaleOn(it) - (layers.depth("home")?.scale ?: 1f)) }
        }
        assertTrue("$gap", gap < 1e-3f)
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
    fun `reopening a card keeps the pages still closing inside it`() {
        push("home"); push("light"); play(700); push("lux"); play(700)
        pop(); play(40); pop(); play(40)
        val before = layers.find("lux")!!.frame.value
        push("light again", "light")
        assertEquals(listOf("home", "lux", "light again"), layers.all.map { it.id })
        // 还画在同一张卡片打开的那页里面，不会按那一页的坐标直接画到屏幕上
        assertFalse(layers.isRoot(layers.find("lux")!!))
        assertEquals(before, layers.find("lux")!!.frame.value)
        play(700)
        assertEquals(listOf("light again"), layers.all.map { it.id })
    }

    /** 收到一半又点：底色已经退掉一部分，页面第一帧就要画，不然会透出下面的列表。 */
    @Test
    fun `picking a page up shows it from the first frame`() {
        push("home"); push("light"); play(700)
        assertTrue(layers.find("light")!!.ready)
        pop(); play(56); push("light again", "light")
        val fresh = layers.find("light again")!!
        assertTrue(fresh.cover(layers.root) < 1f)
        assertTrue(fresh.ready)
        // 平常打开时第一帧由底色盖着，页面晚一帧再画
        push("lux")
        assertFalse(layers.find("lux")!!.ready)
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
