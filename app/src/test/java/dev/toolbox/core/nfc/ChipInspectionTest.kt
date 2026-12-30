package dev.toolbox.core.nfc

import android.nfc.tech.MifareUltralight
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChipInspectionTest {
    private fun version(type: Int, subtype: Int, storage: Int) =
        byteArrayOf(0, 4, type.toByte(), subtype.toByte(), 1, 0, storage.toByte(), 3)

    private fun page(vararg bytes: Int) = ByteArray(4) { bytes[it].toByte() }

    private fun pagesOf(total: Int): Array<ByteArray> = Array(total) { page(0x10 + it % 0xE0, it, 0xA5, 0x5A) }

    private fun read(pages: Array<ByteArray>, address: Int, limit: Int = pages.size): ByteArray =
        (0 until 4).map { i -> (address + i).let { p -> if (p >= limit) p - limit else p } }
            .fold(ByteArray(0)) { acc, p -> acc + pages[p] }

    // ── 认型号 ──

    @Test
    fun `chip comes from the same version table as the summary`() {
        assertEquals(Type2Chip.NTAG213, type2Chip(version(4, 2, 0x0F), null))
        assertEquals(Type2Chip.NTAG215, type2Chip(version(4, 2, 0x11), null))
        assertEquals(Type2Chip.NTAG216, type2Chip(version(4, 2, 0x13), null))
        assertEquals(Type2Chip.UL_EV1_48, type2Chip(version(3, 1, 0x0B), null))
        assertEquals(Type2Chip.UL_EV1_128, type2Chip(version(3, 2, 0x0E), null))
        // NTAG212 这类表里没有的型号：认不出，不退回去用系统的类型提示
        assertNull(type2Chip(version(4, 1, 0x0E), MifareUltralight.TYPE_ULTRALIGHT))
    }

    @Test
    fun `without a version the system ultralight type decides`() {
        assertEquals(Type2Chip.ULTRALIGHT_C, type2Chip(null, MifareUltralight.TYPE_ULTRALIGHT_C))
        assertEquals(Type2Chip.ULTRALIGHT, type2Chip(null, MifareUltralight.TYPE_ULTRALIGHT))
        assertNull(type2Chip(null, MifareUltralight.TYPE_UNKNOWN))
        assertNull(type2Chip(null, null))
    }

    @Test
    fun `capability container gives the page count`() {
        assertEquals(4 + 0x12 * 2, pagesFromCapabilityContainer(page(0xE1, 0x10, 0x12, 0x00)))
        assertEquals(256, pagesFromCapabilityContainer(page(0xE1, 0x10, 0xFF, 0x00)))
        assertNull(pagesFromCapabilityContainer(page(0x00, 0x10, 0x12, 0x00)))
        assertNull(pagesFromCapabilityContainer(null))
    }

    @Test
    fun `read addresses overlap the last block instead of running past the end`() {
        assertEquals(listOf(0, 4, 8, 12, 16, 20, 24, 28, 32, 36, 40, 41), readAddresses(45))
        assertEquals(listOf(0, 4, 8, 12), readAddresses(16))
        assertEquals(listOf(0), readAddresses(4))
    }

    // ── 拼内存 ──

    @Test
    fun `all 45 pages read`() {
        val pages = pagesOf(45)
        val dump = assemblePageDump(45, readAddresses(45).map { it to read(pages, it) })
        assertNull(dump.firstUnreadable)
        assertEquals(45, dump.readPages)
        for (i in 0 until 45) assertArrayEquals("page $i", pages[i], dump.pages[i])
    }

    @Test
    fun `read wrapping back to page 0 marks the rest unreadable`() {
        val pages = pagesOf(45)
        // 从第 0x2A 页起有读保护：第 0x28 次读回的第 3、4 页是第 0、1 页
        val reads = readAddresses(45).map { it to if (it >= 0x2A) null else read(pages, it, limit = 0x2A) }
        val dump = assemblePageDump(45, reads)
        assertEquals(0x2A, dump.firstUnreadable)
        assertArrayEquals(pages[0x29], dump.pages[0x29])
        assertNull(dump.pages[0x2A])
        assertNull(dump.pages[0x2C])
    }

    @Test
    fun `wrap on the last page of a read is caught too`() {
        val pages = pagesOf(45)
        val dump = assemblePageDump(45, listOf(0 to read(pages, 0), 4 to read(pages, 4, limit = 7)))
        assertEquals(7, dump.firstUnreadable)
        assertArrayEquals(pages[6], dump.pages[6])
        assertNull(dump.pages[7])
    }

    @Test
    fun `a failed read leaves everything after it empty`() {
        val pages = pagesOf(45)
        val reads = readAddresses(45).map { it to if (it == 8) null else read(pages, it) }
        val dump = assemblePageDump(45, reads)
        assertEquals(8, dump.firstUnreadable)
        assertEquals(8, dump.readPages)
        assertTrue(dump.pages.drop(8).all { it == null })
    }

    @Test
    fun `wrong reply length counts as a failed read`() {
        val pages = pagesOf(16)
        val dump = assemblePageDump(16, listOf(0 to read(pages, 0), 4 to byteArrayOf(0x00)))
        assertEquals(4, dump.firstUnreadable)
    }

    @Test
    fun `overlapping last block fills the tail`() {
        val pages = pagesOf(45)
        val dump = assemblePageDump(45, readAddresses(45).map { it to read(pages, it) })
        assertArrayEquals(pages[44], dump.pages[44])
        // 只读到末块之前就停的话，末尾几页记为读不出
        val partial = assemblePageDump(45, readAddresses(45).dropLast(1).map { it to read(pages, it) })
        assertEquals(44, partial.firstUnreadable)
    }

    // ── 配置、作用、计数器 ──

    private fun dumpWithConfig(chip: Type2Chip, auth0: Int, access: Int): PageDump {
        val config = chip.configPage!!
        val pages = MutableList<ByteArray?>(chip.pages) { ByteArray(4) }
        pages[config] = page(0x04, 0, 0, auth0)
        pages[config + 1] = page(access, 0, 0, 0)
        return PageDump(pages, null)
    }

    @Test
    fun `auth0 past the last page means no password`() {
        assertEquals(Protection.Off, protectionOf(Type2Chip.NTAG213, dumpWithConfig(Type2Chip.NTAG213, 0xFF, 0x00)))
    }

    @Test
    fun `prot bit decides whether reads are protected too`() {
        assertEquals(Protection.From(0x04, readToo = true), protectionOf(Type2Chip.NTAG213, dumpWithConfig(Type2Chip.NTAG213, 0x04, 0x80)))
        assertEquals(Protection.From(0x29, readToo = false), protectionOf(Type2Chip.NTAG213, dumpWithConfig(Type2Chip.NTAG213, 0x29, 0x10)))
    }

    @Test
    fun `missing config page is unknown and chips without one have no row`() {
        val dump = PageDump(List(45) { null }, 0)
        assertEquals(Protection.Unknown, protectionOf(Type2Chip.NTAG213, dump))
        assertEquals(Protection.Unknown, protectionOf(Type2Chip.NTAG213, null))
        assertNull(protectionOf(Type2Chip.ULTRALIGHT, dump))
        assertNull(protectionOf(null, dump))
    }

    @Test
    fun `page roles follow the config page`() {
        assertEquals(PageRole.UID, pageRole(Type2Chip.NTAG213, 0))
        assertEquals(PageRole.UID, pageRole(Type2Chip.NTAG213, 1))
        assertEquals(PageRole.INTERNAL_LOCK, pageRole(Type2Chip.NTAG213, 2))
        assertEquals(PageRole.CAPABILITY, pageRole(Type2Chip.NTAG213, 3))
        assertNull(pageRole(Type2Chip.NTAG213, 4))
        assertEquals(PageRole.DYNAMIC_LOCK, pageRole(Type2Chip.NTAG213, 0x28))
        assertEquals(PageRole.CONFIG, pageRole(Type2Chip.NTAG213, 0x29))
        assertEquals(PageRole.CONFIG, pageRole(Type2Chip.NTAG213, 0x2A))
        assertEquals(PageRole.PASSWORD, pageRole(Type2Chip.NTAG213, 0x2B))
        assertEquals(PageRole.PASSWORD_ACK, pageRole(Type2Chip.NTAG213, 0x2C))
        assertEquals(PageRole.PASSWORD_ACK, pageRole(Type2Chip.NTAG216, 0xE6))
        assertEquals(PageRole.DYNAMIC_LOCK, pageRole(Type2Chip.UL_EV1_128, 0x24))
        assertNull(pageRole(Type2Chip.UL_EV1_48, 0x0F))
        assertEquals(PageRole.PASSWORD, pageRole(Type2Chip.UL_EV1_48, 0x12))
        assertEquals(PageRole.KEY, pageRole(Type2Chip.ULTRALIGHT_C, 0x2C))
        assertNull(pageRole(null, 0x10))
    }

    @Test
    fun `counter is three bytes little endian`() {
        assertEquals(37, counterValue(byteArrayOf(0x25, 0, 0)))
        assertEquals(0x030201, counterValue(byteArrayOf(1, 2, 3)))
        assertEquals(0xFFFFFF, counterValue(byteArrayOf(-1, -1, -1)))
        assertNull(counterValue(byteArrayOf(0x25, 0)))
        assertNull(counterValue(null))
    }

    @Test
    fun `system codes come from the request system code reply`() {
        val idm = "0123456789ABCDEF"
        fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        // LEN 含它自己：1 + 1 + 8 + 1 + 2 × 2 = 15
        assertEquals(listOf(0x0003, 0xFE00), parseSystemCodes(hex("0F0D" + idm + "02" + "0003FE00")))
        assertEquals(listOf(0x88B4), parseSystemCodes(hex("0D0D" + idm + "01" + "88B4")))
        assertEquals(emptyList<Int>(), parseSystemCodes(hex("0E0D" + idm + "02" + "0003FE00")))
        assertEquals(emptyList<Int>(), parseSystemCodes(hex("0F0D" + idm + "02" + "0003")))
        assertEquals(emptyList<Int>(), parseSystemCodes(hex("0F0B" + idm + "02" + "0003FE00")))
        assertEquals(emptyList<Int>(), parseSystemCodes(ByteArray(0)))
    }

    // ── 整套流程 ──

    /**
     * 假的 NTAG21x / Ultralight：回 NAK 后进入停止态，重连前什么都不回；[removeAfter] 条命令之后标签被拿开。
     * [readLimit] 起读不出（从第 0 页接着给）；[readNakFrom] 起始页在这之后的读回 NAK。
     */
    private class FakeChip(
        val pages: Array<ByteArray>,
        val signature: ByteArray? = ByteArray(32),
        val counter: Int? = 7,
        val readLimit: Int = pages.size,
        val readNakFrom: Int = pages.size,
        val removeAfter: Int = Int.MAX_VALUE,
        val ultralightCAuth: Boolean = false,
    ) : ChipLink {
        val log = mutableListOf<String>()
        var halted = false
        var reconnects = 0
        private var sent = 0

        override fun exchange(command: ByteArray): ByteArray? {
            sent++
            if (sent > removeAfter || halted) return null
            val reply: ByteArray? = when (command[0].toInt()) {
                0x3C -> signature
                0x30 -> {
                    val address = command[1].toInt() and 0xff
                    log += "READ %02X".format(address)
                    if (address >= readNakFrom) {
                        null
                    } else {
                        (0 until 4).map { i -> (address + i).let { p -> if (p >= readLimit) p - readLimit else p } }
                            .fold(ByteArray(0)) { acc, p -> acc + pages[p % pages.size] }
                    }
                }
                0x39 -> {
                    log += "READ_CNT ${command[1]}"
                    counter?.let { byteArrayOf(it.toByte(), 0, 0) }
                }
                0x1A -> {
                    // Ultralight C 认证第一步：回 AF 加 8 字节密文
                    log += "AUTH ${command[1]}"
                    if (ultralightCAuth) byteArrayOf(0xAF.toByte()) + ByteArray(8) { it.toByte() } else null
                }
                else -> null
            }
            if (reply == null) halted = true
            return reply
        }

        override fun reconnect(): Boolean {
            reconnects++
            if (sent >= removeAfter) return false
            halted = false
            return true
        }
    }

    private val ntag213 = version(4, 2, 0x0F)
    private val uid = byteArrayOf(0x04, 0x51, 0x8D.toByte(), 0xFA.toByte(), 0xA9.toByte(), 0x61, 0x80.toByte())

    private fun ntagPages(auth0: Int = 0xFF, access: Int = 0x10): Array<ByteArray> = pagesOf(45).also {
        it[2] = page(0x48, 0x00, 0x00, 0x00)
        it[3] = page(0xE1, 0x10, 0x12, 0x00)
        it[0x29] = page(0x04, 0, 0, auth0)
        it[0x2A] = page(access, 0, 0, 0)
        it[0x2B] = page(0, 0, 0, 0)
        it[0x2C] = page(0, 0, 0, 0)
    }

    @Test
    fun `plain ntag213 is fully inspected`() {
        val tag = FakeChip(ntagPages())
        val result = inspectType2(ntag213, MifareUltralight.TYPE_ULTRALIGHT, uid, tag)
        assertEquals(Type2Chip.NTAG213, result.chip)
        assertEquals(SignatureCheck.Mismatch, result.signature)
        assertEquals(listOf<Int?>(7), result.counters)
        assertFalse(result.counterDisabled)
        assertEquals(Protection.Off, result.protection)
        assertEquals(45, result.dump?.readPages)
        assertNull(result.dump?.firstUnreadable)
        assertEquals(0, tag.reconnects)
        assertEquals("READ 29", tag.log[tag.log.size - 2])
        assertEquals("READ_CNT 2", tag.log.last())
    }

    @Test
    fun `chip that ignores read sig reconnects and still reads memory`() {
        val tag = FakeChip(ntagPages(), signature = null)
        val result = inspectType2(ntag213, null, uid, tag)
        assertEquals(SignatureCheck.NoSignature, result.signature)
        assertEquals(1, tag.reconnects)
        assertEquals(45, result.dump?.readPages)
    }

    @Test
    fun `counter switched off in config is not asked for`() {
        val tag = FakeChip(ntagPages(access = 0x00))
        val result = inspectType2(ntag213, null, uid, tag)
        assertTrue(result.counterDisabled)
        assertNull(result.counters)
        assertTrue(tag.log.none { it.startsWith("READ_CNT") })
    }

    @Test
    fun `read protected tag stops at the boundary and reports what it could`() {
        // 从第 0x12 页起读写都防：第 0x10 次读回绕回第 0 页；配置页读不到，计数器回 NAK 只记「读不到」
        val tag = FakeChip(ntagPages(auth0 = 0x12, access = 0x80), counter = null, readLimit = 0x12, readNakFrom = 0x12)
        val result = inspectType2(ntag213, null, uid, tag)
        assertEquals(0x12, result.dump?.firstUnreadable)
        assertEquals(0x12, result.dump?.readPages)
        assertEquals(Protection.Unknown, result.protection)
        assertEquals(listOf<Int?>(null), result.counters)
        assertFalse(result.counterDisabled)
        // 读回绕回第 0 页后就不再读
        assertEquals("READ 10", tag.log.last { it.startsWith("READ ") })
    }

    @Test
    fun `nak at the start of the protected area stops reading`() {
        val tag = FakeChip(ntagPages(auth0 = 0x10, access = 0x80), readLimit = 0x10, readNakFrom = 0x10)
        val result = inspectType2(ntag213, null, uid, tag)
        assertEquals(0x10, result.dump?.firstUnreadable)
        assertEquals(16, result.dump?.readPages)
        assertEquals("READ 10", tag.log.last { it.startsWith("READ ") })
        // NAK 之后重连，计数器照样去读
        assertEquals(listOf<Int?>(7), result.counters)
    }

    @Test
    fun `tag removed during read sig gives interrupted and nothing else`() {
        val tag = FakeChip(ntagPages(), removeAfter = 0)
        val result = inspectType2(ntag213, null, uid, tag)
        assertEquals(SignatureCheck.Interrupted, result.signature)
        assertNull(result.dump)
        assertNull(result.counters)
        assertFalse(result.counterDisabled)
        assertEquals(Type2Chip.NTAG213, result.chip)
    }

    @Test
    fun `tag removed mid memory keeps the pages already read`() {
        // 第 1 条是 READ_SIG，接着读第 0、4 页，第 4 条命令时标签移开
        val tag = FakeChip(ntagPages(), removeAfter = 3)
        val result = inspectType2(ntag213, null, uid, tag)
        assertEquals(8, result.dump?.firstUnreadable)
        assertEquals(8, result.dump?.readPages)
        assertNull(result.counters)
        assertEquals(Protection.Unknown, result.protection)
    }

    @Test
    fun `unknown nxp chip gets a signature check and reads up to the user area end`() {
        val pages = pagesOf(41).also { it[3] = page(0xE1, 0x10, 0x10, 0x00) }
        val tag = FakeChip(pages)
        val result = inspectType2(version(4, 1, 0x0E), null, uid, tag)
        assertNull(result.chip)
        assertEquals(SignatureCheck.Mismatch, result.signature)
        assertEquals(4 + 0x10 * 2, result.dump?.totalPages)
        assertNull(result.protection)
        assertNull(result.counters)
        assertTrue(tag.log.none { it.startsWith("READ_CNT") })
    }

    @Test
    fun `classic ultralight skips signature and counters`() {
        val tag = FakeChip(pagesOf(16), signature = null)
        val result = inspectType2(null, MifareUltralight.TYPE_ULTRALIGHT, uid, tag)
        assertEquals(Type2Chip.ULTRALIGHT, result.chip)
        assertNull(result.signature)
        assertEquals(16, result.dump?.readPages)
        assertEquals(0, tag.reconnects)
    }

    /** 格式化过的 NTAG203：42 页、能力容器和 Ultralight C 一样，没有 GET_VERSION，读过第 0x29 页绕回第 0 页。 */
    private fun ntag203(): FakeChip = FakeChip(
        pagesOf(42).also { it[3] = page(0xE1, 0x10, 0x12, 0x00) },
        signature = null,
        readLimit = 0x2A,
    )

    @Test
    fun `ntag203 the system calls ultralight c is read by its capability container`() {
        val tag = ntag203()
        val result = inspectType2(null, MifareUltralight.TYPE_ULTRALIGHT_C, uid, tag)
        // 系统只凭能力容器猜 Ultralight C：没有认证应答就不按它的布局读，不凭空多出页和「读不出」
        assertNull(result.chip)
        assertEquals(4 + 0x12 * 2, result.dump?.totalPages)
        assertEquals(4 + 0x12 * 2, result.dump?.readPages)
        assertNull(result.dump?.firstUnreadable)
        assertNull(result.signature)
        assertNull(result.counters)
    }

    @Test
    fun `a real ultralight c answers the authenticate probe and keeps its layout`() {
        val tag = FakeChip(pagesOf(44).also { it[3] = page(0xE1, 0x10, 0x12, 0x00) }, signature = null, ultralightCAuth = true)
        val result = inspectType2(null, MifareUltralight.TYPE_ULTRALIGHT_C, uid, tag)
        assertEquals(Type2Chip.ULTRALIGHT_C, result.chip)
        assertEquals(44, result.dump?.readPages)
        assertNull(result.dump?.firstUnreadable)
        assertEquals("AUTH 0", tag.log.first())
        // 认证只走了第一步：重连一次把它丢掉再读
        assertEquals(1, tag.reconnects)
    }

    @Test
    fun `ev1 reads all three counters`() {
        val tag = FakeChip(pagesOf(20).also { it[0x10] = page(0, 0, 0, 0xFF) }, counter = 3)
        val result = inspectType2(version(3, 1, 0x0B), null, uid, tag)
        assertEquals(Type2Chip.UL_EV1_48, result.chip)
        assertEquals(listOf<Int?>(3, 3, 3), result.counters)
        assertEquals(Protection.Off, result.protection)
    }

    @Test
    fun `failed first read leaves no dump`() {
        val tag = FakeChip(pagesOf(16), signature = null, readNakFrom = 0)
        val result = inspectType2(null, MifareUltralight.TYPE_ULTRALIGHT, uid, tag)
        assertNull(result.dump)
        assertEquals(1, tag.reconnects)
    }
}

/** 把一串（起始页, 读回）拼成内存；读回为 null 表示那次读失败。 */
private fun assemblePageDump(totalPages: Int, reads: List<Pair<Int, ByteArray?>>): PageDump {
    val builder = PageDumpBuilder(totalPages)
    for ((address, bytes) in reads) {
        if (!builder.add(address, bytes)) break
    }
    return builder.build()
}
