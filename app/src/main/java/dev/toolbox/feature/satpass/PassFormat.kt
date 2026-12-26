package dev.toolbox.feature.satpass

import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.measure.NO_READING_TEXT
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 根数新旧的档位，决定提示的说法和要不要预报。 */
internal enum class TleAge {
    /** 三天以内：不提示。 */
    FRESH,

    /** 3–14 天：时间可能差一两分钟。 */
    AGING,

    /** 14–90 天：时间可能差十分钟以上，要换。 */
    STALE,

    /** 超过 90 天，或者历元在 30 天以后：不预报。 */
    EXPIRED,
}

/** 倒计时拆成的（时、分、秒）。 */
internal data class Countdown(val hours: Int, val minutes: Int, val seconds: Int)

/** 空间站过境页的数字格式和分档（纯函数，有单元测试）。单位词由页面从 strings.xml 取。 */
internal object PassFormat {
    private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    private const val DAY_MILLIS = 86_400_000L
    private const val FRESH_DAYS = 3.0
    private const val AGING_DAYS = 14.0
    private const val STALE_DAYS = 90.0
    private const val FUTURE_DAYS = 30.0

    /** 当地时刻「20:14」；没有为「—」。 */
    fun clock(epochMillis: Long?, zone: ZoneId): String =
        epochMillis?.let { CLOCK.format(Instant.ofEpochMilli(it).atZone(zone)) } ?: NO_READING_TEXT

    /** 整度「312°」「−3°」，负号用「−」，四舍五入后的 −0 写成 0。 */
    fun degrees(value: Double?): String {
        if (value == null || !value.isFinite()) return NO_READING_TEXT
        val n = value.roundToInt()
        return if (n < 0) "−${-n}°" else "$n°"
    }

    /** 转多少、抬多少的整数度，不带方向。 */
    fun wholeDegrees(value: Double): Int = abs(value).roundToInt()

    /** 方位角的八方位序号：0 北、1 东北 … 7 西北（每个方位以正方位为中心占 45°）。 */
    fun octant(azimuthDeg: Double): Int = HeadingMath.octant(azimuthDeg.toFloat())

    /** 距离「720」（km 取整）。 */
    fun kilometers(value: Double): String = value.roundToLong().toString()

    /** 过境时长换成整分钟，不足一分钟按一分钟。 */
    fun durationMinutes(millis: Long): Int = (millis / 60_000.0).roundToInt().coerceAtLeast(1)

    /** 到 [targetMillis] 还有多久；已经过了按 0。秒向上取整，免得最后一秒显示「0 秒」时还没到。 */
    fun countdown(nowMillis: Long, targetMillis: Long): Countdown {
        val total = ((targetMillis - nowMillis).coerceAtLeast(0L) + 999L) / 1000L
        return Countdown((total / 3600).toInt(), ((total % 3600) / 60).toInt(), (total % 60).toInt())
    }

    /** 倒计时的大字「1:00:24」；不到一小时「9:42」。 */
    fun digits(c: Countdown): String =
        if (c.hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", c.hours, c.minutes, c.seconds)
        } else {
            String.format(Locale.ROOT, "%d:%02d", c.minutes, c.seconds)
        }

    /** 根数距今多少天（向下取整；历元在未来时为负）。 */
    fun ageDays(epochMillis: Long, nowMillis: Long): Int = floor((nowMillis - epochMillis).toDouble() / DAY_MILLIS).toInt()

    /** 根数新旧的档位，见 [TleAge]。 */
    fun age(epochMillis: Long, nowMillis: Long): TleAge {
        val days = (nowMillis - epochMillis).toDouble() / DAY_MILLIS
        return when {
            days < -FUTURE_DAYS -> TleAge.EXPIRED
            days <= FRESH_DAYS -> TleAge.FRESH
            days <= AGING_DAYS -> TleAge.AGING
            days <= STALE_DAYS -> TleAge.STALE
            else -> TleAge.EXPIRED
        }
    }

    /** 轨道周期「92.7」（分钟，一位小数）。 */
    fun minutes(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

    /** 倾角「51.64°」（两位小数）。 */
    fun inclination(value: Double): String = String.format(Locale.ROOT, "%.2f°", value)
}
