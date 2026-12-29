package dev.toolbox.feature.colorpick

import kotlin.math.abs
import kotlin.math.exp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用假手机跑整个流程：每 75 毫秒一条读数、攒够 300 毫秒才送到，屏幕换灯有延迟。 */
class LampEngineTest {

    private class Thing(val r: Float, val g: Float, val b: Float, val shade: Float = 0.02f)

    /**
     * [nearCamera]：传感器在摄像头附近，只变一圈就看得到。[warm]：房间的光偏暖，四路不一样多。
     * [closes]：看结果时把两颗传感器都关掉，再测时才打开。
     */
    private class Phone(
        calibration: LampCalibration?,
        var room: Float = 300f,
        var power: Float = 1f,
        val nearCamera: Boolean = true,
        val warm: Boolean = false,
        val closes: Boolean = false,
    ) {
        val engine = LampEngine(calibration)
        var now = 10_000L
        var thing: Thing? = null
        val steps = mutableListOf<LampStep>()
        var blinks = 0

        /** 屏幕暗了以后偏蓝的那一路少多少。 */
        var tint = 0f

        /** 距离传感器现在看到的，变了才报，刚打开时也报一次；null 是不报（没有，或者坏了）。 */
        var near: Boolean? = null
        private var told: Boolean? = null

        /** 打开以后过多久才有第一条：光线、距离。 */
        var lightDelay = 0L
        var nearDelay = 0L
        private var closed = closes
        private var openedAt = 0L
        private var lastLamp = Lamp.WHITE
        private val light = FloatArray(3) { 0f }
        private val pending = mutableListOf<LightSample>()
        private var noise = 0

        fun run(millis: Long) {
            val end = now + millis
            while (now < end) {
                now += 5
                if (closes) openOrClose()
                val target = when (if (nearCamera || engine.wide) engine.lamp else Lamp.WHITE) {
                    Lamp.WHITE -> floatArrayOf(1f, 1f, 1f)
                    Lamp.BLACK -> floatArrayOf(0f, 0f, 0f)
                    Lamp.RED -> floatArrayOf(1f, 0f, 0f)
                    Lamp.GREEN -> floatArrayOf(0f, 1f, 0f)
                    Lamp.BLUE -> floatArrayOf(0f, 0f, 1f)
                }
                // 时间常数 45 毫秒：340 毫秒后剩不到千分之一
                for (l in 0..2) light[l] += (target[l] * power - light[l]) * (1 - exp(-5f / 45f))
                if (now % 75 == 0L && reports(lightDelay)) pending += LightSample(now, read())
                if (now % 300 == 0L) {
                    pending.forEach { engine.onSample(it, now) }
                    pending.clear()
                }
                near?.takeIf { it != told && reports(nearDelay) }?.let {
                    told = it
                    engine.onNear(it, now)
                }
                if (now % 100 == 0L && !closed) engine.onTime(now)
                if (engine.lamp != lastLamp) {
                    if (engine.lamp == Lamp.BLACK) blinks++
                    lastLamp = engine.lamp
                }
                if (steps.lastOrNull() != engine.step) steps += engine.step
            }
        }

        fun until(step: LampStep, limit: Long = 8_000): Long {
            val start = now
            while (engine.step != step && now - start < limit) run(5)
            assertEquals(steps.toString(), step, engine.step)
            return now - start
        }

        private fun reports(delay: Long) = !closed && now - openedAt >= delay

        private fun openOrClose() {
            val resting = engine.step == LampStep.REST
            if (closed && !resting) {
                engine.reopened(now)
                openedAt = now
                told = null
            }
            if (resting) pending.clear()
            closed = resting
        }

        private fun read(): FloatArray {
            val t = thing
            val reflect = if (t == null) floatArrayOf(0f, 0f, 0f) else floatArrayOf(t.r, t.g, t.b)
            noise++
            return FloatArray(CHANNELS) { c ->
                var sum = 0f
                for (l in 0..2) sum += RESPONSE[c][l] * light[l] * (reflect[l] + LEAK[l])
                if (c == 2) sum *= 1 - tint
                val ambient = room / 4 * (if (warm) WARM[c] else 1f) * (t?.shade ?: 1f)
                (sum + ambient) * (1 + if (noise % 2 == 0) 0.002f else -0.002f) + 3f
            }
        }
    }

