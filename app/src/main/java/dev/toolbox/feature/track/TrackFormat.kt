package dev.toolbox.feature.track

import dev.toolbox.core.measure.NO_READING_TEXT
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 轨迹页的数字格式（纯函数，有单元测试）。 */
internal object TrackFormat {

    /** 距离：1 km 以下「356 m」，10 km 以下「1.23 km」，再往上「12.3 km」。没有为「—」。 */
    fun distance(meters: Double?): String = when {
        meters == null || !meters.isFinite() -> NO_READING_TEXT
        meters < 999.5 -> "${meters.roundToInt()} m"
        meters < 9_995.0 -> String.format(Locale.ROOT, "%.2f km", meters / 1000)
        else -> String.format(Locale.ROOT, "%.1f km", meters / 1000)
    }

    /** 面积：10 万平方米以下「1,234 m²」（千位分隔），再往上「0.12 km²」。没有为「—」。 */
    fun area(squareMeters: Double?): String = when {
        squareMeters == null || !squareMeters.isFinite() -> NO_READING_TEXT
        squareMeters < 99_999.5 -> String.format(Locale.ROOT, "%,d m²", squareMeters.roundToLong())
        else -> String.format(Locale.ROOT, "%.2f km²", squareMeters / 1e6)
    }

    /** 1 亩 = 10000 / 15 平方米。 */
    const val SQUARE_METERS_PER_MU = 10_000.0 / 15.0

    /** 换成亩，一位小数（不到 0.1 亩时两位）。 */
    fun mu(squareMeters: Double): String {
        val mu = squareMeters / SQUARE_METERS_PER_MU
        return if (mu < 0.095) String.format(Locale.ROOT, "%.2f", mu) else String.format(Locale.ROOT, "%.1f", mu)
    }

    /** 用时「05:07」，一小时以上「1:05:07」。 */
    fun elapsed(millis: Long): String {
        val total = (millis.coerceAtLeast(0) / 1000)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%02d:%02d", m, s)
    }

    /** 整米「±4 m」里的数字部分。 */
    fun meters(value: Double): String = value.roundToInt().toString()

    /** 网格间距「10 m」「500 m」「2 km」。 */
    fun gridStep(meters: Double): String =
        if (meters >= 1000) {
            val km = meters / 1000
            if (km == km.roundToLong().toDouble()) "${km.roundToLong()} km" else String.format(Locale.ROOT, "%.1f km", km)
        } else if (meters >= 1) {
            "${meters.roundToLong()} m"
        } else {
            String.format(Locale.ROOT, "%.1f m", meters)
        }
}
