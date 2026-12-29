package dev.toolbox.feature.altitude

import dev.toolbox.core.fixed

/** 读屏说「最近多久」用的时间：放得下已记录数据的最小一档，最长 6 小时（和 [PressureTrend] 保留的长度一样）。 */
enum class TrendWindow(val millis: Long) {
    MIN_1(1 * MINUTE),
    MIN_3(3 * MINUTE),
    MIN_10(10 * MINUTE),
    MIN_30(30 * MINUTE),
    HOUR_1(60 * MINUTE),
    HOUR_3(180 * MINUTE),
    HOUR_6(360 * MINUTE),
    ;

    companion object {
        /** 能放下 [spanMillis] 的最小一档；超过 6 小时按 6 小时（更早的已经被丢掉）。 */
        fun forSpan(spanMillis: Long): TrendWindow = entries.firstOrNull { spanMillis <= it.millis } ?: HOUR_6
    }
}

private const val MINUTE = 60_000L

/**
 * 一份趋势快照里读屏要说的两样：最近多久、气压变了多少（取到 0.1 hPa，念的就是这么多；不到两个点时为 null）。
 * 曲线一秒换二十几份快照，这两样要过一阵才变一次。
 */
data class TrendNote(val window: TrendWindow, val changeHpa: Double?) {
    companion object {
        fun of(trend: TrendSnapshot): TrendNote {
            val window = TrendWindow.forSpan(trend.spanMillis)
            val change = PressureTrend.change(trend, window.millis)?.first
            // 加 0.0 是把 −0.0 变成 0.0：两个都念「0.0」，别算作变了
            return TrendNote(window, change?.let { fixed(it, 1).toDouble() + 0.0 })
        }
    }
}

/** 这一页的小判断，纯函数，单元测试覆盖。 */
object AltitudeLogic {
    /** 能填的已知海拔范围（米）：死海岸边约 −430 m，珠峰 8849 m。 */
    const val MIN_KNOWN_ALTITUDE = -500.0
    const val MAX_KNOWN_ALTITUDE = 9000.0

    fun isPlausibleAltitude(meters: Double): Boolean = meters.isFinite() && meters in MIN_KNOWN_ALTITUDE..MAX_KNOWN_ALTITUDE

    /**
     * 解析输入框里的海拔：允许前面一个负号（「-」或「−」）、一个小数点。空、只有符号、解析不了时返回 null。
     */
    fun parseAltitude(text: String): Double? {
        val normalized = text.trim().replace('−', '-')
        if (normalized.isEmpty() || normalized == "-" || normalized == ".") return null
        return normalized.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** 输入框只收：开头一个负号、数字、一个小数点，最多 [maxLength] 个字符。 */
    fun sanitizeAltitudeInput(text: String, maxLength: Int = MAX_INPUT_LENGTH): String = buildString {
        var dot = false
        text.forEachIndexed { i, c ->
            when {
                c.isDigit() -> append(c)
                c == '.' && !dot -> {
                    dot = true
                    append(c)
                }
                (c == '-' || c == '−') && i == 0 -> append('-')
            }
        }
    }.take(maxLength)

    const val MAX_INPUT_LENGTH = 7

    /** 中位数（卫星海拔取几次定位的中位数，去掉偶尔的跳变）。空列表返回 null。 */
    fun median(values: List<Double>): Double? {
        val sorted = values.filter { it.isFinite() }.sorted()
        if (sorted.isEmpty()) return null
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }
}
