package dev.toolbox.ui.theme

import androidx.compose.animation.EnterExitState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
    private var cardColor = Color.White
    private var kept = emptySet<String>()
    private val layers = PageLayers(findBar = { bar }, keepsWhenCovered = { it in kept }) { page, key -> cards[page to key]?.let { r -> PageCard().also { it.bounds = { r }; it.color = cardColor } } }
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
        layers.find("sound")!!.built = true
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
            // 头两帧站着不动，从开动算起
            play(openFor + 16)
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

    /** 别的页还在动时打开：框照常展开，内容没搭好就一直由底色盖着，搭好再垫着画两帧才露出来。 */
    @Test
    fun `a page opened while another moves stays covered until it is built`() {
        push("home"); push("light")
        assertFalse(layers.find("light")!!.staged)
        play(700); pop(); play(40); push("sound")
        val sound = layers.find("sound")!!
        assertTrue(sound.staged)
        assertFalse(sound.built)
        play(900) { assertEquals(1f, sound.cover(layers.root), 0f) }
        assertEquals(layers.root.height, sound.frame.value.height, 0.5f)
        assertEquals(PageGoal.OPENING, sound.goal)
        sound.built = true
        play(16) { assertEquals(1f, sound.cover(layers.root), 0f) }
        play(40)
        assertTrue(sound.cover(layers.root) in 0.05f..0.95f)
        play(100)
        assertEquals(PageGoal.REST, sound.goal)
        assertEquals(listOf("sound"), layers.all.map { it.id })
    }

    @Test
    fun `leaving a page before it is built never uncovers it`() {
        push("home"); push("light"); play(700); pop(); play(40); push("sound"); play(80)
        val sound = layers.find("sound")!!
        pop()
        play(800) { assertEquals(1f, sound.cover(layers.root), 0f) }
        assertEquals(listOf("home"), layers.all.map { it.id })
    }

    /** 底色已经退掉一部分的那种重新展开，或者底色是透明的卡片，盖不住没搭好的页面。 */
    @Test
    fun `a page that cannot be covered is built at once`() {
        push("home"); push("light"); play(700)
        pop(); play(56); push("light again", "light")
        assertFalse(layers.find("light again")!!.staged)
        cardColor = Color.Transparent
        push("lux")
        assertFalse(layers.find("lux")!!.staged)
    }

    /** 首页、分类页盖住了也留着：返回时还是原来那一页，不重新搭；从退后的样子回来。 */
    @Test
    fun `kept pages stay under the one on top`() {
        kept = setOf("home", "light")
        push("home"); push("light"); play(700)
        val home = layers.find("home")!!
        assertTrue(home.covered)
        assertFalse(home.moving)
        assertFalse(layers.anyMovingOn("home"))
        push("lux"); play(700)
        val light = layers.find("light")!!
        assertEquals(listOf("home", "light", "lux"), layers.all.map { it.id })
        assertEquals(listOf(true, true, false), layers.all.map { it.covered })
        // 不会被当成还在转场
        assertTrue(layers.all.all { it.current == it.target })
        pop(); play(80); pop(); play(40)
        assertTrue(layers.find("light") === light && layers.find("home") === home)
        assertFalse(home.covered)
        assertTrue(home.depth.value > 0f)
        assertEquals(PageMove.CARD, light.move)
        play(900)
        assertEquals(listOf("home"), layers.all.map { it.id })
        assertEquals(EnterExitState.Visible, home.current)
        assertEquals(0f, home.depth.value, 0f)
    }

    @Test
    fun `a kept page that left the stack goes away`() {
        kept = setOf("home", "light")
        push("home"); push("light"); play(700); push("lux"); play(700)
        // 一帧里退两层：两页都收回自己的来处
        stack.removeAt(stack.lastIndex); pop()
        assertEquals(listOf("light", "lux"), layers.all.filter { it.goal == PageGoal.CLOSING }.map { it.id })
        play(900)
        assertEquals(listOf("home"), layers.all.map { it.id })
    }

    /** 转场走完前又打开了别的页，正在收回的那页不留。 */
    @Test
    fun `a closing page is not kept`() {
        kept = setOf("home", "light", "sound")
        push("home"); push("light"); play(700); pop(); play(40); push("sound")
        layers.find("sound")!!.built = true
        play(900)
        assertEquals(listOf("home", "sound"), layers.all.map { it.id })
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

    @Test
    fun `a slow frame delays the motion instead of making it jump`() {
        fun heights(late: Long): List<Float> {
            layers.show("reset", null, reduced = true) { true }
            stack.clear()
            layers.show("home", "home", reduced = true) { true }
            stack += "home"
            push("light")
            val all = ArrayList<Float>()
            for (i in 0 until 40) {
                now += if (i == 6) late else 8_000_000L
                layers.step(layers.find("light")!!, now, 1f)
                all += height("light")
            }
            return all
        }
        val steady = heights(8_000_000L)
        val slow = heights(45_000_000L)
        // 晚了 45 毫秒的那一帧只走 20 毫秒的路，后面照原来的速度接着走
        assertEquals(steady.take(6), slow.take(6))
        val step = slow[6] - slow[5]
        assertTrue("$step", step < (steady[8] - steady[5]) * 1.01f)
        assertTrue(slow[39] > steady[39] * 0.99f)
        // 60 Hz 的屏幕一帧 16.7 毫秒，不受影响
        assertTrue(heights(16_700_000L)[6] > steady[7])
    }

    @Test
    fun `a page is painted under its cover only while opening`() {
        push("home")
        push("light")
        val light = layers.find("light")!!
        light.cardColor = Color.White
        fun warms(hasCard: Boolean = true) = light.warmsUnder(light.cover(layers.root), light.opacity(layers.root), hasCard)
        play(16)
        assertTrue(light.cover(layers.root) >= 1f)
        assertTrue(warms())
        // 底色还没盖严、下面又没有卡片垫着：会透出来，不画
        assertFalse(warms(hasCard = false))
        light.cardColor = Color.White.copy(alpha = 0.5f)
        assertFalse(warms())
        light.cardColor = Color.White
        play(700)
        pop()
        // 收回的整段里都不垫：末尾底色淡掉时露出来的是卡片，不是页面
        var covered = 0
        play(500) {
            if (light.cover(layers.root) >= 1f) covered++
            assertFalse(warms())
        }
        assertTrue(covered > 3)
    }

    @Test
    fun `a page stands still until frames are on time again`() {
        push("home"); play(16)
        // 第一帧做了很多活，下一帧晚到：这段时间里一直停在卡片上
        fun frame(ms: Double) {
            now += (ms * 1e6).toLong()
            layers.step(layers.find("light")!!, now, 1f)
        }
        push("light")
        val card = layers.find("light")!!.frame.value
        frame(8.3); frame(25.0)
        assertEquals(card, layers.find("light")!!.frame.value)
        frame(8.3)
        val first = layers.find("light")!!.frame.value
        assertTrue(first.height > card.height)
        // 走的是正常的一步，没有把等的时间补上
        frame(8.3)
        assertTrue(layers.find("light")!!.frame.value.height > first.height)
        assertTrue(first.height - card.height < layers.root.height / 10)
    }

    @Test
    fun `a slow screen or endless late frames do not keep a page waiting`() {
        fun framesToStart(gaps: List<Double>): Int {
            val m = RectMotion(Rect(0f, 0f, 100f, 100f))
            var t = 1_000_000_000L
            gaps.forEachIndexed { i, ms ->
                t += (ms * 1e6).toLong()
                m.step(t, PageMotion.ContainerOpen) { Rect(0f, 0f, 1000f, 2000f) }
                if (m.value.height > 100f) return i
            }
            return -1
        }
        assertEquals(2, framesToStart(List(20) { 8.3 }))
        assertEquals(2, framesToStart(List(20) { 11.1 }))
        assertEquals(2, framesToStart(List(20) { 16.7 }))
        assertTrue(framesToStart(List(20) { 20.0 + it % 2 * 12 }) in 1..5)
    }
}
