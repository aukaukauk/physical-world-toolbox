package dev.toolbox.feature.navmsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsLnavTest {

    private fun decoded(data: ByteArray): LnavResult.Decoded {
        val result = GpsLnav.decode(data)
        assertTrue("应当解出来，实际 $result", result is LnavResult.Decoded)
        return result as LnavResult.Decoded
    }

    @Test
    fun `parity of the preamble word matches the hand computed value`() {
        // d = 0x8B0000、D29* = D30* = 0 → 校验 0b010010，整字 0x22C00012
        val p = GpsLnav.parity(0x8B0000, 0, 0)
        assertEquals(0b010010, p)
        assertEquals(0x22C00012, (0x8B0000 shl 6) or p)
    }

    @Test
    fun `words take the low 30 bits of every 4 bytes`() {
        val data = LnavFrame.pack(List(10) { 0x3FFF_FFFF })
        data[0] = (data[0].toInt() or 0xC0).toByte()
        val words = checkNotNull(GpsLnav.words(data))
        words.forEach { assertEquals(0x3FFF_FFFF, it) }
        assertEquals(null, GpsLnav.words(ByteArray(39)))
    }

    @Test
    fun `subframe 1 decodes week health iodc and clock terms`() {
        val sf = decoded(LnavFrame.clock(week10 = 240, iodc = 0x1A5, tow = 6_000).bytes()).subframe as LnavClock
        assertEquals(6_000L, sf.tow)
        assertEquals(240, sf.week10)
        assertEquals(2288, GpsCalendar.fullWeek(sf.week10, 10, 2288))
        assertEquals(2, sf.uraIndex)
        assertEquals(0, sf.health)
        assertEquals(0x1A5, sf.iodc)
        assertEquals(Math.scalb(-11.0, -31), sf.tgd, 0.0)
        assertEquals(27_000L * 16, sf.toc)
        assertEquals(0.0, sf.af2, 0.0)
        assertEquals(Math.scalb(-10.0, -43), sf.af1, 0.0)
        assertEquals(Math.scalb(12_345.0, -31), sf.af0, 0.0)
    }

    @Test
    fun `subframe 2 gives the semi major axis and eccentricity`() {
        val sf = decoded(LnavFrame.ephemeris2(iode = 0xA5).bytes()).subframe as LnavEphemeris2
        assertEquals(0xA5, sf.iode)
        assertEquals(Math.scalb(-1_234.0, -5), sf.crs, 0.0)
        assertEquals(Math.scalb(12_000.0, -43), sf.deltaN, 0.0)
        assertEquals(Math.scalb(-1_000_000_000.0, -31), sf.m0, 0.0)
        assertEquals(Math.scalb(-500.0, -29), sf.cuc, 0.0)
        assertEquals(0.0123, sf.e, 1e-9)
        assertEquals(Math.scalb(600.0, -29), sf.cus, 0.0)
        assertEquals(5153.6, sf.sqrtA, 1e-5)
        assertEquals(26_559.59, sf.sqrtA * sf.sqrtA / 1000.0, 0.01)
        assertEquals(27_000L * 16, sf.toe)
    }

    @Test
    fun `subframe 3 gives the inclination`() {
        val sf = decoded(LnavFrame.ephemeris3(iode = 0xA5, i0Deg = 55.1).bytes()).subframe as LnavEphemeris3
        assertEquals(0xA5, sf.iode)
        assertEquals(55.1, sf.i0 * 180.0, 1e-6)
        assertEquals(Math.scalb(100.0, -29), sf.cic, 0.0)
        assertEquals(Math.scalb(-1_500_000_000.0, -31), sf.omega0, 0.0)
        assertEquals(Math.scalb(-77.0, -29), sf.cis, 0.0)
        assertEquals(Math.scalb(9_000.0, -5), sf.crc, 0.0)
        assertEquals(Math.scalb(1_234_567_890.0, -31), sf.omega, 0.0)
        assertEquals(Math.scalb(-20_000.0, -43), sf.omegaDot, 0.0)
        assertEquals(Math.scalb(-300.0, -43), sf.idot, 0.0)
    }

    @Test
    fun `page 18 gives the ionosphere and the leap second announcement`() {
        val sf = decoded(LnavFrame.ionoUtc().bytes()).subframe as LnavIonoUtc
        assertEquals(1.1176e-8, sf.alpha[0], 1e-11)
        assertEquals(7.4506e-9, sf.alpha[1], 1e-12)
        assertEquals(-5.9605e-8, sf.alpha[2], 1e-11)
        assertEquals(-5.9605e-8, sf.alpha[3], 1e-11)
        assertEquals(90_112.0, sf.beta[0], 0.0)
        assertEquals(0.0, sf.beta[1], 0.0)
        assertEquals(-196_608.0, sf.beta[2], 0.0)
        assertEquals(-65_536.0, sf.beta[3], 0.0)
        assertEquals(Math.scalb(5.0, -50), sf.a1, 0.0)
        assertEquals(Math.scalb(-12.0, -30), sf.a0, 0.0)
        assertEquals(147L * 4096, sf.tot)
        assertEquals(0x30, sf.wnt)
        assertEquals(18, sf.deltaTls)
        assertEquals(2300 % 256, sf.wnLsf)
        assertEquals(7, sf.dn)
        assertEquals(19, sf.deltaTlsf)
        // 第 2300 周的第 7 天（周六）末尾生效
        val week = GpsCalendar.fullWeek(sf.wnLsf, 8, 2288)
        assertEquals(2300, week)
        assertEquals("2024-02-10", NavFormat.date(GpsCalendar.leapEpochDay(week, sf.dn)))
    }

    @Test
    fun `other pages of subframes 4 and 5 only report the sv id`() {
        val page = decoded(LnavFrame.almanac(5, 17).bytes()).subframe as LnavPage
        assertEquals(5, page.subframeId)
        assertEquals(17, page.svId)
        assertEquals(1, page.dataId)
    }

    @Test
    fun `both bit polarity conventions and a fully inverted frame decode to the same fields`() {
        val frame = LnavFrame.ephemeris2(iode = 0x3C)
        val restored = frame.bytes(LnavPolarity.RESTORED)
        val transmitted = frame.bytes(LnavPolarity.TRANSMITTED)
        val inverted = frame.bytes(LnavPolarity.TRANSMITTED, invert = true)
        // 这组数据里有 D30* = 1 的字，两种打包确实不同
        assertFalse(restored.contentEquals(transmitted))

        val a = decoded(restored)
        val b = decoded(transmitted)
        val c = decoded(inverted)
        assertEquals(LnavPolarity.RESTORED, a.polarity)
        assertEquals(LnavPolarity.TRANSMITTED, b.polarity)
        assertFalse(a.inverted)
        assertTrue(c.inverted)
        assertEquals(a.subframe, b.subframe)
        assertEquals(a.subframe, c.subframe)
    }

    @Test
    fun `flipping any single bit fails the parity check`() {
        val good = LnavFrame.ephemeris3(iode = 7).bytes()
        // 第 2–10 字（第 1 字里的前导另有测试）的每一个数据位和校验位
        for (word in 1 until 10) {
            for (bit in 0 until 30) {
                val data = good.copyOf()
                val index = word * 32 + 2 + bit
                data[index ushr 3] = (data[index ushr 3].toInt() xor (1 shl (7 - (index and 7)))).toByte()
                assertSame("字 $word 位 $bit", LnavResult.ParityFailed, GpsLnav.decode(data))
            }
        }
    }

    @Test
    fun `unknown preamble or wrong length is not recognised`() {
        val data = LnavFrame.clock(240, 1).bytes()
        // 前导改成 0x8A
        data[0] = (data[0].toInt() and 0xC0 or (0x8A ushr 2)).toByte()
        data[1] = (data[1].toInt() and 0x3F or ((0x8A and 3) shl 6)).toByte()
        assertSame(LnavResult.BadFormat, GpsLnav.decode(data))
        assertSame(LnavResult.BadFormat, GpsLnav.decode(ByteArray(39)))
        assertSame(LnavResult.BadFormat, GpsLnav.decode(ByteArray(41)))
    }

    @Test
    fun `trusting the chip decodes a frame with cleared parity only when the subframe id agrees`() {
        val words = LnavFrame.clock(240, 3).words(LnavPolarity.RESTORED).map { it and 0x3FFF_FFC0 }
        val data = LnavFrame.pack(words)
        assertSame(LnavResult.ParityFailed, GpsLnav.decode(data))
        assertSame(LnavResult.ParityFailed, GpsLnav.decode(data, trustSubframe = 2))
        val trusted = GpsLnav.decode(data, trustSubframe = 1) as LnavResult.Decoded
        assertTrue(trusted.trusted)
        assertEquals(240, (trusted.subframe as LnavClock).week10)
    }
}
