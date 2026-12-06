package dev.toolbox.feature.celllog

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** 「什么时候见到的」的三种说法，页面按种类取文案。 */
internal sealed interface SeenText {
    /** 今天：「今天 14:30」。 */
    data class Today(val time: String) : SeenText

    /** 7 天内：「3 天前」。 */
    data class DaysAgo(val days: Int) : SeenText

    /** 更早：「2026-11-02」。 */
    data class OnDate(val date: String) : SeenText
}

/** 收集簿的文字格式（纯函数，有单元测试）。 */
internal object CellLogFormat {

    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    private val DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
    private val DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

    /** 一周以内说「n 天前」，再往前写日期。 */
    const val DAYS_AGO_LIMIT = 7

    /** 按本地日历算：同一天「今天 14:30」；1–6 天前「n 天前」；更早写日期。比现在还晚（改过系统时间）按今天算。 */
    fun seenText(millis: Long, nowMillis: Long, zone: ZoneId): SeenText {
        val seen = Instant.ofEpochMilli(millis).atZone(zone)
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(seen.toLocalDate(), today)
        return when {
            days <= 0 -> SeenText.Today(TIME.format(seen))
            days < DAYS_AGO_LIMIT -> SeenText.DaysAgo(days.toInt())
            else -> SeenText.OnDate(DATE.format(seen))
        }
    }

    /** 详情里的完整时间「2026-11-02 14:30」。 */
    fun dateTime(millis: Long, zone: ZoneId): String = DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(zone))

    /** 信号「−97」：负号用 U+2212。 */
    fun dbm(value: Int): String = if (value < 0) "−${-value}" else value.toString()

    /** 位置精度、距离的整米数。 */
    fun meters(value: Float): String = Math.round(value).toString()

    /**
     * 制式加频段：「LTE B3」「GSM DCS 1800」。频段名本身已经以制式名开头（GSM 的「GSM 900」）时只写频段，
     * 不写成「GSM GSM 900」。
     */
    fun radio(ratLabel: String, band: String?): String = when {
        band == null -> ratLabel
        namesRat(ratLabel, band) -> band
        else -> "$ratLabel $band"
    }

    /**
     * 标题里的制式加频段，字和 [radio] 一样，只是能连着的空格换成不换行空格：制式名、频段名内部的空格
     * （「5G NR」「DCS 1800」）；频段名不带空格时还有制式和频段之间那个，「LTE B3」「5G NR n41」整段不拆。
     * 频段名自带空格时制式和频段之间留普通空格：「GSM DCS 1800」整段连上，大字体下比一行还宽时只能从数字中间断开，
     * 留着这个空格就折成「GSM / DCS 1800」。
     */
    fun radioTitle(ratLabel: String, band: String?): String {
        val rat = ratLabel.replace(' ', NBSP)
        return when {
            band == null -> rat
            namesRat(ratLabel, band) -> band.replace(' ', NBSP)
            ' ' in band -> "$rat ${band.replace(' ', NBSP)}"
            else -> "$rat$NBSP$band"
        }
    }

    /** 频段名本身已经以制式名开头（GSM 的「GSM 900」）。 */
    private fun namesRat(ratLabel: String, band: String): Boolean = band == ratLabel || band.startsWith("$ratLabel ")

    private const val NBSP = '\u00A0'
}
