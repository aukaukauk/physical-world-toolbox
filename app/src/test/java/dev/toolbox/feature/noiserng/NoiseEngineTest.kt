package dev.toolbox.feature.noiserng

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** 合成噪声整条跑：麦克风帧、传感器读数 → 窗口、检测、估计 → 熵池 → 缓冲 → 抽取。 */
class NoiseEngineTest {

    private val q = 0.0023942017

    private fun engine(vararg sources: NoiseSource, onDraw: (DrawState) -> Unit = {}) =
        NoiseEngine(sources.associateWith { 0f }, secureBytes = { it.fill(0x55) }, onDraw = onDraw).also { it.restart(0) }

    private fun NoiseEngine.state(source: NoiseSource) = snapshot(0).sources.getValue(source)

    /** 麦克风：960 个样本一帧，时间戳每帧 +20 ms。 */
    private class MicFeeder(val engine: NoiseEngine, seed: Long) {
        val random = Random(seed)
        var t = 1_000_000_000L

        fun feed(frames: Int, sample: Random.() -> Int) {
            repeat(frames) {
                engine.acceptMic(FloatArray(960) { random.sample().coerceIn(-32766, 32766) / 32768f }, t)
                t += 20_000_000L
            }
        }
    }

    private fun Random.gauss(sigma: Double) = Math.round(nextGaussian() * sigma).toInt()

    /** 三轴传感器：每 5 ms 一条，读数是 q × 计数；不会连着给出逐位相同的两条。 */
    private inner class SensorFeeder(val engine: NoiseEngine, val source: NoiseSource, seed: Long) {
        val random = Random(seed)
        var t = 1_000_000_000L
        private var last: IntArray? = null

        fun feed(readings: Int, axes: Int = 3, count: Random.(axis: Int) -> Int) {
            repeat(readings) {
                var c: IntArray
                do {
                    c = IntArray(axes) { random.count(it) }
                } while (last?.contentEquals(c) == true)
                last = c
                engine.acceptSensor(source, FloatArray(axes) { (q * c[it]).toFloat() }, t)
                t += 5_000_000L
            }
        }
    }

    @Test
    fun `a noisy microphone fills its first window on the 18th frame`() {
        val e = engine(NoiseSource.MIC)
        val mic = MicFeeder(e, 42)
        mic.feed(17) { gauss(5.0) }
        var s = e.snapshot(mic.t)
        assertEquals(4080L, s.symbols)
        assertEquals(0L, s.blocks)
        assertEquals(0, s.availableBits)
        assertEquals(EngineSourceState.PREPARING, s.sources.getValue(NoiseSource.MIC).state)
        assertNull(s.rateBitsPerSecond)
        mic.feed(1) { gauss(5.0) }
        s = e.snapshot(mic.t)
        val m = s.sources.getValue(NoiseSource.MIC)
        assertEquals(EngineSourceState.COUNTING, m.state)
        assertTrue(m.estimateMilli!! >= 1000)
        // 每符号封顶 1 位：4096 个符号 → 4096 位熵 → 8 块
        assertEquals(4_096_000L, m.creditedMilli)
        assertEquals(8L, s.blocks)
        assertEquals(2048, s.availableBits)
        assertEquals(4_096_000L, s.creditedMilli)
        assertNotNull(s.rateBitsPerSecond)
        val noise = m.noise!!
        assertTrue(noise in 4.0..6.0)
    }

    @Test
    fun `a quiet microphone is low entropy and never reported as failed`() {
        val e = engine(NoiseSource.MIC)
        val mic = MicFeeder(e, 7)
        repeat(80) {
            mic.feed(1) { gauss(0.3) }
            assertNotEquals(EngineSourceState.HEALTH_FAILED, e.state(NoiseSource.MIC).state)
        }
        assertEquals(EngineSourceState.LOW_ENTROPY, e.state(NoiseSource.MIC).state)
        assertEquals(0L, e.snapshot(0).blocks)
        assertEquals(0L, e.state(NoiseSource.MIC).creditedMilli)
    }

