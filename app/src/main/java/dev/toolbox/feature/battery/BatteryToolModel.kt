package dev.toolbox.feature.battery

import dev.toolbox.core.source.battery.BatteryCurrent
import dev.toolbox.core.source.battery.BatteryMath
import dev.toolbox.core.source.battery.BatteryReading
import dev.toolbox.core.source.battery.BatteryState
import dev.toolbox.core.source.battery.BatteryStatus
import dev.toolbox.core.source.battery.CurrentDirection
import kotlin.math.abs

/*
 * 充电与电池工具的纯计算：本次统计、功率曲线、充满 / 用完时间的估算。不碰 Android 对象，单元测试覆盖。
 *
 * 电流、功率的正负号沿用电池数据源的约定（[BatteryCurrent]）：充电为正、放电为负。
 */

/** 两条读数隔了这么久就当作中断（退到后台、数据源停过）：曲线在这里断开，统计不跨过中断积分。 */
const val SESSION_GAP_NANOS = 2_000_000_000L

/** 功率曲线的时间窗：最近 10 分钟。 */
const val TRAIL_WINDOW_MILLIS = 600_000L

/** 刚打开时曲线至少按这么宽画，头几个点不拉成一条长横线。 */
const val TRAIL_MIN_WINDOW_MILLIS = 15_000L

/** 曲线这一刻画多长时间：从最早的点 [oldest] 到最新的点 [latest]，最多 [TRAIL_WINDOW_MILLIS]。 */
fun trailWindowMillis(oldest: Long?, latest: Long?): Long =
    if (oldest == null || latest == null) TRAIL_MIN_WINDOW_MILLIS else (latest - oldest).coerceIn(TRAIL_MIN_WINDOW_MILLIS, TRAIL_WINDOW_MILLIS)

/** 估算用最近这么久的平均电流。 */
const val TREND_WINDOW_NANOS = 300_000_000_000L

/** 平均电流至少攒够这么久的读数才拿来估算。 */
const val TREND_MIN_NANOS = 30_000_000_000L

/** 平均电流的绝对值小于这个（mA）就不估：电池几乎没有充放，算出来是几百小时，没有意义。 */
const val TREND_MIN_MILLIAMPS = 20f

/** 按电量变化估算时，电量至少变了这么多（%）、过了这么久才算。 */
const val LEVEL_TREND_MIN_PERCENT = 2
const val LEVEL_TREND_MIN_NANOS = 120_000_000_000L

/** 估出来超过这么久就只写「超过 2 天」，不给一个看起来很准的数。 */
const val ESTIMATE_CAP_MILLIS = 48L * 3_600_000L

private const val NANOS_PER_HOUR = 3_600_000_000_000.0

/**
 * 统计用的一条样本：从 [BatteryReading] 抽出来的几项。
 *
 * @property direction 这条读数时电流该往哪边走（[BatteryCurrent.direction]）。
 */
data class BatterySample(
    val timeNanos: Long,
    val currentMilliAmps: Float?,
    val voltageVolts: Float?,
    val levelPercent: Int?,
    val temperatureCelsius: Float?,
    val direction: CurrentDirection,
    val chargeCounterMicroAmpHours: Int? = null,
) {
    /** 带正负号的功率（W）：和电流同号，充电为正、放电为负。缺电压或电流时为 null。 */
    val signedWatts: Float?
        get() = signedPower(voltageVolts, currentMilliAmps)

    companion object {
        fun of(r: BatteryReading): BatterySample = BatterySample(
            timeNanos = r.timestampNanos,
            currentMilliAmps = r.currentMilliAmps,
            voltageVolts = r.state.voltageVolts,
            levelPercent = r.state.levelPercent,
            temperatureCelsius = r.state.temperatureCelsius,
            direction = BatteryCurrent.direction(r.state.status, r.state.plugged),
            chargeCounterMicroAmpHours = r.chargeCounterMicroAmpHours,
        )
    }
}

/** 带正负号的功率（W）。[BatteryMath.powerWatts] 给的是绝对值，正负号跟电流走。 */
fun signedPower(volts: Float?, milliAmps: Float?): Float? {
    val w = BatteryMath.powerWatts(volts, milliAmps) ?: return null
    return if (milliAmps != null && milliAmps < 0f && w > 0f) -w else w
}

// ── 本次统计 ──

