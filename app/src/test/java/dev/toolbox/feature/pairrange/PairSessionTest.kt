package dev.toolbox.feature.pairrange

import dev.toolbox.feature.sonar.SonarMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * 两台虚拟手机一起跑：一条公共采样时钟（48 kHz），每台有自己的会话、生成器、放音延迟和录音起点。
 * 每 240 个采样各渲染一块写进自己的「出声带」；麦克风 = 自己的声音延 7 个采样 × 0.3 + 对方的声音延 280 个采样 × 0.01 + 噪声；
 * 每 960 个采样喂一帧（时间戳按采样数推），执行返回的发声帧号。
 */
class PairSessionTest {

    private val speed = SonarMath.speedOfSound(SonarMath.DEFAULT_TEMP_C.toDouble())

    /**
     * 显示值的真值：对方的声音比自己的多走 273 个采样，两边各一次，x = 2 × 273 个采样，距离 = 声速 / 2 × x。
     * （不归零时不含扬声器到麦克风那一段，这里两台的这一段都算在 7 个采样里。）
     */
    private val truth = speed * (PARTNER_DELAY - OWN_DELAY) / RATE.toDouble()

    private class Snapshot(val time: Double, val readout: PairReadout, val newMeasure: Boolean)

    private inner class Phone(val recStart: Int, var playDelay: Int, seed: Int, noiseSeed: Int) {
        val session = PairSession(Random(seed))
        val generator = ReplyGenerator(PairMath.chirp(RATE))
        val tape = FloatArray(TOTAL + 20_000)
        private val noise = Random(noiseSeed)
        private val block = FloatArray(BLOCK)
        private val frame = FloatArray(FRAME)
        private var filled = 0
        private var frameStart = 0
        var outputStarted = false
        private var renderFrame = 0L
        private var last: PairReadout? = null
        val history = mutableListOf<Snapshot>()

        /** 这台从第几帧起丢几帧（不喂，时间戳照实跳过去）。 */
        var dropFrom = -1
        var dropCount = 0
        private var frameIndex = 0

        /** 这台的麦克风在这段时间里只有噪声。 */
        var muted: IntRange = IntRange.EMPTY

        fun render(n: Int) {
            if (!outputStarted) return
            generator.render(block, BLOCK, renderFrame)
            renderFrame += BLOCK
            for (i in 0 until BLOCK) {
                val g = n + playDelay + i
                if (g < tape.size) tape[g] += block[i]
            }
        }

        fun hear(n: Int, other: Phone, partnerPaths: List<Pair<Int, Double>>) {
            for (i in 0 until BLOCK) {
                val g = n + i
                if (g < recStart) continue
                var s = noise.gaussian() * NOISE
                if (g !in muted) {
                    s += 0.3 * at(tape, g - OWN_DELAY)
                    for ((delay, gain) in partnerPaths) s += gain * at(other.tape, g - delay)
                }
                if (filled == 0) frameStart = g
                frame[filled++] = s.toFloat()
                if (filled == FRAME) {
                    filled = 0
                    deliver(g + 1)
                }
            }
        }

        private fun deliver(now: Int) {
            val index = frameIndex++
            if (dropFrom in 0..index && index < dropFrom + dropCount) return
            // 麦克风真的在录了才开始放
            if (!outputStarted) outputStarted = true
            val dropped = generator.dropped
            val step = session.push(frame.copyOf(), RATE, frameStart * 1_000_000_000L / RATE, generator.renderedUpTo, dropped, RATE)
            step.emitAtFrame?.let(generator::schedule)
            val prev = last
            val cur = step.readout
            val fresh = cur.recent.isNotEmpty() && (prev == null || prev.recent.isEmpty() || cur.recent.last() != prev.recent.last())
            history += Snapshot(now.toDouble() / RATE, cur, fresh)
            last = cur
        }

        fun phase(): PairPhase? = history.lastOrNull()?.readout?.phase

        fun shownDistance(r: PairReadout): Double? = PairMath.distance(r.recent, null, speed)
    }

    private fun at(tape: FloatArray, index: Int): Double = if (index in tape.indices) tape[index].toDouble() else 0.0

    private class Run(val a: Phone, val b: Phone)

