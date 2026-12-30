package dev.toolbox.feature.integrity

import dev.toolbox.core.source.gnss.DEFAULT_LEAP_SECONDS
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.gnss.agcL1Db
import dev.toolbox.core.source.gnss.gpsNanosOf
import dev.toolbox.core.source.gnss.utcUnixNanosOf
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.feature.gnsstime.GnssTimeMath
import dev.toolbox.feature.sky.SkyMath
import kotlin.math.abs
import kotlin.reflect.KClass

/** 喂给 [IntegrityMonitor] 的三路输入。 */
sealed interface IntegrityEvent {
    val timestampNanos: Long

    /** 一次卫星状态回调（约每秒一次），每秒的量在这时采样。 */
    data class Status(val snapshot: GnssSnapshot) : IntegrityEvent {
        override val timestampNanos: Long get() = snapshot.timestampNanos
    }

    /** 一个原始观测量历元：带 AGC 和接收机钟。 */
    data class Raw(val snapshot: GnssMeasurementSnapshot) : IntegrityEvent {
        override val timestampNanos: Long get() = snapshot.timestampNanos
    }

    /** 一次卫星定位结果。 */
    data class Fix(val location: GnssLocation) : IntegrityEvent {
        override val timestampNanos: Long get() = location.timestampNanos
    }
}

/** 信噪比掉了的那一刻，增益是什么情况。 */
enum class BlockedAgc {
    /** 增益和正常值比没变：多半是遮挡。 */
    STEADY,

    /**
     * 手机报告增益，但这一刻没有可比的读数（读数断了，正常值还没记下，或者卫星全被压掉、观测量是空的）。
     * 这时分不出是遮挡还是干扰，不能说成「多半是遮挡」。
     */
    MISSING,

    /** 这台手机不报告增益。 */
    NOT_REPORTED,
}

/** 卡片上的判定，从低到高。 */
enum class IntegrityLevel { UNKNOWN, LEARNING, NORMAL, NOTICE, SUSPICIOUS }

/** 一条原因和它带的数。 */
sealed interface IntegrityReason {
    val level: IntegrityLevel

    /** 增益降了，信噪比也掉了：附近可能有同频段的强信号。 */
    data class Jamming(val agcDropDb: Double, val cn0DropDb: Double) : IntegrityReason {
        override val level get() = IntegrityLevel.SUSPICIOUS
    }

    /** 只有增益降了，卫星信号还在。 */
    data class AgcOnly(val agcDropDb: Double) : IntegrityReason {
        override val level get() = IntegrityLevel.NOTICE
    }

    /** 只有信噪比掉了，增益没变（或者没有可比的增益读数）：只换一句说明，不升级别。[agc] 决定换哪一句。 */
    data class Blocked(val cn0DropDb: Double, val agc: BlockedAgc) : IntegrityReason {
        override val level get() = IntegrityLevel.NORMAL
    }

    /** 位置在 [seconds] 秒里跳了 [kilometers] 千米，超出速度和精度能解释的范围。 */
    data class PositionJump(val seconds: Double, val kilometers: Double) : IntegrityReason {
        override val level get() = IntegrityLevel.SUSPICIOUS
    }

    /** 卫星时间相对开机时钟跳了 [seconds] 秒。 */
    data class TimeJump(val seconds: Double) : IntegrityReason {
        override val level get() = IntegrityLevel.SUSPICIOUS
    }

    /** 卫星时间和手机系统时钟差 [seconds] 秒。 */
    data class TimeVsSystem(val seconds: Double) : IntegrityReason {
        override val level get() = IntegrityLevel.NOTICE
    }

    /** [satellites] 颗参与定位的卫星信号强度几乎一样；同时增益也降了（[withAgcDrop]）时升为可疑。 */
    data class Uniform(val satellites: Int, val withAgcDrop: Boolean) : IntegrityReason {
        override val level get() = if (withAgcDrop) IntegrityLevel.SUSPICIOUS else IntegrityLevel.NOTICE
    }

    /** 定位结果来自模拟位置应用。 */
    data object Mock : IntegrityReason {
        override val level get() = IntegrityLevel.NOTICE
    }
}