/**
 * 打开这一页以来的统计（离开页面或点「重新统计」清零）。
 *
 * 积分按「上一条读数的值 × 两条之间的时间」算，两条之间隔了超过 [SESSION_GAP_NANOS]（退到后台）的那一段不算，
 * 所以 [coveredNanos] 是真正有读数的时长，不是墙上时间。电量、温度是广播里的绝对值，中断前后照常比较。
 *
 * @property chargedMilliAmpHours 电流为正（充进电池）的累计。
 * @property drainedMilliAmpHours 电流为负（从电池放出）的累计，写正数。
 * @property peakChargeWatts 充电功率的最大值；没充过电为 null。
 * @property peakDrainWatts 放电功率绝对值的最大值；没放过电为 null。
 * @property interruptions 中断了几次。
 */
data class SessionStats(
    val startNanos: Long? = null,
    val coveredNanos: Long = 0L,
    val chargedMilliAmpHours: Double = 0.0,
    val drainedMilliAmpHours: Double = 0.0,
    val chargedWattHours: Double = 0.0,
    val drainedWattHours: Double = 0.0,
    val powerNanos: Long = 0L,
    val signedWattNanos: Double = 0.0,
    val peakChargeWatts: Float? = null,
    val peakDrainWatts: Float? = null,
    val minCelsius: Float? = null,
    val maxCelsius: Float? = null,
    val firstLevel: Int? = null,
    val lastLevel: Int? = null,
    val interruptions: Int = 0,
    val previous: BatterySample? = null,
) {
    /** 平均功率（W，带正负号）；还没有功率数据时为 null。 */
    val averageWatts: Float?
        get() = if (powerNanos > 0L) (signedWattNanos / powerNanos).toFloat() else null

    /** 有没有任何读数。 */
    val isEmpty: Boolean get() = previous == null

    /** 电量变化（百分点，带正负号）；不到两份电量时为 null。 */
    val levelChange: Int?
        get() = if (firstLevel != null && lastLevel != null) lastLevel - firstLevel else null

    fun add(s: BatterySample): SessionStats {
        val prev = previous
        val elapsed = if (prev != null) s.timeNanos - prev.timeNanos else 0L
        val dt = if (elapsed in 1L..SESSION_GAP_NANOS) elapsed else 0L
        val hours = dt / NANOS_PER_HOUR
        // 上一个样本在这段时间里一直有效。峰值和温度则看当前样本，间隔过长也能刷新。
        val amps = if (dt > 0L) prev?.currentMilliAmps else null
        var charged = chargedMilliAmpHours
        var drained = drainedMilliAmpHours
        if (amps != null) {
            if (amps >= 0f) charged += amps * hours else drained -= amps * hours
        }
        val power = if (dt > 0L) prev?.signedWatts else null
        val current = s.signedWatts
        return SessionStats(
            startNanos = startNanos ?: s.timeNanos,
            coveredNanos = coveredNanos + dt,
            chargedMilliAmpHours = charged,
            drainedMilliAmpHours = drained,
            chargedWattHours = if (power != null && power >= 0f) chargedWattHours + power * hours else chargedWattHours,
            drainedWattHours = if (power != null && power < 0f) drainedWattHours - power * hours else drainedWattHours,
            powerNanos = if (power != null) powerNanos + dt else powerNanos,
            signedWattNanos = if (power != null) signedWattNanos + power.toDouble() * dt else signedWattNanos,
            peakChargeWatts = if (current != null && current > 0f) maxOfNullable(peakChargeWatts, current) else peakChargeWatts,
            peakDrainWatts = if (current != null && current < 0f) maxOfNullable(peakDrainWatts, -current) else peakDrainWatts,
            minCelsius = minOfNullable(minCelsius, s.temperatureCelsius),
            maxCelsius = maxOfNullable(maxCelsius, s.temperatureCelsius),
            firstLevel = firstLevel ?: s.levelPercent,
            lastLevel = s.levelPercent ?: lastLevel,
            interruptions = if (elapsed > SESSION_GAP_NANOS) interruptions + 1 else interruptions,
            previous = s,
        )
    }
}

private fun minOfNullable(a: Float?, b: Float?): Float? = when {
    a == null -> b
    b == null -> a
    else -> minOf(a, b)
}

private fun maxOfNullable(a: Float?, b: Float?): Float? = when {
    a == null -> b
    b == null -> a
    else -> maxOf(a, b)
}

// ── 平均电流和电量变化的趋势 ──

