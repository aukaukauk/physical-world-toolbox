package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.feature.celllog.CellLogFixtures.loggedLte
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class CellLogCsvTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    /** 2026-12-05 15:00:00 北京时间。 */
    private val t = 1_796_454_000_000L

    private fun lines(text: String): List<String> {
        assertTrue("以 BOM 开头", text.startsWith("\uFEFF"))
        assertTrue("行尾是 CRLF", text.endsWith("\r\n"))
        return text.removePrefix("\uFEFF").removeSuffix("\r\n").split("\r\n")
    }

    @Test
    fun `the header lists the columns`() {
        val header = lines(CellLogCsv.text(emptyList(), zone)).single()
        assertEquals(
            "rat,mcc,mnc,cell_id,enb,sector,area_code,pci,channel,band,operator,served,first_seen,last_seen,visits,best_dbm,lat,lon",
            header,
        )
    }

    @Test
    fun `an LTE row has its eNB, sector and the strongest point`() {
        val cell = loggedLte(
            cellId = 123_456_789L,
            firstSeen = t - 86_400_000L,
            lastSeen = t + 1_234L,
            bestDbm = -88,
            points = listOf(
                CellPoint(39.9, 116.4, 8, -100, null, t),
                CellPoint(39.912345678, 116.398765432, 8, -88, 12, t),
            ),
        )
        val row = lines(CellLogCsv.text(listOf(cell), zone))[1]
        assertEquals(
            "LTE,460,00,123456789,482253,21,21514,214,1300,B3,中国移动,1," +
                "2026-12-04T15:00:00+08:00,2026-12-05T15:00:01+08:00,1,-88,39.91235,116.39877",
            row,
        )
    }

    @Test
    fun `an NR row leaves eNB and sector empty and an unlocated cell has no coordinates`() {
        val cell = loggedLte(cellId = 9_876_543_210L, rat = CellRat.NR, band = "n78", lastSeen = t, operator = null, bestDbm = null)
        val row = lines(CellLogCsv.text(listOf(cell), zone))[1]
        assertEquals("NR,460,00,9876543210,,,21514,214,1300,n78,,1,2026-12-05T15:00:00+08:00,2026-12-05T15:00:00+08:00,1,,,", row)
    }

    @Test
    fun `non-finite coordinates are left empty and text with commas or quotes is quoted`() {
        val cell = loggedLte(
            operator = "Say \"hi\", ok",
            lastSeen = t,
            points = listOf(CellPoint(Double.NaN, Double.POSITIVE_INFINITY, null, -90, null, t)),
        )
        val row = lines(CellLogCsv.text(listOf(cell), zone))[1]
        assertTrue(row, row.contains(",\"Say \"\"hi\"\", ok\","))
        assertTrue(row, row.endsWith(",-97,,"))
    }
}
