package dev.toolbox.feature.doppler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

class ReflectTrackerTest {

    private val carrier = 18_000.0

    /** 回波频移 50 Hz 对应的手速：声音走一个来回，343.42 × 50 / 36000。 */
    private val echoSpeed = DopplerMath.SPEED_OF_SOUND * 50 / (2 * carrier)

    private class Timed(val time: Double, val reading: DopplerReading)

    /**
     * 信号级：本机载波（带 −80 dBFS 的白噪）加上可有可无的上下两条回波，经下变频、减直流的基带谱喂给跟踪器。
     * 噪声用固定种子。
     */
    private class Rig(val rate: Int, carrier: Double) {
        val analyzer = DopplerAnalyzer(rate, carrier, removeCarrier = true)
        val tracker = ReflectTracker(carrier)
        private val carrierHz = carrier
        private val direct = ToneSource(rate, noise = 1e-4, seed = 5)
        private val upper = ToneSource(rate)
        private val lower = ToneSource(rate)
        private val frame = frameSize(rate)
        val readings = mutableListOf<Timed>()

        /** 放 [seconds] 秒：载波幅度 [level]，频率高 / 低 [shift] 的回波各 [up]、[down]。 */
        fun play(seconds: Double, level: Double = 0.1, up: Double = 0.0, down: Double = 0.0, shift: Double = 50.0): List<Timed> {
            val out = mutableListOf<Timed>()
            repeat((seconds * 50).roundToInt()) {
                val x = direct.next(frame, carrierHz, level)
                val a = upper.next(frame, carrierHz + shift, up)
                val b = lower.next(frame, carrierHz - shift, down)
                for (i in x.indices) x[i] += a[i] + b[i]
                analyzer.push(x).forEach { out += Timed(it.timeSeconds, tracker.push(it)) }
            }
            readings += out
            return out
        }
    }

    // ── 信号级 ──

    private fun assertQuietRun(rate: Int) {
        val rig = Rig(rate, carrier)
        assertEquals(DopplerPhase.SEARCHING, rig.tracker.phase)
        rig.play(10.0)
        val phases = rig.readings.map { it.reading.phase }
        // 依次自检 → 校零 → 测速，进了测速就不再出来
        val firstTracking = phases.indexOf(DopplerPhase.TRACKING)
        assertTrue("$rate Hz 应进入测速", firstTracking > 0)
        assertTrue(phases.take(firstTracking).all { it == DopplerPhase.ZEROING })
        assertTrue(phases.drop(firstTracking).all { it == DopplerPhase.TRACKING })
        assertTrue("进测速不超过 2 秒", rig.readings[firstTracking].time < 2.0)
        rig.readings.drop(firstTracking).forEach {
            assertEquals("$rate Hz 只有载波和底噪时一直没动", GestureDirection.STILL, it.reading.direction)
            assertEquals(0.0, it.reading.frameVelocity!!, 0.0)
        }
    }

    @Test
    fun `a still carrier with background noise zeroes and then stays still`() = assertQuietRun(48_000)

    @Test
    fun `at 44_1 kHz the mirror line goes into the baseline and does not trigger`() = assertQuietRun(44_100)

    /** 校零后第 3 秒起放 0.5 秒回波，返回回波期间（出现 0.2 秒之后）和停掉以后的读数。 */
    private fun echo(rig: Rig, up: Double, down: Double): Pair<List<Timed>, List<Timed>> {
        rig.play(3.0)
        assertEquals(DopplerPhase.TRACKING, rig.tracker.phase)
        val during = rig.play(0.5, up = up, down = down)
        val after = rig.play(1.5)
        return during.filter { it.time >= 3.2 && it.time <= 3.5 } to after
    }

    @Test
    fun `an echo shifted up reads as approaching at about half a metre per second`() {
        val (during, _) = echo(Rig(48_000, carrier), up = 0.001, down = 0.0)
        assertTrue(during.isNotEmpty())
        during.forEach {
            assertEquals(GestureDirection.APPROACH, it.reading.direction)
            assertEquals(echoSpeed, it.reading.displayVelocity!!, 0.06)
            assertEquals(echoSpeed, it.reading.frameVelocity!!, 0.06)
            assertTrue(it.reading.shiftHz!! > 0)
        }
    }

    @Test
    fun `an echo shifted down reads as receding with a negative speed`() {
        val (during, _) = echo(Rig(48_000, carrier), up = 0.0, down = 0.001)
        assertTrue(during.isNotEmpty())
        during.forEach {
            assertEquals(GestureDirection.RECEDE, it.reading.direction)
            assertEquals(-echoSpeed, it.reading.displayVelocity!!, 0.06)
        }
    }