/**
 * 最近 [windowNanos] 的电流，求平均给估算用。只在同一个方向（一直充电或一直放电）、没有中断的一段里平均：
 * 插拔电源、退到后台回来都从头攒。不上报电流的读数跳过。
 *
 * 不是线程安全的，由 [BatterySession] 在锁里调用。
 */
class CurrentTrend(private val windowNanos: Long = TREND_WINDOW_NANOS) {
    private val times = ArrayDeque<Long>()
    private val values = ArrayDeque<Float>()
    private var direction: CurrentDirection? = null
    private var sum = 0.0

    fun add(s: BatterySample) {
        val i = s.currentMilliAmps ?: return
        val last = times.lastOrNull()
        if (direction != s.direction || (last != null && (s.timeNanos - last > SESSION_GAP_NANOS || s.timeNanos < last))) {
            clear()
            direction = s.direction
        }
        times.addLast(s.timeNanos)
        values.addLast(i)
        sum += i
        while (times.size > 1 && s.timeNanos - times.first() > windowNanos) {
            times.removeFirst()
            sum -= values.removeFirst()
        }
    }

    /** 这一段攒了多久。 */
    val coveredNanos: Long get() = if (times.size < 2) 0L else times.last() - times.first()

    /** 平均电流（mA）；攒得不够 [TREND_MIN_NANOS] 时为 null。读数间隔是固定的，直接按条数平均。 */
    val averageMilliAmps: Float?
        get() = if (coveredNanos >= TREND_MIN_NANOS && values.isNotEmpty()) (sum / values.size).toFloat() else null

    fun clear() {
        times.clear()
        values.clear()
        sum = 0.0
        direction = null
    }
}

/**
 * 电量百分比的变化速度：从方向（充电 / 放电）开始的那一刻起算。电量是系统给的绝对值，中断前后照常比较。
 * 电量变了至少 [LEVEL_TREND_MIN_PERCENT]、过了至少 [LEVEL_TREND_MIN_NANOS] 才给速度。
 */
data class LevelTrend(
    val direction: CurrentDirection? = null,
    val anchorNanos: Long = 0L,
    val anchorLevel: Int? = null,
    val latestNanos: Long = 0L,
    val latestLevel: Int? = null,
) {
    fun add(s: BatterySample): LevelTrend {
        val level = s.levelPercent ?: return this
        if (direction != s.direction || anchorLevel == null || s.timeNanos < latestNanos) {
            return LevelTrend(s.direction, s.timeNanos, level, s.timeNanos, level)
        }
        return copy(latestNanos = s.timeNanos, latestLevel = level)
    }

    /** 每小时变多少个百分点（带正负号）；变化还不够时为 null。 */
    val percentPerHour: Float?
        get() {
            val a = anchorLevel ?: return null
            val b = latestLevel ?: return null
            val dt = latestNanos - anchorNanos
            if (abs(b - a) < LEVEL_TREND_MIN_PERCENT || dt < LEVEL_TREND_MIN_NANOS) return null
            return ((b - a) / (dt / NANOS_PER_HOUR)).toFloat()
        }
}

// ── 估算 ──

/** 估的是什么：充满还是用完。 */
enum class EstimateTarget { FULL, EMPTY }

/** 按什么估的。 */
enum class EstimateBasis {
    /** 剩余电荷 ÷ 最近几分钟的平均电流。 */
    CURRENT,

    /** 电量百分比的变化速度。 */
    LEVEL,

    /** 系统自己估的充满时间（`computeChargeTimeRemaining`）。 */
    SYSTEM,
}

/** 估不出来的原因。 */
enum class EstimatePending {
    /** 平均电流还没攒够。 */
    COLLECTING,

    /** 本机不报电流或剩余电荷，要等电量变一变才能按电量估。 */
    WAITING_FOR_LEVEL,

    /** 电池几乎没有充放（例如充电器的功率刚好和耗电抵消），或电流方向和充电状态对不上。 */
    NO_NET_FLOW,
}

sealed interface BatteryEstimate {
    /** 还要 [millis] 毫秒；[capped] 时实际比 [ESTIMATE_CAP_MILLIS] 还长。 */
    data class Time(val target: EstimateTarget, val millis: Long, val basis: EstimateBasis, val capped: Boolean = false) : BatteryEstimate

    /** 已经充满。 */
    data object Full : BatteryEstimate

    data class Pending(val target: EstimateTarget, val reason: EstimatePending) : BatteryEstimate

