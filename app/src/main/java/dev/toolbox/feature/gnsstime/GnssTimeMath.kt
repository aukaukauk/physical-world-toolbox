package dev.toolbox.feature.gnsstime

import dev.toolbox.core.fixed
import dev.toolbox.core.source.gnss.NANOS_PER_SECOND
import java.util.RandomAccess
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/*
 * 卫星授时的算术：钟差、平滑、走时快慢、嘀声的帧位置和格式。纯 Kotlin，不碰 android.*，单元测试覆盖。
 *
 * 时间基准有三种，别混：
 * - UTC（Unix 纪元起的纳秒）：卫星时间换算来的，或系统墙上时钟；
 * - ert：`SystemClock.elapsedRealtimeNanos`，开机以来的单调时钟，读数和芯片配对时间戳都是它；
 * - nanoTime：`System.nanoTime()`，音频帧时间（`AudioOutput.frameToNanos`）是它。
 */

/** 一次系统钟采样：墙上时钟 [wallMillis] 读到的那一刻是 [ertNanos]（前后两次开机时钟的中点）。 */
data class ClockSample(val ertNanos: Long, val wallMillis: Long)

/** 曲线上的点：每 [bucketNanos] 一段取中位数。逐秒的钟差带着一两毫秒的抖动，十分钟画在一起只是一条粗带子，看不出走势。 */
fun offsetTrend(points: List<OffsetPoint>, bucketNanos: Long = 5_000_000_000L): List<OffsetPoint> {
    if (points.isEmpty()) return emptyList()
    val result = ArrayList<OffsetPoint>()
    var offsets = LongArray(minOf(16, points.size))
    var count = 0
    var key = Math.floorDiv(points.first().ertNanos, bucketNanos)
    var last = 0L
    fun finish() {
        offsets.sort(0, count)
        result.add(OffsetPoint(last, (offsets[(count - 1) / 2] + offsets[count / 2]) / 2))
        count = 0
    }

    // 通常按历元到达，只需一桶工作区。接收机时间戳偶尔倒退，跨桶时沿用按首次出现顺序分组的语义。
    for (point in points) {
        val bucket = Math.floorDiv(point.ertNanos, bucketNanos)
        if (bucket != key) {
            if (bucket < key) return groupedTrend(points, bucketNanos)
            finish()
            key = bucket
        }
        if (count == offsets.size) offsets = offsets.copyOf(count * 2)
        offsets[count++] = point.offsetNanos
        last = point.ertNanos
    }
    finish()
    return result
}