    private fun calibrated(): LampCalibration {
        val phone = Phone(null)
        phone.engine.resume(phone.now)
        phone.until(LampStep.WAIT_PAPER)
        phone.thing = PAPER
        phone.until(LampStep.READY)
        return phone.engine.calibration!!
    }

    private fun Phone.assertResult(r: Float, g: Float, b: Float) {
        val c = engine.result!!
        val text = c.joinToString()
        assertTrue(text, abs(c[0] - r) < 0.02f && abs(c[1] - g) < 0.02f && abs(c[2] - b) < 0.02f)
    }

    @Test
    fun `first use calibrates bare then paper and measures the next thing`() {
        val phone = Phone(null)
        phone.engine.resume(phone.now)
        phone.until(LampStep.WAIT_PAPER)
        phone.run(3_000)
        assertEquals(LampStep.WAIT_PAPER, phone.engine.step)
        phone.thing = PAPER
        phone.until(LampStep.READY)
        assertNotNull(phone.engine.calibration)
        // 白纸还没拿开，不会马上测它
        phone.run(3_000)
        assertTrue(phone.engine.occupied)
        assertEquals(0, phone.engine.shots)
        phone.thing = null
        phone.run(2_500)
        assertFalse(phone.engine.occupied)
        phone.thing = PURPLE
        phone.until(LampStep.SHOW)
        phone.assertResult(PURPLE.r, PURPLE.g, PURPLE.b)
    }

    @Test
    fun `a thing on the glass is measured by itself in about a second`() {
        val phone = Phone(calibrated(), power = 1.7f)
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.run(2_000)
        phone.thing = PURPLE
        val took = phone.until(LampStep.SHOW)
        assertTrue("用了 $took 毫秒", took <= 1_900)
        phone.assertResult(PURPLE.r, PURPLE.g, PURPLE.b)
        assertEquals(1, phone.engine.shots)
        // 拿开就收起来
        phone.run(1_500)
        assertEquals(LampStep.SHOW, phone.engine.step)
        phone.thing = null
        phone.until(LampStep.CHECK, 900)
        phone.until(LampStep.REST, 1_000)
    }

    @Test
    fun `a sensor away from the camera falls back to the whole screen`() {
        val phone = Phone(null, nearCamera = false)
        phone.engine.resume(phone.now)
        phone.until(LampStep.WAIT_PAPER)
        assertTrue(phone.engine.wide)
        phone.thing = PAPER
        phone.until(LampStep.READY)
        phone.thing = null
        phone.run(2_500)
        phone.thing = PURPLE
        phone.until(LampStep.SHOW)
        phone.assertResult(PURPLE.r, PURPLE.g, PURPLE.b)

        val again = Phone(phone.engine.calibration, nearCamera = false)
        again.engine.resume(again.now)
        again.until(LampStep.READY)
        assertTrue(again.engine.wide)
        // 就在摄像头附近的不会改成整屏
        val usual = Phone(calibrated(), room = 5_000f)
        usual.engine.resume(usual.now)
        usual.until(LampStep.READY)
        assertFalse(usual.engine.wide)
    }

    @Test
    fun `an idle glass never blinks and slow room light is followed`() {
        val phone = Phone(calibrated())
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        val before = phone.blinks
        repeat(40) {
            phone.room *= 1.02f
            phone.run(500)
        }
        assertEquals(before, phone.blinks)
        assertEquals(LampStep.READY, phone.engine.step)
    }

    @Test
    fun `room lights coming on blink once without a result`() {
        val phone = Phone(calibrated())
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        val before = phone.blinks
        phone.room = 2_000f
        phone.run(5_000)
        assertEquals(before + 1, phone.blinks)
        assertEquals(0, phone.engine.shots)
        assertFalse(phone.engine.loose)
        phone.thing = PURPLE
        phone.until(LampStep.SHOW)
        phone.assertResult(PURPLE.r, PURPLE.g, PURPLE.b)
    }

