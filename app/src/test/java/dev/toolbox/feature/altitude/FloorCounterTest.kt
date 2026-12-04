package dev.toolbox.feature.altitude

import org.junit.Assert.assertEquals
import org.junit.Test

class FloorCounterTest {

    @Test
    fun `noise within half a floor plus hysteresis does not count`() {
        val counter = FloorCounter()
        listOf(0.3, -0.5, 1.2, 1.89, -1.89, 0.0).forEach { assertEquals(0, counter.update(it)) }
    }

    @Test
    fun `climbing stairs counts floors`() {
        val counter = FloorCounter()
        val heights = (0..90).map { it * 0.1 } // 0 到 9 m
        val floors = heights.map { counter.update(it) }
        assertEquals(3, floors.last())
        // 每层在越过 1.9 m、4.9 m、7.9 m 之后才加一（避开正好在边界上的点，浮点误差会让它落在任一边）
        assertEquals(0, floors[18])
        assertEquals(1, floors[20])
        assertEquals(1, floors[48])
        assertEquals(2, floors[50])
        assertEquals(2, floors[78])
        assertEquals(3, floors[80])
    }

    @Test
    fun `standing on a landing between floors does not flicker`() {
        val counter = FloorCounter()
        counter.update(3.0)
        assertEquals(1, counter.floors)
        // 平台在 4.5 m（1 层和 2 层正中间），加上 ±0.3 m 的抖动
        listOf(4.5, 4.8, 4.2, 4.7, 4.4).forEach { assertEquals(1, counter.update(it)) }
        // 往回走到 1.2 m 也还没越过回差
        assertEquals(1, counter.update(1.2))
        assertEquals(0, counter.update(1.0))
    }

    @Test
    fun `elevator jumps several floors at once`() {
        val counter = FloorCounter()
        assertEquals(4, counter.update(12.2))
        assertEquals(-2, counter.update(-6.1))
    }

    @Test
    fun `going down counts negative floors`() {
        val counter = FloorCounter()
        assertEquals(-1, counter.update(-3.2))
        assertEquals(-1, counter.update(-4.6))
        assertEquals(-2, counter.update(-5.0))
    }

    @Test
    fun `custom floor height`() {
        val counter = FloorCounter(floorHeightMeters = 4.0, hysteresisMeters = 0.5)
        assertEquals(0, counter.update(2.4))
        assertEquals(1, counter.update(2.6))
    }

    @Test
    fun `non finite input and reset`() {
        val counter = FloorCounter()
        counter.update(6.0)
        assertEquals(2, counter.update(Double.NaN))
        counter.reset()
        assertEquals(0, counter.floors)
        assertEquals(0, counter.update(1.0))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `hysteresis must be smaller than half a floor`() {
        FloorCounter(floorHeightMeters = 3.0, hysteresisMeters = 1.6)
    }
}
