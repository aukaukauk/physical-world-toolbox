package dev.toolbox.feature.datasource

import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RowThrottle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceRowsTest {

    private val second = 1_000_000_000L

    @Test
    fun `recent rows keep the last ten seconds`() {
        val rows = RecentRows(width = 1)
        for (i in 0..20) rows.add(i * second, doubleArrayOf(i.toDouble()))
        val snap = rows.snapshot()
        // 最新是 20 s，窗口 10 s：10..20 留下
        assertEquals(10.0, snap.first().values[0], 0.0)
        assertEquals(20.0, snap.last().values[0], 0.0)
        assertEquals(11, snap.size)
    }

    @Test
    fun `recent rows drop replayed and older rows`() {
        val rows = RecentRows(width = 1)
        assertTrue(rows.add(5 * second, doubleArrayOf(1.0)))
        assertFalse(rows.add(5 * second, doubleArrayOf(2.0)))
        assertFalse(rows.add(4 * second, doubleArrayOf(3.0)))
        assertEquals(listOf(1.0), rows.snapshot().map { it.values[0] })
    }

    @Test
    fun `recent rows copy the array and respect capacity`() {
        val rows = RecentRows(width = 2, capacity = 3)
        val reused = DoubleArray(2)
        for (i in 1..5) {
            reused[0] = i.toDouble()
            reused[1] = Double.NaN
            rows.add(i.toLong(), reused)
        }
        val snap = rows.snapshot()
        assertEquals(listOf(3.0, 4.0, 5.0), snap.map { it.values[0] })
        assertTrue(snap.all { it.values[1].isNaN() })
    }

    @Test(expected = IllegalArgumentException::class)
    fun `recent rows reject a row of the wrong width`() {
        RecentRows(width = 2).add(1L, doubleArrayOf(1.0))
    }

    @Test
    fun `throttle passes at most one row per interval`() {
        val t = RowThrottle(FAST_ROW_INTERVAL_NANOS)
        val passed = (0 until 100).map { i -> t.tryPass(i * 5_000_000L) } // 200 Hz
        assertEquals(50, passed.count { it })
        // 重放的旧读数不放行
        assertFalse(t.tryPass(0L))
        t.reset()
        assertTrue(t.tryPass(0L))
    }

    @Test
    fun `csv has bom crlf header with units and relative seconds`() {
        val columns = listOf(RecordColumn("a", "加速度计 X 轴（设备坐标系）", "m/s²"), RecordColumn("b", "精度", null))
        val rows = listOf(
            TimedRow(5_000_000_000L, doubleArrayOf(9.81, 3.0)),
            TimedRow(5_016_666_667L, doubleArrayOf(Double.NaN, 3.0)),
        )
        val csv = SourceCsv.build(columns, rows)
        assertTrue(csv.startsWith("\uFEFF"))
        val lines = csv.removePrefix("\uFEFF").split("\r\n")
        assertEquals("从第一行起的时间 (s),加速度计 X 轴（设备坐标系） (m/s²),精度", lines[0])
        assertEquals("0.000000,9.81,3", lines[1])
        assertEquals("0.016667,,3", lines[2])
        assertEquals("", lines[3]) // 最后一行也以 CRLF 结尾
        assertEquals(4, lines.size)
        assertFalse(csv.replace("\r\n", "").contains('\n'))
    }

    @Test
    fun `csv numbers are plain decimals and non finite values are empty`() {
        assertEquals("0.0000001", SourceCsv.number(1e-7))
        assertEquals("12345678900", SourceCsv.number(1.23456789e10))
        assertEquals("-97", SourceCsv.number(-97.0))
        assertEquals("0.333333333", SourceCsv.number(1.0 / 3))
        assertEquals("0", SourceCsv.number(-0.0))
        assertEquals("", SourceCsv.number(Double.NaN))
        assertEquals("", SourceCsv.number(Double.NEGATIVE_INFINITY))
    }

    @Test
    fun `csv header fields with commas and quotes are escaped`() {
        val csv = SourceCsv.build(listOf(RecordColumn("v0", "名称, 带 \"引号\"", null)), emptyList())
        assertEquals("\uFEFF从第一行起的时间 (s),\"名称, 带 \"\"引号\"\"\"\r\n", csv)
    }

    @Test
    fun `nullable numbers become nan`() {
        assertTrue((null as Float?).orNaN().isNaN())
        assertTrue(Float.POSITIVE_INFINITY.orNaN().isNaN())
        assertEquals(2.5, 2.5f.orNaN(), 0.0)
        assertTrue((null as Int?).orNaN().isNaN())
        assertEquals(-58.0, (-58).orNaN(), 0.0)
    }

    @Test
    fun `source bar stays while a recording is still showing`() {
        assertTrue(showSourceBar(readable = true, recording = dev.toolbox.core.record.RecorderState.Idle))
        assertFalse(showSourceBar(readable = false, recording = dev.toolbox.core.record.RecorderState.Idle))
        assertTrue(
            showSourceBar(
                readable = false,
                recording = dev.toolbox.core.record.RecorderState.Recording("r", 0, 0, 0),
            ),
        )
    }
}