/**
 * 「信号环境」卡的状态。初值是一个完整能画的「还没有卫星数据」。
 *
 * @property learningSecondsLeft 记录正常值还要多少秒；0 表示记满了 30 秒（或者还没开始）。
 * @property hasBaseline 至少有一个量（C/N0、L1 或 L5 的 AGC）记下了正常值。记满 30 秒但一个都没有时
 *   （比如室内卫星太少、手机又不报增益）仍是「记录中」：没有正常值可比，不能说「正常」。
 * @property reasons 在场的全部原因，按级别从高到低、再按出现先后排。
 * @property agcAvailable 这台手机报告 L1 / L5 的接收机增益。还不知道时按「有」算，不提前说没有；这一轮见过一次
 *   就一直算「有」（之后读数断了是这一刻没有，不是手机不报）。
 * @property agcL1Db L1 的 AGC，最近 5 秒的中位数；[agcL1DeltaDb] 是它减正常值。没有为 null。
 * @property cn0TopDbHz 给人看的强星平均 C/N0：最强至多 5 颗真实卫星的平均，最近 5 秒的中位数；没有可见卫星时
 *   为 null。[cn0DeltaDb] 是检测用的那个量（不足 5 颗时按底值补）减正常值，两者在卫星少于 5 颗时不能互减。
 */
data class IntegrityUiState(
    val level: IntegrityLevel = IntegrityLevel.UNKNOWN,
    val learningSecondsLeft: Int = 0,
    val hasBaseline: Boolean = false,
    val reasons: List<IntegrityReason> = emptyList(),
    val agcAvailable: Boolean = true,
    val agcL1Db: Double? = null,
    val agcL1DeltaDb: Double? = null,
    val agcL5Db: Double? = null,
    val agcL5DeltaDb: Double? = null,
    val cn0TopDbHz: Double? = null,
    val cn0DeltaDb: Double? = null,
) {
    /** 「重新记录正常值」能不能点：有卫星数据、记满了 30 秒，而且确实记下了正常值。 */
    val canReset: Boolean get() = level != IntegrityLevel.UNKNOWN && learningSecondsLeft == 0 && hasBaseline

    /** 卡片上列出的原因（最多三条）：只在「留意」「可疑」时列，「正常」时遮挡那一句放在第一行。 */
    val shownReasons: List<IntegrityReason>
        get() = if (level >= IntegrityLevel.NOTICE) reasons.take(MAX_SHOWN_REASONS) else emptyList()

    /** 级别是「正常」时第一行要换成的那句遮挡说明；没有为 null。 */
    val blocked: IntegrityReason.Blocked?
        get() = if (level == IntegrityLevel.NORMAL) reasons.firstNotNullOfOrNull { it as? IntegrityReason.Blocked } else null

    companion object {
        const val MAX_SHOWN_REASONS = 3
    }
}

/**
 * 判断信号环境的状态机：逐条吃 [IntegrityEvent]，每条之后给出新的 [IntegrityUiState]。不碰 android.*，
 * 时间全由参数给；不是线程安全的，在一个协程里逐条调用。
 *
 * - 每个量（强星平均 C/N0、L1 / L5 的 AGC）在卫星状态回调时采样，各留 180 秒。
 *   `正常值 = 距今 10–130 秒之间可进基线样本的中位数`（至少 20 个才更新，否则沿用上一次的），
 *   `现在 = 最近 5 秒样本的中位数`（至少 3 个）。
 * - 异常期间的样本不进基线，否则持续的干扰两分钟后就被当成新的正常值、提示自己消失。
 *   增益降了（干扰、只有增益降了）时两种样本都不进；只有信噪比掉了（遮挡）时只有 C/N0 的不进，
 *   增益没变，增益的样本照常进。可见卫星少于 4 颗的那一秒，C/N0 的样本也不进基线（但照样算「现在」，
 *   这样卫星全被压掉时信噪比的下跌还看得见）。
 * - 每条原因在条件消失后再保留 [IntegrityMath.HOLD_NANOS]。
 *
 * @param startNanos 开始时刻（开机时钟）。早于它的事件是共享流重放的旧值，丢掉；只有「不支持原始观测量」
 *   例外：它说的是设备能力，不是旧读数，而且数据源只在注册时发这一次，丢了就再也拿不到。
 * @param rawSupported 本机有原始观测量数据源；没有时一开始就按「不报告增益」算。
 * @param restarted 这是点了「重新记录正常值」后换上的监视器：第一条卫星状态来之前就说「记录中」，
 *   不先退回「还没有卫星数据」（天上的星一直都在，只是重放的旧快照早于开始时刻被丢掉了）。
 */
