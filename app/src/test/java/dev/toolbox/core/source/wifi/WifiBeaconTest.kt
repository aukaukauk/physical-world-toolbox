package dev.toolbox.core.source.wifi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class WifiBeaconTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun el(id: Int, vararg body: Int) = RawElement(id, 0, bytes(*body))

    private fun ext(idExt: Int, body: ByteArray) = RawElement(255, idExt, body)

    private fun parse(vararg e: RawElement) = parseBeacon(e.toList())

    @Test
    fun `country code needs two capital letters`() {
        assertEquals("CN", parse(el(7, 0x43, 0x4E, 0x20)).countryCode)
        assertNull(parse(el(7, 0x31, 0x32, 0x20)).countryCode)
        assertNull(parse(el(7, 0x43)).countryCode)
    }

    @Test
    fun `bss load gives stations and utilization`() {
        val b = parse(el(11, 0x05, 0x00, 0x80, 0x00, 0x00))
        assertEquals(5, b.stationCount)
        assertEquals(0.502f, b.channelUtilization!!, 0.001f)
        // 太短当没有
        val short = parse(el(11, 0x05, 0x00, 0x80, 0x00))
        assertNull(short.stationCount)
        assertNull(short.channelUtilization)
    }

    @Test
    fun `ht streams are the last non zero byte of the mcs set`() {
        assertEquals(2, parse(el(45, 0, 0, 0, 0xFF, 0xFF, 0, 0)).streams)
        assertEquals(4, parse(el(45, 0, 0, 0, 0xFF, 0, 0, 0x01)).streams)
        assertNull(parse(el(45, 0, 0, 0, 0, 0, 0, 0)).streams)
        assertNull(parse(el(45, 0, 0, 0, 0xFF, 0xFF, 0)).streams)
    }

    @Test
    fun `vht streams come from the rx mcs map`() {
        assertEquals(2, parse(el(191, 0, 0, 0, 0, 0xFA, 0xFF)).streams)
        assertNull(parse(el(191, 0, 0, 0, 0, 0xFF, 0xFF)).streams)
        assertNull(parse(el(191, 0, 0, 0, 0, 0xFA)).streams)
    }

    @Test
    fun `he streams sit at offset seventeen of the extension body`() {
        val he = ByteArray(19).also {
            it[17] = 0xEA.toByte()
            it[18] = 0xFF.toByte()
        }
        val b = parse(ext(35, he))
        assertEquals(3, b.streams)
        assertTrue(b.he)
        val short = parse(ext(35, ByteArray(18)))
        assertNull(short.streams)
        assertTrue(short.he)
    }

    @Test
    fun `streams take the largest of ht vht and he`() {
        val b = parse(el(45, 0, 0, 0, 0xFF, 0, 0, 0), el(191, 0, 0, 0, 0, 0xEA, 0xFF))
        assertEquals(3, b.streams)
    }

    @Test
    fun `mcs map stream count`() {
        assertEquals(8, mcsMapStreams(0x0000))
        assertEquals(1, mcsMapStreams(0xFFFE))
        assertNull(mcsMapStreams(0xFFFF))
    }

    @Test
    fun `wifi 7 and multi link extensions`() {
        val b = parse(ext(108, ByteArray(2)), ext(107, ByteArray(4)))
        assertTrue(b.eht)
        assertTrue(b.multiLink)
        assertFalse(parse(ext(106, ByteArray(2))).eht)
    }

    @Test
    fun `roaming capabilities`() {
        val b = parse(el(70, 0, 0, 0, 0, 0), el(54, 0, 0, 0))
        assertTrue(b.has11k)
        assertTrue(b.has11r)
        assertFalse(b.has11v)
        assertTrue(parse(el(127, 0x00, 0x00, 0x08)).has11v)
        assertFalse(parse(el(127, 0x00, 0x00)).has11v)
        assertFalse(parse(el(127, 0x00, 0x00, 0x04)).has11v)
    }

    @Test
    fun `wps model strings`() {
        val b = parse(el(221, 0x00, 0x50, 0xF2, 0x04, 0x10, 0x21, 0x00, 0x03, 0x41, 0x42, 0x43, 0x10, 0x23, 0x00, 0x02, 0x58, 0x59))
        val wps = assertNotNullWps(b)
        assertEquals("ABC", wps.manufacturer)
        assertEquals("XY", wps.modelName)
        assertNull(wps.modelNumber)
        assertNull(wps.deviceName)
        // WPS 本身不算厂商标记
        assertTrue(b.vendorOuis.isEmpty())
    }

    @Test
    fun `wps stops at a length that runs past the end`() {
        val b = parse(el(221, 0x00, 0x50, 0xF2, 0x04, 0x10, 0x21, 0x00, 0x03, 0x41, 0x42, 0x43, 0x10, 0x23, 0x00, 0x09, 0x58, 0x59))
        val wps = assertNotNullWps(b)
        assertEquals("ABC", wps.manufacturer)
        assertNull(wps.modelName)
    }

    @Test
    fun `wps strings drop control characters and blanks`() {
        // 设备名「 A\u0000B 」→「AB」；型号编号全是空白 → 没有
        val b = parse(
            el(221, 0x00, 0x50, 0xF2, 0x04, 0x10, 0x11, 0x00, 0x05, 0x20, 0x41, 0x00, 0x42, 0x20, 0x10, 0x24, 0x00, 0x02, 0x20, 0x20),
        )
        val wps = assertNotNullWps(b)
        assertEquals("AB", wps.deviceName)
        assertNull(wps.modelNumber)
    }

    @Test
    fun `wps text is cut to sixty four characters`() {
        val long = ByteArray(100) { 'a'.code.toByte() }
        assertEquals(64, wpsText(long, 0, long.size)!!.length)
        val chinese = "路".repeat(70).toByteArray(Charsets.UTF_8)
        assertEquals("路".repeat(64), wpsText(chinese, 0, chinese.size))
    }

    @Test
    fun `wps element without known attributes is no wps`() {
        assertNull(parse(el(221, 0x00, 0x50, 0xF2, 0x04, 0x10, 0x42, 0x00, 0x01, 0x31)).wps)
    }

    @Test
    fun `vendor marks keep chip vendors and skip standard ones`() {
        val b = parse(
            el(221, 0x00, 0x10, 0x18, 0x02, 0x00),
            el(221, 0x50, 0x6F, 0x9A, 0x09, 0x00),
            el(221, 0x00, 0x0F, 0xAC, 0x01),
            el(221, 0x00, 0x50, 0xF2, 0x02, 0x01),
            el(221, 0x00, 0x10, 0x18, 0x01),
            el(221, 0x00, 0x03, 0x7F, 0x01),
            // 不够 4 字节，不算
            el(221, 0x00, 0xE0, 0x4C),
        )
        assertEquals(listOf(0x001018, 0x00037F), b.vendorOuis)
    }

    @Test
    fun `first element of a kind wins`() {
        assertEquals("CN", parse(el(7, 0x43, 0x4E, 0x20), el(7, 0x55, 0x53, 0x20)).countryCode)
    }

    @Test
    fun `no elements gives an empty beacon`() {
        assertEquals(WifiBeacon(), parseBeacon(emptyList()))
    }

    @Test
    fun `random bytes never throw`() {
        val random = Random(1)
        val ids = intArrayOf(7, 11, 45, 54, 70, 127, 191, 221, 255)
        repeat(200) {
            val elements = List(random.nextInt(0, 12)) {
                val id = if (random.nextBoolean()) ids[random.nextInt(ids.size)] else random.nextInt(0, 256)
                val ext = if (random.nextBoolean()) intArrayOf(35, 107, 108)[random.nextInt(3)] else random.nextInt(0, 256)
                val body = random.nextBytes(random.nextInt(0, 40))
                // 一半的厂商元素做成 WPS 的开头，让解析走到属性那一层
                if (id == 221 && body.size >= 4 && random.nextBoolean()) {
                    body[0] = 0x00
                    body[1] = 0x50
                    body[2] = 0xF2.toByte()
                    body[3] = 0x04
                }
                RawElement(id, ext, body)
            }
            parseBeacon(elements)
        }
    }

    private fun assertNotNullWps(b: WifiBeacon): WpsInfo {
        assertNotNull(b.wps)
        return b.wps!!
    }
}
