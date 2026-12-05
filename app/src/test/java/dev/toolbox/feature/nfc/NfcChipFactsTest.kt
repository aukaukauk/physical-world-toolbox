package dev.toolbox.feature.nfc

import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.FelicaInfo
import dev.toolbox.core.nfc.OriginalityKey
import dev.toolbox.core.nfc.PageDump
import dev.toolbox.core.nfc.PageRole
import dev.toolbox.core.nfc.Protection
import dev.toolbox.core.nfc.SignatureCheck
import dev.toolbox.core.nfc.Type2Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcChipFactsTest {
    private fun page(vararg bytes: Int) = ByteArray(4) { bytes[it].toByte() }

    private fun inspection(
        chip: Type2Chip? = Type2Chip.NTAG213,
        dump: PageDump? = null,
        signature: SignatureCheck? = null,
        counters: List<Int?>? = null,
        counterDisabled: Boolean = false,
        protection: Protection? = null,
        felica: FelicaInfo? = null,
    ) = ChipInspection(chip, signature, counters, counterDisabled, protection, dump, felica)

    @Test
    fun `dump lines show page number hex ascii and role`() {
        val pages = List<ByteArray?>(45) { page(0, 0, 0, 0) }.toMutableList()
        pages[4] = page(0x48, 0x69, 0x21, 0x0A)
        pages[0x2B] = page(0xFF, 0x7F, 0x20, 0x7E)
        val lines = dumpLines(Type2Chip.NTAG213, PageDump(pages, null))
        assertEquals(45, lines.size)
        assertEquals(DumpLine("00", "00 00 00 00", "....", PageRole.UID), lines[0])
        assertEquals(DumpLine("03", "00 00 00 00", "....", PageRole.CAPABILITY), lines[3])
        assertEquals(DumpLine("04", "48 69 21 0A", "Hi!.", null), lines[4])
        assertEquals(DumpLine("2B", "FF 7F 20 7E", ".. ~", PageRole.PASSWORD), lines[0x2B])
        assertEquals(PageRole.PASSWORD_ACK, lines[0x2C].role)
    }

    @Test
    fun `unreadable pages have no bytes`() {
        val pages = List(45) { if (it < 0x2A) page(1, 2, 3, 4) else null }
        val lines = dumpLines(Type2Chip.NTAG213, PageDump(pages, 0x2A))
        assertEquals(DumpLine("2A", null, null, PageRole.CONFIG), lines[0x2A])
        assertEquals("01 02 03 04", lines[0x29].hex)
    }

    @Test
    fun `ultralight c key pages are listed as unreadable`() {
        val lines = dumpLines(Type2Chip.ULTRALIGHT_C, PageDump(List(44) { page(0, 0, 0, 0) }, null))
        assertEquals(48, lines.size)
        assertEquals(DumpLine("2F", null, null, PageRole.KEY), lines.last())
    }

    @Test
    fun `lock bytes come from page 2`() {
        fun lockFacts(b2: Int, b3: Int): ChipFacts? {
            val pages = List<ByteArray?>(16) { page(0, 0, 0, 0) }.toMutableList()
            pages[2] = page(0x48, 0x00, b2, b3)
            return chipFacts(inspection(chip = Type2Chip.ULTRALIGHT, dump = PageDump(pages, null)))
        }
        val open = lockFacts(0x00, 0x00)
        assertEquals("00 00", open?.lockBytes)
        assertEquals(false, open?.locked)
        val locked = lockFacts(0x0F, 0x00)
        assertEquals("0F 00", locked?.lockBytes)
        assertEquals(true, locked?.locked)
        assertEquals(true, lockFacts(0x00, 0x01)?.locked)
        // 只冻结了锁定位本身，没有锁页
        assertEquals(false, lockFacts(0x07, 0x00)?.locked)
    }

    @Test
    fun `memory reports size unreadable start and password note`() {
        val pages = List(45) { if (it < 0x2A) page(0, 0, 0, 0) else null }
        val facts = chipFacts(inspection(dump = PageDump(pages, 0x2A)))
        val memory = facts?.memory
        assertEquals(45, memory?.pages)
        assertEquals(180, memory?.bytes)
        assertEquals("2A", memory?.firstUnreadable)
        assertEquals(false, memory?.hasPasswordPages)

        val all = chipFacts(inspection(dump = PageDump(List(45) { page(0, 0, 0, 0) }, null)))?.memory
        assertNull(all?.firstUnreadable)
        assertEquals(true, all?.hasPasswordPages)
    }

    @Test
    fun `no memory card when no page was read`() {
        val facts = chipFacts(inspection(dump = PageDump(List(45) { null }, 0), protection = Protection.Unknown))
        assertNull(facts?.memory)
        assertNull(facts?.lockBytes)
        assertEquals(Protection.Unknown, facts?.protection)
    }

    @Test
    fun `counter rows by chip`() {
        assertEquals(CounterFact.Reads(37), chipFacts(inspection(counters = listOf(37)))?.counter)
        assertEquals(CounterFact.Unreadable, chipFacts(inspection(counters = listOf(null)))?.counter)
        assertEquals(CounterFact.Disabled, chipFacts(inspection(counterDisabled = true))?.counter)
        assertEquals(
            CounterFact.Ev1(listOf(0, 12, null)),
            chipFacts(inspection(chip = Type2Chip.UL_EV1_48, counters = listOf(0, 12, null)))?.counter,
        )
        assertNull(chipFacts(inspection(signature = SignatureCheck.Mismatch))?.counter)
    }

    @Test
    fun `nothing to show gives null`() {
        assertNull(chipFacts(inspection()))
        assertNull(chipFacts(inspection(chip = null)))
    }

    @Test
    fun `signature alone is enough for the check card`() {
        val facts = chipFacts(inspection(signature = SignatureCheck.Genuine(OriginalityKey.NTAG21X)))
        assertEquals(SignatureCheck.Genuine(OriginalityKey.NTAG21X), facts?.signature)
        assertTrue(facts?.hasCheckRows == true)
        assertNull(facts?.memory)
    }

    @Test
    fun `felica system codes and pmm`() {
        val facts = chipFacts(
            inspection(chip = null, felica = FelicaInfo(listOf(0x0003, 0xFE00), byteArrayOf(0x01, 0x20, 0x22, 0x04, 0x27, 0x67, 0x4E, -1))),
        )
        assertEquals(listOf("0003", "FE00"), facts?.felica?.systemCodes)
        assertEquals("01 20 22 04 27 67 4E FF", facts?.felica?.pmm)
        assertTrue(facts?.hasCheckRows == true)
        assertFalse(facts?.memory != null)
        assertNull(chipFacts(inspection(chip = null, felica = FelicaInfo(emptyList(), null)))?.felica?.pmm)
    }
}