    @Test
    fun `a thing already on the glass has to be taken away before brightness is gauged`() {
        val phone = Phone(calibrated())
        phone.thing = PURPLE
        phone.engine.resume(phone.now)
        phone.until(LampStep.CLEAR)
        val before = phone.blinks
        phone.run(4_000)
        assertEquals(before, phone.blinks)
        phone.thing = null
        phone.until(LampStep.READY)
        assertEquals(0, phone.engine.shots)
    }

    @Test
    fun `a loose thing is not measured until it is pressed on`() {
        val phone = Phone(calibrated())
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = Thing(0.3f, 0.02f, 0.2f, shade = 0.7f)
        phone.run(4_000)
        assertTrue(phone.engine.loose)
        assertEquals(LampStep.READY, phone.engine.step)
        assertEquals(0, phone.engine.shots)
        phone.thing = PURPLE
        phone.until(LampStep.SHOW)
        phone.assertResult(PURPLE.r, PURPLE.g, PURPLE.b)
    }

    @Test
    fun `paper that is not pressed on is refused and asked for again`() {
        val phone = Phone(null)
        phone.engine.resume(phone.now)
        phone.until(LampStep.WAIT_PAPER)
        phone.thing = Thing(0.1f, 0.1f, 0.1f, shade = 0.4f)
        phone.run(5_000)
        assertEquals(LampStep.WAIT_PAPER, phone.engine.step)
        assertTrue(phone.engine.loose)
        assertNull(phone.engine.calibration)
        phone.thing = PAPER
        phone.until(LampStep.READY)
    }

    @Test
    fun `measuring by hand works for something the glass barely sees`() {
        val phone = Phone(calibrated(), room = 0f)
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = Thing(0.01f, 0.01f, 0.01f)
        phone.run(3_000)
        assertEquals(0, phone.engine.shots)
        phone.engine.measureNow(phone.now)
        phone.until(LampStep.SHOW)
        phone.assertResult(0.01f, 0.01f, 0.01f)
    }

    @Test
    fun `a brightness change under the thing voids the colour and asks again`() {
        for (room in listOf(0f, 300f, 3_000f)) {
            for (power in listOf(0.86f, 1.16f)) {
                val phone = Phone(calibrated(), room = room, warm = true)
                val engine = phone.engine
                engine.onNear(false, phone.now)
                engine.resume(phone.now)
                phone.until(LampStep.READY)
                phone.thing = BROWN
                engine.onNear(true, phone.now)
                // 东西刚贴上来，系统就把屏幕调了
                phone.power = power
                phone.until(LampStep.SHOW)
                phone.run(1_500)
                phone.thing = null
                engine.onNear(false, phone.now)
                assertEquals(LampStep.CHECK, engine.step)
                phone.until(LampStep.READY, 2_500)
                assertTrue("$room $power", engine.shifted)
                assertNull(engine.result)
                // 已经按新亮度量过，马上能再测
                phone.run(1_000)
                assertEquals(LampStep.READY, engine.step)
                phone.thing = BROWN
                engine.onNear(true, phone.now)
                phone.until(LampStep.SHOW)
                assertFalse(engine.shifted)
                phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
            }
        }
    }

    @Test
    fun `starting before the thing touches the glass does not leave the room light in the colour`() {
        // 先悬着一会儿：有的完全不影响读数，有的挡掉一点光、反射一点光
        val hovers = listOf(null, Thing(0.03f, 0.02f, 0.01f, shade = 0.8f), Thing(0.08f, 0.05f, 0.02f, shade = 0.5f))
        for (room in listOf(300f, 1_500f, 4_000f)) for (hover in hovers) for (wait in 100L..1_500L step 200) {
            val phone = Phone(calibrated(), room = room, warm = true)
            phone.engine.onNear(false, phone.now)
            phone.engine.resume(phone.now)
            phone.until(LampStep.READY)
            phone.run(1_500)
            phone.engine.onNear(true, phone.now)
            phone.thing = hover
            phone.run(wait)
            phone.thing = BROWN
            phone.until(LampStep.SHOW)
            phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
        }
    }

