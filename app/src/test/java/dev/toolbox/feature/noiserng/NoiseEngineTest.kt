package dev.toolbox.feature.noiserng

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 合成噪声整条跑：麦克风帧、相机帧、传感器读数 → 固定块 → 哈希 → 结果。 */
class NoiseEngineTest {
    private val hash = ToeplitzHash(SEED)

    /** 一台假手机：按真实的节拍往引擎里喂数据，时间自己往前走。 */
    private inner class Phone(vararg sources: NoiseSource, seed: Long = 1, secure: (ByteArray) -> Unit = { it.fill(0x55) }) {
        val states = mutableListOf<DrawState>()
        val engine = NoiseEngine(sources.associateWith { 0f }, { hash }, secure) { states += it }
        private val sources = sources.toList()
        private val random = Random(seed)
        var now = 1_000_000_000L
        private var ticks = 0

        /** 每个源噪声的标准差（以最低位为 1）；0 是死的。 */
        val sigma = NoiseSource.counted.associateWith { 6.0 }.toMutableMap()

        init {
            engine.restart(0)
        }

        private fun noise(s: NoiseSource) = Math.round(random.nextGaussian() * sigma.getValue(s)).toInt()

        /** 走 [millis] 毫秒，或者走到 [until] 成立。 */
        fun run(millis: Int, until: () -> Boolean = { false }) {
            repeat(millis) {
                if (until()) return
                now += 1_000_000
                ticks++
                if (NoiseSource.MIC in sources && ticks % 20 == 0) {
                    engine.accept(NoiseInput.Mic(FloatArray(960) { noise(NoiseSource.MIC) / 32768f }, now), now)
                }
                if (NoiseSource.CAMERA in sources && ticks % 33 == 0) {
                    engine.accept(NoiseInput.Camera(ByteArray(64 * 64) { (120 + noise(NoiseSource.CAMERA)).toByte() }, now), now)
                }
                for (s in listOf(NoiseSource.ACCELEROMETER, NoiseSource.GYROSCOPE, NoiseSource.MAGNETOMETER)) {
                    if (s in sources && ticks % 5 == 0) {
                        engine.accept(NoiseInput.Sensor(s, FloatArray(3) { (1000 + noise(s)) * 0.0625f }, now), now)
                    }
                }
                if (ticks % 100 == 0) engine.accept(NoiseInput.Tick, now)
            }
        }

        /** 抽一次，返回结果和等了多少毫秒。 */
        fun draw(request: DrawRequest = DrawRequest.Integer(1, 100)): Pair<DrawResult, Int> {
            val before = states.size
            assertTrue(engine.draw(request, now))
            assertEquals(request, states[before].pending)
            val start = now
            run(6_000) { states.size > before + 1 }
            assertNull(states.last().pending)
            return states.last().history.first() to ((now - start) / 1_000_000).toInt()
        }
    }

    private val motion = arrayOf(NoiseSource.ACCELEROMETER, NoiseSource.GYROSCOPE, NoiseSource.MAGNETOMETER)

