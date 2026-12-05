package dev.toolbox.feature.blesensor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BtHomeTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    @Test
    fun `all four objects encode in ascending id order`() {
        val encoded = encodeBtHome(BtHomeReadings(packetId = 9, batteryPercent = 86, pressureHpa = 1013.25, lux = 320.0))
        assertEquals("40 00 09 01 56 04 CD 8B 01 05 00 7D 00", hex(encoded))
    }

    @Test
    fun `examples from the BTHome documentation`() {
        assertEquals("40 04 13 8A 01", hex(encodeBtHome(BtHomeReadings(pressureHpa = 1008.83))))
        assertEquals("40 05 13 8A 14", hex(encodeBtHome(BtHomeReadings(lux = 13460.67))))
        assertEquals("40 01 61", hex(encodeBtHome(BtHomeReadings(batteryPercent = 97))))
    }

    @Test
    fun `missing and invalid values are left out and large values are clamped`() {
        assertEquals("40 00 09 05 00 7D 00", hex(encodeBtHome(BtHomeReadings(packetId = 9, lux = 320.0))))
        assertEquals("40 05 FF FF FF", hex(encodeBtHome(BtHomeReadings(lux = 2_000_000.0))))
        assertEquals("40 05 00 00 00", hex(encodeBtHome(BtHomeReadings(lux = -3.0))))
        assertEquals("40 00 09", hex(encodeBtHome(BtHomeReadings(packetId = 9, pressureHpa = Double.NaN))))
        assertEquals("40", hex(encodeBtHome(BtHomeReadings(lux = Double.POSITIVE_INFINITY))))
        assertEquals("40 01 64", hex(encodeBtHome(BtHomeReadings(batteryPercent = 140))))
    }

    @Test
    fun `object ids are strictly increasing and the longest packet is 13 bytes`() {
        val encoded = encodeBtHome(BtHomeReadings(255, 100, 1100.0, 120_000.0))
        assertEquals(13, encoded.size)
        val ids = listOf(encoded[1], encoded[3], encoded[5], encoded[9]).map { it.toInt() and 0xFF }
        assertEquals(listOf(0x00, 0x01, 0x04, 0x05), ids)
        assertTrue(ids.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun `decode reverses encode`() {
        val cases = listOf(
            BtHomeReadings(9, 86, 1013.25, 320.0),
            BtHomeReadings(packetId = 0, lux = 0.5),
            BtHomeReadings(pressureHpa = 1008.83),
            BtHomeReadings(),
        )
        for (x in cases) assertEquals(x, decodeBtHome(encodeBtHome(x)))
    }

    @Test
    fun `decode stops at an unknown object and keeps what came before`() {
        assertEquals(BtHomeReadings(packetId = 9, batteryPercent = 86), decodeBtHome(bytes(0x40, 0x00, 0x09, 0x01, 0x56, 0x02, 0x11, 0x22, 0x05, 0x00, 0x7D, 0x00)))
        // 截断的照度
        assertEquals(BtHomeReadings(packetId = 9), decodeBtHome(bytes(0x40, 0x00, 0x09, 0x05, 0x00, 0x7D)))
    }

    @Test
    fun `decode rejects other device info bytes`() {
        assertNull(decodeBtHome(bytes(0x41, 0x00, 0x09)))
        assertNull(decodeBtHome(bytes(0x44, 0x00, 0x09)))
        assertNull(decodeBtHome(ByteArray(0)))
    }

    @Test
    fun `publisher changes content only when readings change`() {
        val publisher = BtHomePublisher()
        val r = BtHomeReadings(batteryPercent = 80, lux = 12.0)
        val first = publisher.offer(r)
        assertArrayEquals(encodeBtHome(r.copy(packetId = 0)), first)
        assertNull(publisher.offer(r))
        assertNull(publisher.offer(r.copy(packetId = 77)))
        assertEquals(0, publisher.packetId)

        val next = publisher.offer(r.copy(lux = 13.0))
        assertArrayEquals(encodeBtHome(BtHomeReadings(1, 80, null, 13.0)), next)
        assertEquals(1, publisher.packetId)
        assertArrayEquals(next, publisher.lastPayload)
    }

    @Test
    fun `packet id wraps after 255 and reset starts over`() {
        val publisher = BtHomePublisher()
        repeat(256) { publisher.offer(BtHomeReadings(lux = it.toDouble())) }
        assertEquals(255, publisher.packetId)
        publisher.offer(BtHomeReadings(lux = 1000.0))
        assertEquals(0, publisher.packetId)

        publisher.reset()
        assertNull(publisher.packetId)
        // 重新开始后同样的读数也要发一次
        val again = publisher.offer(BtHomeReadings(lux = 1000.0))
        assertArrayEquals(encodeBtHome(BtHomeReadings(packetId = 0, lux = 1000.0)), again)
    }

    @Test
    fun `interval mean averages then clears and repeats the last value on an empty second`() {
        val mean = IntervalMean()
        assertNull(mean.take())
        mean.add(1000.0)
        mean.add(1001.0)
        mean.add(1002.0)
        assertEquals(1001.0, mean.take()!!, 1e-9)
        assertEquals(1001.0, mean.take()!!, 1e-9)
        mean.add(990.0)
        mean.add(Double.NaN)
        assertEquals(990.0, mean.take()!!, 1e-9)
        mean.clear()
        assertNull(mean.take())
    }
}
