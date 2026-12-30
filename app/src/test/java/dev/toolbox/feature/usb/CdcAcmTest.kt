package dev.toolbox.feature.usb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CdcAcmTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private val notify = EndpointDescriptor(0x81, 0x03, 8, 16)
    private val bulkOut = EndpointDescriptor(0x02, 0x02, 64, 0)
    private val bulkIn = EndpointDescriptor(0x82, 0x02, 64, 0)

    private fun control(id: Int) = UsbInterfaceInfo(id, 0, CdcAcm.CLASS_COMM, CdcAcm.SUBCLASS_ACM, 0x01, endpoints = listOf(notify))
    private fun data(id: Int, alt: Int = 0, eps: List<EndpointDescriptor> = listOf(bulkOut, bulkIn)) =
        UsbInterfaceInfo(id, alt, CdcAcm.CLASS_DATA, 0, 0, endpoints = eps)

    private val pico = listOf(control(0), data(1))

    // ── 线路编码 ──

    @Test
    fun encodesDefaultLineCoding() {
        // 115200 = 0x0001C200，小端；停止位 1（代码 0）、无校验、8 位
        assertArrayEquals(bytes(0x00, 0xC2, 0x01, 0x00, 0x00, 0x00, 0x08), LineCoding().encode())
    }

    @Test
    fun encodesOtherFrames() {
        val coding = LineCoding(baudRate = 9_600, dataBits = 7, parity = Parity.EVEN, stopBits = StopBits.TWO)
        assertArrayEquals(bytes(0x80, 0x25, 0x00, 0x00, 0x02, 0x02, 0x07), coding.encode())
        assertArrayEquals(
            bytes(0x00, 0x10, 0x0E, 0x00, 0x01, 0x01, 0x08),
            LineCoding(921_600, 8, Parity.ODD, StopBits.ONE_AND_HALF).encode(),
        )
    }

    @Test
    fun decodesWhatItEncodes() {
        LineCoding.FRAMES.forEach { frame ->
            LineCoding.BAUD_RATES.forEach { baud ->
                val coding = frame.copy(baudRate = baud)
                assertEquals(coding, LineCoding.decode(coding.encode()))
            }
        }
    }

    @Test
    fun rejectsBadReplies() {
        assertNull(LineCoding.decode(bytes(0x00, 0xC2, 0x01)))
        assertNull(LineCoding.decode(bytes(0x00, 0xC2, 0x01, 0x00, 0x05, 0x00, 0x08)))
        assertNull(LineCoding.decode(bytes(0x00, 0xC2, 0x01, 0x00, 0x00, 0x07, 0x08)))
        assertNull(LineCoding.decode(bytes(0x00, 0xC2, 0x01, 0x00, 0x00, 0x00, 0x09)))
        assertNull(LineCoding.decode(bytes(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x08)))
        // 最高位置位的波特率是负数
        assertNull(LineCoding.decode(bytes(0x00, 0x00, 0x00, 0x80, 0x00, 0x00, 0x08)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidDataBits() {
        LineCoding(dataBits = 9)
    }

    @Test
    fun labels() {
        assertEquals("8N1", LineCoding().frameLabel)
        assertEquals("7E2", LineCoding(dataBits = 7, parity = Parity.EVEN, stopBits = StopBits.TWO).frameLabel)
        assertEquals("8O1.5", LineCoding(parity = Parity.ODD, stopBits = StopBits.ONE_AND_HALF).frameLabel)
        assertEquals("115200 · 8N1", LineCoding().summary)
        assertEquals(listOf("8N1", "8E1", "8O1", "7E1", "8N2"), LineCoding.FRAMES.map { it.frameLabel })
    }

    // ── 控制请求 ──

    @Test
    fun buildsClassRequests() {
        val set = CdcAcm.setLineCoding(2, LineCoding())
        assertEquals(0x21, set.requestType)
        assertEquals(0x20, set.request)
        assertEquals(0, set.value)
        assertEquals(2, set.index)
        assertEquals(7, set.length)
        assertEquals(ControlRequest(0x21, 0x20, 0, 2, LineCoding().encode()), set)

        val get = CdcAcm.getLineCoding(0)
        assertEquals(0xA1, get.requestType)
        assertEquals(0x21, get.request)
        assertEquals(7, get.length)
    }

    @Test
    fun controlLineStateBits() {
        assertEquals(3, CdcAcm.setControlLineState(0, dtr = true, rts = true).value)
        assertEquals(1, CdcAcm.setControlLineState(0, dtr = true, rts = false).value)
        assertEquals(2, CdcAcm.setControlLineState(0, dtr = false, rts = true).value)
        val off = CdcAcm.setControlLineState(4, dtr = false, rts = false)
        assertEquals(0, off.value)
        assertEquals(0x22, off.request)
        assertEquals(4, off.index)
        assertNull(off.data)
        assertEquals(0, off.length)
    }

    @Test
    fun breakDurationIsClamped() {
        assertEquals(0x23, CdcAcm.sendBreak(0, 250).request)
        assertEquals(250, CdcAcm.sendBreak(0, 250).value)
        assertEquals(0xFFFF, CdcAcm.sendBreak(0, 100_000).value)
        assertEquals(0, CdcAcm.sendBreak(0, -5).value)
    }

    @Test
    fun controlRequestComparesDataByContent() {
        val a = ControlRequest(0x21, 0x20, 0, 0, bytes(1, 2, 3))
        val b = ControlRequest(0x21, 0x20, 0, 0, bytes(1, 2, 3))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, ControlRequest(0x21, 0x20, 0, 0, bytes(1, 2, 4)))
        assertNotEquals(a, ControlRequest(0x21, 0x20, 0, 0, null))
    }

    // ── 找接口和端点 ──

    @Test
    fun findsStandardLayout() {
        val layout = CdcAcm.layout(pico)!!
        assertEquals(0, layout.controlInterface)
        assertEquals(1, layout.dataInterface)
        assertEquals(0, layout.dataAlternateSetting)
        assertEquals(0x82, layout.bulkIn.address)
        assertEquals(0x02, layout.bulkOut.address)
        assertEquals(0x81, layout.notify?.address)
    }

    @Test
    fun prefersDataInterfaceRightAfterControl() {
        val layout = CdcAcm.layout(listOf(data(0), control(2), data(3)))!!
        assertEquals(2, layout.controlInterface)
        assertEquals(3, layout.dataInterface)
    }

    @Test
    fun fallsBackToAnyDataInterface() {
        assertEquals(5, CdcAcm.layout(listOf(control(0), data(5)))?.dataInterface)
    }

    @Test
    fun usesAlternateSettingThatHasBulkEndpoints() {
        val layout = CdcAcm.layout(listOf(control(0), data(1, alt = 0, eps = emptyList()), data(1, alt = 1)))!!
        assertEquals(1, layout.dataInterface)
        assertEquals(1, layout.dataAlternateSetting)
    }

    @Test
    fun noLayoutWithoutAcmOrBulkPair() {
        assertNull(CdcAcm.layout(emptyList()))
        assertNull(CdcAcm.layout(listOf(data(1))))
        assertNull(CdcAcm.layout(listOf(control(0), data(1, eps = listOf(bulkIn)))))
        // 通信类但不是 ACM 子类（例如 ECM 网卡）
        assertNull(CdcAcm.layout(listOf(UsbInterfaceInfo(0, 0, CdcAcm.CLASS_COMM, 0x06, 0), data(1))))
    }

    @Test
    fun controlWithoutNotifyEndpointIsFine() {
        val bare = UsbInterfaceInfo(0, 0, CdcAcm.CLASS_COMM, CdcAcm.SUBCLASS_ACM, 0)
        assertNull(CdcAcm.layout(listOf(bare, data(1)))!!.notify)
    }

    // ── 写入分块 ──

    @Test
    fun splitsWritesIntoChunks() {
        fun chunks(size: Int, chunk: Int = CdcAcm.WRITE_CHUNK): List<Int> {
            val lengths = mutableListOf<Int>()
            var total = 0
            val sent = CdcAcm.write(size, chunk) { offset, n, _ ->
                assertEquals(total, offset)
                total += n
                lengths += n
                n
            }
            assertEquals(size, sent)
            return lengths
        }
        assertTrue(chunks(0).isEmpty())
        assertEquals(listOf(4, 4, 2), chunks(10, 4))
        assertEquals(1, chunks(CdcAcm.WRITE_CHUNK).size)
        assertEquals(2, chunks(CdcAcm.WRITE_CHUNK + 1).size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun chunkSizeMustBePositive() {
        CdcAcm.write(3, chunk = 0) { _, _, _ -> 0 }
    }

    @Test
    fun partialWritesDoNotSkipOrRepeatBytes() {
        val input = ByteArray(16_387) { (it xor (it shr 8)).toByte() }
        val random = kotlin.random.Random(83)
        repeat(128) {
            val output = java.io.ByteArrayOutputStream()
            val n = CdcAcm.write(input.size, nanos = { 0L }) { start, count, timeout ->
                assertTrue(count in 1..CdcAcm.WRITE_CHUNK)
                assertEquals(1000, timeout)
                val accepted = random.nextInt(1, count + 1)
                output.write(input, start, accepted)
                accepted
            }
            assertEquals(input.size, n)
            assertArrayEquals(input, output.toByteArray())
        }
    }

    @Test
    fun noProgressErrorAndDeadlineStopAtTheLastAcknowledgedByte() {
        for (last in listOf(0, -1, 8000, -2)) {
            val offsets = mutableListOf<Int>()
            val n = CdcAcm.write(9000, nanos = { 0L }) { start, _, _ ->
                offsets += start
                when {
                    start == 0 -> 4096
                    start == 4096 -> 7
                    last == -2 -> error("断开")
                    else -> last
                }
            }
            assertEquals(4103, n)
            assertEquals(listOf(0, 4096, 4103), offsets)
        }
        var time = 0L
        val waits = mutableListOf<Int>()
        val n = CdcAcm.write(10, nanos = { time }) { _, _, timeout ->
            waits += timeout
            time += 500_100_000L
            1
        }
        assertEquals(2, n)
        assertEquals(listOf(1000, 500), waits)
    }

    @Test
    fun nonDefaultInterfaceMustBeSelectedBeforeOpening() {
        assertTrue(CdcAcm.selectDataInterface(0) { error("默认接口不能切换") })
        assertFalse(CdcAcm.selectDataInterface(1) { false })
        assertTrue(CdcAcm.selectDataInterface(1) { true })
    }

    // ── 串口芯片 ──

    private val vendorSpecific = listOf(
        UsbInterfaceInfo(0, 0, 0xFF, 0x01, 0x02, endpoints = listOf(EndpointDescriptor(0x82, 0x02, 32, 0), EndpointDescriptor(0x02, 0x02, 32, 0))),
    )

    @Test
    fun identifiesSerialChips() {
        assertEquals(SerialChip.CDC_ACM, SerialChips.identify(0x2E8A, 0x000A, pico))
        // CH9102 是 WCH 的，但走标准 CDC-ACM
        assertEquals(SerialChip.CDC_ACM, SerialChips.identify(0x1A86, 0x55D4, pico))
        assertEquals(SerialChip.FTDI, SerialChips.identify(0x0403, 0x6001, vendorSpecific))
        assertEquals(SerialChip.CH34X, SerialChips.identify(0x1A86, 0x7523, vendorSpecific))
        assertEquals(SerialChip.CP210X, SerialChips.identify(0x10C4, 0xEA60, vendorSpecific))
        assertEquals(SerialChip.PL2303, SerialChips.identify(0x067B, 0x2303, vendorSpecific))
        assertNull(SerialChips.identify(0x1A86, 0x1234, vendorSpecific))
        assertNull(SerialChips.identify(0x10C4, 0x8A2A, vendorSpecific))
        assertNull(SerialChips.identify(0x046D, 0x0825, emptyList()))
    }

    @Test
    fun onlyCdcAcmIsSupported() {
        assertTrue(SerialChip.CDC_ACM.supported)
        assertFalse(SerialChip.FTDI.supported)
        assertFalse(SerialChip.CH34X.supported)
        assertFalse(SerialChip.CP210X.supported)
        assertFalse(SerialChip.PL2303.supported)
    }
}