    /**
     * 跑 [seconds] 秒。[atTick] 在每个 240 采样的块开始时调用（模拟扰动）；[pathsB] 是 A 的声音到 B 的路径，反之亦然。
     */
    private fun run(
        seconds: Double,
        seeds: Pair<Int, Int> = 3 to 8,
        partnerPaths: List<Pair<Int, Double>> = listOf(PARTNER_DELAY to 0.01),
        setup: (Phone, Phone) -> Unit = { _, _ -> },
        atTick: (Int, Phone, Phone) -> Unit = { _, _, _ -> },
    ): Run {
        val a = Phone(recStart = 0, playDelay = 2400, seed = seeds.first, noiseSeed = 101)
        val b = Phone(recStart = (0.7 * RATE).toInt(), playDelay = 5200, seed = seeds.second, noiseSeed = 202)
        setup(a, b)
        val total = (seconds * RATE).toInt()
        var n = 0
        while (n < total) {
            atTick(n, a, b)
            a.render(n)
            b.render(n)
            a.hear(n, b, partnerPaths)
            b.hear(n, a, partnerPaths)
            n += BLOCK
        }
        return Run(a, b)
    }

    private fun Phone.medianDistance(): Double {
        val r = history.last().readout
        return speed / 2 * PairMath.shownMedian(r.recent)!!
    }

    /** [from] 秒之后显示出来的距离都在真值 ± [tolerance] 以内。 */
    private fun Phone.assertShownWithin(from: Double, tolerance: Double, name: String) {
        history.filter { it.time >= from }.forEach { s ->
            shownDistance(s.readout)?.let { d ->
                assertTrue("$name 在 ${s.time} s 显示 $d m，真值 $truth m", abs(d - truth) <= tolerance)
            }
        }
    }

    /** [from] 到 [to] 秒之间有一次准确的新测量。 */
    private fun Phone.hasGoodMeasure(from: Double, to: Double): Boolean = history.any { s ->
        s.newMeasure && s.time > from && s.time <= to && abs(speed / 2 * s.readout.recent.last() - truth) < 0.01
    }

    @Test
    fun `truth is about 1_953 m`() {
        assertEquals(1.953, truth, 0.001)
    }

    @Test
    fun `two phones settle into ranging and agree on the distance`() {
        val r = run(20.0)
        for ((name, phone) in listOf("A" to r.a, "B" to r.b)) {
            assertEquals(name, PairPhase.RANGING, phone.phase())
            assertEquals("$name 的距离", truth, phone.medianDistance(), 0.01)
            val errors = phone.history.mapNotNull { it.readout.replyErrorSeconds }.distinct()
            assertTrue("$name 有回应偏差", errors.isNotEmpty())
            errors.forEach { assertTrue("$name 的回应偏差 $it", abs(it) <= 1.5 / RATE) }
            assertTrue(phone.history.none { it.readout.replyBad })
        }
    }

    @Test
    fun `a reflection 2 ms after the partner path does not change the result`() {
        val r = run(25.0, partnerPaths = listOf(PARTNER_DELAY to 0.01, PARTNER_DELAY + 96 to 0.008))
        for ((name, phone) in listOf("A" to r.a, "B" to r.b)) {
            assertEquals(name, PairPhase.RANGING, phone.phase())
            assertEquals("$name 的距离", truth, phone.medianDistance(), 0.01)
            phone.assertShownWithin(8.0, 0.05, name)
        }
    }

    @Test
    fun `muting one phone for 4 s makes the other lose it, then both come back`() {
        val muteFrom = 8 * RATE
        val muteTo = 12 * RATE
        val r = run(25.0, setup = { _, b -> b.muted = muteFrom until muteTo })
        assertTrue(
            "A 应当显示对方不见了",
            r.a.history.any { it.time in 8.0..12.5 && it.readout.phase == PairPhase.LOST },
        )
        for ((name, phone) in listOf("A" to r.a, "B" to r.b)) {
            assertTrue("$name 在静音结束后 12 秒内回到测距", phone.hasGoodMeasure(12.0, 24.0))
            assertEquals(name, PairPhase.RANGING, phone.phase())
            phone.assertShownWithin(8.0, 0.05, name)
        }
    }

