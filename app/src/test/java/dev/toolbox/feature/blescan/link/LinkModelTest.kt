package dev.toolbox.feature.blescan.link

import dev.toolbox.core.gatt.GattCharacteristicInfo
import dev.toolbox.core.gatt.GattConnectionState
import dev.toolbox.core.gatt.GattServiceInfo
import dev.toolbox.core.gatt.GattStatusException
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.ui.haptics.HapticKind
import java.io.IOException
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkModelTest {
    private val custom = UUID.fromString("ebe0ccb0-7a0a-4b0c-8a1a-6ff2997da3a6")

    private fun bytes(vararg values: Int) = BleBytes(ByteArray(values.size) { values[it].toByte() })
    private fun ch(uuid: UUID, properties: Int) = GattCharacteristicInfo(uuid, properties, emptyList())
    private fun service(uuid: UUID, vararg items: GattCharacteristicInfo) = GattServiceInfo(uuid, true, items.toList())
    private fun ok(check: WriteCheck) = (check as WriteCheck.Ok).bytes.hex()

    @Test
    fun `the device's own services come first and generic ones last`() {
        val services = listOf(
            service(uuid16(0x1800), ch(uuid16(0x2A00), READ)),
            service(uuid16(0x1801), ch(uuid16(0x2A05), NOTIFY)),
            service(uuid16(0x180A), ch(uuid16(0x2A29), READ)),
            service(custom, ch(custom, READ), ch(uuid16(0xFFF1), WRITE)),
            service(uuid16(0x180F), ch(uuid16(0x2A19), READ or NOTIFY)),
        )
        assertEquals(
            listOf(CharKey(3, 0), CharKey(3, 1), CharKey(4, 0), CharKey(2, 0), CharKey(0, 0), CharKey(1, 0)),
            displayOrder(services),
        )
        // 认得、能订阅的排在不认识的前面；通用属性里的通知不算
        assertEquals(CharKey(4, 0), firstSelection(services))
        assertEquals(CharKey(3, 0), firstSelection(services.take(4)))
        assertNull(firstSelection(emptyList()))
    }

    @Test
    fun `primary action follows what the characteristic can do`() {
        assertEquals(OpKind.SUBSCRIBE, primaryOp(ch(custom, READ or WRITE or NOTIFY)))
        assertEquals(OpKind.WRITE, primaryOp(ch(custom, READ or WRITE)))
        assertEquals(OpKind.READ, primaryOp(ch(custom, READ)))
        assertNull(primaryOp(ch(custom, 0)))
    }

    @Test
    fun `known values become a number with the other fields kept`() {
        val beat = valueView(uuid16(0x2A37), bytes(0x10, 72, 0x2C, 0x03))
        assertEquals(ValueKind.NUMBER, beat.kind)
        assertEquals("72", beat.main)
        assertEquals(72f, beat.number)
        // 812 / 1024 s 只写三位小数
        assertTrue(beat.more.any { it.value == "0.793" })
        val cold = valueView(uuid16(0x2A6E), bytes(0x18, 0xFC))
        assertTrue(cold.main.startsWith("−10"))
        assertEquals(-10f, cold.number)
        assertEquals("胸口", valueView(uuid16(0x2A38), bytes(1)).main)
    }

    @Test
    fun `unknown bytes are text only when long enough and printable`() {
        assertEquals(ValueKind.TEXT, valueView(custom, BleBytes("Hello".toByteArray())).kind)
        assertEquals(ValueKind.HEX, valueView(custom, bytes(0x41)).kind)
        assertEquals(ValueKind.HEX, valueView(custom, bytes(0, 0, 0, 0)).kind)
        val short = valueView(custom, bytes(0x01, 0x3F))
        assertEquals("01 3F", short.main)
        assertEquals("16129", short.more.single { it.label == FIELD_INTEGER }.value)
        assertEquals("", valueView(custom, bytes()).main)
    }

    @Test
    fun `presentation format turns a private value into a number`() {
        // 0x2904：uint8，指数 0，单位百分比
        val view = valueView(custom, bytes(55), bytes(0x04, 0x00, 0xAD, 0x27, 0x01, 0x00, 0x00))
        assertEquals(ValueKind.NUMBER, view.kind)
        assertEquals("55", view.main)
    }

    @Test
    fun `long values are shortened at the top only`() {
        val long = valueView(custom, bytes(1, 2, 3, 4, 5, 6))
        assertEquals("01 02 03 04…", headText(long))
        assertTrue(isShortened(long))
        assertEquals("01 02 03 04", headText(valueView(custom, bytes(1, 2, 3, 4))))
    }

    @Test
    fun `hex input accepts common separators`() {
        assertEquals("01 A0 FF", ok(parseHex("01 a0,FF")))
        assertEquals("01 A0", ok(parseHex("0x01:0xA0")))
        assertEquals("01 A0", ok(parseHex("01A0")))
        assertEquals(WriteCheck.OddDigits, parseHex("01 A"))
        assertEquals(WriteCheck.BadInput, parseHex("0G"))
        assertEquals(WriteCheck.Empty, parseHex("  "))
    }

    @Test
    fun `numbers are little endian and as wide as the current value`() {
        assertEquals("01", ok(parseNumber("1", null)))
        assertEquals("01 00", ok(parseNumber("1", 2)))
        assertEquals("2C 01", ok(parseNumber("300", 1)))
        assertEquals("00 00 01 00", ok(parseNumber("65536", null)))
        assertEquals("FF", ok(parseNumber("−1", null)))
        assertEquals("FF", ok(parseNumber("255", null)))
        assertEquals("80 FF", ok(parseNumber("-128", 2)))
        assertEquals(WriteCheck.BadInput, parseNumber("1.5", null))
        assertEquals(WriteCheck.TooLong(8), parseNumber("99999999999999999999", null))
    }

    @Test
    fun `writes longer than one packet need a response`() {
        assertEquals(512, writeLimit(ch(custom, WRITE), 23))
        assertEquals(20, writeLimit(ch(custom, WRITE_NO_RESPONSE), 23))
        assertEquals(WriteCheck.TooLong(2), checkWrite("abc", WriteFormat.TEXT, null, 2))
        assertEquals("61 62", ok(checkWrite("ab", WriteFormat.TEXT, null, 2)))
    }

    @Test
    fun `bytes can be rewritten in another format when it makes sense`() {
        assertEquals("16129", formatBytes(bytes(0x01, 0x3F), WriteFormat.NUMBER))
        assertEquals("ab", formatBytes(bytes(0x61, 0x62), WriteFormat.TEXT))
        assertNull(formatBytes(bytes(0x01, 0x3F), WriteFormat.TEXT))
        assertNull(formatBytes(BleBytes(ByteArray(9)), WriteFormat.NUMBER))
    }

    @Test
    fun `failures map to a reason`() {
        assertEquals(OpFailure.NEEDS_PAIRING, opError(GattStatusException(5), linkUp = true).kind)
        assertEquals(OpFailure.DENIED, opError(GattStatusException(3), linkUp = true).kind)
        assertEquals(OpFailure.DISCONNECTED, opError(IOException(), linkUp = false).kind)
        assertEquals(OpFailure.NO_PERMISSION, opError(SecurityException(), linkUp = true).kind)
        assertEquals(DropKind.OUT_OF_RANGE, connectFailure(IOException(), GattConnectionState.Disconnected(8, "")).kind)
        assertEquals(LinkDrop(DropKind.OTHER, 133), dropForStatus(133))
        assertEquals(DropKind.REMOTE, dropForStatus(0x13).kind)
    }

    @Test
    fun `haptic only marks results the user is waiting for`() {
        assertEquals(HapticKind.CONFIRM, linkHaptic(LinkPhase.CONNECTING, LinkPhase.CONNECTED, null))
        assertEquals(HapticKind.REJECT, linkHaptic(LinkPhase.CONNECTED, LinkPhase.DISCONNECTED, LinkDrop(DropKind.REMOTE)))
        assertNull(linkHaptic(LinkPhase.CONNECTED, LinkPhase.DISCONNECTED, LinkDrop(DropKind.USER)))
        assertNull(linkHaptic(LinkPhase.IDLE, LinkPhase.CONNECTING, null))
    }

    @Test
    fun `curve range keeps small wobbles small`() {
        val flat = traceRange(listOf(72f, 72f))
        assertTrue(72f in flat && flat.start < 72f && flat.endInclusive > 72f)
        val wide = traceRange(listOf(60f, 120f))
        assertEquals(60f, wide.start, 1e-3f)
        assertEquals(120f, wide.endInclusive, 1e-3f)
        assertEquals(TRACE_POINTS, (0..200).fold(emptyList<Float>()) { t, v -> appendTrace(t, v.toFloat()) }.size)
        assertEquals(listOf(1f), appendTrace(listOf(1f), null))
    }

    @Test
    fun `every byte fits into the bit grid's rows`() {
        for (n in 1..4 * BIT_ROWS) assertTrue("$n", (n * 8 + bitColumns(n) - 1) / bitColumns(n) <= BIT_ROWS)
    }

    @Test
    fun `log lines say what happened and why`() {
        val words = LogWords(
            LogKind.entries.associateWith { if (it == LogKind.MTU) "MTU %1\$s" else it.name },
            failures = mapOf("NEEDS_PAIRING" to "需要先配对"),
            drops = mapOf("REMOTE" to "对方断开"),
        )
        val log = listOf(
            LogEntry(1, 0, LogKind.MTU, detail = "247"),
            LogEntry(2, 1_500, LogKind.READ, "电量", "56"),
            LogEntry(3, 2_000, LogKind.FAILED, "电量", "NEEDS_PAIRING", 5),
            LogEntry(4, 3_000, LogKind.DROPPED, detail = "REMOTE", code = 0x13),
        )
        assertEquals(
            "00:00:00.000  MTU 247\n00:00:01.500  电量 · READ  56\n00:00:02.000  电量 · FAILED  需要先配对  0x05\n00:00:03.000  DROPPED  对方断开  0x13\n",
            logText(log, words, ZoneOffset.UTC),
        )
    }

    @Test
    fun `log keeps the newest entries and earlier lists stay as they were`() {
        val book = LinkLog(keep = 5)
        val all = (1L..23L).map { LogEntry(it, it, LogKind.READ) }
        val lists = all.map(book::add)
        // 全部加完再看：前面给出去的每一份都还是那时最近的 5 条
        lists.forEachIndexed { i, list -> assertEquals(all.subList(maxOf(0, i - 4), i + 1), list) }
        assertEquals(listOf(23L, 22L, 21L), lists.last().takeLast(3).asReversed().map { it.id })
    }

    @Test
    fun `ids are written short`() {
        assertEquals("0x2A19", shortId(uuid16(0x2A19)))
        assertEquals("EBE0CCB0", briefId(custom))
        assertEquals("EBE0CCB0-7A0A-4B0C-\n8A1A-6FF2997DA3A6", wrappedId(custom))
    }

    private companion object {
        const val READ = 0x02
        const val WRITE_NO_RESPONSE = 0x04
        const val WRITE = 0x08
        const val NOTIFY = 0x10
    }
}
