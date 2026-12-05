package dev.toolbox.core.source.gnss

import kotlin.math.roundToLong

/*
 * 由接收机钟（GnssClockData）换算 GPS 时和 UTC。纯 Kotlin，不碰 android.*，单元测试覆盖。
 *
 * 依据 Android `GnssClock` 的 API 文档：接收机对 GPS 时的估计 = TimeNanos − (FullBiasNanos + BiasNanos)，
 * UTC = 上式 − LeapSecond × 1e9。和 [receiverGpsNanos] 不同，这里每个历元都用这一历元自己的钟差，
 * 得到的是芯片眼里的「真时间」；[receiverGpsNanos] 用整段订阅固定的基准，含接收机钟差，是给伪距用的。
 *
 * 量级：2026 年 GPS 时约 1.48e18 ns，加上 GPS 纪元的 3.16e17 后约 1.8e18，离 Long 的上限 9.2e18 还远。
 */

/** 1980-01-06T00:00:00Z（GPS 纪元）的 Unix 纳秒。 */
const val GPS_EPOCH_UNIX_NANOS = 315_964_800L * NANOS_PER_SECOND

/** 这一历元接收机对 GPS 时的估计（1980-01-06 起的纳秒）；钟里没有 `fullBiasNanos`（还没估出 GPS 时）时为 null。 */
fun gpsNanosOf(clock: GnssClockData): Long? = clock.fullBiasNanos?.let {
    clock.timeNanos - it - (clock.biasNanos?.takeIf(Double::isFinite)?.roundToLong() ?: 0L)
}

/** GPS 时 → UTC（Unix 纪元起的纳秒）。[leapSeconds] 是 GPS − UTC 的闰秒数。 */
fun utcUnixNanosOf(gpsNanos: Long, leapSeconds: Int): Long =
    GPS_EPOCH_UNIX_NANOS + gpsNanos - leapSeconds * NANOS_PER_SECOND

/** GPS 周数（不折 1024 周）。 */
fun gpsWeekOf(gpsNanos: Long): Int = (gpsNanos / WEEK_NANOS).toInt()

/** 周内秒。 */
fun gpsTowSecondsOf(gpsNanos: Long): Double = (gpsNanos % WEEK_NANOS) / 1e9
