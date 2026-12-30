package dev.toolbox.core.source.bluetooth

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BleTableRegressionTest {
    @Test
    fun `cached rows expire when only the connectable bit has grown stale`() {
        val table = BleDeviceTable(ttlNanos = 10)
        table.add(BleAdvert("A", null, -51, true, 8))
        table.add(BleAdvert("A", null, -51, false, 12))
        table.add(BleAdvert("B", null, -55, false, 15))
        val first = table.snapshot(17)
        assertTrue(first.first().connectable)
        assertSame(first, table.snapshot(18))
        val expired = table.snapshot(19)
        assertNotSame(first, expired)
        assertFalse(expired.first().connectable)
        assertSame(first[1], expired[1])
        assertTrue(first.first().connectable)
        // 前一刻的快照也能重新计算，不能假定时钟只会向前。
        assertEquals(first, table.snapshot(16))
        table.prune(23)
        assertEquals(listOf("B"), table.snapshot(23).map { it.address })
        table.clear()
        assertTrue(table.snapshot(24).isEmpty())
        table.add(BleAdvert("A", null, -72, false, 24))
        assertEquals(1, table.snapshot(24).single().advertCount)
    }

    @Test
    fun `alternating replies do not hide a later change back to the original value`() {
        val table = BleDeviceTable()
        val original = BleAdData(flags = 5)
        val reply = BleAdData(localName = "房间")
        val different = BleAdData(flags = 1)
        val ads = listOf(original, reply, original, reply, different, reply, original, reply)
        var expected: BleAdData? = null
        for ((i, ad) in ads.withIndex()) {
            table.add(BleAdvert("A", null, -50, false, i.toLong(), advertising = ad))
            expected = ad.mergedOver(expected)
            val device = table.snapshot(i.toLong()).single()
            assertEquals(expected, device.advertising)
            assertEquals(i + 1, device.advertCount)
        }
    }

    @Test
    fun `in place intervals match grouped sorted events and leave input unchanged`() {
        val random = Random(9)
        repeat(3000) { i ->
            val input = LongArray(i % 53) { random.nextLong(-50, 200) * 1_000_000L }
            val copy = input.copyOf()
            val events = ArrayList<Long>()
            for (t in input.sorted()) {
                if (events.isEmpty() || t - events.last() > SAME_EVENT_NANOS) events.add(t)
            }
            val gaps = events.zipWithNext { a, b -> b - a }.sorted()
            val expected = if (gaps.size < MIN_INTERVAL_SAMPLES) null else {
                ((gaps[(gaps.size - 1) / 4] + 500_000L) / 1_000_000L).toInt()
            }
            assertEquals(expected, estimateAdvertisingIntervalMillis(input))
            assertArrayEquals(copy, input)
        }
    }
}