    @Test
    fun `dropping four frames on one phone recovers within 12 s`() {
        val r = run(25.0, setup = { a, _ ->
            a.dropFrom = 8 * 50
            a.dropCount = 4
        })
        val dropAt = 8.0
        for ((name, phone) in listOf("A" to r.a, "B" to r.b)) {
            assertTrue("$name 断档后 12 秒内回到测距", phone.hasGoodMeasure(dropAt + 1.0, dropAt + 12.0))
            assertEquals(name, PairPhase.RANGING, phone.phase())
            phone.assertShownWithin(dropAt, 0.05, name)
        }
    }

    @Test
    fun `a gap in the recording restarts the boot after the last sound and a quiet gap`() {
        // 单独一台、全是静音：墙上时钟按采样数走，放音渲染到的帧号跟着它；第 3 帧后录音断了 100 ms
        val session = PairSession(Random(1))
        val silence = FloatArray(FRAME)
        fun push(wall: Int) = session.push(silence, RATE, wall * 1_000_000_000L / RATE, wall.toLong(), -1L, RATE)

        val boot = push(0).emitAtFrame
        assertEquals((PairMath.BOOT_LEAD_SECONDS * RATE).toLong(), boot)
        assertNull(push(FRAME).emitAtFrame)
        assertNull(push(2 * FRAME).emitAtFrame)

        // 断档后从头自举，但要等已经排出去的那一声放完、再静 0.3 s
        val quietUntil = boot!! + CHIRP_FRAMES + (PairMath.RESET_QUIET_SECONDS * RATE).toLong()
        var wall = 3 * FRAME + GAP
        while (wall < quietUntil) {
            val step = push(wall)
            assertNull("$wall 帧时还在等那一声放完", step.emitAtFrame)
            assertEquals(PairPhase.BOOT, step.readout.phase)
            wall += FRAME
        }
        assertEquals(quietUntil, wall.toLong())
        assertEquals(wall + (PairMath.BOOT_LEAD_SECONDS * RATE).toLong(), push(wall).emitAtFrame)
    }

    @Test
    fun `dropping a single frame is caught by relocking within 3 s`() {
        val dropAt = 8.0
        val r = run(25.0, setup = { a, _ ->
            a.dropFrom = 8 * 50
            a.dropCount = 1
        })
        // 断档检测发现不了：A 的录音采样号少了 960，下一声自己的落点早 20 ms，被重新锁定认回来
        val after = r.a.history.filter { it.time > dropAt }.mapNotNull { it.readout.replyErrorSeconds }
        assertTrue("A 的回应偏差应出现一次约 −20 ms：${after.distinct()}", after.any { abs(it + 0.02) < 0.0005 })
        for ((name, phone) in listOf("A" to r.a, "B" to r.b)) {
            assertTrue("$name 3 秒内恢复正常测量", phone.hasGoodMeasure(dropAt + 1.5, dropAt + 3.0))
            assertEquals(name, PairPhase.RANGING, phone.phase())
            phone.assertShownWithin(dropAt, 0.05, name)
        }
    }

    @Test
    fun `an output underrun of 5 ms is relocked on the next sound`() {
        val shiftAt = 8 * RATE
        val r = run(25.0, atTick = { n, a, _ -> if (n == shiftAt) a.playDelay += 240 })
        val after = r.a.history.filter { it.time > 8.0 }.mapNotNull { it.readout.replyErrorSeconds }
        assertTrue("A 的回应偏差应出现一次约 +5 ms：${after.distinct()}", after.any { abs(it - 0.005) < 0.0005 })
        // 对方那一次测量偏大约 0.86 m，但中位数挡掉了
        val jump = 0.005 * speed / 2
        assertTrue(
            "B 应有一次偏大的测量",
            r.b.history.any { s -> s.newMeasure && s.time > 8.0 && abs(speed / 2 * s.readout.recent.last() - truth - jump) < 0.1 },
        )
        for ((name, phone) in listOf("A" to r.a, "B" to r.b)) {
            assertEquals(name, PairPhase.RANGING, phone.phase())
            phone.assertShownWithin(8.0, 0.05, name)
        }
    }

    private companion object {
        const val RATE = 48_000
        const val BLOCK = 240
        const val FRAME = 960
        const val OWN_DELAY = 7
        const val PARTNER_DELAY = 280
        const val NOISE = 0.001
        const val TOTAL = 25 * RATE + RATE
        const val CHIRP_FRAMES = 960
        const val GAP = 4_800
    }
}
