package dev.toolbox.feature.doppler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToLong

class DopplerTrackerTest {

    private val rate = 48_000
    private val carrier = 18_000.0

    /** 静止时听到的频率：两台手机的时钟差 50 ppm 左右。 */
    private val still = 18_000.9

    private class Rig(rate: Int, carrier: Double, noise: Double = 0.0) {
        val analyzer = DopplerAnalyzer(rate, carrier, removeCarrier = false)
        val tracker = ListenTracker(carrier)
        val tone = ToneSource(rate, noise)
        private val frame = frameSize(rate)
        val readings = mutableListOf<DopplerReading>()

        /** 放 [seconds] 秒频率 [hz] 的声，返回这期间的读数。 */
        fun play(seconds: Double, hz: Double, amplitude: Double = 0.1): List<DopplerReading> {
            val out = mutableListOf<DopplerReading>()
            repeat((seconds * 50).roundToLong().toInt()) {
                analyzer.push(tone.next(frame, hz, amplitude)).forEach { out += tracker.push(it) }
            }
            readings += out
            return out
        }
    }

    @Test
    fun `zeroes on a still tone, then reads one metre per second for a 52_41 Hz shift`() {
        val rig = Rig(rate, carrier)
        rig.play(2.0, still)
        assertEquals(DopplerPhase.TRACKING, rig.tracker.phase)
        assertEquals(0.9, rig.tracker.refHz!!, 0.3)
        val after = rig.play(0.5, still + 52.41)
        val last = after.last()
        assertEquals(DopplerPhase.TRACKING, last.phase)
        assertEquals(1.00, last.displayVelocity!!, 0.02)
        assertEquals(52.41, last.shiftHz!!, 0.5)
    }

    @Test
    fun `a lower frequency reads as moving away`() {
        val rig = Rig(rate, carrier)
        rig.play(2.0, still)
        val last = rig.play(0.5, still - 26.2).last()
        assertEquals(-0.50, last.displayVelocity!!, 0.02)
    }

    @Test
    fun `noise alone never counts as a source`() {
        val rig = Rig(rate, carrier, noise = 0.01)
        rig.play(3.0, still, amplitude = 0.0)
        assertTrue(rig.readings.isNotEmpty())
        rig.readings.forEach { assertEquals(DopplerPhase.SEARCHING, it.phase) }
        assertNull(rig.tracker.refHz)
    }

    @Test
    fun `a tone hopping by 5 Hz never settles and says so after three seconds`() {
        val rig = Rig(rate, carrier)
        repeat(10) {
            rig.play(0.2, still)
            rig.play(0.2, still + 5.0)
        }
        assertNull(rig.tracker.refHz)
        rig.readings.forEach {
            assertTrue(it.phase == DopplerPhase.SEARCHING || it.phase == DopplerPhase.ZEROING)
            assertNull(it.displayVelocity)
        }
        assertTrue(rig.readings.last().zeroingSlow)
        // 开头的三秒里不提示
        assertFalse(rig.readings.take(ListenTracker.SLOW_ZEROING_FRAMES).any { it.zeroingSlow })
    }

    @Test
    fun `the slow-zeroing hint counts again after the source goes away for a while`() {
        val rig = Rig(rate, carrier)
        rig.play(0.5, still)
        assertEquals(DopplerPhase.ZEROING, rig.tracker.phase)
        rig.play(5.0, still, amplitude = 0.0)
        assertEquals(DopplerPhase.SEARCHING, rig.tracker.phase)
        // 不稳的声：一直停在校零，前三秒不提示，之后才提示
        val back = mutableListOf<DopplerReading>()
        repeat(10) {
            back += rig.play(0.2, still)
            back += rig.play(0.2, still + 5.0)
        }
        val zeroing = back.dropWhile { it.phase != DopplerPhase.ZEROING }
        assertFalse(zeroing.take(ListenTracker.SLOW_ZEROING_FRAMES).any { it.zeroingSlow })
        assertTrue(back.last().zeroingSlow)
    }

    @Test
    fun `a brief dropout while zeroing keeps counting toward the slow hint`() {
        val rig = Rig(rate, carrier)
        // 跳动的声等了 2.4 秒，断 0.2 秒（不到声源丢失的门限），再跳 1 秒：合起来超过三秒，要提示
        repeat(6) {
            rig.play(0.2, still)
            rig.play(0.2, still + 5.0)
        }
        assertFalse(rig.readings.any { it.zeroingSlow })
        rig.play(0.2, still, amplitude = 0.0)
        val after = mutableListOf<DopplerReading>()
        repeat(3) {
            after += rig.play(0.2, still)
            after += rig.play(0.2, still + 5.0)
        }
        assertTrue(after.last().zeroingSlow)
    }

