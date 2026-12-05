package dev.toolbox.feature.droneid

import dev.toolbox.core.source.bluetooth.BleBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 把「12 22 23 …」这样的十六进制串变成字节。 */
internal fun hexBytes(hex: String): BleBytes =
    BleBytes(hex.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray())

internal const val LOCATION_HEX = "12 22 23 28 04 80 61 9D 12 68 6A 67 48 98 08 AC 08 34 08 5B 03 39 30 01 00"
internal const val BASIC_ID_HEX = "02 12 31 35 38 31 46 35 46 4B 44 32 32 39 4E 30 30 41 00 00 00 00 00 00 00"
internal const val SYSTEM_HEX = "42 00 E0 51 9D 12 10 4F 67 48 01 00 00 00 00 00 00 00 F8 07 80 B2 E6 0E 00"

class OpenDroneIdTest {

    private fun location(hex: String = LOCATION_HEX) = parseDroneMessage(hexBytes(hex)) as DroneMessage.Location

    /** 位置消息里改一个字节。 */
    private fun locationWith(index: Int, value: Int): DroneMessage.Location {
        val bytes = LOCATION_HEX.split(' ').toMutableList()
        bytes[index] = "%02X".format(value)
        return location(bytes.joinToString(" "))
    }

    @Test
    fun `location message decodes every field`() {
        val m = location()
        assertEquals(2, m.status)
        assertEquals(false, m.heightAboveGround)
        assertEquals(215.0, m.directionDeg!!, 0.0)
        assertEquals(10.0, m.speedHorizontal!!, 1e-9)
        assertEquals(2.0, m.speedVertical!!, 1e-9)
        assertEquals(31.2304, m.latitude!!, 1e-9)
        assertEquals(121.4737, m.longitude!!, 1e-9)
        assertEquals(100.0, m.altitudeBaro!!, 1e-9)
        assertEquals(110.0, m.altitudeGeo!!, 1e-9)
        assertEquals(50.0, m.height!!, 1e-9)
        assertEquals(1234.5, m.timestampSeconds!!, 1e-9)
    }

    @Test
    fun `basic id decodes type, aircraft and serial`() {
        val m = parseDroneMessage(hexBytes(BASIC_ID_HEX)) as DroneMessage.BasicId
        assertEquals(1, m.idType)
        assertEquals(2, m.uaType)
        assertEquals("1581F5FKD229N00A", m.id)
    }

    @Test
    fun `system message decodes the operator position`() {
        val m = parseDroneMessage(hexBytes(SYSTEM_HEX)) as DroneMessage.System
        assertEquals(0, m.operatorLocationType)
        assertEquals(31.23, m.operatorLatitude!!, 1e-9)
        assertEquals(121.473, m.operatorLongitude!!, 1e-9)
        assertEquals(20.0, m.operatorAltitudeGeo!!, 1e-9)
        assertEquals(250_000_000L, m.timestampSeconds)
    }

    @Test
    fun `self id and operator id are ascii`() {
        val self = parseDroneMessage(hexBytes("32 00 48 69 21" + " 00".repeat(20))) as DroneMessage.SelfId
        assertEquals("Hi!", self.text)
        val op = parseDroneMessage(hexBytes("52 00 41 42 43" + " 00".repeat(20))) as DroneMessage.OperatorId
        assertEquals("ABC", op.id)
        val empty = parseDroneMessage(hexBytes("52 00" + " 00".repeat(23))) as DroneMessage.OperatorId
        assertNull(empty.id)
    }

    @Test
    fun `unprintable bytes in text become question marks`() {
        val m = parseDroneMessage(hexBytes("32 00 41 07 42" + " 00".repeat(20))) as DroneMessage.SelfId
        assertEquals("A?B", m.text)
    }

    @Test
    fun `authentication and unknown types are only recorded`() {
        assertEquals(DroneMessage.Other(2), parseDroneMessage(hexBytes("22" + " 00".repeat(24))))
        assertEquals(DroneMessage.Other(7), parseDroneMessage(hexBytes("72" + " 00".repeat(24))))
    }

    @Test
    fun `zero latitude and longitude mean no position`() {
        val bytes = LOCATION_HEX.split(' ').toMutableList()
        for (i in 5..12) bytes[i] = "00"
        val m = location(bytes.joinToString(" "))
        assertNull(m.latitude)
        assertNull(m.longitude)
    }

