package dev.toolbox.feature.navmsg

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class NavBitsTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `unsigned reads big endian across a byte boundary`() {
        assertEquals(0x50L, NavBits.unsigned(bytes(0xA5, 0x0F), 4, 8))
        assertEquals(0xA50FL, NavBits.unsigned(bytes(0xA5, 0x0F), 0, 16))
        assertEquals(1, NavBits.bit(bytes(0xA5), 0))
        assertEquals(0, NavBits.bit(bytes(0xA5), 1))
    }

    @Test
    fun `signed is two's complement`() {
        assertEquals(-1L, NavBits.signed(bytes(0xFF), 0, 8))
        assertEquals(127L, NavBits.signed(bytes(0x7F), 0, 8))
        // 22 位、最高位为 1：0x200001 → −(2^21) + 1
        val value = 0x200001L shl 2
        val data = bytes((value ushr 16).toInt() and 0xFF, (value ushr 8).toInt() and 0xFF, value.toInt() and 0xFF)
        assertEquals(-(1L shl 21) + 1, NavBits.signed(data, 0, 22))
    }

    @Test
    fun `bits past the end read as zero`() {
        assertEquals(0, NavBits.bit(bytes(0xFF), 8))
        assertEquals(0xF0L, NavBits.unsigned(bytes(0xFF), 4, 8))
    }

    @Test
    fun `pack writes msb first and pads the last byte`() {
        assertArrayEquals(bytes(0xA0), NavBits.pack(intArrayOf(1, 0, 1)))
        assertArrayEquals(bytes(0xA5, 0x80), NavBits.pack(intArrayOf(1, 0, 1, 0, 0, 1, 0, 1, 1)))
    }
}