    @Test
    fun `digital silence is reported as silent`() {
        val e = engine(NoiseSource.MIC)
        val mic = MicFeeder(e, 1)
        // 第一帧 240 个符号：第 61 个时重复计数检测已经失败，但状态不跟着变
        mic.feed(1) { 0 }
        assertEquals(EngineSourceState.PREPARING, e.state(NoiseSource.MIC).state)
        mic.feed(17) { 0 }
        val m = e.state(NoiseSource.MIC)
        assertEquals(EngineSourceState.SILENT, m.state)
        assertEquals(0, m.estimateMilli)
        mic.feed(18) { 0 }
        assertEquals(EngineSourceState.SILENT, e.state(NoiseSource.MIC).state)
        assertEquals(0L, e.snapshot(0).blocks)
    }

    @Test
    fun `accelerometer trains on 256 readings then counts half a bit per symbol`() {
        val e = engine(NoiseSource.ACCELEROMETER)
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 11)
        acc.feed(256) { 4000 + gauss(4.0) }
        assertEquals(0L, e.snapshot(0).symbols)
        assertEquals(EngineSourceState.PREPARING, e.state(NoiseSource.ACCELEROMETER).state)
        acc.feed(341) { 4000 + gauss(4.0) }
        assertEquals(1023L, e.snapshot(0).symbols)
        assertEquals(0L, e.snapshot(0).blocks)
        acc.feed(1) { 4000 + gauss(4.0) }
        val s = e.snapshot(0)
        assertEquals(1026L, s.symbols)
        assertEquals(1L, s.blocks)
        assertEquals(256, s.availableBits)
        val a = s.sources.getValue(NoiseSource.ACCELEROMETER)
        assertEquals(EngineSourceState.COUNTING, a.state)
        assertEquals(512_000L, a.creditedMilli)
        assertTrue(a.estimateMilli!! > 500)
    }

    @Test
    fun `a gyroscope lying still is low entropy`() {
        val e = engine(NoiseSource.GYROSCOPE)
        val gyro = SensorFeeder(e, NoiseSource.GYROSCOPE, 5)
        gyro.feed(256 + 2000) { axis -> 1000 * (axis + 1) + gauss(GYRO_STILL_SIGMA) }
        val g = e.state(NoiseSource.GYROSCOPE)
        assertEquals(EngineSourceState.LOW_ENTROPY, g.state)
        assertTrue(g.estimateMilli!! < NoiseSource.GYROSCOPE.designMilli)
        assertEquals(0L, g.creditedMilli)
        assertEquals(0L, e.snapshot(0).blocks)
    }

    @Test
    fun `a constant axis is left out and the others carry on`() {
        val e = engine(NoiseSource.MAGNETOMETER)
        val mag = SensorFeeder(e, NoiseSource.MAGNETOMETER, 3)
        mag.feed(256) { axis -> if (axis == 2) 7000 else 4000 + gauss(4.0) }
        assertEquals(1, e.state(NoiseSource.MAGNETOMETER).frozenLanes)
        // 只剩两轴：每条读数 2 个符号，512 条正好一个窗口
        mag.feed(511) { axis -> if (axis == 2) 7000 else 4000 + gauss(4.0) }
        assertEquals(1022L, e.snapshot(0).symbols)
        assertEquals(0L, e.snapshot(0).blocks)
        mag.feed(1) { axis -> if (axis == 2) 7000 else 4000 + gauss(4.0) }
        assertEquals(EngineSourceState.COUNTING, e.state(NoiseSource.MAGNETOMETER).state)
        assertEquals(1L, e.snapshot(0).blocks)
    }

    @Test
    fun `a sensor that never moves is frozen`() {
        val e = engine(NoiseSource.BAROMETER)
        repeat(300) { e.acceptSensor(NoiseSource.BAROMETER, floatArrayOf(1013.25f), 1_000_000_000L + it * 40_000_000L) }
        assertEquals(EngineSourceState.FROZEN, e.state(NoiseSource.BAROMETER).state)
    }

    @Test
    fun `a stuck axis while counting revokes the pending credit at once`() {
        val e = engine(NoiseSource.ACCELEROMETER)
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 9)
        // 很安静：估计在 0.25 和 0.5 之间，计入额不够一块，留在池子里
        acc.feed(256 + 342) { 4000 + gauss(0.38) }
        var a = e.state(NoiseSource.ACCELEROMETER)
        assertEquals(EngineSourceState.COUNTING, a.state)
        assertTrue(a.estimateMilli!! in 251..499)
        val pending = e.pendingMilli(NoiseSource.ACCELEROMETER)
        assertTrue(pending > 0)
        assertEquals(pending, a.creditedMilli)
        assertEquals(0L, e.snapshot(0).blocks)

        // x 轴卡住：第 121 个相同的位让重复计数检测失败
        acc.feed(130) { axis -> if (axis == 0) 4000 else 4000 + gauss(4.0) }
        a = e.state(NoiseSource.ACCELEROMETER)
        assertEquals(EngineSourceState.HEALTH_FAILED, a.state)
        assertEquals(0L, e.pendingMilli(NoiseSource.ACCELEROMETER))
        assertEquals(0L, a.creditedMilli)
        assertEquals(0L, e.snapshot(0).blocks)

        // 恢复正常：出过问题的窗口作废，下一个完整窗口重新计入
        acc.feed(700) { 4000 + gauss(4.0) }
        a = e.state(NoiseSource.ACCELEROMETER)
        assertEquals(EngineSourceState.COUNTING, a.state)
        assertEquals(512_000L, a.creditedMilli)
        assertEquals(1L, e.snapshot(0).blocks)
    }

    @Test
    fun `stale and repeated timestamps are dropped`() {
        val e = engine(NoiseSource.MIC)
        e.restart(5_000)
        val frame = FloatArray(960) { (it % 50) / 32768f }
        e.acceptMic(frame, 4_999)
        assertFalse(e.state(NoiseSource.MIC).running)
        assertEquals(0L, e.snapshot(0).symbols)
        e.acceptMic(frame, 6_000)
        e.acceptMic(frame, 6_000)
        e.acceptMic(frame, 5_500)
        assertTrue(e.state(NoiseSource.MIC).running)
        assertEquals(240L, e.snapshot(0).symbols)
    }

    @Test
    fun `restart keeps the buffer and the pool`() {
        val e = engine(NoiseSource.ACCELEROMETER, NoiseSource.GYROSCOPE)
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 21)
        acc.feed(256 + 342) { 4000 + gauss(4.0) }
        val gyro = SensorFeeder(e, NoiseSource.GYROSCOPE, 22)
        gyro.feed(256 + 342) { 4000 + gauss(0.38) }
        val pending = e.pendingMilli(NoiseSource.GYROSCOPE)
        assertTrue(pending > 0)
        assertEquals(256, e.snapshot(0).availableBits)
        e.restart(acc.t)
        val s = e.snapshot(0)
        assertEquals(256, s.availableBits)
        assertEquals(1L, s.blocks)
        assertEquals(pending, e.pendingMilli(NoiseSource.GYROSCOPE))
        assertEquals(EngineSourceState.PREPARING, s.sources.getValue(NoiseSource.ACCELEROMETER).state)
        assertFalse(s.sources.getValue(NoiseSource.ACCELEROMETER).running)
    }

    @Test
    fun `the barometer is only observed`() {
        val e = engine(NoiseSource.BAROMETER)
        val random = Random(4)
        var last = Float.NaN
        var t = 1_000_000_000L
        var fed = 0
        while (fed < 256 + 2100) {
            val v = (0.01 * (101_300 + random.gauss(4.0))).toFloat()
            if (v == last) continue
            last = v
            e.acceptSensor(NoiseSource.BAROMETER, floatArrayOf(v), t)
            t += 40_000_000L
            fed++
        }
        val b = e.state(NoiseSource.BAROMETER)
        assertEquals(EngineSourceState.OBSERVING, b.state)
        assertTrue(b.estimateMilli!! >= NoiseSource.BAROMETER.designMilli)
        assertEquals(0L, b.creditedMilli)
        assertEquals(0L, e.snapshot(0).blocks)
        assertEquals(0L, e.snapshot(0).creditedMilli)
    }

    @Test
    fun `a waiting draw completes when the next block arrives`() {
        val states = mutableListOf<DrawState>()
        val e = engine(NoiseSource.ACCELEROMETER) { states += it }
        assertTrue(e.draw(DrawRequest.Dice(6, 3)))
        assertEquals(DrawRequest.Dice(6, 3), states.last().pending)
        assertEquals(9, states.last().shortfall)
        // 等位时不接新的抽取
        assertFalse(e.draw(DrawRequest.Coin))
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 31)
        acc.feed(256 + 341) { 4000 + gauss(4.0) }
        assertNotNull(e.drawState().pending)
        acc.feed(1) { 4000 + gauss(4.0) }
        val done = states.last()
        assertNull(done.pending)
        assertEquals(1, done.history.size)
        val r = done.history.single()
        assertEquals(1, r.number)
        assertEquals(3, r.values.size)
        assertTrue(r.values.all { it in 1L..6L })
        assertEquals(256 - r.bitsUsed.toInt(), e.snapshot(0).availableBits)
        assertEquals(r.bitsUsed, e.snapshot(0).usedBits)
    }

    @Test
    fun `cancelling a draw throws away the bits it took`() {
        val e = engine(NoiseSource.ACCELEROMETER)
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 41)
        acc.feed(256 + 342) { 4000 + gauss(4.0) }
        assertEquals(256, e.snapshot(0).availableBits)
        e.draw(DrawRequest.Hex(64))
        assertEquals(0, e.snapshot(0).availableBits)
        assertEquals(256, e.drawState().shortfall)
        e.cancelDraw()
        assertNull(e.drawState().pending)
        assertEquals(256L, e.snapshot(0).usedBits)
        assertTrue(e.drawState().history.isEmpty())
        // 下一次抽取只用新来的块
        acc.feed(342) { 4000 + gauss(4.0) }
        e.draw(DrawRequest.Hex(32))
        assertEquals(1, e.drawState().history.size)
        assertEquals(1, e.drawState().history.single().number)
        assertEquals(512L, e.snapshot(0).usedBits)
    }

    @Test
    fun `wipe clears buffer, history and views`() {
        val e = engine(NoiseSource.ACCELEROMETER)
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 51)
        acc.feed(256 + 342) { 4000 + gauss(4.0) }
        e.draw(DrawRequest.Coin)
        assertEquals(1, e.drawState().history.size)
        e.wipe()
        val s = e.snapshot(0)
        assertEquals(0, s.availableBits)
        assertTrue(e.drawState().history.isEmpty())
        assertEquals(0, s.sha.mapBits)
        assertEquals(0L, s.creditedMilli)
    }

    @Test
    fun `display views come from their own rings`() {
        val e = engine(NoiseSource.ACCELEROMETER)
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 61)
        acc.feed(256 + 400) { 4000 + gauss(4.0) }
        val s = e.snapshot(0)
        assertEquals(setOf(NoiseSource.ACCELEROMETER), s.raw.keys)
        assertEquals(256, s.raw.getValue(NoiseSource.ACCELEROMETER).mapBits)
        assertTrue(s.debiased.getValue(NoiseSource.ACCELEROMETER).mapBits > 0)
        assertEquals(256, s.sha.mapBits)
        // 「SecureRandom」视图：每次快照追加 32 字节（测试里是 0x55）
        assertEquals(256, s.secure.mapBits)
        assertEquals(0x5555555555555555L, s.secure.map[0])
    }

    private companion object {
        /** 平放的陀螺仪：噪声远小于一格。 */
        const val GYRO_STILL_SIGMA = 0.15
    }
}