class IntegrityMonitor(
    private val startNanos: Long,
    rawSupported: Boolean = true,
    private val restarted: Boolean = false,
) {

    private class Sample(val nanos: Long, val value: Double, var eligible: Boolean)

    /** 一个量的样本和正常值。 */
    private class Series {
        val samples = ArrayDeque<Sample>()
        var baseline: Double? = null
        var now: Double? = null

        fun add(nanos: Long, value: Double, eligible: Boolean): Sample =
            Sample(nanos, value, eligible).also { samples.addLast(it) }

        /** 丢掉过期的样本，重算正常值和「现在」。 */
        fun update(nowNanos: Long) {
            while (samples.isNotEmpty() && nowNanos - samples.first().nanos > IntegrityMath.SAMPLE_KEEP_NANOS) {
                samples.removeFirst()
            }
            val base = samples.filter {
                it.eligible &&
                    nowNanos - it.nanos >= IntegrityMath.BASELINE_NEWEST_NANOS &&
                    nowNanos - it.nanos <= IntegrityMath.BASELINE_OLDEST_NANOS
            }
            if (base.size >= IntegrityMath.BASELINE_MIN_SAMPLES) baseline = IntegrityMath.median(base.map { it.value })
            val recent = samples.filter { nowNanos - it.nanos < IntegrityMath.NOW_WINDOW_NANOS && it.nanos <= nowNanos }
            now = if (recent.size >= IntegrityMath.NOW_MIN_SAMPLES) IntegrityMath.median(recent.map { it.value }) else null
        }

        val delta: Double? get() = now?.let { n -> baseline?.let { n - it } }
    }

    private class Active(var reason: IntegrityReason, val firstSeenNanos: Long, var lastSeenNanos: Long)

    private val cn0 = Series()

    /** 卡片上显示的强星平均（不补底）；只算「现在」，不参与判定。 */
    private val cn0Shown = Series()
    private val agcL1 = Series()
    private val agcL5 = Series()

    private var firstStatusNanos: Long? = null
    private var lastStatusNanos: Long? = null

    private var lastRawNanos: Long? = null
    private var lastAgcL1: Double? = null
    private var lastAgcL5: Double? = null
    private var epochsWithoutAgc = 0
    private var agcSeen = false
    private var agcAvailable = rawSupported

    private var previousFix: GnssLocation? = null
    private var previousTimeDiff: Long? = null

    private val active = LinkedHashMap<KClass<out IntegrityReason>, Active>()

    /**
     * 吃一条事件，返回新的状态。
     *
     * @param wallMillis 这一刻的系统墙上时钟（`System.currentTimeMillis`），比较卫星时间和手机时钟用。
     * @param nowNanos 这一刻的开机时钟（`SystemClock.elapsedRealtimeNanos`）。
     */
    fun accept(event: IntegrityEvent, wallMillis: Long, nowNanos: Long): IntegrityUiState {
        val capability = event is IntegrityEvent.Raw && event.snapshot.status == GnssRawStatus.NOT_SUPPORTED
        if (event.timestampNanos >= startNanos || capability) {
            when (event) {
                is IntegrityEvent.Status -> onStatus(event.snapshot, nowNanos)
                is IntegrityEvent.Raw -> onRaw(event.snapshot, wallMillis, nowNanos)
                is IntegrityEvent.Fix -> onFix(event.location, nowNanos)
            }
        }
        active.values.removeAll { nowNanos - it.lastSeenNanos > IntegrityMath.HOLD_NANOS }
        return state()
    }

    /** 增益降了的原因（干扰、只有增益降了）：它说明了信噪比为什么掉，同时在场的「遮挡」那一句就撤掉。 */
    private fun raiseAgcReason(reason: IntegrityReason, nowNanos: Long) {
        active.remove(IntegrityReason.Blocked::class)
        raise(reason, nowNanos)
    }

    /** 「干扰」或「只有增益降了」还在保留期里。 */
    private fun agcReasonHeld(nowNanos: Long): Boolean =
        listOf(IntegrityReason.Jamming::class, IntegrityReason.AgcOnly::class).any { kind ->
            active[kind]?.let { nowNanos - it.lastSeenNanos <= IntegrityMath.HOLD_NANOS } == true
        }

    private fun raise(reason: IntegrityReason, nowNanos: Long) {
        val existing = active[reason::class]
        if (existing == null) {
            active[reason::class] = Active(reason, nowNanos, nowNanos)
        } else {
            existing.reason = reason
            existing.lastSeenNanos = nowNanos
        }
    }

    private fun onStatus(snapshot: GnssSnapshot, nowNanos: Long) {
        val t = snapshot.timestampNanos
        if (firstStatusNanos == null) firstStatusNanos = t
        lastStatusNanos = t

        val visible = SkyMath.visibleSatellites(snapshot.satellites)
        val top = IntegrityMath.strongest(visible)
        val cn0Sample = cn0.add(t, top.forDetection, visible.size >= IntegrityMath.MIN_CN0_SATS)
        top.forDisplay?.let { cn0Shown.add(t, it, false) }
        val rawFresh = lastRawNanos?.let { abs(t - it) <= IntegrityMath.AGC_FRESH_NANOS } == true
        val l1Sample = lastAgcL1?.takeIf { rawFresh }?.let { agcL1.add(t, it, true) }
        val l5Sample = lastAgcL5?.takeIf { rawFresh }?.let { agcL5.add(t, it, true) }
        cn0.update(t)
        cn0Shown.update(t)
        agcL1.update(t)
        agcL5.update(t)

        // 两个频点里更负的那个：只有一个频点受影响时也要看得出来
        val dAgc = listOfNotNull(agcL1.delta, agcL5.delta).minOrNull()
        val dCn0 = cn0.delta
        val agcDrop = dAgc?.takeIf { it <= -IntegrityMath.AGC_DROP_DB }?.let { -it }
        val cn0Drop = dCn0?.takeIf { it <= -IntegrityMath.CN0_DROP_DB }?.let { -it }
        val agcDropped = agcDrop != null
        val blocked = cn0Drop != null && (dAgc == null || abs(dAgc) < IntegrityMath.AGC_STABLE_DB)

        when {
            agcDrop != null && cn0Drop != null -> raiseAgcReason(IntegrityReason.Jamming(agcDrop, cn0Drop), nowNanos)
            agcDrop != null -> raiseAgcReason(IntegrityReason.AgcOnly(agcDrop), nowNanos)
            // 增益刚降过、那条原因还在保留期里时（比如干扰源刚关，增益先回来、卫星还没重新捕获），
            // 不能说「增益没变，多半是遮挡」：这时信噪比还低多半是干扰的余波
            cn0Drop != null && blocked && !agcReasonHeld(nowNanos) -> {
                // 没有变化量不等于手机不报增益：报增益的手机这一刻缺读数时只能说分不出
                val agc = when {
                    dAgc != null -> BlockedAgc.STEADY
                    agcAvailable -> BlockedAgc.MISSING
                    else -> BlockedAgc.NOT_REPORTED
                }
                raise(IntegrityReason.Blocked(cn0Drop, agc), nowNanos)
            }
        }

        // 异常的这一秒不进基线：增益降了时都不进，只有信噪比掉了时只挡 C/N0
        if (agcDropped) {
            l1Sample?.eligible = false
            l5Sample?.eligible = false
        }
        if (agcDropped || blocked) cn0Sample.eligible = false

        val used = visible.filter { it.usedInFix }.map { it.cn0DbHz.toDouble() }
        if (used.size >= IntegrityMath.UNIFORM_MIN_SATS) {
            val std = IntegrityMath.standardDeviation(used)
            if (std != null && std < IntegrityMath.UNIFORM_STD_DB && used.average() >= IntegrityMath.UNIFORM_MIN_MEAN) {
                raise(IntegrityReason.Uniform(used.size, withAgcDrop = agcDropped), nowNanos)
            }
        }
    }

    private fun onRaw(snapshot: GnssMeasurementSnapshot, wallMillis: Long, nowNanos: Long) {
        when (snapshot.status) {
            GnssRawStatus.NOT_SUPPORTED -> {
                agcAvailable = false
                return
            }
            GnssRawStatus.RUNNING -> Unit
            else -> return
        }
        val l1 = agcL1Db(snapshot.agc, snapshot.observations)
        val l5 = IntegrityMath.agcL5Db(snapshot.agc, snapshot.observations)
        lastRawNanos = snapshot.timestampNanos
        lastAgcL1 = l1
        lastAgcL5 = l5
        // 「不报告增益」只用来说从来没见过的手机：见过一次就一直算有（之后断了是这一刻没有读数）。
        // 观测量是空的历元（一颗星都没跟上）说明不了手机报不报，不计数
        if (l1 != null || l5 != null) {
            agcSeen = true
            agcAvailable = true
            epochsWithoutAgc = 0
        } else if (!agcSeen && snapshot.observations.isNotEmpty() && ++epochsWithoutAgc >= IntegrityMath.NO_AGC_EPOCHS) {
            agcAvailable = false
        }
        checkTime(snapshot, wallMillis, nowNanos)
    }

    /**
     * 时间的两条：卫星时间相对开机时钟跳了（真 GPS 时相对开机时钟不会跳；接收机硬件钟重启由 `fullBiasNanos`
     * 自己吸收），和卫星时间跟手机系统时钟差太多。接收机自己说钟还不准（不确定度超过 1 ms，比如定位前只有
     * 网络注入的粗时间）的历元不比，免得它校准的那一下被当成跳变。
     */
    private fun checkTime(snapshot: GnssMeasurementSnapshot, wallMillis: Long, nowNanos: Long) {
        val clock = snapshot.clock
        val uncertain = clock?.biasUncertaintyNanos?.let { it > GnssTimeMath.MAX_BIAS_UNCERTAINTY_NANOS } == true
        val gps = clock?.takeUnless { uncertain }?.let(::gpsNanosOf)
        if (clock == null || gps == null) {
            previousTimeDiff = null
            return
        }
        // 历元对到开机时钟的时刻，取法和卫星授时一样：芯片给的配对时刻可信就用，否则用快照时间，再不行用现在
        val epochErt = GnssTimeMath.pairedEpochNanos(clock.elapsedRealtimeNanos, nowNanos)
            ?: GnssTimeMath.pairedEpochNanos(snapshot.timestampNanos, nowNanos)
            ?: nowNanos
        // 跳变比的是 GPS 时（不是 UTC），闰秒数变化不算跳
        val diff = gps - epochErt
        previousTimeDiff?.let { previous ->
            val jump = diff - previous
            if (abs(jump) > IntegrityMath.TIME_JUMP_NANOS) raise(IntegrityReason.TimeJump(abs(jump) / 1e9), nowNanos)
        }
        previousTimeDiff = diff
        val utc = utcUnixNanosOf(gps, clock.leapSecond ?: DEFAULT_LEAP_SECONDS)
        val offset = GnssTimeMath.systemOffsetNanos(utc, epochErt, wallMillis, nowNanos)
        if (abs(offset) > IntegrityMath.TIME_VS_SYSTEM_NANOS) raise(IntegrityReason.TimeVsSystem(abs(offset) / 1e9), nowNanos)
    }

    private fun onFix(fix: GnssLocation, nowNanos: Long) {
        if (fix.isMock) raise(IntegrityReason.Mock, nowNanos)
        val previous = previousFix
        previousFix = fix
        if (previous == null) return
        val dtNanos = fix.timestampNanos - previous.timestampNanos
        if (dtNanos <= 0 || dtNanos > IntegrityMath.JUMP_MAX_GAP_NANOS) return
        val seconds = dtNanos / 1e9
        val meters = IntegrityMath.haversineMeters(previous.latitude, previous.longitude, fix.latitude, fix.longitude)
        val accuracySum = (previous.accuracyMeters ?: 0f).toDouble() + (fix.accuracyMeters ?: 0f).toDouble()
        val speed = listOfNotNull(previous.speedMetersPerSecond, fix.speedMetersPerSecond).maxOrNull()?.toDouble()
        if (meters > IntegrityMath.allowedJumpMeters(accuracySum, speed, seconds)) {
            raise(IntegrityReason.PositionJump(seconds, meters / 1_000.0), nowNanos)
        }
    }

    /** 当前状态；还没吃过事件时就是开始时该显示的样子。 */
    fun state(): IntegrityUiState {
        val reasons = active.values
            .sortedWith(compareByDescending<Active> { it.reason.level }.thenBy { it.firstSeenNanos })
            .map { it.reason }
        val first = firstStatusNanos
        val last = lastStatusNanos
        val learningLeft = if (first == null || last == null) {
            if (restarted) IntegrityMath.LEARN_SECONDS else 0
        } else {
            val covered = ((last - first) / 1_000_000_000L).toInt() + 1
            (IntegrityMath.LEARN_SECONDS - covered).coerceAtLeast(0)
        }
        // 记满 30 秒不够：一个正常值都没有时信噪比和增益的检查都没在工作，不能说「正常」
        val hasBaseline = cn0.baseline != null || agcL1.baseline != null || agcL5.baseline != null
        val top = reasons.firstOrNull()?.level
        val level = when {
            top != null && top >= IntegrityLevel.NOTICE -> top
            first == null && !restarted -> IntegrityLevel.UNKNOWN
            learningLeft > 0 || !hasBaseline -> IntegrityLevel.LEARNING
            else -> IntegrityLevel.NORMAL
        }
        return IntegrityUiState(
            level = level,
            learningSecondsLeft = learningLeft,
            hasBaseline = hasBaseline,
            reasons = reasons,
            agcAvailable = agcAvailable,
            agcL1Db = agcL1.now,
            agcL1DeltaDb = agcL1.delta,
            agcL5Db = agcL5.now,
            agcL5DeltaDb = agcL5.delta,
            cn0TopDbHz = cn0Shown.now,
            cn0DeltaDb = cn0.delta,
        )
    }
}