    /** 直接构造一帧：[heard] 时第 0 格有一条比底噪高 50 dB 的谱线，否则只有底噪。 */
    private fun frame(heard: Boolean): BasebandFrame {
        val n = DopplerMath.SPECTRUM_SIZE
        return BasebandFrame(DoubleArray(n) { if (heard && it == 0) 1e-4 else 1e-9 }, 1500.0 / n, 0.0, 0.0)
    }

    @Test
    fun `a source flickering at the threshold stays in zeroing and gets the slow hint`() {
        val tracker = ListenTracker(carrier)
        // 有效帧和无效帧交替（以有效帧开头、结尾）：攒不够校零，但一直是「校零中」，不在「找声源」和「校零中」之间来回跳
        val flicker = List(2 * ListenTracker.SLOW_ZEROING_FRAMES + 1) { tracker.push(frame(heard = it % 2 == 0)) }
        flicker.forEach { assertEquals(DopplerPhase.ZEROING, it.phase) }
        assertNull(tracker.refHz)
        assertFalse(flicker.take(ListenTracker.SLOW_ZEROING_FRAMES).any { it.zeroingSlow })
        assertTrue("等了三秒还没稳，提示一直留着", flicker.drop(ListenTracker.SLOW_ZEROING_FRAMES + 1).all { it.zeroingSlow })
        // 连续无效超过声源丢失的门限，才回到找声源
        val gone = List(ListenTracker.LOST_FRAMES + 1) { tracker.push(frame(heard = false)) }
        assertTrue(gone.dropLast(1).all { it.phase == DopplerPhase.ZEROING })
        assertEquals(DopplerPhase.SEARCHING, gone.last().phase)
        assertFalse(gone.last().zeroingSlow)
    }

    @Test
    fun `a second of silence loses the source, and it comes back with the same zero`() {
        val rig = Rig(rate, carrier)
        rig.play(2.0, still)
        rig.play(0.5, still + 52.41)
        val ref = rig.tracker.refHz
        val held = rig.readings.last().displayVelocity
        val silent = rig.play(1.0, still, amplitude = 0.0)
        assertEquals(DopplerPhase.LOST, silent.last().phase)
        assertEquals("读数停在最后的值", held!!, silent.last().displayVelocity!!, 0.02)
        assertNull(silent.last().frameVelocity)
        // 丢之前先有 0.5 s 的宽限
        assertTrue(silent.take(ListenTracker.LOST_FRAMES).none { it.phase == DopplerPhase.LOST })
        val back = rig.play(0.5, still)
        assertEquals(DopplerPhase.TRACKING, back.last().phase)
        assertEquals(ref, rig.tracker.refHz)
        assertEquals(0.0, back.last().displayVelocity!!, 0.02)
    }

    @Test
    fun `rezero starts over`() {
        val rig = Rig(rate, carrier)
        rig.play(2.0, still)
        rig.tracker.rezero()
        assertEquals(DopplerPhase.SEARCHING, rig.tracker.phase)
        assertNull(rig.tracker.refHz)
        val next = rig.play(0.1, still + 10.0)
        assertNull(next.first().displayVelocity)
        assertEquals(DopplerPhase.ZEROING, next.last().phase)
        rig.play(1.5, still + 10.0)
        assertEquals(DopplerPhase.TRACKING, rig.tracker.phase)
        assertEquals(10.9, rig.tracker.refHz!!, 0.3)
    }

    @Test
    fun `per-frame speed and the display value are given separately`() {
        val rig = Rig(rate, carrier)
        rig.play(2.0, still)
        val moving = rig.play(1.0, still + 30.0)
        val tracking = moving.filter { it.phase == DopplerPhase.TRACKING }
        assertTrue(tracking.isNotEmpty())
        tracking.forEach { r ->
            assertNotNull(r.frameVelocity)
            val shown = r.displayVelocity!!
            assertEquals("显示值是 0.01 的整数倍", 0.0, abs(shown * 100 - Math.rint(shown * 100)), 1e-4)
        }
        // 刚换频的几帧：逐帧值已经变了，平均后的显示值还没跟上
        val first = tracking.first { (it.frameVelocity ?: 0.0) > 0.3 }
        assertTrue(first.displayVelocity!! < first.frameVelocity!!)
    }
}
