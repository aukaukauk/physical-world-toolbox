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

    /** 三轴传感器：默认每 5 ms 一条，读数是 q × 计数；不会连着给出逐位相同的两条。 */
    private inner class SensorFeeder(val engine: NoiseEngine, val source: NoiseSource, seed: Long) {
        val random = Random(seed)
        var t = 1_000_000_000L
        private var last: IntArray? = null

        fun feed(readings: Int, axes: Int = 3, periodNanos: Long = 5_000_000L, count: Random.(axis: Int) -> Int) {
            repeat(readings) {
                var c: IntArray
                do {
                    c = IntArray(axes) { random.count(it) }
                } while (last?.contentEquals(c) == true)
                last = c
                engine.acceptSensor(source, FloatArray(axes) { (q * c[it]).toFloat() }, t)
                t += periodNanos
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
        // 检测照样在跑、也失败过（九成的样本是 0）：只是先看估计，状态是「熵不够」
        assertTrue(e.healthFailures(NoiseSource.MIC).second > 0)
    }

    @Test
    fun `digital silence is reported as silent`() {
        val e = engine(NoiseSource.MIC)
        val mic = MicFeeder(e, 1)
        // 第一帧 240 个符号：第 61 个时重复计数检测已经失败，但状态不跟着变
        mic.feed(1) { 0 }
        assertEquals(EngineSourceState.PREPARING, e.state(NoiseSource.MIC).state)
        assertEquals(3L to 0L, e.healthFailures(NoiseSource.MIC))
        mic.feed(17) { 0 }
        val m = e.state(NoiseSource.MIC)
        assertEquals(EngineSourceState.SILENT, m.state)
        assertEquals(0, m.estimateMilli)
        mic.feed(18) { 0 }
        assertEquals(EngineSourceState.SILENT, e.state(NoiseSource.MIC).state)
        assertEquals(0L, e.snapshot(0).blocks)
        // 36 帧 8640 个 0：重复计数检测在第 61、121、181……个失败（143 次），
        // 适应比例检测每 512 个一段、在第 422 个失败（17 次）；两种对每个符号都跑
        assertEquals(143L to 17L, e.healthFailures(NoiseSource.MIC))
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
    fun `a constant axis that starts moving is used again`() {
        val e = engine(NoiseSource.MAGNETOMETER)
        val mag = SensorFeeder(e, NoiseSource.MAGNETOMETER, 4)
        mag.feed(256 + 100) { axis -> if (axis == 2) 7000 else 4000 + gauss(4.0) }
        assertEquals(1, e.state(NoiseSource.MAGNETOMETER).frozenLanes)
        assertEquals(200L, e.snapshot(0).symbols)
        // 手机拿起来了，z 也开始变：整个传感器重新识别 256 条，之后三轴都出位
        mag.feed(256) { 4000 + gauss(4.0) }
        assertEquals(0, e.state(NoiseSource.MAGNETOMETER).frozenLanes)
        assertEquals(200L, e.snapshot(0).symbols)
        mag.feed(10) { 4000 + gauss(4.0) }
        assertEquals(230L, e.snapshot(0).symbols)
    }

    @Test
    fun `an axis that almost never changes parity fails the proportion test`() {
        val e = engine(NoiseSource.ACCELEROMETER)
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 13)
        acc.feed(256) { 4000 + gauss(4.0) }
        // x 轴的计数只有每第 100 条是奇数：同一个位最多连着 99 个，重复计数检测抓不到；
        // y、z 照常，混在一起的窗口每符号约 0.5 位，前两个窗口计入。
        // 适应比例检测的第一个窗口（1024 个 x 符号）里，到第 937 条（i = 936）和第一个相同的正好 928 个
        var failedAt = -1
        for (i in 0 until 1024) {
            acc.feed(1) { axis ->
                when {
                    axis != 0 -> 4000 + gauss(4.0)
                    i % 100 == 99 -> 4001 + 2 * gauss(2.0)
                    else -> 4000 + 2 * gauss(2.0)
                }
            }
            if (failedAt < 0 && e.state(NoiseSource.ACCELEROMETER).state == EngineSourceState.HEALTH_FAILED) failedAt = i
        }
        assertEquals(936, failedAt)
        assertEquals(EngineSourceState.HEALTH_FAILED, e.state(NoiseSource.ACCELEROMETER).state)
        assertEquals(0L to 1L, e.healthFailures(NoiseSource.ACCELEROMETER))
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
    fun `a counting sensor whose readings stop changing is not counting after three seconds`() {
        val e = engine(NoiseSource.ACCELEROMETER)
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 81)
        acc.feed(256 + 342) { 4000 + gauss(4.0) }
        assertEquals(EngineSourceState.COUNTING, e.state(NoiseSource.ACCELEROMETER).state)
        val credited = e.state(NoiseSource.ACCELEROMETER).creditedMilli
        val symbols = e.snapshot(0).symbols
        // 平放、读数停在一个值上：第一条和之前的不同，出 3 个符号；之后每条都和上一条逐位相同，整条丢掉
        val still = FloatArray(3) { (q * 4100).toFloat() }
        val t0 = acc.t
        e.acceptSensor(NoiseSource.ACCELEROMETER, still, t0)
        assertEquals(symbols + 3, e.snapshot(0).symbols)
        for (k in 1..599) e.acceptSensor(NoiseSource.ACCELEROMETER, still, t0 + k * 5_000_000L)
        assertEquals(symbols + 3, e.snapshot(0).symbols)
        // 离上一个符号 2.995 秒：还算计入中
        assertEquals(EngineSourceState.COUNTING, e.state(NoiseSource.ACCELEROMETER).state)
        e.acceptSensor(NoiseSource.ACCELEROMETER, still, t0 + 600 * 5_000_000L)
        val a = e.state(NoiseSource.ACCELEROMETER)
        assertEquals(EngineSourceState.FROZEN, a.state)
        // 只是不再报计入中：已计入的不动
        assertEquals(credited, a.creditedMilli)
        // 又动了：出了符号，马上又是计入中（窗口还没满，上一个窗口仍是计入的）
        e.acceptSensor(NoiseSource.ACCELEROMETER, FloatArray(3) { (q * 4101).toFloat() }, t0 + 601 * 5_000_000L)
        assertEquals(symbols + 6, e.snapshot(0).symbols)
        assertEquals(EngineSourceState.COUNTING, e.state(NoiseSource.ACCELEROMETER).state)
    }

    @Test
    fun `identifying the steps again is not taken as stalled`() {
        val e = engine(NoiseSource.MAGNETOMETER)
        val mag = SensorFeeder(e, NoiseSource.MAGNETOMETER, 3)
        // 和「一个轴不变」那条一样：z 不变，x、y 攒满一个窗口
        mag.feed(256 + 512) { axis -> if (axis == 2) 7000 else 4000 + gauss(4.0) }
        assertEquals(EngineSourceState.COUNTING, e.state(NoiseSource.MAGNETOMETER).state)
        val symbols = e.snapshot(0).symbols
        // z 也动了：整个传感器重新识别。这个磁力计 50 Hz，256 条要 5 秒多，期间不出符号也不算停住
        mag.feed(256, periodNanos = 20_000_000L) { 4000 + gauss(4.0) }
        assertEquals(symbols, e.snapshot(0).symbols)
        assertEquals(EngineSourceState.COUNTING, e.state(NoiseSource.MAGNETOMETER).state)
        mag.feed(1, periodNanos = 20_000_000L) { 4000 + gauss(4.0) }
        assertEquals(symbols + 3, e.snapshot(0).symbols)
        assertEquals(EngineSourceState.COUNTING, e.state(NoiseSource.MAGNETOMETER).state)
    }

    @Test
    fun `a counting microphone that only clips is not counting after three seconds`() {
        val e = engine(NoiseSource.MIC)
        val mic = MicFeeder(e, 42)
        mic.feed(18) { gauss(5.0) }
        assertEquals(EngineSourceState.COUNTING, e.state(NoiseSource.MIC).state)
        val symbols = e.snapshot(0).symbols
        // 满幅：每个样本都当削波跳过，帧照常来，一个符号也不出
        val clipped = FloatArray(960) { 1f }
        val last = mic.t - 20_000_000L
        for (k in 1..149) e.acceptMic(clipped, last + k * 20_000_000L)
        assertEquals(symbols, e.snapshot(0).symbols)
        assertEquals(EngineSourceState.COUNTING, e.state(NoiseSource.MIC).state)
        e.acceptMic(clipped, last + 150 * 20_000_000L)
        assertEquals(EngineSourceState.FROZEN, e.state(NoiseSource.MIC).state)
    }

    @Test
    fun `blocks dropped by a full buffer are not counted as output`() {
        val e = engine(NoiseSource.MIC)
        val mic = MicFeeder(e, 17)
        // 每个窗口出 8 块：8 个窗口（约 137 帧）填满 64 块的缓冲
        mic.feed(160) { gauss(5.0) }
        var s = e.snapshot(mic.t)
        assertTrue(s.bufferFull)
        assertEquals(16384, s.availableBits)
        assertTrue(s.rateBitsPerSecond!! > 0)
        val blocks = s.blocks
        // 再录 5 秒多：块照样压出来（「已压缩」在涨），但一块也没进缓冲，「产出」是 0
        mic.feed(260) { gauss(5.0) }
        s = e.snapshot(mic.t)
        assertTrue(s.blocks > blocks)
        assertEquals(16384, s.availableBits)
        assertEquals(0.0, s.rateBitsPerSecond!!, 0.0)
        // 重新开始：还没压出块时没有速率；压出来了、缓冲还满着时是 0
        e.restart(mic.t)
        assertNull(e.snapshot(mic.t).rateBitsPerSecond)
        mic.feed(18) { gauss(5.0) }
        s = e.snapshot(mic.t)
        assertEquals(EngineSourceState.COUNTING, s.sources.getValue(NoiseSource.MIC).state)
        assertEquals(0.0, s.rateBitsPerSecond!!, 0.0)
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
        assertEquals(0, e.snapshot(0, BitViewKind.SHA).bitView.mapBits)
        assertEquals(0L, s.creditedMilli)
    }

    @Test
    fun `display views come from their own rings`() {
        val e = engine(NoiseSource.ACCELEROMETER)
        val acc = SensorFeeder(e, NoiseSource.ACCELEROMETER, 61)
        acc.feed(256 + 400) { 4000 + gauss(4.0) }
        val s = e.snapshot(0, BitViewKind.RAW, NoiseSource.ACCELEROMETER)
        assertEquals(listOf(NoiseSource.ACCELEROMETER), s.viewSources)
        assertEquals(256, s.bitView.mapBits)
        val debiased = e.snapshot(0, BitViewKind.DEBIASED, NoiseSource.ACCELEROMETER).bitView
        assertTrue(debiased.mapBits > 0)
        assertEquals(256, e.snapshot(0, BitViewKind.SHA).bitView.mapBits)
        // 「SecureRandom」视图：每次快照追加 32 字节（测试里是 0x55）
        val secure = e.snapshot(0, BitViewKind.SECURE).bitView
        assertEquals(256, secure.mapBits)
        assertEquals(0x5555555555555555L, secure.map[0])
    }

    @Test
    fun `only the chosen view is built, falling back to a running source`() {
        val e = engine(NoiseSource.MIC, NoiseSource.ACCELEROMETER, NoiseSource.GYROSCOPE)
        SensorFeeder(e, NoiseSource.ACCELEROMETER, 71).feed(256 + 100) { 4000 + gauss(4.0) }
        SensorFeeder(e, NoiseSource.GYROSCOPE, 72).feed(256 + 10) { 4000 + gauss(4.0) }
        // 麦克风没在录：退回第一个在运行的（加速度计 300 位，位图满 256）
        val fallback = e.snapshot(0, BitViewKind.RAW, NoiseSource.MIC)
        assertEquals(listOf(NoiseSource.ACCELEROMETER, NoiseSource.GYROSCOPE), fallback.viewSources)
        assertEquals(256, fallback.bitView.mapBits)
        assertEquals(256, e.snapshot(0).bitView.mapBits)
        // 陀螺仪只有 30 位
        assertEquals(30, e.snapshot(0, BitViewKind.RAW, NoiseSource.GYROSCOPE).bitView.mapBits)
        // 没有在运行的源时原始位是空的，压缩后的照常
        val idle = engine(NoiseSource.ACCELEROMETER)
        assertEquals(0, idle.snapshot(0, BitViewKind.RAW, NoiseSource.ACCELEROMETER).bitView.mapBits)
        assertTrue(idle.snapshot(0, BitViewKind.RAW).viewSources.isEmpty())
    }

    private companion object {
        /** 平放的陀螺仪：噪声远小于一格。 */
        const val GYRO_STILL_SIGMA = 0.15
    }
}
