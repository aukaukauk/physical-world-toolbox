package dev.toolbox.feature.blescan.sim

import dev.toolbox.core.bleperipheral.HostKey
import dev.toolbox.core.bleperipheral.LEGACY_ADVERTISING_MAX_BYTES
import dev.toolbox.core.bleperipheral.legacyAdvertisingSize
import dev.toolbox.core.gatt.parseCharacteristic
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleManufacturerData
import dev.toolbox.core.source.bluetooth.BlePacket
import dev.toolbox.feature.blescan.link.toArray
import dev.toolbox.feature.blescan.packetCsv
import dev.toolbox.feature.blescan.packetLines
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimModelTest {
    private fun bytes(vararg values: Int) = BleBytes(ByteArray(values.size) { values[it].toByte() })
    private val nus = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")

    /** 编出来的值用读取那一头的解析读回来。 */
    private fun readBack(config: SimConfig): Map<Int, String> = simServices(config).flatMap { it.characteristics }.associate {
        (it.uuid.mostSignificantBits shr 32).toInt() to parseCharacteristic(it.uuid, it.value.toArray())!!.first().value
    }

    @Test
    fun `ready made devices send values the reader understands`() {
        assertEquals(mapOf(0x2A37 to "72", 0x2A38 to "胸口"), readBack(SimConfig(SimKind.HEART)))
        assertEquals("240", readBack(SimConfig(SimKind.HEART, heartRate = 240))[0x2A37])
        assertEquals("80", readBack(SimConfig(SimKind.BATTERY))[0x2A19])
        val climate = readBack(SimConfig(SimKind.CLIMATE, temperature = -105, humidity = 45))
        assertEquals(-10.5f, climate.getValue(0x2A6E).toFloat(), 1e-3f)
        assertEquals(45f, climate.getValue(0x2A6F).toFloat(), 1e-3f)
        assertEquals("−10.5", temperatureText(-105))
    }

    @Test
    fun `custom characteristics group by service and keep their place`() {
        val a = SimCharacteristic(uuid16(0xFFF0), uuid16(0xFFF1))
        val b = SimCharacteristic(nus, uuid16(0xFFF2))
        val c = SimCharacteristic(uuid16(0xFFF0), uuid16(0xFFF3))
        val list = listOf(a, b, c)
        val services = simServices(SimConfig(SimKind.CUSTOM, custom = list))
        assertEquals(listOf(2, 1), services.map { it.characteristics.size })
        list.forEachIndexed { i, item ->
            val key = customKeys(list)[i]
            assertEquals(item.uuid, services[key.service].characteristics[key.characteristic].uuid)
        }
        assertEquals(HostKey(0, 1), customKeys(list)[2])
        assertEquals(3, customKeys(list).size)
    }

    @Test
    fun `value changes keep the shape, structure changes do not`() {
        val base = simServices(SimConfig(SimKind.HEART))
        assertTrue(sameShape(base, simServices(SimConfig(SimKind.HEART, heartRate = 90))))
        assertFalse(sameShape(base, simServices(SimConfig(SimKind.BATTERY))))
    }

    @Test
    fun `the advert names the services or copies a device`() {
        assertEquals(listOf(uuid16(0x180D).toString()), simAdvertisement(SimConfig(SimKind.HEART)).data.serviceUuids)
        val copied = BleAdData(manufacturerData = listOf(BleManufacturerData(0x004C, BleBytes(ByteArray(23)))))
        val config = SimConfig(SimKind.CUSTOM, copied = CopiedAdvert("x", copied))
        val spec = simAdvertisement(config)
        assertEquals(copied.manufacturerData, spec.data.manufacturerData)
        assertTrue(spec.data.serviceUuids.isEmpty())
        // 只有自定义那一档照抄
        assertTrue(simAdvertisement(config.copy(kind = SimKind.HEART)).data.manufacturerData.isEmpty())
        val many = simAdvertisement(SimConfig(SimKind.CUSTOM, custom = List(5) { SimCharacteristic(UUID(it.toLong(), 1), uuid16(0xFFF1)) }))
        assertTrue(legacyAdvertisingSize(many.data, connectable = true) <= LEGACY_ADVERTISING_MAX_BYTES)
        assertFalse(many.includeName)
        assertTrue(simAdvertisement(SimConfig(withName = true)).includeName)
    }

    @Test
    fun `uuid input takes the short and the full form`() {
        assertEquals(uuid16(0xFFF0), parseUuid(" 0xfff0 "))
        assertEquals(nus, parseUuid("6E400001B5A3F393E0A9E50E24DCCA9E"))
        assertEquals(nus, parseUuid("6e400001-b5a3-f393-e0a9-e50e24dcca9e"))
        assertNull(parseUuid("FFF"))
        assertNull(parseUuid("GGGG"))
    }

    @Test
    fun `custom list survives saving`() {
        val list = listOf(
            SimCharacteristic(nus, uuid16(0xFFF1), read = true, write = true, notify = true, value = bytes(1, 0x3F)),
            SimCharacteristic(uuid16(0xFFF0), nus, read = false, write = true, notify = false),
        )
        assertEquals(list, SimCodec.decode(SimCodec.encode(list)))
        assertTrue(SimCodec.decode(SimCodec.encode(emptyList())).isEmpty())
        assertEquals(1, SimCodec.decode("garbage\n" + SimCodec.encode(list.take(1))).size)
        assertEquals(uuid16(0xFFF2), nextCharacteristic(DEFAULT_CUSTOM).uuid)
    }

    @Test
    fun `packet list shows gaps and only the bytes that changed`() {
        val packets = listOf(BlePacket(0, -50, bytes(1)), BlePacket(100_000_000, -52, bytes(1)), BlePacket(250_000_000, -51, bytes(2)))
        val lines = packetLines(packets, 10)
        assertEquals(listOf(150L, 100L, null), lines.map { it.gapMillis })
        assertEquals(listOf("02", null, "01"), lines.map { it.hex })
        assertEquals(1, packetLines(packets, 1).size)
        assertEquals("h\n0.000,-50,01\n0.100,-52,01\n0.250,-51,02\n", packetCsv(packets, "h"))
    }
}
