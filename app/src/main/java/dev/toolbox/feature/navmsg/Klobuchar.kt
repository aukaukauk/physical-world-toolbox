package dev.toolbox.feature.navmsg

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * GPS 广播电离层模型（Klobuchar，IS-GPS-200 20.3.3.5.2.5），只算头顶方向（仰角 90°，倾斜因子为 1）：
 * 这时穿刺点就是接收机自己的位置。
 */
object Klobuchar {
    const val SPEED_OF_LIGHT: Double = 299_792_458.0
    private const val NIGHT_DELAY = 5e-9

    /** 穿刺点纬度的上下限（半周），规范给的。 */
    private const val MAX_LATITUDE = 0.416

    /**
     * 头顶方向 L1 的电离层延迟（秒）。
     *
     * @param alpha α0–α3，[beta] β0–β3（第 18 页原值）。
     * @param gpsSecondsOfDay GPS 时的日内秒。
     */
    fun zenithDelaySeconds(
        alpha: List<Double>,
        beta: List<Double>,
        latitudeDeg: Double,
        longitudeDeg: Double,
        gpsSecondsOfDay: Double,
    ): Double {
        require(alpha.size == 4 && beta.size == 4)
        val phi = (latitudeDeg / 180.0).coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
        val lambda = longitudeDeg / 180.0
        val phiM = phi + 0.064 * cos((lambda - 1.617) * PI)
        val t = floorMod(43_200.0 * lambda + gpsSecondsOfDay, DAY_SECONDS.toDouble())
        var amp = 0.0
        var per = 0.0
        var power = 1.0
        for (n in 0 until 4) {
            amp += alpha[n] * power
            per += beta[n] * power
            power *= phiM
        }
        amp = amp.coerceAtLeast(0.0)
        per = per.coerceAtLeast(72_000.0)
        val x = 2 * PI * (t - 50_400.0) / per
        return if (abs(x) < 1.57) NIGHT_DELAY + amp * (1 - x * x / 2 + x * x * x * x / 24) else NIGHT_DELAY
    }

    /** 同 [zenithDelaySeconds]，换成米。 */
    fun zenithDelayMeters(
        alpha: List<Double>,
        beta: List<Double>,
        latitudeDeg: Double,
        longitudeDeg: Double,
        gpsSecondsOfDay: Double,
    ): Double = zenithDelaySeconds(alpha, beta, latitudeDeg, longitudeDeg, gpsSecondsOfDay) * SPEED_OF_LIGHT

    private fun floorMod(value: Double, period: Double): Double = value - period * floor(value / period)
}

/** GPS 时和 Unix 时之间的换算（整秒）。 */
object GpsCalendar {
    /** GPS 时零点（1980-01-06 00:00 UTC）的 Unix 秒。 */
    const val GPS_EPOCH_UNIX_SECONDS: Long = 315_964_800L
    const val SECONDS_PER_WEEK: Long = 604_800L

    /** 没收到电文时按这个闰秒换算（2017 年起一直是 18 秒）。 */
    const val DEFAULT_LEAP_SECONDS: Int = 18

    /** Galileo 周数从 1999-08-22 起算，比 GPS 周少 1024。 */
    const val GALILEO_WEEK_OFFSET: Int = 1024

    /** 由系统时间（Unix 毫秒）算出的 GPS 整周，作为还原 10 位、8 位周数的参考。 */
    fun referenceWeek(unixMillis: Long, leapSeconds: Int = DEFAULT_LEAP_SECONDS): Int =
        Math.floorDiv(unixMillis / 1000 - GPS_EPOCH_UNIX_SECONDS + leapSeconds, SECONDS_PER_WEEK).toInt()

    /** GPS 时的日内秒。 */
    fun gpsSecondsOfDay(unixMillis: Long, leapSeconds: Int = DEFAULT_LEAP_SECONDS): Double {
        val gpsMillis = unixMillis - GPS_EPOCH_UNIX_SECONDS * 1000 + leapSeconds * 1000L
        return Math.floorMod(gpsMillis, DAY_SECONDS * 1000) / 1000.0
    }

    /** 把只剩低 [bits] 位的周数还原成离 [referenceWeek] 最近的完整周。 */
    fun fullWeek(truncated: Int, bits: Int, referenceWeek: Int): Int {
        val span = 1 shl bits
        val k = ((referenceWeek - truncated).toDouble() / span).roundToLong()
        return (truncated + span * k).toInt()
    }

    /**
     * 闰秒生效的那一天（UTC 日期，从 1970-01-01 起的天数）：第 [week] 周（完整 GPS 周）的第 [dn] 天，1 = 周日，
     * 闰秒在这一天末尾插入。用这一天中午换算，几十秒的 GPS–UTC 差不会跨日。
     */
    fun leapEpochDay(week: Int, dn: Int): Long {
        val gpsSeconds = week * SECONDS_PER_WEEK + (dn - 1) * DAY_SECONDS + DAY_SECONDS / 2
        return Math.floorDiv(gpsSeconds + GPS_EPOCH_UNIX_SECONDS, DAY_SECONDS)
    }
}

private const val DAY_SECONDS = 86_400L
