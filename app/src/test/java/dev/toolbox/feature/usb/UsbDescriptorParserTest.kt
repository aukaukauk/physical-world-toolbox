package dev.toolbox.feature.usb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbDescriptorParserTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    // 一块典型的 CDC-ACM 开发板：复合设备（0xEF / 02 / 01），一个接口关联把两个接口合成串口功能
    private val device = intArrayOf(0x12, 0x01, 0x00, 0x02, 0xEF, 0x02, 0x01, 0x40, 0x8A, 0x2E, 0x0A, 0x00, 0x00, 0x01, 0x01, 0x02, 0x03, 0x01)
    private val config = intArrayOf(0x09, 0x02, 0x4B, 0x00, 0x02, 0x01, 0x00, 0x80, 0xFA)
    private val iad = intArrayOf(0x08, 0x0B, 0x00, 0x02, 0x02, 0x02, 0x00, 0x00)
    private val control = intArrayOf(0x09, 0x04, 0x00, 0x00, 0x01, 0x02, 0x02, 0x00, 0x04)
    private val functional = intArrayOf(
        0x05, 0x24, 0x00, 0x20, 0x01, // 头
        0x05, 0x24, 0x01, 0x00, 0x01, // 调用管理
        0x04, 0x24, 0x02, 0x02, // ACM
        0x05, 0x24, 0x06, 0x00, 0x01, // 联合：控制 0、从属 1
    )
    private val notify = intArrayOf(0x07, 0x05, 0x81, 0x03, 0x08, 0x00, 0x10)
    private val data = intArrayOf(0x09, 0x04, 0x01, 0x00, 0x02, 0x0A, 0x00, 0x00, 0x00)
    private val bulkOut = intArrayOf(0x07, 0x05, 0x02, 0x02, 0x40, 0x00, 0x00)
    private val bulkIn = intArrayOf(0x07, 0x05, 0x82, 0x02, 0x40, 0x00, 0x00)

    private val full = device + config + iad + control + functional + notify + data + bulkOut + bulkIn

    @Test
    fun parsesDeviceDescriptor() {
        val d = UsbDescriptorParser.parse(bytes(*full)).device!!
        assertEquals(0x0200, d.usbVersion)
        assertEquals(0xEF, d.deviceClass)
        assertEquals(0x02, d.deviceSubclass)
        assertEquals(0x01, d.deviceProtocol)
        assertEquals(64, d.maxPacketSize0)
        assertEquals(0x2E8A, d.vendorId)
        assertEquals(0x000A, d.productId)
        assertEquals(0x0100, d.deviceVersion)
        assertEquals(1, d.manufacturerIndex)
        assertEquals(2, d.productIndex)
        assertEquals(3, d.serialIndex)
        assertEquals(1, d.configurationCount)
    }

    @Test
    fun parsesConfigurationInterfacesAndEndpoints() {
        val parsed = UsbDescriptorParser.parse(bytes(*full))
        assertFalse(parsed.truncated)
        assertEquals(0, parsed.skipped)
        assertEquals(93, parsed.byteCount)
        val c = parsed.configurations.single()
        assertEquals(75, c.totalLength)
        assertEquals(2, c.interfaceCount)
        assertEquals(1, c.value)
        assertFalse(c.selfPowered)
        assertFalse(c.remoteWakeup)
        assertEquals(500, c.maxPowerMilliAmps(superSpeed = false))
        assertEquals(2000, c.maxPowerMilliAmps(superSpeed = true))

        val association = c.associations.single()
        assertEquals(0, association.firstInterface)
        assertEquals(2, association.interfaceCount)
        assertEquals(0x02, association.functionClass)

        assertEquals(2, c.interfaces.size)
        val ctrl = c.interfaces[0]
        assertEquals(0x02, ctrl.interfaceClass)
        assertEquals(0x02, ctrl.interfaceSubclass)
        assertEquals(4, ctrl.nameIndex)
        assertEquals(listOf(0x00, 0x01, 0x02, 0x06), ctrl.functional.map { it.subtype })
        assertEquals(listOf(0x00, 0x01), ctrl.functional.last().payload)
        val ep = ctrl.endpoints.single()
        assertEquals(0x81, ep.address)
        assertTrue(ep.isIn)
        assertEquals(1, ep.number)
        assertEquals(EndpointType.INTERRUPT, ep.type)
        assertEquals(8, ep.packetSize)
        assertEquals(16, ep.interval)

        val dataIf = c.interfaces[1]
        assertEquals(0x0A, dataIf.interfaceClass)
        assertEquals(listOf(0x02, 0x82), dataIf.endpoints.map { it.address })
        assertTrue(dataIf.endpoints.all { it.type == EndpointType.BULK && it.packetSize == 64 })
        assertEquals(3, parsed.endpoints.size)
    }

    @Test
    fun stopsAtTruncatedDescriptorAndKeepsWhatWasRead() {
        // 控制接口后面的头描述符说有 5 字节，只剩 3 字节
        val parsed = UsbDescriptorParser.parse(bytes(*(device + config + control + intArrayOf(0x05, 0x24, 0x00))))
        assertTrue(parsed.truncated)
        assertEquals(1, parsed.configurations.single().interfaces.size)
        assertTrue(parsed.configurations.single().interfaces.single().functional.isEmpty())
    }

    @Test
    fun lengthBelowTwoIsTruncation() {
        val parsed = UsbDescriptorParser.parse(bytes(*(device + intArrayOf(0x01, 0x01))))
        assertTrue(parsed.truncated)
        assertEquals(0x2E8A, parsed.device?.vendorId)
        assertTrue(parsed.configurations.isEmpty())
    }

    @Test
    fun countsUnknownAndOrphanDescriptors() {
        val hid = intArrayOf(0x09, 0x21, 0x11, 0x01, 0x00, 0x01, 0x22, 0x3F, 0x00)
        // 接口之前的端点没有归属，也算跳过
        val parsed = UsbDescriptorParser.parse(bytes(*(device + config + notify + control + hid + notify)))
        assertEquals(2, parsed.skipped)
        assertFalse(parsed.truncated)
        assertEquals(1, parsed.configurations.single().interfaces.single().endpoints.size)
    }

    @Test
    fun shortKnownDescriptorIsSkipped() {
        // 只有 4 字节的「设备描述符」
        val parsed = UsbDescriptorParser.parse(bytes(0x04, 0x01, 0x00, 0x02))
        assertNull(parsed.device)
        assertEquals(1, parsed.skipped)
    }

    @Test
    fun emptyInput() {
        val parsed = UsbDescriptorParser.parse(ByteArray(0))
        assertNull(parsed.device)
        assertTrue(parsed.configurations.isEmpty())
        assertFalse(parsed.truncated)
        assertEquals(0, parsed.byteCount)
    }

    @Test
    fun parsesStringDescriptor() {
        val pico = bytes(0x0A, 0x03, 0x50, 0x00, 0x69, 0x00, 0x63, 0x00, 0x6F, 0x00)
        assertEquals("Pico", UsbDescriptorParser.parseString(pico))
        // 控制传输只读回来 6 字节
        assertEquals("Pi", UsbDescriptorParser.parseString(pico, 6))
        assertEquals("温度", UsbDescriptorParser.parseString(bytes(0x06, 0x03, 0x29, 0x6E, 0xA6, 0x5E)))
        assertNull(UsbDescriptorParser.parseString(bytes(0x0A, 0x02, 0x50, 0x00)))
        assertNull(UsbDescriptorParser.parseString(bytes(0x02, 0x03)))
        assertNull(UsbDescriptorParser.parseString(bytes(0x04, 0x03, 0x20, 0x00)))
        assertNull(UsbDescriptorParser.parseString(bytes(0x04)))
    }

    @Test
    fun formatsVersions() {
        assertEquals("2.0", UsbVersions.usb(0x0200))
        assertEquals("1.1", UsbVersions.usb(0x0110))
        assertEquals("2.0.1", UsbVersions.usb(0x0201))
        assertEquals("3.2", UsbVersions.usb(0x0320))
        assertEquals("10.0", UsbVersions.usb(0x1000))
        assertEquals("1.00", UsbVersions.device(0x0100))
        assertEquals("2.64", UsbVersions.device(0x0264))
        assertEquals("2E8A", UsbVersions.hex4(0x2E8A))
        assertEquals("000A", UsbVersions.hex4(0x000A))
        assertEquals("0xEF", UsbVersions.hex2(0xEF))
        assertEquals("0x02", UsbVersions.hex2(0x102))
    }

    @Test
    fun endpointPacketSizeAndExtraTransactions() {
        val ep = EndpointDescriptor(address = 0x83, attributes = 0x01, maxPacketSize = 0x1400, interval = 1)
        assertEquals(3, ep.number)
        assertTrue(ep.isIn)
        assertEquals(EndpointType.ISOCHRONOUS, ep.type)
        assertEquals(1024, ep.packetSize)
        assertEquals(2, ep.extraTransactions)
        assertFalse(EndpointDescriptor(0x02, 0x02, 64, 0).isIn)
    }

    private fun bulk(size: Int) = EndpointDescriptor(0x82, 0x02, size, 0)
    private fun interrupt(size: Int) = EndpointDescriptor(0x81, 0x03, size, 10)
    private fun dev(version: Int, ep0: Int) = DeviceDescriptor(version, 0, 0, 0, ep0, 0, 0, 0, 0, 0, 0, 1)

    @Test
    fun guessesSpeedFromPacketSizes() {
        assertEquals(UsbSpeedGuess.SUPER, UsbSpeed.guess(dev(0x0320, 9), emptyList()))
        assertEquals(UsbSpeedGuess.SUPER, UsbSpeed.guess(null, listOf(bulk(1024))))
        assertEquals(UsbSpeedGuess.HIGH, UsbSpeed.guess(dev(0x0200, 64), listOf(bulk(512))))
        assertEquals(UsbSpeedGuess.HIGH, UsbSpeed.guess(null, listOf(interrupt(1024))))
        assertEquals(UsbSpeedGuess.HIGH, UsbSpeed.guess(null, listOf(EndpointDescriptor(0x81, 0x01, 0x0C00, 1))))
        assertEquals(UsbSpeedGuess.FULL, UsbSpeed.guess(dev(0x0200, 64), listOf(bulk(64), interrupt(8))))
        assertEquals(UsbSpeedGuess.LOW_OR_FULL, UsbSpeed.guess(dev(0x0110, 8), listOf(interrupt(8))))
        assertEquals(UsbSpeedGuess.LOW_OR_FULL, UsbSpeed.guess(null, listOf(interrupt(4))))
        assertEquals(UsbSpeedGuess.UNKNOWN, UsbSpeed.guess(dev(0x0200, 64), listOf(interrupt(8))))
        assertEquals(UsbSpeedGuess.UNKNOWN, UsbSpeed.guess(null, emptyList()))
    }
}
