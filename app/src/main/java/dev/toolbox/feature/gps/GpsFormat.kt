package dev.toolbox.feature.gps

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * GPS 页的读数格式。纯函数，单元测试覆盖。负号用「−」（U+2212）；非有限值返回 null，界面显示「—」。
 */
object GpsFormat {

    /** 水平 / 垂直精度：10 m 以下一位小数，以上取整（和卫星天空图一致）。 */
    fun accuracy(meters: Float): String? {
        if (!meters.isFinite() || meters < 0f) return null
        return if (meters < 10f) String.format(Locale.ROOT, "%.1f", meters) else meters.roundToInt().toString()
    }

    /** 海拔：一位小数，负数用「−」。 */
    fun altitude(meters: Double): String? {
        if (!meters.isFinite()) return null
        return minus(String.format(Locale.ROOT, "%.1f", meters))
    }

    /** 方向：整度，0–359。 */
    fun bearing(degrees: Float): String? {
        if (!degrees.isFinite()) return null
        val d = ((degrees.roundToInt() % 360) + 360) % 360
        return "$d°"
    }

    /** 八方位的第几个：0 是北，顺时针，每个占 45°。 */
    fun octant(degrees: Float): Int? =
        if (!degrees.isFinite()) null else (((degrees / 45f).roundToInt() % 8) + 8) % 8

    /** m/s → km/h，一位小数。 */
    fun kmh(metersPerSecond: Float): String? =
        if (metersPerSecond.isFinite() && metersPerSecond >= 0f) String.format(Locale.ROOT, "%.1f", metersPerSecond * 3.6f) else null

    /** 比这还慢时分不清是走动还是误差。 */
    const val MOVING_METERS_PER_SECOND = 0.6f

    private val UTC_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC)

    /** 定位时刻的 UTC 时间「13:34:00」。时间无效（≤ 0）时返回 null。 */
    fun utcTime(millis: Long): String? = if (millis <= 0L) null else UTC_TIME.format(Instant.ofEpochMilli(millis))

    /** 首次定位用时：100 秒以内一位小数，以上取整。 */
    fun seconds(nanos: Long): String? {
        if (nanos < 0L) return null
        val s = nanos / 1e9
        return if (s < 100.0) String.format(Locale.ROOT, "%.1f", s) else s.roundToInt().toString()
    }

    /** 把 ASCII 负号换成「−」；四舍五入成 0 的负数（「-0.0」）去掉负号。 */
    fun minus(text: String): String =
        if (text.startsWith('-') && text.all { it == '-' || it == '0' || it == '.' }) text.drop(1) else text.replace('-', '−')
}
