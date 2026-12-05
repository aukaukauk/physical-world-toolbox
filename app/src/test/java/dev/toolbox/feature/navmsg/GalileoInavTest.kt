package dev.toolbox.feature.navmsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GalileoInavTest {

    private fun decoded(data: ByteArray): InavWord {
        val result = GalileoInav.decode(data)
        assertTrue("应当解出来，实际 $result", result is InavResult.Decoded)
        return (result as InavResult.Decoded).word
    }

    @Test
    fun `crc24q of the standard check string`() {
        val ascii = "123456789".toByteArray(Charsets.US_ASCII)
        assertEquals(0xCDE703, GalileoInav.crc24q(ascii, 0, ascii.size * 8))
        assertEquals(0, GalileoInav.crc24q(ByteArray(4), 0, 32))
    }

    @Test
    fun `word type 5 decodes the ionosphere health and time`() {
        val page = InavWordBuilder(5)
            .put(6, 11, 185)
            .put(17, 11, -62)
            .put(28, 14, 300)
            .put(47, 10, -12)
            .put(57, 10, 7)
            .put(67, 2, 0)
            .put(69, 2, 2)
            .put(73, 12, 1_272)
            .put(85, 20, 345_600)
            .page()
        val word = decoded(page) as InavIono
        assertEquals(46.25, word.ai0, 0.0)
        assertEquals(Math.scalb(-62.0, -8), word.ai1, 0.0)
        assertEquals(Math.scalb(300.0, -15), word.ai2, 0.0)
        assertEquals(Math.scalb(-12.0, -32), word.bgdE5a, 0.0)
        assertEquals(Math.scalb(7.0, -32), word.bgdE5b, 0.0)
        assertEquals(0, word.e5bHealth)
        assertEquals(2, word.e1bHealth)
        assertEquals(1_272, word.week)
        assertEquals(345_600L, word.tow)
    }

    @Test
    fun `word type 6 decodes utc and the leap second`() {
        val page = InavWordBuilder(6)
            .put(6, 32, -1_234)
            .put(38, 24, 3)
            .put(62, 8, 18)
            .put(70, 8, 10)
            .put(78, 8, 0x20)
            .put(86, 8, ((2300 - 1024) % 256).toLong())
            .put(94, 3, 7)
            .put(97, 8, 19)
            .put(105, 20, 345_601)
            .page()
        val word = decoded(page) as InavUtc
        assertEquals(Math.scalb(-1_234.0, -30), word.a0, 0.0)
        assertEquals(Math.scalb(3.0, -50), word.a1, 0.0)
        assertEquals(18, word.deltaTls)
        assertEquals(36_000L, word.tot)
        assertEquals(0x20, word.wn0t)
        assertEquals(252, word.wnLsf)
        assertEquals(7, word.dn)
        assertEquals(19, word.deltaTlsf)
        assertEquals(345_601L, word.tow)
    }

    @Test
    fun `ephemeris words give the orbit shape and the version`() {
        val one = decoded(
            InavWordBuilder(1)
                .put(6, 10, 77)
                .put(16, 14, 1_000)
                .put(30, 32, -5)
                .put(62, 32, LnavFrame.raw(0.0002, -33))
                .put(94, 32, LnavFrame.raw(5440.6, -19))
                .page(),
        ) as InavEphemeris1
        assertEquals(77, one.iodNav)
        assertEquals(60_000L, one.toe)
        assertEquals(Math.scalb(-5.0, -31), one.m0, 0.0)
        assertEquals(0.0002, one.e, 1e-9)
        assertEquals(5440.6, one.sqrtA, 1e-5)

        val two = decoded(
            InavWordBuilder(2)
                .put(6, 10, 77)
                .put(48, 32, LnavFrame.raw(56.0 / 180.0, -31))
                .put(112, 14, -9)
                .page(),
        ) as InavEphemeris2
        assertEquals(77, two.iodNav)
        assertEquals(56.0, two.i0 * 180.0, 1e-6)
        assertEquals(Math.scalb(-9.0, -43), two.idot, 0.0)

        assertEquals(InavEphemerisRest(3, 77), decoded(InavWordBuilder(3).put(6, 10, 77).page()))
        assertEquals(InavEphemerisRest(4, 77), decoded(InavWordBuilder(4).put(6, 10, 77).page()))
    }

    @Test
    fun `time and ggto words`() {
        val time = decoded(InavWordBuilder(0).put(6, 2, 2).put(96, 12, 1_272).put(108, 20, 3_600).page()) as InavTime
        assertTrue(time.timeValid)
        assertEquals(1_272, time.week)
        assertEquals(3_600L, time.tow)

        val ggto = decoded(InavWordBuilder(10).put(86, 16, -40).put(102, 12, 2).put(114, 8, 5).put(122, 6, 33).page()) as InavGgto
        assertEquals(Math.scalb(-40.0, -35), ggto.a0g, 0.0)
        assertEquals(Math.scalb(2.0, -51), ggto.a1g, 0.0)
        assertEquals(18_000L, ggto.t0g)
        assertEquals(33, ggto.wn0g)

        assertEquals(InavOther(63), decoded(InavWordBuilder(63).page()))
    }

    @Test
    fun `swapped halves a bad crc or a wrong length are not decoded`() {
        val builder = InavWordBuilder(5).put(6, 11, 185)
        assertSame(InavResult.BadFormat, GalileoInav.decode(builder.page(swapHalves = true)))
        assertSame(InavResult.CrcFailed, GalileoInav.decode(builder.page(corruptCrc = true)))
        assertSame(InavResult.BadFormat, GalileoInav.decode(builder.page().copyOf(28)))
        // 告警页（页类型位为 1）
        val alert = builder.page()
        alert[0] = (alert[0].toInt() or 0x40).toByte()
        assertSame(InavResult.BadFormat, GalileoInav.decode(alert))
    }

    @Test
    fun `the word joins bits 2 to 113 and 116 to 131`() {
        val builder = InavWordBuilder(1).put(100, 28, 0xABCDEF1)
        val page = builder.page()
        assertEquals(0xABCDEF1L, NavBits.unsigned(GalileoInav.word(page), 100, 28))
        // 后 16 位在奇半页里
        assertEquals(0xDEF1L, NavBits.unsigned(page, 116, 16))
    }
}