    @Test
    fun `raw altitude zero is invalid`() {
        val bytes = LOCATION_HEX.split(' ').toMutableList()
        bytes[17] = "00"
        bytes[18] = "00"
        assertNull(location(bytes.joinToString(" ")).height)
    }

    @Test
    fun `speed 255 is invalid only with the multiplier bit`() {
        // 0x23：状态 2、加 180、倍率 1
        val withMultiplier = LOCATION_HEX.split(' ').toMutableList().apply { this[1] = "23"; this[3] = "FF" }
        assertNull(location(withMultiplier.joinToString(" ")).speedHorizontal)
        assertEquals(63.75, locationWith(3, 0xFF).speedHorizontal!!, 1e-9)
        // 倍率 1 的有效值：10 × 0.75 + 63.75
        val fast = LOCATION_HEX.split(' ').toMutableList().apply { this[1] = "23"; this[3] = "0A" }
        assertEquals(71.25, location(fast.joinToString(" ")).speedHorizontal!!, 1e-9)
    }

    @Test
    fun `vertical speed 63 is invalid and negatives decode`() {
        assertNull(locationWith(4, 0x7E).speedVertical)
        assertEquals(-1.5, locationWith(4, 0xFD).speedVertical!!, 1e-9)
    }

    @Test
    fun `direction above 360 is invalid`() {
        // 0xB5 = 181，加 180 = 361
        assertNull(locationWith(2, 0xB5).directionDeg)
        assertEquals(359.0, locationWith(2, 0xB3).directionDeg!!, 0.0)
    }

    @Test
    fun `timestamp FFFF is invalid`() {
        val bytes = LOCATION_HEX.split(' ').toMutableList().apply { this[21] = "FF"; this[22] = "FF" }
        assertNull(location(bytes.joinToString(" ")).timestampSeconds)
    }

    @Test
    fun `height reference bit`() {
        assertTrue(locationWith(1, 0x26).heightAboveGround)
    }

    @Test
    fun `single message frame`() {
        val messages = parseDroneFrame(hexBytes("0D 07 $LOCATION_HEX"))
        assertEquals(1, messages.size)
        assertTrue(messages.single() is DroneMessage.Location)
    }

    @Test
    fun `message pack frame`() {
        val messages = parseDroneFrame(hexBytes("0D 07 F2 19 02 $BASIC_ID_HEX $LOCATION_HEX"))
        assertEquals(2, messages.size)
        assertTrue(messages[0] is DroneMessage.BasicId)
        assertTrue(messages[1] is DroneMessage.Location)
    }

    @Test
    fun `pack declaring more messages than present decodes what is there`() {
        val messages = parseDroneFrame(hexBytes("0D 07 F2 19 03 $BASIC_ID_HEX $LOCATION_HEX"))
        assertEquals(2, messages.size)
    }

    @Test
    fun `wrong app code is empty`() {
        assertTrue(parseDroneFrame(hexBytes("0C 07 $LOCATION_HEX")).isEmpty())
    }

    @Test
    fun `pack with a message size other than 25 is empty`() {
        assertTrue(parseDroneFrame(hexBytes("0D 07 F2 18 02 $BASIC_ID_HEX $LOCATION_HEX")).isEmpty())
    }

    @Test
    fun `pack with a bad count is empty`() {
        assertTrue(parseDroneFrame(hexBytes("0D 07 F2 19 00 $BASIC_ID_HEX")).isEmpty())
        assertTrue(parseDroneFrame(hexBytes("0D 07 F2 19 0A $BASIC_ID_HEX")).isEmpty())
    }

    @Test
    fun `frames shorter than 27 bytes are empty`() {
        val short = LOCATION_HEX.split(' ').dropLast(1).joinToString(" ")
        assertTrue(parseDroneFrame(hexBytes("0D 07 $short")).isEmpty())
        assertTrue(parseDroneFrame(hexBytes("0D")).isEmpty())
        assertTrue(parseDroneFrame(hexBytes("")).isEmpty())
    }

    @Test
    fun `every truncation of a pack stays safe`() {
        val full = "0D 07 F2 19 02 $BASIC_ID_HEX $LOCATION_HEX".split(' ')
        for (n in 0..full.size) {
            val messages = parseDroneFrame(hexBytes(full.take(n).joinToString(" ")))
            assertTrue("长度 $n", messages.size <= 2)
        }
    }
}
