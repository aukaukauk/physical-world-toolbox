package dev.toolbox.core.gatt

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GattValuesTest {
    private fun bytes(hex: String) = hex.replace(" ", "").hexToByteArray()
    private fun fields(id: Int, hex: String) = requireNotNull(parseCharacteristic(uuid16(id), bytes(hex)))

    @Test fun namesUseTheEntireBluetoothBaseAndKeepVendorIdsSeparate() {
        // Bluetooth SIG Assigned Numbers §3.4、3.7、3.8；Nordic UART Service 的服务和 RX/TX。
        for (number in listOf(0, 0x180d, 0xffff)) assertEquals(number, uuid16(number).shortOrNull())
        assertEquals(UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb"), uuid16(0x2a37))
        assertNull(UUID.fromString("00012a37-0000-1000-8000-00805f9b34fb").shortOrNull())
        assertNull(UUID.fromString("00002a37-0000-1000-8000-00805f9b34fc").shortOrNull())
        for (invalid in listOf(-1, 65536)) org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { uuid16(invalid) }
        assertEquals("心率", GattNames.service(uuid16(0x180d))?.chinese)
        assertEquals("Blood Pressure Measurement", GattNames.characteristic(uuid16(0x2a35))?.english)
        assertEquals("Characteristic Presentation Format", GattNames.descriptor(uuid16(0x2904))?.english)
        assertNull(GattNames.service(uuid16(0x2a37)))
        assertNull(GattNames.characteristic(uuid16(0x2902)))
        assertNull(GattNames.descriptor(uuid16(0x1810)))
        fun uart(index: Int) = UUID.fromString("6e40000$index-b5a3-f393-e0a9-e50e24dcca9e")
        assertEquals("Nordic UART Service", GattNames.service(uart(1))?.english)
        assertEquals("Nordic UART RX", GattNames.characteristic(uart(2))?.english)
        assertEquals("Nordic UART TX", GattNames.characteristic(uart(3))?.english)
    }

    @Test fun decimalMedicalFloatSpecialValuesRequireZeroExponent() {
        // Bluetooth SIG GATT Specification Supplement §2.1.1 的五个特殊值。
        for (raw in 0x07fe..0x0802) {
            assertNull(ieee11073SFloat(byteArrayOf(raw.toByte(), (raw shr 8).toByte()), 0))
            val long = raw + 0x7ff800
            // 32 位特殊值从 0x007FFFFE 连续到 0x00800002。
            assertNull(ieee11073Float(byteArrayOf(long.toByte(), (long shr 8).toByte(), (long shr 16).toByte(), 0), 0))
        }
        assertEquals(36.5, ieee11073Float(bytes("00 6D 01 00 FF"), 1)!!, 1e-10)
        assertEquals(-5.5, ieee11073SFloat(bytes("00 C9 FF"), 1)!!, 1e-10)
        assertEquals(20470.0, ieee11073SFloat(bytes("FF 17"), 0)!!, 0.0)
        assertNull(ieee11073Float(ByteArray(3), 0))
        assertNull(ieee11073SFloat(ByteArray(4), Int.MAX_VALUE))
        assertNull(ieee11073Float(ByteArray(4), -1))
    }

    @Test fun rawViewsRejectBrokenUtf8AndPreserveIntegerSign() {
        val sixteen = rawViews(bytes("FE FF")).associate { it.label to it.value }
        assertEquals("FE FF", sixteen["十六进制"])
        assertEquals("-2", sixteen["sint16"])
        assertEquals("65534", sixteen["uint16"])
        assertNull(sixteen["UTF-8"])
        assertEquals("中文", rawViews("中文".toByteArray()).single { it.label == "UTF-8" }.value)
        assertTrue(rawViews(bytes("00 0A")).none { it.label == "UTF-8" })
        assertEquals("1.0", rawViews(bytes("00 00 80 3F")).single { it.label == "float32" }.value)
        assertEquals("-128", rawViews(bytes("80")).single { it.label == "sint8" }.value)
        assertEquals("", rawViews(byteArrayOf()).single().value)
    }

    @Test fun presentationFormatAppliesTheExponentToIntegersOnly() {
        // Bluetooth Core Vol 3 Part G §3.3.3.5：{格式、指数、单位、小端命名空间说明}。
        fun parse(value: String, format: String) = parseWithPresentationFormat(bytes(value), bytes(format))
        assertEquals(GattField("特征值", "-12.3", "°C"), parse("85 FF", "0E FF 2F 27 01 00 00"))
        assertEquals("4095", parse("FF 0F", "05 00 00 27 01 00 00")?.value)
        assertEquals("-1", parse("FF 0F", "0D 00 00 27 01 00 00")?.value)
        assertEquals("18446744073709551615", parse("FF".repeat(8), "0A 00 00 27 01 00 00")?.value)
        assertEquals("1.0", parse("00 00 80 3F", "14 FE 00 27 01 00 00")?.value)
        assertEquals("36.5", parse("6D F1", "16 00 2F 27 01 00 00")?.value)
        assertEquals("中", parse("2D 4E", "1A 00 00 27 01 00 00")?.value)
        assertEquals("是", parse("01", "01 00 00 27 01 00 00")?.value)
        assertNull(parse("02", "01 00 00 27 01 00 00"))
        assertNull(parse("FF", "19 00 00 27 01 00 00"))
        assertNull(parse("", "06 00 00 27 01 00 00"))
        assertNull(parse("01", "FF 00 00 27 01 00 00"))
        assertNull(parse("01", "04 00"))
    }

    @Test fun heartRateSupportsBothWidthsContactEnergyAndAllRrIntervals() {
        // HRS §3.1.1，0x1F 指明 uint16、接触、能量和 RR，RR 单位 1/1024 s。
        val data = fields(0x2a37, "1F 2C01 F401 0004 0002")
        assertEquals(listOf("300", "已接触", "500", "1", "0.5"), data.map { it.value })
        assertEquals(listOf("次/分", null, "kJ", "s", "s"), data.map { it.unit })
        assertEquals("72", fields(0x2a37, "00 48").first().value)
        assertEquals("未接触", fields(0x2a37, "04 48")[1].value)
        for (bad in listOf("01 FF", "10 48", "10 48 00", "00 48 FF")) {
            assertNull(parseCharacteristic(uuid16(0x2a37), bytes(bad)))
        }
    }

    @Test fun scalarSensorAndDeviceInformationCharacteristics() {
        // GSS 的 Temperature、Humidity、Pressure、Battery Level、PnP ID 和 Appearance 定义。
        assertEquals(GattField("气压", "101325", "Pa"), fields(0x2a6d, "02 76 0F 00").single())
        assertEquals(GattField("温度", "-5.5", "°C"), fields(0x2a6e, "DA FD").single())
        assertEquals("50", fields(0x2a6f, "88 13").single().value)
        assertEquals("未知", fields(0x2a6e, "00 80").single().value)
        assertEquals("未知", fields(0x2a6f, "FF FF").single().value)
        assertEquals("84", fields(0x2a19, "54").single().value)
        for (id in 0x2a24..0x2a29) assertEquals("设备", parseCharacteristic(uuid16(id), "设备".toByteArray())!!.single().value)
        assertEquals(listOf("USB-IF","0x1234","0x5678","0x0102"), fields(0x2a50, "02 34 12 78 56 02 01").map { it.value })
        assertEquals(listOf("0x0341","13","1"), fields(0x2a01, "41 03").map { it.value })
        assertNull(parseCharacteristic(uuid16(0x2a6f), bytes("01")))
        assertNull(parseCharacteristic(uuid16(0x2a24), bytes("FF")))
        assertNull(parseCharacteristic(UUID.randomUUID(), byteArrayOf()))
    }

    @Test fun thermometerAndClockRespectOptionalFieldsAndUnknownDates() {
        // HTS §3.1 和 CTS §3.1，使用闰日以及 1/256 秒字段。
        val temp = fields(0x2a1c, "07 6D 01 00 FF E8 07 02 1D 0C 22 38 06")
        assertEquals(GattField("体温", "36.5", "°F"), temp[0])
        assertEquals("2024-02-29 12:34:56", temp[1].value)
        assertEquals("口腔", temp[2].value)
        assertEquals("未知", fields(0x2a1c, "00 FF FF 7F 00").single().value)
        val clock = fields(0x2a2b, "E8 07 02 1D 0C 22 38 04 80 05")
        assertEquals(listOf("2024-02-29 12:34:56","星期四","0.5","手动设置、时区变更"), clock.map { it.value })
        assertEquals("????-??-?? 00:00:00", fields(0x2a2b, "00".repeat(10)).first().value)
        assertNull(parseCharacteristic(uuid16(0x2a2b), bytes("E7 07 02 1D 00 00 00 00 00 00")))
    }

    @Test fun cyclingAndRunningKeepCountsAndTimeUnits() {
        // CSCS §3.1 和 RSCS §3.1，计数器按无符号小端；单帧事件不能推算骑行速度。
        val cycling = fields(0x2a5b, "03 FFFFFFFF 0004 FFFF 0002")
        assertEquals(listOf("4294967295","1","65535","0.5"), cycling.map { it.value })
        val running = fields(0x2a53, "07 8001 5A 7D00 D2040000")
        assertEquals(listOf("1.5","90","1.25","123.4","跑步"), running.map { it.value })
        assertEquals("步行", fields(0x2a53, "00 0001 50").last().value)
        assertNull(parseCharacteristic(uuid16(0x2a5b), bytes("01 00")))
        assertNull(parseCharacteristic(uuid16(0x2a53), bytes("01 00 01 50")))
    }
}
