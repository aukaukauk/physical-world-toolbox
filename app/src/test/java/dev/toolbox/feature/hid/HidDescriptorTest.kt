package dev.toolbox.feature.hid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HidDescriptorTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun `descriptor is 143 bytes and parses to the end`() {
        assertEquals(143, HID_DESCRIPTOR.size)
        val items = hidItems(HID_DESCRIPTOR)
        val last = items.last()
        assertEquals(HID_DESCRIPTOR.size, last.offset + 1 + last.size)
        assertEquals(HID_DESCRIPTOR.size, items.sumOf { 1 + it.size })
    }

    @Test
    fun `collections open and close four times and never nest below zero`() {
        val items = hidItems(HID_DESCRIPTOR)
        assertEquals(4, items.count { it.code == COLLECTION })
        assertEquals(4, items.count { it.code == END_COLLECTION })
        var depth = 0
        items.forEach {
            if (it.code == COLLECTION) depth++
            if (it.code == END_COLLECTION) depth--
            assertTrue("嵌套在 ${it.offset} 处变成负数", depth >= 0)
        }
        assertEquals(0, depth)
    }

    @Test
    fun `report ids are in order`() {
        val ids = hidItems(HID_DESCRIPTOR).filter { it.code == REPORT_ID }.map { it.data.toInt() }
        assertEquals(listOf(REPORT_KEYBOARD, REPORT_MOUSE, REPORT_PAN, REPORT_CONSUMER), ids)
    }

    @Test
    fun `input bits per report match the report sizes`() {
        // 按全局项（报告长度、个数、编号）累计每个报告的输入位数
        val bits = mutableMapOf<Int, Long>()
        var size = 0L
        var count = 0L
        var id = 0
        hidItems(HID_DESCRIPTOR).forEach {
            when (it.code) {
                REPORT_SIZE -> size = it.data
                REPORT_COUNT -> count = it.data
                REPORT_ID -> id = it.data.toInt()
                INPUT -> bits[id] = (bits[id] ?: 0L) + size * count
            }
        }
        assertEquals(8L * KEYBOARD_REPORT_SIZE, bits[REPORT_KEYBOARD])
        assertEquals(8L * MOUSE_REPORT_SIZE, bits[REPORT_MOUSE])
        assertEquals(8L * CONSUMER_REPORT_SIZE, bits[REPORT_CONSUMER])
        assertEquals(8L * PAN_REPORT_SIZE, bits[REPORT_PAN])
    }

    @Test
    fun `mouse axes are signed minus 127 to 127`() {
        val items = hidItems(HID_DESCRIPTOR)
        val logicalMin = items.filter { it.code == LOGICAL_MINIMUM && it.size == 1 }.map { it.data.toByte().toInt() }
        assertTrue(-127 in logicalMin)
        assertTrue(items.any { it.code == LOGICAL_MAXIMUM && it.data == 127L })
    }

    @Test
    fun `truncated and long items are rejected`() {
        assertThrows { hidItems(bytes(0x26, 0xFF)) }
        assertThrows { hidItems(bytes(0xFE, 0x00, 0x00)) }
    }

    @Test
    fun `report builders`() {
        assertArrayEquals(bytes(0x02, 0x00, 0x04, 0, 0, 0, 0, 0), keyboardReport(0x02, 0x04))
        assertArrayEquals(bytes(0x01, 0x7F, 0x81, 0x00), mouseReport(1, 300, -300, 0))
        assertArrayEquals(bytes(0x00, 0xF6, 0x0A, 0xFF), mouseReport(0, -10, 10, -1))
        assertArrayEquals(bytes(0xE9, 0x00), consumerReport(0xE9))
        assertArrayEquals(bytes(0xFE), panReport(-2))
        assertArrayEquals(bytes(0x7F), panReport(300))
        assertArrayEquals(bytes(0xFF, 0x03), consumerReport(0x3FF))
    }

    @Test
    fun `idle reports are all zero and sized by id`() {
        assertArrayEquals(ByteArray(8), idleReport(REPORT_KEYBOARD))
        assertArrayEquals(ByteArray(4), idleReport(REPORT_MOUSE))
        assertArrayEquals(ByteArray(2), idleReport(REPORT_CONSUMER))
        assertNull(idleReport(0))
        assertArrayEquals(ByteArray(1), idleReport(REPORT_PAN))
        assertNull(idleReport(5))
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        }
        throw AssertionError("应当抛 IllegalArgumentException")
    }

    private companion object {
        // 前缀去掉长度位以后的「类型 + 标签」（HID 1.11 §6.2.2）
        const val INPUT = 0x80
        const val COLLECTION = 0xA0
        const val END_COLLECTION = 0xC0
        const val LOGICAL_MINIMUM = 0x14
        const val LOGICAL_MAXIMUM = 0x24
        const val REPORT_SIZE = 0x74
        const val REPORT_ID = 0x84
        const val REPORT_COUNT = 0x94
    }
}