    @Test
    fun `paper arriving late does not spoil the calibration`() {
        for (room in listOf(300f, 4_000f)) for (wait in 100L..1_500L step 200) {
            val phone = Phone(null, room = room, warm = true)
            phone.engine.onNear(false, phone.now)
            phone.engine.resume(phone.now)
            phone.until(LampStep.WAIT_PAPER)
            phone.run(1_500)
            phone.engine.onNear(true, phone.now)
            phone.run(wait)
            phone.thing = PAPER
            phone.until(LampStep.READY, 12_000)
            phone.run(1_000)
            phone.thing = null
            phone.engine.onNear(false, phone.now)
            phone.run(3_000)
            phone.thing = BROWN
            phone.engine.onNear(true, phone.now)
            phone.until(LampStep.SHOW)
            phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
        }
    }

    @Test
    fun `room light changing under the thing does not void the colour`() {
        for (after in listOf(100f, 280f, 900f, 2_000f)) {
            val phone = Phone(calibrated(), warm = true)
            phone.engine.onNear(false, phone.now)
            phone.engine.resume(phone.now)
            phone.until(LampStep.READY)
            phone.thing = BROWN
            phone.engine.onNear(true, phone.now)
            phone.until(LampStep.SHOW)
            phone.run(1_500)
            phone.room = after
            phone.thing = null
            phone.engine.onNear(false, phone.now)
            phone.until(LampStep.REST, 2_500)
            assertFalse(phone.engine.shifted)
            phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
        }
    }

    @Test
    fun `lifting early is checked once the colour has been seen`() {
        val phone = Phone(calibrated())
        phone.engine.onNear(false, phone.now)
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = BROWN
        phone.engine.onNear(true, phone.now)
        phone.until(LampStep.SHOW)
        phone.thing = null
        phone.engine.onNear(false, phone.now)
        assertEquals(LampStep.SHOW, phone.engine.step)
        assertTrue(phone.until(LampStep.CHECK) in 900L..1_200L)
        assertTrue(phone.until(LampStep.REST) <= 1_000)
    }

    @Test
    fun `the next measurement gauges the brightness first`() {
        val phone = Phone(calibrated())
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = BROWN
        // 一直贴着不拿开，颜色自己收起来
        phone.until(LampStep.REST)
        phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
        phone.power = 0.86f
        phone.thing = null
        // 看结果时有东西晃过，不会自己开始测
        phone.engine.onNear(true, phone.now)
        phone.run(3_000)
        assertEquals(LampStep.REST, phone.engine.step)
        phone.engine.onNear(false, phone.now)
        phone.engine.again(phone.now)
        val ready = phone.until(LampStep.READY)
        assertTrue("用了 $ready 毫秒", ready <= 1_500)
        phone.thing = BROWN
        phone.until(LampStep.SHOW)
        phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
    }

    @Test
    fun `closing the sensors on the result changes neither the next measurement nor its timing`() {
        // 看结果时东西拿开了、没拿开、换成了白纸（四路多得差不多，最像屏幕变亮），屏幕也可能变了
        for (room in listOf(0f, 300f, 3_000f)) for (left in listOf(null, BROWN, PAPER)) for (power in listOf(1f, 0.86f)) {
            val (open, closed) = listOf(false, true).map { closes ->
                val phone = Phone(calibrated(), room = room, warm = true, closes = closes)
                phone.near = false
                phone.engine.resume(phone.now)
                phone.until(LampStep.READY)
                phone.thing = BROWN
                phone.near = true
                phone.until(LampStep.REST)
                phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
                phone.lightDelay = 250
                phone.nearDelay = 400
                phone.run(5_000)
                phone.thing = left
                phone.near = left != null
                phone.power = power
                phone.run(5_000)
                assertEquals(LampStep.REST, phone.engine.step)
                phone.engine.again(phone.now)
                val took = mutableListOf<Long>()
                if (left != null) {
                    // 还盖着东西：要先拿开
                    took += phone.until(LampStep.CLEAR)
                    phone.run(2_000)
                    assertEquals(LampStep.CLEAR, phone.engine.step)
                    phone.thing = null
                    phone.near = false
                }
                took += phone.until(LampStep.READY)
                phone.thing = GREEN
                phone.near = true
                took += phone.until(LampStep.SHOW)
                phone.assertResult(GREEN.r, GREEN.g, GREEN.b)
                took
            }
            assertEquals("$room $power", open, closed)
        }
    }