private fun groupedTrend(points: List<OffsetPoint>, bucketNanos: Long): List<OffsetPoint> =
    points.groupBy { Math.floorDiv(it.ertNanos, bucketNanos) }.values.map { bucket ->
        val sorted = bucket.map { it.offsetNanos }.sorted()
        OffsetPoint(bucket.last().ertNanos, (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2)
    }

/** 一个钟差样本：历元在 [ertNanos]，手机比卫星快 [offsetNanos]。 */
data class OffsetPoint(val ertNanos: Long, val offsetNanos: Long)

/** 嘀声的排法：第 k 声从 `anchorFrame + k × 采样率` 帧开始，那一声对着这一分钟的第 `anchorSecondOfMinute + k` 秒。 */
data class TickPlan(val anchorFrame: Long, val anchorSecondOfMinute: Int)

/** 钟差读数怎么说。[UNPAIRED]：历元没配对，读数里含回调延迟，分不出快慢。 */
enum class OffsetVerdict { FAST, SLOW, SAME, WITHIN_JITTER, UNPAIRED }

object GnssTimeMath {

    /** 芯片给的配对时刻要落在「现在之前 0–5 秒」里才用（有的实现给的值和开机时钟对不上）。 */
    const val MAX_PAIR_AGE_NANOS = 5_000_000_000L

    /** 采一次墙上时钟前后两次读开机时钟相隔超过这个（被调度打断）就不要这一次。 */
    const val MAX_SAMPLE_SPREAD_NANOS = 1_000_000L

    /** 接收机钟的不确定度在这以内才算「对上了」：定位前芯片可能只有网络注入的粗时间。 */
    const val MAX_BIAS_UNCERTAINTY_NANOS = 1_000_000.0

    /** 芯片配对过的样本离中位数超过这个，按系统时钟被改过处理（网络校时或手动改）。 */
    const val JUMP_NANOS = 50_000_000L

    /** 平滑窗口：保留最近这么多个钟差，显示其中最近 [MEDIAN_COUNT] 个的中位数。 */
    const val WINDOW_COUNT = 30
    const val MEDIAN_COUNT = 10

    /** 走时快慢：留最近 10 分钟，至少 [DRIFT_MIN_POINTS] 个点、跨度至少 [DRIFT_MIN_SPAN_NANOS] 才算。 */
    const val DRIFT_WINDOW_NANOS = 600_000_000_000L
    const val DRIFT_MIN_POINTS = 180
    const val DRIFT_MIN_SPAN_NANOS = 180_000_000_000L

    /** 新算出的嘀声锚点和旧锚点（顺延整数秒）相差不到半毫秒就不换，免得配对噪声让嘀声前后抖。 */
    const val ANCHOR_KEEP_NANOS = 500_000L

    /** 嘀声在放时，超过这么久没有新的配对过的卫星时间就自动停；只来没配对的历元也一样。 */
    const val TICK_EXPIRE_NANOS = 60_000_000_000L

    /** 粗略模式（用定位结果里的时间）：只准到约 0.1 秒。 */
    const val COARSE_RESOLUTION_NANOS = 100_000_000L

    /**
     * 粗略模式和没配对的样本用的跳变门槛：它们本身就有几十到几百毫秒的噪声，用 [JUMP_NANOS]
     * 会把正常的抖动当成改了时钟、一再清空窗口。
     */
    const val LOOSE_JUMP_NANOS = 5 * COARSE_RESOLUTION_NANOS

    private const val NANOS_PER_MILLI = 1_000_000L

    /**
     * 向下截断到毫秒的读数（`System.currentTimeMillis` 这类）折成纳秒：加半毫秒补截断，
     * 不然平均早 0.5 毫秒，按整毫秒显示时会系统性地偏一格。
     */
    fun truncatedMillisToNanos(millis: Long): Long = millis * NANOS_PER_MILLI + NANOS_PER_MILLI / 2

    /** 芯片的配对时刻 [epochErtNanos] 可信时返回它；没有、比现在晚、或比现在早 5 秒以上返回 null。 */
    fun pairedEpochNanos(epochErtNanos: Long?, nowNanos: Long): Long? =
        epochErtNanos?.takeIf { it <= nowNanos && nowNanos - it <= MAX_PAIR_AGE_NANOS }

    /**
     * 手机系统时钟比卫星时间快多少（纳秒，正 = 快）：把墙上时钟的读数按开机时钟折回到历元时刻，再减卫星 UTC。
     * 两头相减的都是开机时钟，和 nanoTime 无关。墙上时钟的读数是截断到毫秒的，按 [truncatedMillisToNanos] 折算。
     */
    fun systemOffsetNanos(utcNanos: Long, epochErtNanos: Long, wallMillis: Long, sampleErtNanos: Long): Long =
        truncatedMillisToNanos(wallMillis) - (sampleErtNanos - epochErtNanos) - utcNanos

    /** 采一次墙上时钟：前后各读一次开机时钟取中点；两次相隔超过 [MAX_SAMPLE_SPREAD_NANOS] 返回 null。 */
    fun sampleClocks(elapsedNanos: () -> Long, wallMillis: () -> Long): ClockSample? {
        val e1 = elapsedNanos()
        val wall = wallMillis()
        val e2 = elapsedNanos()
        val spread = e2 - e1
        if (spread < 0 || spread > MAX_SAMPLE_SPREAD_NANOS) return null
        return ClockSample(e1 + spread / 2, wall)
    }

    /**
     * 开机时钟减 nanoTime（两者亮屏时同速，差是个常数）：把开机时钟夹在两次 nanoTime 中间读，
     * 连读 [tries] 次取夹得最紧的一次。这里是专门求两个单调时钟的偏移，所以才把它们相减。
     */
    fun ertMinusNanoTime(elapsedNanos: () -> Long, nanoTime: () -> Long, tries: Int = 3): Long {
        var best = Long.MAX_VALUE
        var result = 0L
        repeat(tries) {
            val n1 = nanoTime()
            val e = elapsedNanos()
            val n2 = nanoTime()
            val width = n2 - n1
            if (width in 0 until best) {
                best = width
                result = e - (n1 + width / 2)
            }
        }
        return result
    }

    /** 从 [utcNanos] 到下一个 UTC 整秒还有多少纳秒；正好在整秒上返回一整秒。 */
    fun nanosToNextSecond(utcNanos: Long): Long = NANOS_PER_SECOND - Math.floorMod(utcNanos, NANOS_PER_SECOND)

    /** [utcNanos] 是这一分钟的第几秒（不管闰秒）。 */
    fun secondOfMinute(utcNanos: Long): Int = Math.floorMod(Math.floorDiv(utcNanos, NANOS_PER_SECOND), 60L).toInt()

    /** nanoTime 时刻 [nanoTick] 对应音频流的第几帧（第 0 帧在 [frameZeroNanos] 放出来）。 */
    fun tickFrame(nanoTick: Long, frameZeroNanos: Long, sampleRate: Int): Long =
        ((nanoTick - frameZeroNanos).toDouble() * sampleRate / NANOS_PER_SECOND).roundToLong()

    /**
     * 按最近一个历元（卫星 UTC [utcNanos] 对着开机时钟 [epochErtNanos]）排嘀声：下一个整秒的开机时钟时刻，
     * 减 [ertMinusNano] 换到 nanoTime，再按音频时钟换成帧号。
     */
    fun planTick(utcNanos: Long, epochErtNanos: Long, ertMinusNano: Long, frameZeroNanos: Long, sampleRate: Int): TickPlan {
        val toNext = nanosToNextSecond(utcNanos)
        val nanoTick = epochErtNanos + toNext - ertMinusNano
        return TickPlan(tickFrame(nanoTick, frameZeroNanos, sampleRate), secondOfMinute(utcNanos + toNext))
    }

    /** 新锚点 [newFrame] 和旧锚点 [oldFrame] 顺延整数秒后相差不到 [ANCHOR_KEEP_NANOS]：保留旧的。 */
    fun keepAnchor(oldFrame: Long, newFrame: Long, sampleRate: Int): Boolean {
        val rate = sampleRate.toLong()
        val d = Math.floorMod(newFrame - oldFrame, rate)
        val distance = minOf(d, rate - d)
        return distance * NANOS_PER_SECOND < ANCHOR_KEEP_NANOS * rate
    }

    /** 每个历元重算出 [next] 后真正要用的排法：差得不多时保留 [current]。 */
    fun nextPlan(current: TickPlan?, next: TickPlan, sampleRate: Int): TickPlan =
        if (current != null && keepAnchor(current.anchorFrame, next.anchorFrame, sampleRate)) current else next

    /** 正在放嘀声、最近一个配对过的「已对上」历元在 [lastPairedNanos]：到 [nowNanos] 是不是该自动停了。 */
    fun tickExpired(lastPairedNanos: Long?, nowNanos: Long): Boolean =
        lastPairedNanos == null || nowNanos - lastPairedNanos > TICK_EXPIRE_NANOS

    /** 差得正好约 1 秒（±50 ms）：可能是闰秒变了而手机没有报告闰秒。 */
    fun suspectLeapMismatch(offsetNanos: Long): Boolean = abs(abs(offsetNanos) - NANOS_PER_SECOND) < JUMP_NANOS

    /**
     * 钟差读数的说法，和主读数的取整一致（[GnssTimeFormat.offset]）：按显示的分辨率四舍五入后是 0 时不说快慢，
     * 不是 0 但没超出抖动时也不说。分辨率在已对上时是 1 毫秒，粗略模式和没配对时是 0.1 秒；抖动也比分辨率大时
     * 说「在抖动范围内」，不硬说「差不到 1 毫秒」。
     *
     * [unpaired]：历元时刻用的是回调到达的时刻，钟差里混着几十到几百毫秒、总是偏快的延迟，差不到
     * [LOOSE_JUMP_NANOS] 时分不出快慢，单说这一点。
     */
    fun verdict(offsetNanos: Long, jitterNanos: Long?, coarse: Boolean, unpaired: Boolean = false): OffsetVerdict {
        val resolution = if (coarse || unpaired) COARSE_RESOLUTION_NANOS else NANOS_PER_MILLI
        val jitter = jitterNanos ?: 0L
        val noise = if (unpaired) maxOf(jitter, LOOSE_JUMP_NANOS) else jitter
        val shown = Math.round(offsetNanos.toDouble() / resolution)
        return when {
            shown != 0L && abs(offsetNanos) >= noise -> if (offsetNanos > 0) OffsetVerdict.FAST else OffsetVerdict.SLOW
            unpaired -> OffsetVerdict.UNPAIRED
            shown != 0L || jitter > resolution -> OffsetVerdict.WITHIN_JITTER
            else -> OffsetVerdict.SAME
        }
    }

    /**
     * 走时快慢（毫秒 / 小时）：钟差对时间的最小二乘直线的斜率。点数不足 [DRIFT_MIN_POINTS] 或跨度不足
     * [DRIFT_MIN_SPAN_NANOS] 时为 null。1 ppm = 3.6 ms / 小时。
     */
    fun driftMsPerHour(points: List<OffsetPoint>): Double? {
        if (points.size < DRIFT_MIN_POINTS) return null
        val data = if (points is RandomAccess) points else points.toList()
        val t0 = data.first().ertNanos
        val span = data.last().ertNanos - t0
        if (span < DRIFT_MIN_SPAN_NANOS) return null
        val y0 = data.first().offsetNanos
        var sx = 0.0
        var sy = 0.0
        for (i in data.indices) {
            val p = data[i]
            sx += (p.ertNanos - t0) / 1e9
            sy += (p.offsetNanos - y0) / 1e6
        }
        val mx = sx / data.size
        val my = sy / data.size
        var sxy = 0.0
        var sxx = 0.0
        for (i in data.indices) {
            val p = data[i]
            val x = (p.ertNanos - t0) / 1e9 - mx
            val y = (p.offsetNanos - y0) / 1e6 - my
            sxy += x * y
            sxx += x * x
        }
        if (sxx <= 0.0) return null
        return sxy / sxx * 3_600.0
    }

    /** 线性插值的分位数（[p] 在 0..1），[sorted] 的前 [size] 个数已排好序、不为空。 */
    internal fun percentile(sorted: LongArray, size: Int, p: Double): Double {
        val pos = p * (size - 1)
        val lo = floor(pos).toInt()
        val hi = minOf(lo + 1, size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }
}

/**
 * 钟差的平滑：保留最近 [GnssTimeMath.WINDOW_COUNT] 个，显示值是最近 [GnssTimeMath.MEDIAN_COUNT] 个的中位数，
 * 抖动是窗口里 (P90 − P10) / 2。另留最近 10 分钟的样本算走时快慢、画曲线。
 * 新样本离中位数超过跳变门槛（系统时钟被改过）时全部清空，从这一个重新开始。不是线程安全的。
 */
class OffsetTracker {
    private val window = ArrayDeque<Long>()
    // 同一块数组只往后写。已经发布的读数只持有当时那一段，再来样本或清空也不会改旧窗口。
    private var samples = arrayOfNulls<OffsetPoint>(64)
    private var first = 0
    private var end = 0
    private val sorted = LongArray(GnssTimeMath.WINDOW_COUNT)

    // 定位、授时历元、网络钟与秒针各自触发刷新，只有钟差样本改变时需要重新统计。
    private var savedPoints: List<OffsetPoint>? = null
    private var savedMedian: Long? = null
    private var savedJitter: Long? = null
    private var savedDrift: Double? = null
    private var hasDrift = false

    private fun invalidate() {
        savedPoints = null
        savedMedian = null
        savedJitter = null
        hasDrift = false
    }

    /**
     * 加一个样本；离中位数超过 [jumpNanos] 时先清空。返回 true 表示这一个让窗口清空重来了。
     * 门槛按样本的质量给：配对过的用 [GnssTimeMath.JUMP_NANOS]，粗略或没配对的用 [GnssTimeMath.LOOSE_JUMP_NANOS]。
     */
    fun add(ertNanos: Long, offsetNanos: Long, jumpNanos: Long = GnssTimeMath.JUMP_NANOS): Boolean {
        val median = medianNanos
        val jumped = median != null && abs(offsetNanos - median) > jumpNanos
        if (jumped) clear() else invalidate()
        window.addLast(offsetNanos)
        while (window.size > GnssTimeMath.WINDOW_COUNT) window.removeFirst()
        while (first < end && ertNanos - samples[first]!!.ertNanos > GnssTimeMath.DRIFT_WINDOW_NANOS) first++
        val kept = end - first
        // 数组满了或采样突然变稀时才搬一次，过期元素不会随使用时间一直积攒。
        if (end == samples.size || (first > 64 && kept < samples.size / 4)) {
            samples = samples.copyInto(arrayOfNulls(maxOf(64, kept * 2)), startIndex = first, endIndex = end)
            first = 0
            end = kept
        }
        samples[end++] = OffsetPoint(ertNanos, offsetNanos)
        return jumped
    }

    fun clear() {
        window.clear()
        samples = arrayOfNulls(64)
        first = 0
        end = 0
        invalidate()
    }

    /** 最近 [GnssTimeMath.MEDIAN_COUNT] 个的中位数；还没有样本为 null。 */
    val medianNanos: Long?
        get() {
            if (window.isEmpty()) return null
            if (savedMedian != null) return savedMedian
            val n = minOf(window.size, GnssTimeMath.MEDIAN_COUNT)
            for (i in 0 until n) sorted[i] = window[window.size - n + i]
            sorted.sort(0, n)
            val median = if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
            savedMedian = median
            return median
        }

    /** 窗口里 (P90 − P10) / 2；不足 3 个样本为 null。 */
    val jitterNanos: Long?
        get() {
            if (window.size < 3) return null
            if (savedJitter != null) return savedJitter
            val n = window.size
            for (i in 0 until n) sorted[i] = window[i]
            sorted.sort(0, n)
            val jitter = ((GnssTimeMath.percentile(sorted, n, 0.9) - GnssTimeMath.percentile(sorted, n, 0.1)) / 2).roundToLong()
            savedJitter = jitter
            return jitter
        }

    /** 最近 10 分钟的样本，旧的在前。固定范围的只读视图，后续添加不影响已发布的读数。 */
    val points: List<OffsetPoint>
        get() = savedPoints ?: Epochs(samples, first, end - first).also { savedPoints = it }

    private class Epochs(
        private val data: Array<OffsetPoint?>,
        private val first: Int,
        override val size: Int,
    ) : AbstractList<OffsetPoint>(), RandomAccess {
        override fun get(index: Int): OffsetPoint {
            if (index !in 0 until size) throw IndexOutOfBoundsException(index.toString())
            return data[first + index]!!
        }
    }

    fun driftMsPerHour(): Double? {
        if (!hasDrift) {
            savedDrift = GnssTimeMath.driftMsPerHour(points)
            hasDrift = true
        }
        return savedDrift
    }
}

/** 钟差读数：[value] 是数字，[seconds] 为 true 时单位是秒，否则是毫秒。 */
data class OffsetText(val value: String, val seconds: Boolean)

/** 卫星授时页的数字格式。`Locale.ROOT`，负号 U+2212。 */
object GnssTimeFormat {
    private const val MINUS = '−'

    /**
     * 钟差：已对上时四舍五入到毫秒（「+3」「−12」「0」），到 1 秒以上换成秒、两位小数（「+1.24」）；
     * [coarse]（粗略模式）一律用秒、一位小数。[signed] 为 false 时不带正负号（句子里用）。
     */
    fun offset(nanos: Long, coarse: Boolean, signed: Boolean = true): OffsetText {
        if (coarse) {
            val tenths = Math.round(nanos / 1e8)
            return OffsetText(sign(tenths, signed) + fixed(abs(tenths) / 10.0, 1), seconds = true)
        }
        val millis = Math.round(nanos / 1e6)
        if (abs(millis) >= 1_000) {
            val hundredths = Math.round(nanos / 1e7)
            return OffsetText(sign(hundredths, signed) + fixed(abs(hundredths) / 100.0, 2), seconds = true)
        }
        return OffsetText(sign(millis, signed) + abs(millis).toString(), seconds = false)
    }

    private fun sign(rounded: Long, signed: Boolean): String = when {
        !signed || rounded == 0L -> ""
        rounded > 0 -> "+"
        else -> MINUS.toString()
    }

    /** 正负都可能的小数，一位小数（走时快慢、晶振频偏）；四舍五入为 0 时不带符号。 */
    fun signedTenths(value: Double): String {
        val tenths = Math.round(value * 10)
        return sign(tenths, true) + fixed(abs(tenths) / 10.0, 1)
    }

    /** 不确定度、抖动这类正数：小于 10 时一位小数，否则取整。 */
    fun magnitude(value: Double): String =
        if (abs(value) < 10) fixed(abs(value), 1) else Math.round(abs(value)).toString()

    /** 纳秒 → 毫秒的 [magnitude]。 */
    fun millis(nanos: Double): String = magnitude(nanos / 1e6)

    /** 时分秒「HH:mm:ss」：Unix 毫秒 [unixMillis] 加上时区偏移 [offsetSeconds]。 */
    fun clock(unixMillis: Long, offsetSeconds: Int = 0): String {
        val s = Math.floorMod(Math.floorDiv(unixMillis, 1_000L) + offsetSeconds, 86_400L)
        return String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3_600, s / 60 % 60, s % 60)
    }

    /** [clock] 里的秒 0–59，表盘上的圆点停在这一格。 */
    fun secondOfMinute(unixMillis: Long): Int = Math.floorMod(Math.floorDiv(unixMillis, 1_000L), 60L).toInt()

    /** 时区标签：「UTC」「UTC+8」「UTC−3:30」。整点的不写分钟，小时不补零。 */
    fun utcOffset(offsetSeconds: Int): String {
        if (offsetSeconds == 0) return "UTC"
        val a = abs(offsetSeconds)
        val sign = if (offsetSeconds > 0) "+" else MINUS.toString()
        val h = a / 3_600
        val m = a / 60 % 60
        return if (m == 0) "UTC$sign$h" else String.format(Locale.ROOT, "UTC%s%d:%02d", sign, h, m)
    }

    /** 周内秒，取整到秒。 */
    fun tow(seconds: Double): String = floor(seconds).toLong().toString()
}
