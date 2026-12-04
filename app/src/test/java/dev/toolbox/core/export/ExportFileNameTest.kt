package dev.toolbox.core.export

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportFileNameTest {
    private val utc = ZoneId.of("UTC")

    // 2026-12-03 23:05:00 UTC
    private val time = 1_796_339_100_000L

    @Test
    fun `title date and extension are joined`() {
        assertEquals("轨迹_20261203_2305.gpx", exportFileName("轨迹", "gpx", time, utc))
    }

    @Test
    fun `the zone decides the date`() {
        assertEquals("轨迹_20261204_0705.gpx", exportFileName("轨迹", "gpx", time, ZoneId.of("Asia/Shanghai")))
    }

    @Test
    fun `characters a file system rejects become underscores`() {
        assertEquals("a_b_c_20261203_2305.wav", exportFileName("a/b:c", "wav", time, utc))
        assertEquals("粉噪 1_3 倍频程_20261203_2305.wav", exportFileName("粉噪 1/3 倍频程", "wav", time, utc))
    }

    @Test
    fun `an empty or all-invalid title falls back`() {
        assertEquals("导出_20261203_2305.txt", exportFileName("", "txt", time, utc))
        assertEquals("导出_20261203_2305.txt", exportFileName(" ./\\ ", "txt", time, utc))
    }

    @Test
    fun `long titles are cut to 55 code points without splitting a surrogate pair`() {
        val name = exportFileName("😀".repeat(80), "csv", time, utc)
        val title = name.removeSuffix("_20261203_2305.csv")
        assertEquals(55, title.codePointCount(0, title.length))
        assertTrue(title.all { it.isSurrogate() })
        assertEquals(110, title.length)
    }
}