    @Test
    fun `gauging waits for the proximity sensor to report again after it was closed`() {
        for (delay in listOf(100L, 1_200L, 1_800L)) {
            // 屏幕暗、颜色偏一点：知道上面没有东西才敢认，不然会叫人把不存在的东西拿开
            val phone = Phone(calibrated(), power = 0.25f, closes = true)
            phone.tint = 0.09f
            phone.near = false
            phone.engine.resume(phone.now)
            phone.until(LampStep.READY)
            phone.thing = BROWN
            phone.near = true
            phone.until(LampStep.REST)
            phone.nearDelay = delay
            phone.thing = null
            phone.near = false
            phone.run(1_000)
            phone.steps.clear()
            // 刚点「再测一个」又退回结果，还没等到就又关了：不管在结果上停多久，下次照样要等
            for (pause in listOf(1_600L, 2_500L, 30_000L)) {
                phone.engine.again(phone.now)
                phone.run(50)
                phone.engine.rest(phone.now)
                phone.run(pause)
                phone.engine.again(phone.now)
                phone.until(LampStep.READY)
                assertFalse("$delay $pause", LampStep.CLEAR in phone.steps)
                phone.engine.rest(phone.now)
                phone.run(1_000)
            }

            // 看结果时换上了白纸：不能照关掉之前的「没有东西」，把它当成屏幕变亮
            val swapped = Phone(calibrated(), closes = true)
            swapped.near = false
            swapped.engine.resume(swapped.now)
            swapped.until(LampStep.READY)
            swapped.thing = BROWN
            swapped.until(LampStep.REST)
            swapped.nearDelay = delay
            swapped.thing = PAPER
            swapped.near = true
            swapped.run(1_000)
            swapped.engine.again(swapped.now)
            swapped.until(LampStep.CLEAR)
            assertFalse("$delay", swapped.engine.dim)
        }
    }

    @Test
    fun `a proximity sensor that goes silent after closing holds the gauge only once`() {
        val phone = Phone(calibrated(), closes = true)
        phone.near = false
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = BROWN
        phone.until(LampStep.REST)
        phone.thing = null
        phone.near = null
        phone.run(1_000)
        phone.engine.again(phone.now)
        assertTrue(phone.until(LampStep.READY) in 2_000L..2_400L)
        phone.thing = GREEN
        phone.until(LampStep.REST)
        phone.assertResult(GREEN.r, GREEN.g, GREEN.b)
        phone.thing = null
        phone.run(1_000)
        phone.engine.again(phone.now)
        assertTrue(phone.until(LampStep.READY) <= 1_500)
    }

    @Test
    fun `what the proximity sensor said before closing is forgotten`() {
        // 黑屋子里从读数看不出盖没盖住，只能靠它
        val phone = Phone(calibrated(), room = 0f, closes = true)
        phone.near = false
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = BROWN
        phone.near = true
        phone.until(LampStep.REST)
        // 看结果时拿开了，它重新打开以后却一直不报
        phone.thing = null
        phone.near = null
        phone.run(1_000)
        phone.engine.again(phone.now)
        phone.until(LampStep.READY)
        val shots = phone.engine.shots
        phone.run(6_000)
        assertEquals(shots, phone.engine.shots)
    }

    @Test
    fun `the screen changing by itself while waiting does not tint the result`() {
        for (room in listOf(0f, 300f, 3_000f, 9_000f)) {
            for (power in listOf(0.86f, 0.93f, 1.16f)) {
                val phone = Phone(calibrated(), room = room, warm = true)
                phone.engine.onNear(false, phone.now)
                phone.engine.resume(phone.now)
                phone.until(LampStep.READY)
                phone.run(1_500)
                phone.power = power
                phone.run(4_000)
                assertEquals("$room $power", LampStep.READY, phone.engine.step)
                assertEquals("$room $power", 0, phone.engine.shots)
                phone.thing = BROWN
                phone.until(LampStep.SHOW)
                phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
            }
        }
    }

