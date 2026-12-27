package dev.toolbox.feature.csranging

import java.util.Locale
import kotlin.math.roundToInt

/**
 * 实测刷新率：最近 [windowNanos] 内收到几条读数。读数断了以后窗口里只剩旧的，
 * 超过窗口就算不出来（null），不会一直显示断之前的速率。
 */
internal class RateMeter(private val windowNanos: Long = 2_000_000_000L) {
    private val times = ArrayDeque<Long>()

    fun add(nanos: Long) {
        times.addLast(nanos)
        trim(nanos)
    }

    fun reset() = times.clear()

    /** 现在的速率（Hz）；不到两条读数、或最近一条已经超出窗口时为 null。 */
    fun hz(nowNanos: Long): Double? {
        trim(nowNanos)
        if (times.size < 2) return null
        val span = times.last() - times.first()
        if (span <= 0L) return null
        return (times.size - 1) * 1e9 / span
    }

    private fun trim(now: Long) {
        while (times.isNotEmpty() && now - times.first() > windowNanos) times.removeFirst()
    }
}

/** 读数的文字格式。负号用「−」，读不到返回 null（界面显示「—」）。 */
internal object RangeFormat {

    /** 距离（m），一位小数：误差有几十厘米，再细没有意义。近处偶尔报出很小的负数（标定偏差），照实显示。 */
    fun distance(meters: Float?): String? = meters?.takeIf { it.isFinite() }?.let { signed(String.format(Locale.ROOT, "%.1f", it)) }

    /** 刷新率：不到 10 Hz 一位小数，否则整数。 */
    fun rate(hz: Double?): String? = hz?.takeIf { it.isFinite() && it > 0.0 }?.let {
        if (it < 10.0) String.format(Locale.ROOT, "%.1f", it) else it.roundToInt().toString()
    }

    /** 距上次读数多久（s）：不到 10 秒一位小数，否则整数；超过一小时不再写数。 */
    fun age(nanos: Long?): String? {
        if (nanos == null || nanos < 0L) return null
        val seconds = nanos / 1e9
        return when {
            seconds < 10.0 -> String.format(Locale.ROOT, "%.1f", seconds)
            seconds < 3600.0 -> seconds.toInt().toString()
            else -> null
        }
    }

    /** 「-」换成「−」；四舍五入后是零的（「-0.0」）不带负号。 */
    private fun signed(text: String): String {
        if (!text.startsWith("-")) return text
        val body = text.substring(1)
        return if (body.all { it == '0' || it == '.' }) body else "−$body"
    }
}