    @Test
    fun `camera and microphone alone finish in about a second`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC)
        p.run(1_000)
        val (r, waited) = p.draw()
        assertEquals(setOf(NoiseSource.CAMERA, NoiseSource.MIC), r.trusted)
        assertFalse(r.systemOnly)
        assertTrue("等了 $waited 毫秒", waited in 900..1_300)
        assertTrue(r.values.single() in 1..100)
        assertEquals(1, r.number)
    }

    @Test
    fun `motion sensors that filled while the page was open are ready at the press`() {
        val p = Phone(*motion)
        p.run(9_000)
        val (r, waited) = p.draw()
        assertEquals(motion.toSet(), r.trusted)
        assertTrue("等了 $waited 毫秒", waited in 900..1_000)
    }

    @Test
    fun `nothing to wait for gives a system only result`() {
        val p = Phone(NoiseSource.CLOCK)
        val (r, waited) = p.draw()
        assertTrue(r.systemOnly)
        assertTrue(waited <= 1_100)
    }

    @Test
    fun `one trusted source is not enough and the wait is bounded`() {
        val p = Phone(NoiseSource.MIC, NoiseSource.GYROSCOPE)
        p.sigma[NoiseSource.GYROSCOPE] = 0.05
        p.run(2_000)
        val (r, waited) = p.draw()
        assertEquals(setOf(NoiseSource.MIC), r.trusted)
        assertTrue(r.systemOnly)
        assertTrue("等了 $waited 毫秒", waited in 900..4_100)
    }

    @Test
    fun `a block that fails is left out and keeps its place`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC, *motion)
        // 麦克风第一块全是静音，之后才有噪声
        p.sigma[NoiseSource.MIC] = 0.0
        p.run(500)
        assertFalse(NoiseSource.MIC in p.engine.trustedNow())
        p.sigma[NoiseSource.MIC] = 6.0
        p.run(1_000)
        // 第一块的位置已经用掉了，下一块要等按下以后，不会拿好的去换
        assertFalse(NoiseSource.MIC in p.engine.trustedNow())
        assertTrue(NoiseSource.MIC in p.draw().first.trusted)
    }

    @Test
    fun `a microphone that stays silent is never trusted`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC, NoiseSource.ACCELEROMETER)
        p.sigma[NoiseSource.MIC] = 0.0
        p.run(4_000)
        val (r, _) = p.draw()
        assertFalse(NoiseSource.MIC in r.trusted)
        assertFalse(r.systemOnly)
    }

    @Test
    fun `two draws never share data`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC, *motion)
        p.run(3_000)
        val first = p.draw().first
        // 按下以前攒的都用掉了，马上再抽也得重新攒
        assertEquals(emptySet<NoiseSource>(), p.engine.trustedNow())
        val second = p.draw().first
        assertNotEquals(first.trace!!.hash, second.trace!!.hash)
        assertEquals(listOf(2, 1), p.states.last().history.map { it.number })
    }

    @Test
    fun `the same noise with other system bytes gives another key`() {
        fun key(fill: Int): FusionTrace {
            val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC, seed = 3, secure = { it.fill(fill.toByte()) })
            p.run(1_000)
            return p.draw().first.trace!!
        }
        val a = key(1)
        val b = key(2)
        assertEquals(a.hash, b.hash)
        assertNotEquals(a.key, b.key)
    }

    @Test
    fun `passwords and keys leave no trace behind`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC)
        assertNull(p.draw(DrawRequest.Password(16, PasswordCharset.SYMBOLS)).first.trace)
        assertNull(p.draw(DrawRequest.Hex(16)).first.trace)
        assertNotNull(p.draw(DrawRequest.Coin).first.trace)
    }

    @Test
    fun `a second press while gathering is ignored`() {
        val p = Phone(NoiseSource.MIC)
        assertTrue(p.engine.draw(DrawRequest.Coin, p.now))
        assertFalse(p.engine.draw(DrawRequest.Coin, p.now))
    }

    @Test
    fun `replayed and duplicate readings are dropped`() {
        val p = Phone(NoiseSource.MIC)
        val frame = FloatArray(960)
        p.engine.restart(5_000)
        p.engine.accept(NoiseInput.Mic(frame, 4_000), 5_000)
        assertEquals(0, p.engine.symbols(NoiseSource.MIC))
        repeat(2) { p.engine.accept(NoiseInput.Mic(frame, 6_000), 6_000) }
        assertEquals(240, p.engine.symbols(NoiseSource.MIC))
    }

    @Test
    fun `switching a source off and on throws its blocks away`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC)
        p.run(1_000)
        assertTrue(NoiseSource.MIC in p.engine.trustedNow())
        p.engine.resetSource(NoiseSource.MIC, p.now)
        assertEquals(setOf(NoiseSource.CAMERA), p.engine.trustedNow())
    }

    @Test
    fun `extra sources are mixed in but never trusted`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC, NoiseSource.LIGHT, NoiseSource.CLOCK, NoiseSource.WIFI)
        p.engine.accept(NoiseInput.Extra(NoiseSource.LIGHT, intArrayOf(123456)), p.now)
        val r = p.draw().first
        assertTrue(NoiseSource.LIGHT in r.mixed && NoiseSource.CLOCK in r.mixed)
        // 没来过读数的不算掺进去了
        assertFalse(NoiseSource.WIFI in r.mixed)
        assertFalse(NoiseSource.LIGHT in r.trusted)
    }

    @Test
    fun `history is capped and wiped on leaving`() {
        val p = Phone(NoiseSource.CLOCK)
        repeat(NoiseParams.HISTORY_LIMIT + 3) { p.draw(DrawRequest.Coin) }
        assertEquals(NoiseParams.HISTORY_LIMIT, p.engine.drawState().history.size)
        p.engine.wipe()
        assertTrue(p.engine.drawState().history.isEmpty())
    }
}
