package dev.toolbox.feature.irremote

import dev.toolbox.core.ir.IrCode
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrKey
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProfiles
import dev.toolbox.core.ir.IrProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IrRemoteMathTest {

    @Test
    fun `field limits agree with the encoder for every protocol`() {
        for (p in IrProtocol.entries) {
            val maxA = IrFieldLimits.max(IrFieldLimits.addressBits(p))
            val maxC = IrFieldLimits.max(IrFieldLimits.commandBits(p))
            IrEncoder.encode(IrCode(p, maxA, maxC))
            assertThrows(IllegalArgumentException::class.java) { IrEncoder.encode(IrCode(p, maxA + 1, 0)) }
            assertThrows(IllegalArgumentException::class.java) { IrEncoder.encode(IrCode(p, 0, maxC + 1)) }
        }
        assertEquals(16, IrFieldLimits.addressBits(IrProtocol.NEC_EXTENDED))
        assertEquals(13, IrFieldLimits.addressBits(IrProtocol.SONY20))
        assertEquals(7, IrFieldLimits.commandBits(IrProtocol.RC5))
    }

    @Test
    fun `hex fields accept an optional prefix and any case`() {
        assertEquals(FieldResult.Ok(0xe6), parseField("E6", NumberBase.HEX, 255))
        assertEquals(FieldResult.Ok(0xe6), parseField(" 0xe6 ", NumberBase.HEX, 255))
        assertEquals(FieldResult.Ok(0), parseField("0X0", NumberBase.HEX, 255))
        assertEquals(FieldResult.OutOfRange(255), parseField("100", NumberBase.HEX, 255))
        assertEquals(FieldResult.OutOfRange(31), parseField("FFFFFFFF", NumberBase.HEX, 31))
        assertEquals(FieldResult.Invalid, parseField("G1", NumberBase.HEX, 255))
        assertEquals(FieldResult.Invalid, parseField("0x", NumberBase.HEX, 255))
        assertEquals(FieldResult.Invalid, parseField("123456789", NumberBase.HEX, 255))
        assertEquals(FieldResult.Empty, parseField("  ", NumberBase.HEX, 255))
    }

    @Test
    fun `decimal fields only take digits`() {
        assertEquals(FieldResult.Ok(255), parseField("255", NumberBase.DEC, 255))
        assertEquals(FieldResult.OutOfRange(255), parseField("256", NumberBase.DEC, 255))
        assertEquals(FieldResult.OutOfRange(65535), parseField("9999999999", NumberBase.DEC, 65535))
        assertEquals(FieldResult.Invalid, parseField("-1", NumberBase.DEC, 255))
        assertEquals(FieldResult.Invalid, parseField("1F", NumberBase.DEC, 255))
    }

    @Test
    fun `formatting fields and ranges`() {
        assertEquals("07", formatField(7, NumberBase.HEX, 8))
        assertEquals("1C5A", formatField(0x1c5a, NumberBase.HEX, 13))
        assertEquals("7", formatField(7, NumberBase.DEC, 8))
        assertEquals("0x00–0xFF（0–255）", formatRange(8))
        assertEquals("0x0000–0xFFFF（0–65535）", formatRange(16))
        assertEquals("0x00–0x1F（0–31）", formatRange(5))
    }

    @Test
    fun `custom input builds a code only when both fields are valid`() {
        val input = CustomCodeInput(IrProtocol.SAMSUNG32, NumberBase.HEX, "07", "E6")
        assertEquals(IrCode(IrProtocol.SAMSUNG32, 7, 0xe6), input.code)
        assertNull(input.copy(command = "").code)
        assertNull(input.copy(command = "1E6").code)
        // 换协议后范围跟着变：0xE6 超出索尼 12 位命令的 7 位
        assertNull(input.copy(protocol = IrProtocol.SONY12).code)
    }

    @Test
    fun `switching base rewrites valid values and keeps invalid text`() {
        val hex = CustomCodeInput(IrProtocol.NEC_EXTENDED, NumberBase.HEX, "c7ea", "zz")
        val dec = hex.withBase(NumberBase.DEC)
        assertEquals("51178", dec.address)
        assertEquals("zz", dec.command)
        assertEquals("C7EA", dec.withBase(NumberBase.HEX).address)
        assertEquals(hex, hex.withBase(NumberBase.HEX))
    }

    @Test
    fun `carrier and duration formatting`() {
        assertEquals("38\u00A0kHz", formatCarrier(38_000))
        assertEquals("38.03\u00A0kHz", formatCarrier(38_029))
        assertEquals("30–57\u00A0kHz", formatRanges(listOf(30_000..57_000)))
        assertEquals("36\u00A0kHz、38\u00A0kHz", formatRanges(listOf(38_000..38_000, 36_000..36_000)))
        assertEquals("38", formatKhz(38_000))
        assertEquals("38.03", formatKhz(38_029))
        assertEquals("110.0", formatMillis(110_000))
        assertEquals("67.5", formatMillis(67_456))
        assertEquals("0.1%", formatShiftPercent(38_029, 38_000))
    }

    @Test
    fun `carrier snaps only to a close published frequency`() {
        val points = listOf(36_000..36_000, 38_000..38_000, 40_000..40_000)
        assertEquals(38_000, snapCarrier(38_029, points))
        assertEquals(38_000, snapCarrier(38_000, points))
        assertNull(snapCarrier(56_000, points))
        assertEquals(37_000, snapCarrier(37_000, listOf(30_000..57_000)))
        assertNull(snapCarrier(38_000, emptyList()))
        // 2% 的边界：38 kHz 的 2% 是 760 Hz
        assertEquals(38_000, snapCarrier(38_760, listOf(38_000..38_000)))
        assertNull(snapCarrier(38_800, listOf(38_000..38_000)))
    }

    @Test
    fun `plan send explains why a pattern cannot be sent`() {
        val sony = IrEncoder.encode(IrCode(IrProtocol.SONY12, 1, 0x15))
        assertEquals(SendBlock.NoEmitter, planSend(sony, false, listOf(30_000..57_000)).second)
        assertEquals(SendBlock.NoRanges, planSend(sony, true, emptyList()).second)
        assertEquals(SendBlock.CarrierOutOfRange(40_000), planSend(sony, true, listOf(38_000..38_000)).second)
        val ok = planSend(sony, true, listOf(30_000..57_000))
        assertEquals(SendPlan(sony), ok.first)
        assertNull(ok.second)

        val bad = IrPattern(38_000, intArrayOf(500, 0))
        assertTrue(planSend(bad, true, listOf(30_000..57_000)).second is SendBlock.Invalid)

        val pronto = IrPattern(38_029, intArrayOf(9_000, 4_500, 560, 40_000))
        val snapped = planSend(pronto, true, listOf(38_000..38_000)).first!!
        assertEquals(38_000, snapped.pattern.carrierHz)
        assertEquals(38_029, snapped.snappedFromHz)
    }

    @Test
    fun `pronto check reports success and the parser's reason`() {
        val ok = checkPronto(samplePronto())
        assertTrue(ok is ProntoResult.Ok)
        val pattern = (ok as ProntoResult.Ok).pattern
        assertEquals(34, markCount(pattern))
        assertTrue(pattern.carrierHz in 37_500..38_500)
        assertEquals(ProntoResult.Empty, checkPronto("  \n"))
        val wrongCount = checkPronto("0000 006D 0002 0000 0157")
        assertTrue(wrongCount is ProntoResult.Error)
        assertTrue((wrongCount as ProntoResult.Error).reason.isNotEmpty())
        assertTrue(checkPronto("0100 006D 0001 0000 0010 0010") is ProntoResult.Error)
        assertTrue(checkPronto("hello") is ProntoResult.Error)
    }

    @Test
    fun `mark count rounds up an odd number of segments`() {
        assertEquals(2, markCount(IrPattern(38_000, intArrayOf(1, 2, 3))))
        assertEquals(2, markCount(IrPattern(38_000, intArrayOf(1, 2, 3, 4))))
    }

    @Test
    fun `sony layout greys out missing keys and hides the digits`() {
        val sony = IrProfiles.all.first { it.id.startsWith("sony") }
        val layout = remoteLayout(sony)
        assertEquals(MAIN_KEYS, layout.main.map { it.key })
        assertEquals(15, layout.main.size)
        assertFalse(layout.main.first { it.key == IrKey.MENU }.available)
        assertTrue(layout.main.first { it.key == IrKey.POWER }.available)
        assertTrue(layout.digits.isEmpty())
        assertEquals(ProtocolFamily.SIRC, profileFamily(sony))
        assertEquals(listOf(40_000), profileCarriers(sony))
    }

    @Test
    fun `samsung layout has the digit pad with zero in the middle of the last row`() {
        val samsung = IrProfiles.all.first { it.id.startsWith("samsung") }
        val layout = remoteLayout(samsung)
        assertEquals(12, layout.digits.size)
        assertNull(layout.digits[9])
        assertEquals(IrKey.DIGIT_0, layout.digits[10]?.key)
        assertNull(layout.digits[11])
        assertTrue(layout.digits.filterNotNull().all { it.available })
        assertFalse(layout.main.first { it.key == IrKey.MENU }.available)
        assertEquals(ProtocolFamily.SAMSUNG, profileFamily(samsung))
        assertEquals(listOf(38_000), profileCarriers(samsung))
    }

    @Test
    fun `every profile key appears on the panel`() {
        val onPanel = MAIN_KEYS + DIGIT_KEYS.filterNotNull()
        IrProfiles.all.forEach { profile -> assertTrue(onPanel.containsAll(profile.keys.keys)) }
        assertEquals(IrKey.entries.toSet(), onPanel.toSet())
    }

    @Test
    fun `every protocol appears exactly once in the option rows`() {
        val listed = PROTOCOL_ROWS.flatten()
        assertEquals(IrProtocol.entries.toSet(), listed.toSet())
        assertEquals(listed.size, listed.toSet().size)
    }

    @Test
    fun `repeat and toggle rules per protocol`() {
        assertTrue(IrProtocol.NEC.hasDedicatedRepeat())
        assertTrue(IrProtocol.NEC_EXTENDED.hasDedicatedRepeat())
        assertFalse(IrProtocol.SAMSUNG32.hasDedicatedRepeat())
        assertTrue(IrProtocol.RC5.usesToggle())
        assertTrue(IrProtocol.RC6_MODE0.usesToggle())
        assertFalse(IrProtocol.SONY12.usesToggle())
    }

    @Test
    fun `ceil millis`() {
        assertEquals(110L, ceilMillis(110_000))
        assertEquals(111L, ceilMillis(110_001))
        assertEquals(0L, ceilMillis(0))
    }
}