    /** 接着电源但没在充电（或状态不明）：既不是在充也不是在放，没有可估的。 */
    data object NotApplicable : BatteryEstimate
}

/**
 * 估算的输入。
 *
 * @property averageMilliAmps [CurrentTrend.averageMilliAmps]。
 * @property trendCollecting 平均电流在攒（有电流读数，只是还不够久）。
 * @property levelPercentPerHour [LevelTrend.percentPerHour]。
 * @property systemChargeMillis 系统估的充满时间。
 */
data class EstimateInput(
    val direction: CurrentDirection,
    val status: BatteryStatus?,
    val levelPercent: Int?,
    val chargeCounterMicroAmpHours: Int?,
    val averageMilliAmps: Float?,
    val trendCollecting: Boolean,
    val levelPercentPerHour: Float?,
    val systemChargeMillis: Long?,
)

object BatteryEstimator {

    /** 估出来的满电容量（mAh）在这个范围内才认：手机、平板的电池。 */
    private const val MIN_CAPACITY_MAH = 500.0
    private const val MAX_CAPACITY_MAH = 30_000.0

    /**
     * 电量计的剩余电荷（mAh）。文档说是微安时，个别机型报毫安时：按两种单位各算一次满电容量
     * （剩余 ÷ 电量百分比），落在 [MIN_CAPACITY_MAH]–[MAX_CAPACITY_MAH] 的那种就是；都不像（或电量太低算不准）时为 null。
     */
    fun remainingMilliAmpHours(counter: Int?, levelPercent: Int?): Double? {
        if (counter == null || counter <= 0 || levelPercent == null || levelPercent < 5) return null
        for (mah in doubleArrayOf(counter / 1000.0, counter.toDouble())) {
            val full = mah * 100.0 / levelPercent
            if (full in MIN_CAPACITY_MAH..MAX_CAPACITY_MAH) return mah
        }
        return null
    }

    /**
     * 估充满（充电时）或用完（放电时）还要多久。
     *
     * 优先按电流：剩余电荷 ÷ 最近几分钟的平均电流（充满：还差的电荷 ÷ 充电电流）。
     * 充到八成以后手机会自己降低充电电流，所以充满的时间按电流估会偏短；用完的时间假定接下来的用法和最近几分钟一样。
     * 没有电流或剩余电荷时按电量百分比的变化速度估。充电时都估不出来、系统自己有估计的，用系统的。
     */
    fun estimate(input: EstimateInput): BatteryEstimate {
        if (input.status == BatteryStatus.FULL) return BatteryEstimate.Full
        val target = when (input.direction) {
            CurrentDirection.CHARGING -> EstimateTarget.FULL
            CurrentDirection.DISCHARGING -> EstimateTarget.EMPTY
            CurrentDirection.UNKNOWN -> return BatteryEstimate.NotApplicable
        }
        val level = input.levelPercent
        if (target == EstimateTarget.FULL && level != null && level >= 100) return BatteryEstimate.Full
        val remaining = remainingMilliAmpHours(input.chargeCounterMicroAmpHours, level)
        val avg = input.averageMilliAmps
        val sign = if (target == EstimateTarget.FULL) 1f else -1f
        var noFlow = false
        if (remaining != null && level != null && avg != null) {
            val flow = avg * sign
            if (flow >= TREND_MIN_MILLIAMPS) {
                val charge = if (target == EstimateTarget.FULL) remaining * 100.0 / level - remaining else remaining
                return time(target, charge / flow, EstimateBasis.CURRENT)
            }
            noFlow = true
        }
        val rate = input.levelPercentPerHour
        if (level != null && rate != null) {
            val flow = rate * sign
            if (flow > 0f) {
                val percent = if (target == EstimateTarget.FULL) 100 - level else level
                return time(target, percent / flow.toDouble(), EstimateBasis.LEVEL)
            }
            noFlow = true
        }
        if (target == EstimateTarget.FULL) {
            input.systemChargeMillis?.let { return capped(target, it, EstimateBasis.SYSTEM) }
        }
        val reason = when {
            noFlow -> EstimatePending.NO_NET_FLOW
            remaining != null && (avg != null || input.trendCollecting) -> EstimatePending.COLLECTING
            else -> EstimatePending.WAITING_FOR_LEVEL
        }
        return BatteryEstimate.Pending(target, reason)
    }

    private fun time(target: EstimateTarget, hours: Double, basis: EstimateBasis): BatteryEstimate =
        capped(target, (hours * 3_600_000.0).toLong(), basis)

