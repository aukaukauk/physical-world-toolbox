package dev.toolbox.feature.flash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class StrobeMathTest {

    @Test
    fun `period switches from milliseconds to seconds`() {
        assertEquals("83\u00A0ms", StrobeMath.formatPeriod(12.0))
        assertEquals("17\u00A0ms", StrobeMath.formatPeriod(60.0))
        assertEquals("2.00\u00A0s", StrobeMath.formatPeriod(0.5))
    }

    @Test
    fun `steps land on the tenth grid`() {
        assertEquals(12.1, StrobeMath.step(12.0, up = true), 1e-9)
        assertEquals(11.9, StrobeMath.step(12.0, up = false), 1e-9)
        // 24.17（按转速输入的）先走到旁边的格点
        assertEquals(24.2, StrobeMath.step(24.17, up = true), 1e-9)
        assertEquals(24.1, StrobeMath.step(24.17, up = false), 1e-9)
        // 一直按不会因为浮点误差停住或跳格
        var hz = StrobeMath.MIN_HZ
        repeat(145) { hz = StrobeMath.step(hz, up = true) }
        assertEquals(15.0, hz, 1e-9)
    }

    @Test
    fun snapsFormatsAndConverts() {
        assertEquals(12.3, StrobeMath.snap(12.3456), 1e-9)
        assertEquals("12.0", StrobeMath.format(StrobeMath.snap(12.04)))
        // 从转速换算来的值不在格点上，写两位
        assertEquals("24.17", StrobeMath.format(1450 / 60.0))
        assertEquals(720, StrobeMath.rpm(12.0))
        assertEquals(1450, StrobeMath.rpm(1450 / 60.0))
    }

    @Test
    fun flashCapFromMeasuredLatency() {
        // 样本不够时不下结论
        assertNull(StrobeMath.flashCap(List(StrobeMath.MIN_SAMPLES - 1) { 5_000_000L }))
        // 开关一次 5 ms：1 / (4 × 5 ms) = 50 Hz，夹到硬上限 15
        assertEquals(15.0, StrobeMath.flashCap(List(16) { 5_000_000L })!!, 1e-9)
        // 20 ms：12.5 Hz
        assertEquals(12.5, StrobeMath.flashCap(List(16) { 20_000_000L })!!, 1e-9)
        // 偶尔一次很慢（第 90 百分位以外）不影响
        val mostlyFast = List(19) { 20_000_000L } + 200_000_000L
        assertEquals(12.5, StrobeMath.flashCap(mostlyFast)!!, 1e-9)
        // 持续很慢：降到下限 1 Hz
        assertEquals(1.0, StrobeMath.flashCap(List(16) { 400_000_000L })!!, 1e-9)
        // 30 ms：8.33 → 向下取到 0.1 格点
        assertEquals(8.3, StrobeMath.flashCap(List(16) { 30_000_000L })!!, 1e-9)
    }

    @Test
    fun screenFrames() {
        assertEquals(30.0, StrobeMath.screenCap(60.0), 1e-9)
        assertEquals(60.0, StrobeMath.screenCap(120.0), 1e-9)
        assertEquals(45.0, StrobeMath.screenCap(90.0), 1e-9)
        // 12 Hz @ 60 Hz：每周期 5 帧，一半 → 3 帧（四舍五入）
        assertEquals(3, StrobeMath.screenOnFrames(12.0, 60.0))
        // 30 Hz @ 60 Hz：每周期 2 帧，最多亮 1 帧，留 1 帧暗
        assertEquals(1, StrobeMath.screenOnFrames(30.0, 60.0))
        // 1 Hz @ 120 Hz：60 帧
        assertEquals(60, StrobeMath.screenOnFrames(1.0, 120.0))
    }

    /** 模拟垂直同步：第 i 帧在 i / 刷新率 秒。可以随机丢帧。 */
    private fun frames(refreshHz: Double, seconds: Double, drop: Double = 0.0, seed: Int = 1): Sequence<Long> {
        val random = Random(seed)
        val count = (refreshHz * seconds).toLong()
        return (0 until count).asSequence()
            .filter { it == 0L || random.nextDouble() >= drop }
            .map { (it * 1e9 / refreshHz).toLong() }
    }

    @Test
    fun screenClockDoesNotDriftOverAnHour() {
        val hz = 12.5
        val clock = ScreenStrobeClock(hz) { StrobeMath.screenOnFrames(hz, 60.0) }
        var lastStart = 0L
        var previous = false
        for (t in frames(60.0, 3600.0)) {
            val on = clock.isOn(t)
            if (on && !previous) lastStart = t
            previous = on
        }
        // 一小时正好 45000 次，最后一次闪光离理想时刻不到一帧
        assertEquals(45_000L, clock.flashes)
        val ideal = (clock.flashes - 1) * (1e9 / hz)
        assertTrue("最后一次闪光晚了 ${(lastStart - ideal) / 1e6} ms", lastStart - ideal in 0.0..(1e9 / 60))
    }

    @Test
    fun screenClockKeepsAverageRateWithUnevenFramesPerPeriod() {
        // 7 Hz @ 60 Hz：每周期 8.57 帧，间隔在 8、9 帧之间交替，平均正好 7 Hz
        val clock = ScreenStrobeClock(7.0) { StrobeMath.screenOnFrames(7.0, 60.0) }
        val starts = mutableListOf<Long>()
        var previous = false
        for (t in frames(60.0, 60.0)) {
            val on = clock.isOn(t)
            if (on && !previous) starts += t
            previous = on
        }
        assertEquals(420, starts.size)
        val gapsInFrames = starts.zipWithNext { a, b -> ((b - a) * 60 / 1e9).let { kotlin.math.round(it).toInt() } }.toSet()
        assertEquals(setOf(8, 9), gapsInFrames)
    }

    @Test
    fun screenClockSurvivesDroppedFrames() {
        val hz = 5.0
        val clock = ScreenStrobeClock(hz) { StrobeMath.screenOnFrames(hz, 60.0) }
        var maxLate = 0.0
        var previous = false
        var n = 0L
        for (t in frames(60.0, 600.0, drop = 0.2, seed = 7)) {
            val on = clock.isOn(t)
            if (on && !previous) {
                // 这一次闪光对应的周期起点
                val periodStart = kotlin.math.floor(t / (1e9 / hz)) * (1e9 / hz)
                maxLate = maxOf(maxLate, t - periodStart)
                n++
            }
            previous = on
        }
        // 丢 20% 的帧：次数一次不少，晚到的也不超过半个周期，而且不累积
        assertEquals(3000L, clock.flashes)
        assertEquals(3000L, n)
        assertTrue("最晚 ${maxLate / 1e6} ms", maxLate < 0.5 * 1e9 / hz)
    }

    @Test
    fun screenClockNeverStaysLitAboveHalfRefresh() {
        // 60 Hz @ 60 Hz：屏幕做不到，至少不能变成常亮；结果是隔一帧亮一次
        val clock = ScreenStrobeClock(60.0) { StrobeMath.screenOnFrames(60.0, 60.0) }
        val states = frames(60.0, 10.0).map { clock.isOn(it) }.toList()
        assertFalse(states.zipWithNext().any { (a, b) -> a && b })
        assertEquals(300L, clock.flashes)
        assertTrue(abs(states.count { it } - 300) <= 1)
    }
}
