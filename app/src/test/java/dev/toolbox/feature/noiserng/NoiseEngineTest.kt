package dev.toolbox.feature.noiserng

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

        /** 照页面的做法：引擎不要的源就停掉。数据还是照样生成，只是不送。 */
        var onlyWanted = false

        /** 接下来这么多帧麦克风是系统垫的零。 */
        var micZeros = 0

        val wanted: Set<NoiseSource> get() = engine.demand.value.sources

        init {
            engine.restart(0)
        }

        private fun noise(s: NoiseSource) = Math.round(random.nextGaussian() * sigma.getValue(s)).toInt()

        private fun give(s: NoiseSource, input: NoiseInput) {
            if (!onlyWanted || s in wanted) engine.accept(input, now)
        }

        private fun micFrame(): FloatArray {
            val silent = micZeros > 0
            if (silent) micZeros--
            return FloatArray(960) { if (silent) 0f else noise(NoiseSource.MIC) / 32768f }
        }

        /** 走 [millis] 毫秒，或者走到 [until] 成立。 */
        fun run(millis: Int, until: () -> Boolean = { false }) {
            repeat(millis) {
                if (until()) return
                now += 1_000_000
                ticks++
                if (NoiseSource.MIC in sources && ticks % 20 == 0) {
                    give(NoiseSource.MIC, NoiseInput.Mic(micFrame(), now))
                }
                if (NoiseSource.CAMERA in sources && ticks % 33 == 0) {
                    give(NoiseSource.CAMERA, NoiseInput.Camera(ByteArray(64 * 64) { (120 + noise(NoiseSource.CAMERA)).toByte() }, now))
                }
                for (s in listOf(NoiseSource.ACCELEROMETER, NoiseSource.GYROSCOPE, NoiseSource.MAGNETOMETER)) {
                    if (s in sources && ticks % 5 == 0) {
                        give(s, NoiseInput.Sensor(s, FloatArray(3) { (1000 + noise(s)) * 0.0625f }, now))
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
        assertNotEquals(first.trace.hash, second.trace.hash)
        assertEquals(listOf(2, 1), p.states.last().history.map { it.number })
    }

    @Test
    fun `the same noise with other system bytes gives another key`() {
        fun key(fill: Int): FusionTrace {
            val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC, seed = 3, secure = { it.fill(fill.toByte()) })
            p.run(1_000)
            return p.draw().first.trace
        }
        val a = key(1)
        val b = key(2)
        assertEquals(a.hash, b.hash)
        assertNotEquals(a.key, b.key)
    }

    @Test
    fun `passwords and keys keep only a stand-in trace`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC)
        fun decoded(request: DrawRequest) = p.draw(request).first.let { it.values to NoiseDraws.decode(request, it.trace.key.toBigInteger()) }
        for (request in listOf(DrawRequest.Password(16, PasswordCharset.SYMBOLS), DrawRequest.Hex(16))) {
            val (real, drawn) = decoded(request)
            assertNotEquals(real, drawn)
        }
        val (real, drawn) = decoded(DrawRequest.Integer(1, 1_000_000))
        assertEquals(real, drawn)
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
    fun `a source is asked for until its blocks are full and again after a draw`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC, *motion)
        assertEquals(setOf(NoiseSource.CAMERA, NoiseSource.MIC, *motion), p.wanted)
        p.run(1_000)
        // 相机和麦克风按下以前只攒一块，先满；运动传感器两块都是现在攒
        assertEquals(motion.toSet(), p.wanted)
        p.run(9_000)
        assertEquals(NoiseDemand(emptySet(), gathering = false), p.engine.demand.value)

        assertTrue(p.engine.draw(DrawRequest.Coin, p.now))
        assertEquals(NoiseDemand(setOf(NoiseSource.CAMERA, NoiseSource.MIC, *motion), gathering = true), p.engine.demand.value)
        p.run(1_500) { p.states.last().pending == null }
        // 攒的都用掉了，全部重新攒
        assertEquals(NoiseDemand(setOf(NoiseSource.CAMERA, NoiseSource.MIC, *motion), gathering = false), p.engine.demand.value)
    }

    @Test
    fun `an extra source is asked for until its block is full`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC, NoiseSource.LIGHT)
        // 每个数四个字节
        val ints = NoiseParams.EXTRA_BLOCK_BYTES / 4
        p.engine.accept(NoiseInput.Extra(NoiseSource.LIGHT, IntArray(ints - 1) { it }), p.now)
        assertTrue(NoiseSource.LIGHT in p.wanted)
        p.engine.accept(NoiseInput.Extra(NoiseSource.LIGHT, intArrayOf(7)), p.now)
        assertFalse(NoiseSource.LIGHT in p.wanted)
        assertTrue(NoiseSource.LIGHT in p.draw().first.mixed)
        assertTrue(NoiseSource.LIGHT in p.wanted)
    }

    @Test
    fun `a round with too few trusted sources starts over and asks again`() {
        val p = Phone(NoiseSource.MIC, NoiseSource.CAMERA)
        p.sigma[NoiseSource.CAMERA] = 0.0
        p.onlyWanted = true
        p.run(3_000)
        // 相机一直不可信，只剩麦克风一个：不能停在这儿等
        assertTrue(p.wanted.isNotEmpty())
        p.sigma[NoiseSource.CAMERA] = 6.0
        p.run(3_000)
        assertEquals(setOf(NoiseSource.CAMERA, NoiseSource.MIC), p.engine.trustedNow())
        assertEquals(emptySet<NoiseSource>(), p.wanted)
    }

    @Test
    fun `switching a source off and on asks for it again`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC)
        p.run(1_000)
        assertEquals(emptySet<NoiseSource>(), p.wanted)
        p.engine.resetSource(NoiseSource.MIC, p.now)
        assertEquals(setOf(NoiseSource.MIC), p.wanted)
    }

    @Test
    fun `leaving out what is not asked for gives the same result`() {
        fun trace(onlyWanted: Boolean): FusionTrace {
            val p = Phone(*motion, seed = 4)
            p.onlyWanted = onlyWanted
            p.run(12_000)
            assertEquals(emptySet<NoiseSource>(), p.wanted)
            return p.draw().first.trace
        }
        val everything = trace(onlyWanted = false)
        val asked = trace(onlyWanted = true)
        assertEquals(everything.stages, asked.stages)
        assertEquals(everything.key, asked.key)
    }

    @Test
    fun `camera and microphone that stopped are ready again within a draw`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC, *motion)
        p.onlyWanted = true
        p.run(12_000)
        assertEquals(emptySet<NoiseSource>(), p.wanted)
        // 重新打开的麦克风先有 100 毫秒的零
        p.micZeros = 5
        val (r, waited) = p.draw()
        assertEquals(setOf(NoiseSource.CAMERA, NoiseSource.MIC, *motion), r.trusted)
        assertTrue("等了 $waited 毫秒", waited in 900..1_000)
    }

    /** 一条麦克风流水线：先攒满按下以前那一块，停两秒，按下，再打开，开头 [zeros] 帧是零。取走这一轮的块。 */
    private fun reopenedMic(zeros: Int): Map<BlockSlot, ByteArray> {
        val random = Random(8)
        fun noise() = FloatArray(960) { Math.round(random.nextGaussian() * 6).toInt() / 32768f }
        val mic = SourcePipeline(NoiseSource.MIC, 0f)
        var now = 0L
        fun frame(samples: FloatArray) {
            now += 20_000_000
            mic.acceptMic(samples, now)
        }
        mic.restart(0)
        repeat(20) { frame(noise()) }
        assertFalse(mic.wanting)
        now += 2_000_000_000
        mic.press()
        repeat(zeros) { frame(FloatArray(960)) }
        // 零和声音的交界在一帧中间
        if (zeros > 0) frame(noise().also { it.fill(0f, 0, 300) })
        repeat(20) { frame(noise()) }
        return LinkedHashMap<BlockSlot, ByteArray>().also(mic::takeTo)
    }

    @Test
    fun `zeros at the start of a reopened microphone do not cost its block`() {
        val slots = BlockLayout.of(NoiseSource.MIC)
        assertTrue(slots.last().afterPress)
        assertEquals(slots.toSet(), reopenedMic(zeros = 0).keys)
        assertEquals(slots.toSet(), reopenedMic(zeros = 5).keys)
        // 半秒都是零就不是刚打开，是麦克风关着
        assertEquals(setOf(slots.first()), reopenedMic(zeros = 25).keys)
    }

    @Test
    fun `a camera frame from before a pause is not paired with one after it`() {
        val p = Phone(NoiseSource.CAMERA)
        val pair = 64L * 64
        fun frame(millis: Long) {
            p.now += millis * 1_000_000
            p.engine.accept(NoiseInput.Camera(ByteArray(64 * 64) { 120 }, p.now), p.now)
        }
        frame(33)
        frame(33)
        assertEquals(pair, p.engine.symbols(NoiseSource.CAMERA))
        frame(33)
        // 停了一秒：手里那一帧不要了，从这一帧重新配对
        frame(1_000)
        assertEquals(pair, p.engine.symbols(NoiseSource.CAMERA))
        frame(33)
        assertEquals(2 * pair, p.engine.symbols(NoiseSource.CAMERA))
    }

    @Test
    fun `a snapshot is replaced only when another source starts`() {
        val p = Phone(NoiseSource.CAMERA, NoiseSource.MIC)
        val opened = p.engine.snapshots.value
        assertEquals(emptySet<NoiseSource>(), opened.running)
        p.run(100)
        val both = p.engine.snapshots.value
        assertEquals(setOf(NoiseSource.CAMERA, NoiseSource.MIC), both.running)
        p.run(500)
        assertTrue(both === p.engine.snapshots.value)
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
