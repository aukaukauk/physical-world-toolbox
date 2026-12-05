package dev.toolbox.feature.blesensor

import dev.toolbox.core.gatt.GattField
import dev.toolbox.core.gatt.parseCharacteristic
import dev.toolbox.core.gatt.parseWithPresentationFormat
import dev.toolbox.core.gatt.uuid16
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorGattValuesTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `pressure characteristic is in tenths of a pascal and the GATT browser reads it back`() {
        val value = pressureCharacteristic(1013.25)!!
        assertArrayEquals(bytes(0x02, 0x76, 0x0F, 0x00), value)
        assertEquals(listOf(GattField("气压", "101325", "Pa")), parseCharacteristic(uuid16(SensorGattIds.PRESSURE), value))
        assertNull(pressureCharacteristic(Double.NaN))
    }

    @Test
    fun `illuminance characteristic with its presentation format reads back as lux`() {
        val value = illuminanceCharacteristic(320.0)!!
        assertArrayEquals(bytes(0x00, 0x7D, 0x00), value)
        assertArrayEquals(bytes(0x07, 0xFE, 0x31, 0x27, 0x01, 0x00, 0x00), LUX_PRESENTATION_FORMAT)
        assertEquals(GattField("特征值", "320", "lx"), parseWithPresentationFormat(value, LUX_PRESENTATION_FORMAT))
        assertArrayEquals(bytes(0xFF, 0xFF, 0xFF), illuminanceCharacteristic(500_000.0))
    }

    @Test
    fun `cccd writes are recognised`() {
        assertEquals(CccdRequest.SUBSCRIBE, cccdRequest(bytes(0x01, 0x00)))
        assertEquals(CccdRequest.UNSUBSCRIBE, cccdRequest(bytes(0x00, 0x00)))
        assertEquals(CccdRequest.UNSUPPORTED, cccdRequest(bytes(0x02, 0x00)))
        assertEquals(CccdRequest.UNSUPPORTED, cccdRequest(bytes(0x01)))
        assertEquals(CccdRequest.UNSUPPORTED, cccdRequest(bytes(0x01, 0x00, 0x00)))
        assertEquals(CccdRequest.UNSUPPORTED, cccdRequest(null))
    }

    @Test
    fun `read slices from an offset`() {
        val value = bytes(1, 2, 3)
        assertArrayEquals(value, readSlice(value, 0))
        assertArrayEquals(bytes(3), readSlice(value, 2))
        assertArrayEquals(ByteArray(0), readSlice(value, 3))
        assertNull(readSlice(value, 4))
        assertNull(readSlice(value, -1))
    }

    @Test
    fun `reads answer the current value and count the reader`() {
        val table = SensorGattTable(hasPressure = true, hasLight = true)
        assertEquals(GattReply.ok(ByteArray(0)), table.read("A", SensorGattIds.PRESSURE, 0))
        table.setReadings(1013.25, 320.0)
        assertEquals(GattReply.ok(bytes(0x02, 0x76, 0x0F, 0x00)), table.read("A", SensorGattIds.PRESSURE, 0))
        assertEquals(GattReply.ok(bytes(0x7D, 0x00)), table.read("B", SensorGattIds.ILLUMINANCE, 1))
        assertEquals(GattReply.error(GattStatus.INVALID_OFFSET), table.read("C", SensorGattIds.ILLUMINANCE, 4))
        assertEquals(listOf("A", "B"), table.readers)
        // 读数缺一项时保留上一次的值
        table.setReadings(null, 10.0)
        assertEquals(GattReply.ok(bytes(0x02, 0x76, 0x0F, 0x00)), table.read("A", SensorGattIds.PRESSURE, 0))
    }

    @Test
    fun `a missing sensor has no characteristic`() {
        val table = SensorGattTable(hasPressure = false, hasLight = true)
        table.setReadings(1013.25, 320.0)
        assertEquals(GattReply.error(GattStatus.READ_NOT_PERMITTED), table.read("A", SensorGattIds.PRESSURE, 0))
        assertEquals(
            GattReply.error(GattStatus.WRITE_NOT_PERMITTED),
            table.writeDescriptor("A", SensorGattIds.PRESSURE, SensorGattIds.CCCD, bytes(1, 0), prepared = false),
        )
        assertTrue(table.readers.isEmpty())
    }

    @Test
    fun `cccd writes subscribe and unsubscribe and reads report them`() {
        val table = SensorGattTable(hasPressure = true, hasLight = true)
        assertEquals(GattReply.ok(bytes(0, 0)), table.readDescriptor("A", SensorGattIds.PRESSURE, SensorGattIds.CCCD, 0))
        assertEquals(GattReply.ok(bytes(1, 0)), table.writeDescriptor("A", SensorGattIds.PRESSURE, SensorGattIds.CCCD, bytes(1, 0), false))
        assertTrue(table.isSubscribed("A", SensorGattIds.PRESSURE))
        assertEquals(listOf("A"), table.readers)
        assertEquals(GattReply.ok(bytes(1, 0)), table.readDescriptor("A", SensorGattIds.PRESSURE, SensorGattIds.CCCD, 0))
        assertEquals(GattReply.ok(bytes(0, 0)), table.readDescriptor("B", SensorGattIds.PRESSURE, SensorGattIds.CCCD, 0))

        assertEquals(GattReply.ok(bytes(0, 0)), table.writeDescriptor("A", SensorGattIds.PRESSURE, SensorGattIds.CCCD, bytes(0, 0), false))
        assertFalse(table.isSubscribed("A", SensorGattIds.PRESSURE))

        assertEquals(
            GattReply.error(GattStatus.REQUEST_NOT_SUPPORTED),
            table.writeDescriptor("B", SensorGattIds.PRESSURE, SensorGattIds.CCCD, bytes(2, 0), false),
        )
        assertEquals(
            GattReply.error(GattStatus.REQUEST_NOT_SUPPORTED),
            table.writeDescriptor("B", SensorGattIds.PRESSURE, SensorGattIds.CCCD, bytes(1, 0), prepared = true),
        )
        assertEquals(
            GattReply.error(GattStatus.WRITE_NOT_PERMITTED),
            table.writeDescriptor("B", SensorGattIds.ILLUMINANCE, SensorGattIds.PRESENTATION_FORMAT, bytes(1, 0), false),
        )
        assertEquals(listOf("A"), table.readers)
    }

    @Test
    fun `presentation format is only on the illuminance characteristic`() {
        val table = SensorGattTable(hasPressure = true, hasLight = true)
        assertEquals(
            GattReply.ok(LUX_PRESENTATION_FORMAT),
            table.readDescriptor("A", SensorGattIds.ILLUMINANCE, SensorGattIds.PRESENTATION_FORMAT, 0),
        )
        assertEquals(
            GattReply.error(GattStatus.READ_NOT_PERMITTED),
            table.readDescriptor("A", SensorGattIds.PRESSURE, SensorGattIds.PRESENTATION_FORMAT, 0),
        )
        // 读描述符不算读数设备
        assertTrue(table.readers.isEmpty())
    }

    @Test
    fun `characteristics are read only`() {
        assertEquals(GattReply.error(GattStatus.WRITE_NOT_PERMITTED), SensorGattTable(true, true).writeCharacteristic())
    }

    @Test
    fun `disconnecting clears subscriptions and the reader`() {
        val table = SensorGattTable(hasPressure = true, hasLight = true)
        table.writeDescriptor("A", SensorGattIds.ILLUMINANCE, SensorGattIds.CCCD, bytes(1, 0), false)
        table.read("B", SensorGattIds.PRESSURE, 0)
        table.disconnected("A")
        assertFalse(table.isSubscribed("A", SensorGattIds.ILLUMINANCE))
        assertEquals(listOf("B"), table.readers)
        // 不相干的设备断开不影响
        table.disconnected("Z")
        assertEquals(listOf("B"), table.readers)
    }

    @Test
    fun `notifications alternate pressure on even ticks and illuminance on odd ticks`() {
        val table = SensorGattTable(hasPressure = true, hasLight = true)
        table.writeDescriptor("A", SensorGattIds.PRESSURE, SensorGattIds.CCCD, bytes(1, 0), false)
        table.writeDescriptor("A", SensorGattIds.ILLUMINANCE, SensorGattIds.CCCD, bytes(1, 0), false)
        table.writeDescriptor("B", SensorGattIds.ILLUMINANCE, SensorGattIds.CCCD, bytes(1, 0), false)
        // 还没有读数时不发
        assertTrue(table.notifications(2).isEmpty())
        table.setReadings(1013.25, 320.0)
        assertEquals(
            listOf(GattNotification("A", SensorGattIds.PRESSURE, bytes(0x02, 0x76, 0x0F, 0x00))),
            table.notifications(2),
        )
        assertEquals(
            listOf(
                GattNotification("A", SensorGattIds.ILLUMINANCE, bytes(0x00, 0x7D, 0x00)),
                GattNotification("B", SensorGattIds.ILLUMINANCE, bytes(0x00, 0x7D, 0x00)),
            ),
            table.notifications(3),
        )
    }

    @Test
    fun `a device without a barometer only notifies illuminance`() {
        val table = SensorGattTable(hasPressure = false, hasLight = true)
        table.setReadings(1013.25, 320.0)
        table.writeDescriptor("A", SensorGattIds.ILLUMINANCE, SensorGattIds.CCCD, bytes(1, 0), false)
        assertTrue(table.notifications(0).isEmpty())
        assertEquals(1, table.notifications(1).size)
    }
}