    @Test
    fun `echoes on both sides read as moving`() {
        val (during, _) = echo(Rig(48_000, carrier), up = 0.001, down = 0.001)
        assertTrue(during.isNotEmpty())
        during.forEach { assertEquals(GestureDirection.MOVING, it.reading.direction) }
    }

    @Test
    fun `back to still within 0_6 s after the echo stops`() {
        val (_, after) = echo(Rig(48_000, carrier), up = 0.001, down = 0.0)
        // 回波在第 3.5 秒停：窗要 0.17 秒才把它滑出去，再加约 0.3 秒的保持
        val settled = after.filter { it.time >= 3.5 + 0.6 }
        assertTrue(settled.isNotEmpty())
        settled.forEach {
            assertEquals(DopplerPhase.TRACKING, it.reading.phase)
            assertEquals(GestureDirection.STILL, it.reading.direction)
            assertEquals(0.0, it.reading.displayVelocity!!, 0.0)
        }
        // 刚停的那一下还亮着
        assertEquals(GestureDirection.APPROACH, after.first().reading.direction)
    }

    @Test
    fun `at 44_1 kHz an approaching echo still reads about half a metre per second`() {
        val (during, _) = echo(Rig(44_100, carrier), up = 0.001, down = 0.0)
        assertTrue(during.isNotEmpty())
        during.forEach {
            assertEquals(GestureDirection.APPROACH, it.reading.direction)
            assertEquals(echoSpeed, it.reading.displayVelocity!!, 0.06)
        }
    }

    @Test
    fun `a weak carrier says so after a second and recovers by itself`() {
        val rig = Rig(48_000, carrier)
        val weak = rig.play(1.5, level = 1e-4)
        assertEquals(DopplerPhase.WEAK, weak.last().reading.phase)
        // 不到 47 帧不下结论
        assertTrue(weak.take(ReflectTracker.WEAK_FRAMES - 1).all { it.reading.phase == DopplerPhase.SEARCHING })
        assertEquals(DopplerPhase.WEAK, weak[ReflectTracker.WEAK_FRAMES - 1].reading.phase)
        weak.forEach { assertNull(it.reading.displayVelocity) }

        val loud = rig.play(2.5, level = 0.05)
        val firstZeroing = loud.indexOfFirst { it.reading.phase == DopplerPhase.ZEROING }
        assertTrue("载波够了就往下走", firstZeroing in 0..10)
        val firstTracking = loud.indexOfFirst { it.reading.phase == DopplerPhase.TRACKING }
        assertTrue("再过一秒多进测速", firstTracking > firstZeroing + ReflectTracker.ZERO_FRAMES - 2)
        assertEquals(DopplerPhase.TRACKING, loud.last().reading.phase)
        assertEquals(GestureDirection.STILL, loud.last().reading.direction)
    }

    @Test
    fun `an echo that comes and goes from the start never becomes the baseline`() {
        val rig = Rig(48_000, carrier)
        repeat(10) {
            rig.play(0.2, up = 0.001)
            rig.play(0.2)
        }
        assertTrue(rig.readings.isNotEmpty())
        rig.readings.forEach { assertEquals(DopplerPhase.ZEROING, it.reading.phase) }
        assertTrue("等久了说明里换一句", rig.readings.last().reading.zeroingSlow)
    }

    @Test
    fun `a constant sideband from the start goes into the baseline`() {
        val rig = Rig(48_000, carrier)
        rig.play(2.0, up = 0.001)
        assertEquals(DopplerPhase.TRACKING, rig.tracker.phase)
        val later = rig.play(2.0, up = 0.001)
        later.forEach { assertEquals(GestureDirection.STILL, it.reading.direction) }
    }

    @Test
    fun `the level is the carrier coming straight from the speaker`() {
        val rig = Rig(48_000, carrier)
        val r = rig.play(1.0, level = 0.02).last().reading
        assertEquals(0.02, r.peakAmplitude!!, 0.002)
    }

    // ── 帧级 ──

    private val binHz = 1500.0 / DopplerMath.SPECTRUM_SIZE

    /** 直接构造一帧：各格功率由 [power] 给（带符号的格）。 */
    private fun frame(carrierAmplitude: Double = 0.1, power: (Int) -> Double = { BASE }): BasebandFrame {
        val n = DopplerMath.SPECTRUM_SIZE
        return BasebandFrame(DoubleArray(n) { i -> power(if (i < n / 2) i else i - n) }, binHz, carrierAmplitude, 0.0)
    }