    @Test
    fun `the screen changing before the paper arrives redoes the bare round`() {
        val phone = Phone(null)
        phone.engine.resume(phone.now)
        phone.until(LampStep.WAIT_PAPER)
        phone.run(1_500)
        phone.power = 0.86f
        phone.run(5_000)
        assertEquals(LampStep.WAIT_PAPER, phone.engine.step)
        assertFalse(phone.engine.loose)
        phone.thing = PAPER
        phone.until(LampStep.READY)
        phone.thing = null
        phone.run(2_500)
        phone.thing = BROWN
        phone.until(LampStep.SHOW)
        phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
    }

    @Test
    fun `a dimmed and tinted screen still measures instead of asking to clear the glass`() {
        val phone = Phone(calibrated(), power = 0.25f)
        phone.tint = 0.09f
        phone.engine.onNear(false, phone.now)
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        assertFalse(LampStep.CLEAR in phone.steps)
        phone.thing = BROWN
        phone.until(LampStep.SHOW)
        phone.assertResult(BROWN.r, BROWN.g, BROWN.b)

        // 没有距离传感器的手机：点一下「拿开了」就行
        val blind = Phone(calibrated(), power = 0.25f)
        blind.tint = 0.09f
        blind.engine.resume(blind.now)
        blind.until(LampStep.CLEAR)
        blind.run(1_000)
        blind.engine.measureNow(blind.now)
        blind.until(LampStep.READY)
    }

    @Test
    fun `a screen that is too dim says so and goes on once it is bright`() {
        val phone = Phone(calibrated(), power = 0.04f)
        phone.engine.onNear(false, phone.now)
        phone.engine.resume(phone.now)
        phone.until(LampStep.CLEAR)
        assertTrue(phone.engine.dim)
        phone.power = 1f
        phone.until(LampStep.READY)
        assertFalse(phone.engine.dim)
        phone.thing = BROWN
        phone.until(LampStep.SHOW)
        phone.assertResult(BROWN.r, BROWN.g, BROWN.b)
    }

    @Test
    fun `leaving while the colour is full keeps the result`() {
        val phone = Phone(calibrated())
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = PURPLE
        phone.until(LampStep.SHOW)
        phone.engine.resume(phone.now)
        assertEquals(LampStep.REST, phone.engine.step)
    }

    @Test
    fun `the colour folds away by itself when nothing changes`() {
        val phone = Phone(calibrated())
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = PURPLE
        phone.until(LampStep.SHOW)
        assertTrue(phone.until(LampStep.REST) in 2_900L..3_300L)
    }

    @Test
    fun `coming back keeps the result but gauges the brightness again`() {
        val phone = Phone(calibrated())
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = PURPLE
        phone.until(LampStep.REST)
        phone.thing = null
        phone.power = 0.6f
        phone.engine.resume(phone.now)
        assertEquals(LampStep.REST, phone.engine.step)
        phone.engine.again(phone.now)
        assertEquals(LampStep.WARMUP, phone.engine.step)
        phone.until(LampStep.READY)
        phone.thing = GREEN
        phone.until(LampStep.SHOW)
        phone.assertResult(GREEN.r, GREEN.g, GREEN.b)
    }

    @Test
    fun `leaving a recalibration half way keeps the old one`() {
        val old = calibrated()
        val phone = Phone(old)
        phone.engine.resume(phone.now)
        phone.until(LampStep.READY)
        phone.thing = PURPLE
        phone.until(LampStep.REST)
        phone.thing = null
        phone.engine.recalibrate(phone.now)
        phone.until(LampStep.WAIT_PAPER)
        phone.engine.rest(phone.now)
        assertEquals(LampStep.REST, phone.engine.step)
        assertEquals(old, phone.engine.calibration)
    }

    private companion object {
        val RESPONSE = arrayOf(
            floatArrayOf(60f, 520f, 90f),
            floatArrayOf(400f, 110f, 30f),
            floatArrayOf(20f, 60f, 330f),
            floatArrayOf(300f, 330f, 260f),
        )
        val LEAK = floatArrayOf(0.5f, 0.45f, 0.55f)
        val WARM = floatArrayOf(1.2f, 0.9f, 0.4f, 1.5f)
        val PAPER = Thing(1f, 1f, 1f)
        val PURPLE = Thing(0.3f, 0.02f, 0.2f)
        val GREEN = Thing(0.05f, 0.4f, 0.1f)
        val BROWN = Thing(0.26f, 0.15f, 0.06f)
    }
}
