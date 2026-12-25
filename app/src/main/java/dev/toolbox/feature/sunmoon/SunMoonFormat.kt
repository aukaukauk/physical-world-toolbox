package dev.toolbox.feature.sunmoon

import dev.toolbox.core.measure.NO_READING_TEXT
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 太阳 / 月亮页的数字格式（纯函数，有单元测试）。单位词（时、分、天）由页面从 strings.xml 取。 */
internal object SunMoonFormat {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    /** 当地时刻「07:12」；没有为「—」。 */
    fun clock(epochMillis: Long?, zone: ZoneId): String =
        epochMillis?.let { CLOCK.format(Instant.ofEpochMilli(it).atZone(zone)) } ?: NO_READING_TEXT

    /** 一段时间「05:31–06:15」；没有为「—」。 */
    fun window(w: TimeWindow?, zone: ZoneId): String =
        w?.let { clock(it.startMillis, zone) + "–" + clock(it.endMillis, zone) } ?: NO_READING_TEXT

    /** 整度「214°」「−12°」，负号用「−」，四舍五入后的 −0 写成 0。 */
    fun degrees(value: Double): String {
        if (!value.isFinite()) return NO_READING_TEXT
        val n = value.roundToInt()
        return if (n < 0) "−${-n}°" else "$n°"
    }

    /** 时长换成整分钟后的（时, 分）。 */
    fun hoursMinutes(millis: Long): Pair<Int, Int> {
        val minutes = (millis / 60_000.0).roundToLong().coerceAtLeast(0)
        return (minutes / 60).toInt() to (minutes % 60).toInt()
    }

    /** 一段时长「4:16」（时:分），小时不补零。 */
    fun hoursClock(millis: Long): String {
        val (h, m) = hoursMinutes(millis)
        return String.format(Locale.ROOT, "%d:%02d", h, m)
    }

    /** 照亮比例的整数百分比，0–100。只有真正接近 0 / 1 时才写 0 / 100（差半个百分点以内）。 */
    fun percent(fraction: Double): Int = (fraction.coerceIn(0.0, 1.0) * 100).roundToInt()

    /** 一位小数，如月龄「10.3」。 */
    fun oneDecimal(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

    /** 纬度、经度的绝对值（一位小数），南北、东西由页面按正负选字。 */
    fun coordinate(value: Double): String = String.format(Locale.ROOT, "%.1f", abs(value))

    /** 距离「384,400」（km 取整、千位分隔）。 */
    fun kilometers(value: Double): String = String.format(Locale.ROOT, "%,d", value.roundToLong())

    /** 时区偏移「UTC+08:00」「UTC−03:30」「UTC」。 */
    fun utcOffset(offset: ZoneOffset): String {
        if (offset.totalSeconds == 0) return "UTC"
        val id = offset.id // "+08:00"、"-03:30"
        return "UTC" + id.replace('-', '−')
    }
}
