package dev.toolbox.feature.radioclock

import kotlin.math.abs

/** 时间从哪来。优先级：卫星 > 网络 > 系统。 */
enum class TimeKind { SYSTEM, NETWORK, SATELLITE }

/**
 * 一个冻结的时间来源：开机时刻（`elapsedRealtime` 的 0 点）对应的 UTC 毫秒。
 * 之后的任何时刻都按单调时钟推（[utcMillisAt]），系统中途对时、用户拨表都不会让发出去的码跳一下。
 *
 * 用 `Double` 的毫秒：现在的 UTC 毫秒数约 1.8 × 10¹²，这个量级上的分辨率约 0.0002 ms，够用。
 */
data class TimeReference(val baseMillis: Double, val kind: TimeKind) {

    /** 单调时钟 [elapsedNanos]（`SystemClock.elapsedRealtimeNanos()`）那一刻的 UTC 毫秒。 */
    fun utcMillisAt(elapsedNanos: Long): Double = baseMillis + elapsedNanos / 1e6

    companion object {
        /** 同一时刻读到的 UTC 毫秒和单调时钟，换成开机时刻的 UTC 毫秒。 */
        fun base(utcMillis: Long, elapsedNanos: Long): Double = utcMillis - elapsedNanos / 1e6

        /** 选用哪个来源：有卫星用卫星，没有用网络，都没有用系统时钟。 */
        fun pick(satellite: TimeReference?, network: TimeReference?, system: TimeReference): TimeReference =
            satellite ?: network ?: system

        /**
         * 几次卫星定位（各自的 UTC 时间和单调时钟时刻）换成开机时刻的 UTC 毫秒，取中位数；一次都没有时为 null。
         * 偶数次时取中间两个的平均。
         */
        fun satelliteBase(samples: List<SatelliteSample>): Double? {
            if (samples.isEmpty()) return null
            val bases = samples.map { base(it.utcMillis, it.elapsedNanos) }.sorted()
            val mid = bases.size / 2
            return if (bases.size % 2 == 1) bases[mid] else (bases[mid - 1] + bases[mid]) / 2
        }

        /**
         * 卫星给的时间能不能用。定位给的时间不保证对：接收机刚启动、还没收到闰秒参数时可能差出十几秒，
         * 老芯片还有周数翻转差出很多年的毛病；把表对错比对不上更糟，所以先和别的来源比一比。
         *
         * - 有网络时间：差超过 [NETWORK_TOLERANCE_MILLIS] 就不采用。两个互相独立的来源差这么多，更可能错的是刚开机的接收机。
         * - 没有网络时间：只能和系统时钟比，差超过 [SYSTEM_TOLERANCE_MILLIS] 才不采用（多半是周数翻转这类大错）；
         *   系统时钟被手动拨偏几分钟很常见，那正是想用卫星校时的时候。
         *
         * 返回结果里带着和谁比、差多少（卫星减对方，正数表示卫星的时间更晚）。
         */
        fun accept(satelliteBase: Double, networkBase: Double?, systemBase: Double): SatelliteVerdict =
            if (networkBase != null) {
                val diff = satelliteBase - networkBase
                SatelliteVerdict(abs(diff) <= NETWORK_TOLERANCE_MILLIS, TimeKind.NETWORK, diff)
            } else {
                val diff = satelliteBase - systemBase
                SatelliteVerdict(abs(diff) <= SYSTEM_TOLERANCE_MILLIS, TimeKind.SYSTEM, diff)
            }

        const val NETWORK_TOLERANCE_MILLIS = 2_000.0
        const val SYSTEM_TOLERANCE_MILLIS = 10 * 60_000.0
    }
}

/** 一次卫星定位里的时间：定位时刻的 UTC 毫秒，和同一时刻的单调时钟（`elapsedRealtimeNanos`）。 */
data class SatelliteSample(val utcMillis: Long, val elapsedNanos: Long)

/**
 * 卫星时间的检查结果。
 *
 * @property comparedTo 和哪个来源比的（有网络时间就是网络，否则是系统时钟）。
 * @property differenceMillis 卫星减对方，毫秒。
 */
data class SatelliteVerdict(val accepted: Boolean, val comparedTo: TimeKind, val differenceMillis: Double)

/**
 * 第 0 帧从扬声器出来的时刻换成单调时钟（`elapsedRealtimeNanos`）。
 * [f0Nano] 是 `AudioOutput.frameToNanos(0)`（`System.nanoTime()` 基准）；[nowNano]、[nowElapsedNano] 是紧挨着读的两种时钟。
 * 两种时钟不直接互减，只把同一种时钟里的差值搬过去。
 */
fun frameZeroElapsedNanos(f0Nano: Long, nowNano: Long, nowElapsedNano: Long): Long = nowElapsedNano + (f0Nano - nowNano)

/** 什么时候重写生成器的锚点、多久查一次。 */
object AnchorPolicy {
    /** 新算的锚点和生成器里的差这么多（毫秒）以上才写：每次都写的话，时间戳的小抖动会让秒沿每秒跳一下。 */
    const val REWRITE_MILLIS = 2.0

    /** 还没对上、或刚对上的头 [SETTLING_NANOS] 里多久查一次。开头的时间戳是按播放头估的，会早几十毫秒，要尽快纠正。 */
    const val FAST_INTERVAL_MILLIS = 50L

    /** 稳定之后多久查一次：欠载、音频时钟和系统时钟的几十 ppm 漂移都在一秒内吃掉。 */
    const val SLOW_INTERVAL_MILLIS = 1_000L

    const val SETTLING_NANOS = 2_000_000_000L

    fun shouldWrite(current: Double, next: Double): Boolean =
        !next.isNaN() && (current.isNaN() || abs(next - current) > REWRITE_MILLIS)

    /** [alignedAtNanos] 是第一次对上的时刻（没对上为 null），和 [nowNanos] 同一个时钟。 */
    fun intervalMillis(alignedAtNanos: Long?, nowNanos: Long): Long =
        if (alignedAtNanos == null || nowNanos - alignedAtNanos < SETTLING_NANOS) FAST_INTERVAL_MILLIS else SLOW_INTERVAL_MILLIS
}