    /** 上侧 9–18 格抬到 [up]、下侧 9–18 格抬到 [down]，其余是基线。 */
    private fun lit(up: Double = BASE, down: Double = BASE) = frame { b ->
        when (b) {
            in 9..18 -> up
            in -18..-9 -> down
            else -> BASE
        }
    }

    private fun zeroed(): ReflectTracker {
        val t = ReflectTracker(carrier)
        repeat(60) { t.push(frame()) }
        assertEquals(DopplerPhase.TRACKING, t.phase)
        return t
    }

    @Test
    fun `baseline frames zero after 47 frames`() {
        val t = ReflectTracker(carrier)
        val phases = List(60) { t.push(frame()).phase }
        assertTrue(phases.take(ReflectTracker.ZERO_FRAMES - 1).all { it == DopplerPhase.ZEROING })
        assertEquals(DopplerPhase.TRACKING, phases[ReflectTracker.ZERO_FRAMES - 1])
    }

    @Test
    fun `a one-frame spike is not confirmed, two frames are`() {
        val t = zeroed()
        assertEquals(GestureDirection.STILL, t.push(lit(up = 1e-9)).direction)
        assertEquals(GestureDirection.STILL, t.push(frame()).direction)
        assertEquals(GestureDirection.STILL, t.push(lit(up = 1e-9)).direction)
        val confirmed = t.push(lit(up = 1e-9))
        assertEquals(GestureDirection.APPROACH, confirmed.direction)
        // 最突出的是第 9 格（各格一样时取最靠里的）
        assertEquals(DopplerMath.SPEED_OF_SOUND * 9 * binHz / (2 * carrier), confirmed.displayVelocity!!, 1e-9)
    }

    @Test
    fun `a confirmed direction holds for 14 frames after it was last seen`() {
        val t = zeroed()
        t.push(lit(up = 1e-9))
        assertEquals(GestureDirection.APPROACH, t.push(lit(up = 1e-9)).direction)
        val after = List(20) { t.push(frame()) }
        assertTrue(after.take(ReflectTracker.HOLD_FRAMES).all { it.direction == GestureDirection.APPROACH })
        assertTrue("保持期间读数不归零", after[ReflectTracker.HOLD_FRAMES - 1].displayVelocity!! > 0)
        assertTrue(after.drop(ReflectTracker.HOLD_FRAMES).all { it.direction == GestureDirection.STILL })
        assertEquals(0.0, after.last().displayVelocity!!, 0.0)
    }

    @Test
    fun `a confirmed direction flips only after the other side shows twice in a row`() {
        val t = zeroed()
        t.push(lit(up = 1e-9))
        assertEquals(GestureDirection.APPROACH, t.push(lit(up = 1e-9)).direction)
        // 反向只亮一帧：还在保持期，方向和读数都不动
        val once = t.push(lit(down = 1e-9))
        assertEquals(GestureDirection.APPROACH, once.direction)
        assertTrue(once.displayVelocity!! > 0)
        // 连续第二帧才翻过去，速度跟着变号
        val twice = t.push(lit(down = 1e-9))
        assertEquals(GestureDirection.RECEDE, twice.direction)
        assertTrue(twice.displayVelocity!! < 0)
        assertEquals(-DopplerMath.SPEED_OF_SOUND * 9 * binHz / (2 * carrier), twice.displayVelocity, 1e-9)
    }

    @Test
    fun `the same direction seen again during the hold renews it at once`() {
        val t = zeroed()
        t.push(lit(up = 1e-9))
        assertEquals(GestureDirection.APPROACH, t.push(lit(up = 1e-9)).direction)
        repeat(5) { assertEquals(GestureDirection.APPROACH, t.push(frame()).direction) }
        // 已确认的方向再出现一帧就续上，不用再等确认
        assertEquals(GestureDirection.APPROACH, t.push(lit(up = 1e-9)).direction)
        // 保持从这一帧重新算
        val after = List(ReflectTracker.HOLD_FRAMES + 1) { t.push(frame()) }
        assertTrue(after.take(ReflectTracker.HOLD_FRAMES).all { it.direction == GestureDirection.APPROACH })
        assertEquals(GestureDirection.STILL, after.last().direction)
    }

    /** 下侧超出量 1e-8 左右，上侧是它的 [times] 倍：连续两帧后的判定。 */
    private fun sideRatio(times: Double): GestureDirection? {
        val t = zeroed()
        val bandBase = 10 * BASE
        val downExcess = 10 * 1e-9 - bandBase
        val up = (times * downExcess + bandBase) / 10
        t.push(lit(up = up, down = 1e-9))
        return t.push(lit(up = up, down = 1e-9)).direction
    }