    private fun capped(target: EstimateTarget, millis: Long, basis: EstimateBasis): BatteryEstimate =
        if (millis > ESTIMATE_CAP_MILLIS) {
            BatteryEstimate.Time(target, ESTIMATE_CAP_MILLIS, basis, capped = true)
        } else {
            BatteryEstimate.Time(target, millis.coerceAtLeast(0L), basis)
        }
}

// ── 充电器 ──

/**
 * 充电器声明的最大功率（W）= 广播里的最大电流 × 最大电压。最大电压没报时按 USB 默认的 5 V 算（[ChargerRating.assumedVolts]）。
 * 个别机型把电流报成毫安：按微安算出来不到 50 mA 时改按毫安算。算出来不像充电器（0.5–300 W 之外）时为 null。
 */
data class ChargerRating(val watts: Float, val assumedVolts: Boolean)

fun chargerRating(state: BatteryState): ChargerRating? {
    val rawAmps = state.maxChargingMicroAmps ?: return null
    val amps = (rawAmps / 1_000_000.0).let { if (it < 0.05) rawAmps / 1000.0 else it }
    if (amps !in 0.05..15.0) return null
    val volts = state.maxChargingMicroVolts?.let { it / 1_000_000.0 }?.takeIf { it in 3.0..50.0 }
    val watts = amps * (volts ?: 5.0)
    if (watts !in 0.5..300.0) return null
    return ChargerRating(watts.toFloat(), assumedVolts = volts == null)
}

// ── 时长的写法 ──

/** 估算时间的写法：不到一分钟、N 分钟、H 小时 M 分、超过 2 天。 */
sealed interface DurationText {
    data object UnderMinute : DurationText
    data class Minutes(val minutes: Long) : DurationText
    data class HoursMinutes(val hours: Long, val minutes: Long) : DurationText
    data class OverDays(val days: Long) : DurationText
}

fun durationText(millis: Long, capped: Boolean = false): DurationText {
    if (capped) return DurationText.OverDays(ESTIMATE_CAP_MILLIS / 86_400_000L)
    val minutes = (millis + 30_000L) / 60_000L
    return when {
        minutes < 1L -> DurationText.UnderMinute
        minutes < 60L -> DurationText.Minutes(minutes)
        else -> DurationText.HoursMinutes(minutes / 60L, minutes % 60L)
    }
}

/** 统计时长「m:ss」或「h:mm:ss」。 */
fun clockText(nanos: Long): String {
    val total = (nanos / 1_000_000_000L).coerceAtLeast(0L)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return buildString(12) {
        if (h > 0) {
            append(h).append(':')
            if (m < 10) append('0')
        }
        append(m).append(':')
        if (s < 10) append('0')
        append(s)
    }
}

// ── 功率曲线 ──

/** 曲线最多存几个点：10 分钟 × 每秒 4 条 = 2400，加上断点的余量。 */
const val TRAIL_CAPACITY = 2_600

/**
 * 功率曲线的一份快照（不可变）：时间（ms）和带正负号的功率（W）。NaN 是断点，曲线画到这里断开。
 */
class PowerTrailSnapshot internal constructor(
    private val times: LongArray,
    private val values: FloatArray,
    private val start: Int,
    val size: Int,
    internal val owner: Any,
    internal val first: Long,
) {
    constructor(timesMillis: LongArray, watts: FloatArray) : this(timesMillis, watts, 0, timesMillis.size, Any(), 0)

    /** 需要整份数组时才复制。画图按下标读快照，不能看到发布以后追加的样本。 */
    val timesMillis: LongArray get() = times.copyOfRange(start, start + size)
    val watts: FloatArray get() = values.copyOfRange(start, start + size)

    fun timeAt(index: Int): Long = times[position(index)]
    fun wattsAt(index: Int): Float = values[position(index)]

    private fun position(index: Int): Int {
        if (index !in 0 until size) throw IndexOutOfBoundsException(index.toString())
        return start + index
    }

    companion object {
        val EMPTY = PowerTrailSnapshot(LongArray(0), FloatArray(0))
    }
}

/**
 * 最近 [windowMillis] 的功率，连续追加的定长窗口。比通用的滚动历史简单：读数固定每秒 4 条，不用抽稀；
 * 要的是在中断处（退到后台再回来、本机这一条没有电流）留一个 NaN 断点，曲线不把中断前后连成一条斜线。
 *
 * 只保留窗口里的点，外加窗口左边最近的一个（曲线从左边缘接进来）。时间倒退时清空。不是线程安全的。
 */
