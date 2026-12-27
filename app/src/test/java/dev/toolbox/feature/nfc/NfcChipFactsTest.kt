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
    fun `three or more equal data pages become one line`() {
        val data = List(4) { page(0x04, 0, 0, 0) } + List(2) { page(1, 1, 1, 1) } + List(0x28 - 6) { page(0, 0, 0, 0) } + List(5) { page(0, 0, 0, 0) }
        val all = dumpLines(Type2Chip.NTAG213, PageDump(data, null))
        val folded = foldRepeats(all)
        // 有作用的页一样也不合并，只连着两页一样的也不合并
        assertEquals(all.subList(0, 6), folded.subList(0, 6))
        assertEquals(DumpLine("06", "00 00 00 00", "....", null, through = "27"), folded[6])
        assertEquals(all.subList(0x28, all.size), folded.subList(7, folded.size))
    }

    @Test
    fun `unreadable data pages fold but never into readable ones`() {
        val pages = List(8) { page(0, 0, 0, 0) } + List(0x2D - 8) { null }
        val folded = foldRepeats(dumpLines(Type2Chip.NTAG213, PageDump(pages, 8)))
        assertEquals("07", folded.single { it.page == "04" }.through)
        assertEquals(DumpLine("08", null, null, null, through = "27"), folded.single { it.page == "08" })
    }

    @Test
    fun `dump rows join columns with two spaces`() {
        val unreadable = "—— —— —— ——"
        assertEquals("04  48 69 21 0A  Hi!.", dumpRowText(DumpLine("04", "48 69 21 0A", "Hi!.", null), unreadable, null))
        assertEquals("03  E1 10 12 00  ....  CC", dumpRowText(DumpLine("03", "E1 10 12 00", "....", PageRole.CAPABILITY), unreadable, "CC"))
        assertEquals("2A  —— —— —— ——  配置", dumpRowText(DumpLine("2A", null, null, PageRole.CONFIG), unreadable, "配置"))
    }

    @Test
    fun `bytes and role start right after the measured prefixes`() {
        val pages = List<ByteArray?>(45) { page(0, 0, 0, 0) }.toMutableList()
        pages[2] = page(0x52, 0x48, 0x00, 0x00)
        pages[0x2B] = page(0xFF, 0x7F, 0x20, 0x7E)
        pages[0x2C] = null
        val unreadable = "—— —— —— ——"
        val lines = dumpLines(Type2Chip.NTAG213, PageDump(pages, 0x2C))
        assertTrue(DUMP_ROLE_PREFIX.startsWith(DUMP_PAGE_PREFIX))
        for (line in lines) {
            val row = dumpRowText(line, unreadable, role = "作用")
            assertEquals(row, DUMP_PAGE_PREFIX.length, row.indexOf(line.hex ?: unreadable))
        }
        val readableWithRole = lines.filter { it.hex != null && it.role != null }
        assertEquals(8, readableWithRole.size)
        for (line in readableWithRole) {
            val row = dumpRowText(line, unreadable, role = "作用")
            assertEquals(row, DUMP_ROLE_PREFIX.length, row.lastIndexOf("作用"))
        }
    }

    @Test
    fun `continuation lines hang under the role column or else the byte column`() {
        // 系统等宽字体每字约 0.6 em；360 dp 屏的卡片内宽 288 dp
        val roleEm = DUMP_ROLE_PREFIX.length * 0.6f
        val pageEm = DUMP_PAGE_PREFIX.length * 0.6f
        fun indent(fontSize: Float) = dumpRestIndentEm(roleEm * fontSize, pageEm * fontSize, fontSize, 288f)
        // 字体 1.3 倍：12 sp → 15.6 dp，作用说明前面约 215 dp，后面还有约 73 dp
        assertEquals(roleEm, indent(15.6f), 1e-4f)
        // 字体 2.0 倍：12 sp → 24 dp，作用说明前面那一段本身就放不下，退到字节那一列
        assertEquals(pageEm, indent(24f), 1e-4f)
        // 作用说明前面那一段放得下，后面不到两个字，也退到字节那一列
        assertEquals(40f / 15.6f, dumpRestIndentEm(260f, 40f, 15.6f, 288f), 1e-4f)
        // 连页号后面都放不下两个字
        assertEquals(0f, dumpRestIndentEm(300f, 270f, 15.6f, 288f), 0f)
        assertEquals(0f, dumpRestIndentEm(100f, 20f, 0f, 288f), 0f)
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