    @Test
    fun `three times more on one side decides the direction`() {
        assertEquals(GestureDirection.APPROACH, sideRatio(3.0 * (1 + 1e-9)))
        assertEquals(GestureDirection.MOVING, sideRatio(2.9))
        assertEquals(GestureDirection.MOVING, sideRatio(1.0))
        assertEquals(GestureDirection.RECEDE, sideRatio(1 / 3.1))
    }

    @Test
    fun `the baseline follows a slow rise in the background`() {
        val t = zeroed()
        val frames = (20 / (DopplerMath.HOP / 1500.0)).roundToInt()
        repeat(frames) { i ->
            val p = BASE + 3 * BASE * (i + 1) / frames
            assertEquals(GestureDirection.STILL, t.push(frame { p }).direction)
        }
        repeat(5 * 47) { assertEquals(GestureDirection.STILL, t.push(frame { 4 * BASE }).direction) }
        // 基线已经跟到 4e-12：再升到 1.5e-11 也不到 6 倍。没跟的话相对 1e-12 是 15 倍，会一直亮
        repeat(47) { assertEquals(GestureDirection.STILL, t.push(frame { 15 * BASE }).direction) }
    }

    @Test
    fun `a sudden jump in the background stays lit until rezeroed`() {
        val t = zeroed()
        val loud = List(5 * 47) { t.push(frame { 10 * BASE }) }
        // 两侧一起抬：在动，而且亮着的帧上基线不跟，一直亮
        assertTrue(loud.drop(1).all { it.direction == GestureDirection.MOVING })
        t.rezero()
        assertEquals(DopplerPhase.SEARCHING, t.phase)
        val again = List(60) { t.push(frame { 10 * BASE }) }
        assertNull(again.first().direction)
        assertEquals(DopplerPhase.TRACKING, again.last().phase)
        assertEquals(GestureDirection.STILL, again.last().direction)
    }

    @Test
    fun `47 frames of a weak carrier while tracking says weak`() {
        val t = zeroed()
        val low = List(ReflectTracker.WEAK_FRAMES) { t.push(frame(carrierAmplitude = 1e-4)) }
        assertTrue(low.dropLast(1).all { it.phase == DopplerPhase.TRACKING })
        assertEquals(DopplerPhase.WEAK, low.last().phase)
        assertNull(low.last().displayVelocity)
        assertNull(low.last().direction)
        // 载波回来：重新校零
        assertEquals(DopplerPhase.ZEROING, t.push(frame()).phase)
    }

    @Test
    fun `a weak carrier from the start says weak on the 47th frame`() {
        val t = ReflectTracker(carrier)
        val low = List(ReflectTracker.WEAK_FRAMES) { t.push(frame(carrierAmplitude = 1e-4)) }
        assertTrue(low.dropLast(1).all { it.phase == DopplerPhase.SEARCHING })
        assertEquals(DopplerPhase.WEAK, low.last().phase)
        assertFalse(low.any { it.zeroingSlow })
    }

    @Test
    fun `the info card gives the gesture resolution and the slowest reading for each carrier`() {
        // 判定范围按格定死：一格的速度和最靠里那一格（最慢能读出的速度）都随载波变，6 kHz 是 18 kHz 的三倍
        fun bin(carrier: Double) = DopplerMath.velocity(DopplerMath.binHz(48_000), carrier, reflected = true)
        fun fixed(value: Double, decimals: Int) = String.format(Locale.ROOT, "%.${decimals}f", value)
        val xml = File("src/main/res/values/strings_doppler.xml").readText()
        val text = Regex("""<string name="doppler_info_error">(.*?)</string>""").find(xml)!!.groupValues[1]
        assertTrue(text, "18\\u00A0kHz 一格约 ${fixed(bin(18_000.0), 2)}\\u00A0m/s" in text)
        assertTrue("20 kHz 略细", bin(20_000.0) < bin(18_000.0))
        assertTrue(text, "比 ${fixed(ReflectTracker.MIN_BIN * bin(18_000.0), 2)}\\u00A0m/s 慢" in text)
        assertTrue(text, "6\\u00A0kHz 一格约 ${fixed(bin(6_000.0), 2)}\\u00A0m/s" in text)
        assertTrue(text, "比 ${fixed(ReflectTracker.MIN_BIN * bin(6_000.0), 1)}\\u00A0m/s 慢" in text)
    }

    @Test
    fun `the follow rate matches a three second time constant`() {
        assertEquals(0.0071, ReflectTracker.followRate(binHz), 0.0001)
    }

    private companion object {
        const val BASE = 1e-12
    }
}