class PowerTrail(
    private val capacity: Int = TRAIL_CAPACITY,
    private val windowMillis: Long = TRAIL_WINDOW_MILLIS,
) {
    init {
        require(capacity >= 4) { "容量至少 4" }
    }

    // 已发布的区间不再回写。写到末尾再搬一次有效区间，平时只追加一个点并记录窗口边界。
    private var times = LongArray(minOf(capacity, 64))
    private var values = FloatArray(times.size)
    private var source = Any()
    private var first = 0L
    private var published: PowerTrailSnapshot? = null
    private var head = 0
    private var count = 0
    private var lastNanos = 0L

    val size: Int get() = count

    fun add(timeNanos: Long, watts: Float?) {
        if (count > 0 && timeNanos < lastNanos) clear()
        val prev = lastNanos
        lastNanos = timeNanos
        val t = timeNanos / 1_000_000L
        val lastValue = if (count > 0) values[head + count - 1] else Float.NaN
        if (watts == null || !watts.isFinite()) {
            if (count > 0 && !lastValue.isNaN()) push(t, Float.NaN)
            return
        }
        if (!lastValue.isNaN() && timeNanos - prev > SESSION_GAP_NANOS) {
            push(prev / 1_000_000L + 1L, Float.NaN)
        }
        push(t, watts)
        prune(t)
    }

    fun snapshot(): PowerTrailSnapshot {
        if (count == 0) return PowerTrailSnapshot.EMPTY
        return published ?: PowerTrailSnapshot(times, values, head, count, source, first).also { published = it }
    }

    fun clear() {
        times = LongArray(minOf(capacity, 64))
        values = FloatArray(times.size)
        source = Any()
        first = 0
        published = null
        head = 0
        count = 0
        lastNanos = 0L
    }

    private fun drop() {
        first++
        head++
        count--
    }

    private fun push(t: Long, v: Float) {
        if (count == capacity) drop()
        if (head + count == times.size) {
            val length = maxOf(64, count * 2)
            times = times.copyInto(LongArray(length), startIndex = head, endIndex = head + count)
            values = values.copyInto(FloatArray(length), startIndex = head, endIndex = head + count)
            head = 0
        }
        times[head + count] = t
        values[head + count] = v
        count++
        published = null
    }

    private fun prune(now: Long) {
        val start = now - windowMillis
        while (count >= 2 && times[head + 1] <= start) drop()
    }
}

// ── 一次会话 ──

/** [BatterySession.add] 的结果：页面要的全部计算结果。 */
data class SessionView(
    val reading: BatteryReading,
    val stats: SessionStats,
    val estimate: BatteryEstimate,
    val trail: PowerTrailSnapshot,
)

/**
 * 这一页的会话：本次统计、估算用的趋势、功率曲线。ViewModel 持有一个，读数一条条交进来；
 * 退到后台再回来接着攒（中断的那一段不积分、曲线断开），离开页面随 ViewModel 一起丢掉。
 *
 * 读数在后台线程上交进来，「重新统计」在主线程上点，所以方法都加锁。
 */
class BatterySession {
    private val lock = Any()
    private var stats = SessionStats()
    private val trend = CurrentTrend()
    private var level = LevelTrend()
    private val trail = PowerTrail()

    fun add(r: BatteryReading): SessionView = synchronized(lock) {
        val s = BatterySample.of(r)
        stats = stats.add(s)
        trend.add(s)
        level = level.add(s)
        trail.add(s.timeNanos, s.signedWatts)
        val estimate = BatteryEstimator.estimate(
            EstimateInput(
                direction = s.direction,
                status = r.state.status,
                levelPercent = r.state.levelPercent,
                chargeCounterMicroAmpHours = r.chargeCounterMicroAmpHours,
                averageMilliAmps = trend.averageMilliAmps,
                trendCollecting = trend.coveredNanos > 0L,
                levelPercentPerHour = level.percentPerHour,
                systemChargeMillis = r.chargeTimeRemainingMillis,
            ),
        )
        SessionView(r, stats, estimate, trail.snapshot())
    }

    /** 「重新统计」：只清本次统计；估算用的趋势和最近 10 分钟的曲线照旧。 */
    fun resetStats() = synchronized(lock) {
        stats = SessionStats()
    }
}
