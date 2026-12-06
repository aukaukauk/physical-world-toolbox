package dev.toolbox.feature.celllog

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

class CellLogFormatTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    /** 2026-12-05 15:00 北京时间。 */
    private val now = 1_796_454_000_000L
    private val hour = 3_600_000L
    private val day = 24 * hour

    @Test
    fun `earlier today shows the time`() {
        assertEquals(SeenText.Today("14:30"), CellLogFormat.seenText(now - 30 * 60_000L, now, zone))
        // 0 点刚过也是今天
        assertEquals(SeenText.Today("00:00"), CellLogFormat.seenText(now - 15 * hour, now, zone))
    }

    @Test
    fun `within a week shows days ago by calendar day`() {
        // 昨天 23:59 也是 1 天前
        assertEquals(SeenText.DaysAgo(1), CellLogFormat.seenText(now - 15 * hour - 60_000L, now, zone))
        assertEquals(SeenText.DaysAgo(3), CellLogFormat.seenText(now - 3 * day, now, zone))
        assertEquals(SeenText.DaysAgo(6), CellLogFormat.seenText(now - 6 * day, now, zone))
    }

    @Test
    fun `older shows the date`() {
        assertEquals(SeenText.OnDate("2026-11-28"), CellLogFormat.seenText(now - 7 * day, now, zone))
        assertEquals(SeenText.OnDate("2026-11-02"), CellLogFormat.seenText(now - 33 * day, now, zone))
    }

    @Test
    fun `a time in the future counts as today`() {
        assertEquals(SeenText.Today("16:00"), CellLogFormat.seenText(now + hour, now, zone))
    }

    @Test
    fun `date time and numbers`() {
        assertEquals("2026-12-05 15:00", CellLogFormat.dateTime(now, zone))
        assertEquals("−97", CellLogFormat.dbm(-97))
        assertEquals("0", CellLogFormat.dbm(0))
        assertEquals("8", CellLogFormat.meters(7.6f))
    }

    @Test
    fun `radio text names the rat once`() {
        assertEquals("LTE B3", CellLogFormat.radio("LTE", "B3"))
        assertEquals("5G NR n78", CellLogFormat.radio("5G NR", "n78"))
        // GSM 的频段名自带制式名
        assertEquals("GSM 900", CellLogFormat.radio("GSM", "GSM 900"))
        assertEquals("GSM 850", CellLogFormat.radio("GSM", "GSM 850"))
        assertEquals("GSM DCS 1800", CellLogFormat.radio("GSM", "DCS 1800"))
        // 只是开头几个字母相同不算
        assertEquals("GSM GSMX", CellLogFormat.radio("GSM", "GSMX"))
        assertEquals("WCDMA", CellLogFormat.radio("WCDMA", null))
    }
}
