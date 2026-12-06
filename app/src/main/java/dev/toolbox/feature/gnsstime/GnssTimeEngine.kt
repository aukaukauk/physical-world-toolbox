package dev.toolbox.feature.gnsstime

import dev.toolbox.core.source.gnss.DEFAULT_LEAP_SECONDS
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.NANOS_PER_SECOND
import dev.toolbox.core.source.gnss.gpsNanosOf
import dev.toolbox.core.source.gnss.gpsTowSecondsOf
import dev.toolbox.core.source.gnss.gpsWeekOf
import dev.toolbox.core.source.gnss.utcUnixNanosOf
import dev.toolbox.core.source.location.GnssLocation

/** 卫星授时现在处在哪一步。 */
enum class TimePhase {
    /** 还没有可信的卫星时间。 */
    WAITING,

    /** 已对上：接收机估出了 GPS 时、不确定度够小，而且刚定位成功。 */
    LOCKED,

    /** 芯片不给原始观测量（或一直没有 GPS 时）：用定位结果里的时间，只准到约 0.1 秒。 */
    COARSE,

    /** 对上过，但已经 [GnssTimeEngine.STALE_NANOS] 以上没有新的卫星时间；保留最后的钟差。 */
    LOST,
}

/** 一对「卫星 UTC ↔ 开机时钟」：[utcNanos] 那一刻开机时钟读 [ertNanos]。 */
data class TimeAnchor(val utcNanos: Long, val ertNanos: Long) {
    /** 按开机时钟外推的卫星时间（UTC 纳秒）。 */
    fun utcAt(ertNanos: Long): Long = utcNanos + (ertNanos - this.ertNanos)
}

/**
 * 引擎在某一时刻给页面的读数（纯数据）。
 *
 * @property offsetNanos 手机系统时钟比卫星时间快多少（中位数）；还没有为 null。[TimePhase.LOST] 时是最后的值。
 * @property coarse 钟差来自定位结果里的时间（粗略模式）。
 * @property lostSeconds [TimePhase.LOST] 时多久没有新的卫星时间。
 * @property satelliteUnixMillis 按开机时钟外推的卫星时间（UTC 毫秒）；还没有为 null。
 * @property zoneOffsetSeconds 手机时区在 [satelliteUnixMillis] 那一刻的 UTC 偏移。
 * @property leapSeconds 换算 UTC 用的闰秒（[leapReported] 为 false 时是内置的 18）；还没有 GPS 时为 null。
 * @property paired 最近一个历元的时间戳是芯片配对的（true），还是收到回调的时刻（false）；还没有为 null。
 *   没配对时钟差里混着几十到几百毫秒的回调延迟，见 [unpaired]。
 * @property pairUncertaintyNanos 芯片给的配对不确定度；没给或没配对为 null。
 * @property networkDiffNanos 系统网络对时减卫星时间；拿不到、或最近的历元没配对（卫星时间晚了回调延迟）为 null。
 * @property points 最近 10 分钟的钟差样本（曲线）。
 */
data class GnssTimeReading(
    val phase: TimePhase = TimePhase.WAITING,
    val coarse: Boolean = false,
    val offsetNanos: Long? = null,
    val jitterNanos: Long? = null,
    val driftMsPerHour: Double? = null,
    val waitedSeconds: Int = 0,
    val lostSeconds: Int = 0,
    val satelliteUnixMillis: Long? = null,
    val zoneOffsetSeconds: Int = 0,
    val leapSeconds: Int? = null,
    val leapReported: Boolean = false,
    val gpsWeek: Int? = null,
    val towSeconds: Double? = null,
    val biasUncertaintyNanos: Double? = null,
    val paired: Boolean? = null,
    val pairUncertaintyNanos: Double? = null,
    val receiverDriftPpb: Double? = null,
    val networkDiffNanos: Long? = null,
    val leapHint: Boolean = false,
    val points: List<OffsetPoint> = emptyList(),
) {
    val hasOffset: Boolean get() = offsetNanos != null && phase != TimePhase.WAITING

    /**
     * 钟差来自没配对的历元：历元时刻用的是收到回调的时刻，晚了几十到几百毫秒（偏差不可知，总是偏快）。
     * 这时读数只按 0.1 秒显示、不说快慢，也不放嘀声。
     */
    val unpaired: Boolean get() = hasOffset && !coarse && paired == false
}

/**
 * 卫星授时的状态机：吃原始观测量的历元、定位结果、网络对时，按需要的时刻给出 [GnssTimeReading]。
 * 不碰 android.*：所有时间（开机时钟 `nowNanos`、墙上时钟采样）都由参数给，单元测试覆盖。
 * 每次开始订阅建一个（[startNanos] 是开始时刻：共享流重放的、早于它的读数一律丢掉）。不是线程安全的。
 */
class GnssTimeEngine(
    private val startNanos: Long,
    private val zoneOffsetSeconds: (unixMillis: Long) -> Int = { 0 },
) {
    private enum class Mode { FINE, COARSE }

    /** 最近一个有 GPS 时的历元。 */
    private class FineEpoch(
        val gpsNanos: Long,
        val anchor: TimeAnchor,
        val leapSeconds: Int,
        val leapReported: Boolean,
        val paired: Boolean,
        val pairUncertaintyNanos: Double?,
        val biasUncertaintyNanos: Double?,
        val driftPpb: Double?,
    )

    private val tracker = OffsetTracker()
    private var mode: Mode? = null
    private var rawStatus: GnssRawStatus? = null
    private var lastFixNanos: Long? = null
    private var lastGpsTimeNanos: Long? = null
    private var lastFine: FineEpoch? = null
    private var coarseAnchor: TimeAnchor? = null
    private var lastSampleNanos: Long? = null
    private var networkDiffNanos: Long? = null

    /** 最近一次「已对上」的历元在什么时刻收到（开机时钟），配对没配对都算；页面的「已对上」看它。 */
    var lastLockedNanos: Long? = null
        private set

    /**
     * 最近一个「已对上」而且芯片配对过的历元：嘀声按它排，网络对时和它比。没配对的历元时刻晚了回调延迟，
     * 两样都撑不起，不更新它。
     */
    var lockedAnchor: TimeAnchor? = null
        private set

    /**
     * [lockedAnchor] 那个历元在什么时刻收到（开机时钟）：嘀声靠它判断要不要自动停。没配对的历元不续它，
     * 否则只剩没配对的历元时嘀声会一直按旧锚点外推、永远不停。
     */
    var lastPairedLockedNanos: Long? = null
        private set

    /** 跑动的时钟用的锚点：已对上时用卫星时间，粗略模式用定位时间。 */
    val anchor: TimeAnchor?
        get() = if (mode == Mode.COARSE) coarseAnchor ?: lastFine?.anchor else lastFine?.anchor ?: coarseAnchor

    /**
     * 一个历元。[nowNanos] 是收到的时刻，[sample] 是同时采的系统钟（被调度打断时为 null，这一次只更新状态）。
     * 返回 true 表示这一历元「已对上」；配对过的还会更新 [lockedAnchor] 和 [lastPairedLockedNanos]（页面据此重排嘀声）。
     */
    fun acceptEpoch(snapshot: GnssMeasurementSnapshot, nowNanos: Long, sample: ClockSample?): Boolean {
        if (replayed(snapshot.timestampNanos, nowNanos)) return false
        rawStatus = snapshot.status
        val clock = snapshot.clock ?: return false
        val gps = gpsNanosOf(clock) ?: return false
        lastGpsTimeNanos = nowNanos
        val leap = clock.leapSecond ?: DEFAULT_LEAP_SECONDS
        val utc = utcUnixNanosOf(gps, leap)
        val paired = GnssTimeMath.pairedEpochNanos(clock.elapsedRealtimeNanos, nowNanos)
        // 没有配对时刻：数据源这时把收到回调的时刻放在快照时间戳里；那个也不可信就用现在
        val epochErt = paired ?: GnssTimeMath.pairedEpochNanos(snapshot.timestampNanos, nowNanos) ?: nowNanos
        val anchor = TimeAnchor(utc, epochErt)
        lastFine = FineEpoch(
            gpsNanos = gps,
            anchor = anchor,
            leapSeconds = leap,
            leapReported = clock.leapSecond != null,
            paired = paired != null,
            pairUncertaintyNanos = clock.elapsedRealtimeUncertaintyNanos?.takeIf { paired != null && it.isFinite() },
            biasUncertaintyNanos = clock.biasUncertaintyNanos?.takeIf { it.isFinite() },
            driftPpb = clock.driftNanosPerSecond?.takeIf { it.isFinite() },
        )
        val uncertaintyOk = clock.biasUncertaintyNanos.let { it == null || it <= GnssTimeMath.MAX_BIAS_UNCERTAINTY_NANOS }
        if (!uncertaintyOk || !fixFresh(nowNanos)) return false
        lastLockedNanos = nowNanos
        if (paired != null) {
            lockedAnchor = anchor
            lastPairedLockedNanos = nowNanos
        }
        if (sample != null) {
            val offset = GnssTimeMath.systemOffsetNanos(utc, epochErt, sample.wallMillis, sample.ertNanos)
            // 没配对的历元用的是回调到达的时刻，晚几十到几百毫秒不等：按粗略样本的门槛判跳变
            feed(Mode.FINE, epochErt, offset, nowNanos, if (paired != null) GnssTimeMath.JUMP_NANOS else GnssTimeMath.LOOSE_JUMP_NANOS)
        }
        return true
    }

    /** 一次定位：判断定位新不新鲜；粗略模式下它的时间就是钟差的来源。 */
    fun acceptFix(fix: GnssLocation, nowNanos: Long, sample: ClockSample?) {
        if (fix.timestampNanos < startNanos) return
        lastFixNanos = fix.timestampNanos
        if (!coarseActive(nowNanos)) return
        val utc = fix.timeMillis * 1_000_000L
        coarseAnchor = TimeAnchor(utc, fix.timestampNanos)
        if (sample != null) {
            val offset = GnssTimeMath.systemOffsetNanos(utc, fix.timestampNanos, sample.wallMillis, sample.ertNanos)
            feed(Mode.COARSE, fix.timestampNanos, offset, nowNanos, GnssTimeMath.LOOSE_JUMP_NANOS)
        }
    }

    /**
     * 系统最近一次网络对时推算的此刻时间（[networkMillis]，截断到毫秒，在开机时钟 [ertNanos] 读到）。
     * 只和对上过的卫星时间比：等待时的历元可能只有网络注入的粗时间，粗略模式只准到 0.1 秒，都撑不起毫秒读数。
     */
    fun acceptNetworkTime(networkMillis: Long, ertNanos: Long) {
        val satellite = lockedAnchor?.takeIf { mode == Mode.FINE }?.utcAt(ertNanos)
        networkDiffNanos = satellite?.let { GnssTimeMath.truncatedMillisToNanos(networkMillis) - it }
    }

    /** 拿不到网络对时（系统没有对过、或这台手机不支持）。 */
    fun clearNetworkTime() {
        networkDiffNanos = null
    }

    /**
     * 共享流重放的、早于开始的旧历元。快照时间戳是芯片给的配对时刻时，有的实现给的值落在另一个时基上、
     * 一直比开始还早：那不是旧读数，不能每个历元都丢掉，要交给「没配对」的分支。重放只在订阅的那一下送来，
     * 所以早于开始的时间戳只在它可信（落在现在之前 0–5 秒），或者刚开始 [REPLAY_WINDOW_NANOS] 以内时当重放。
     */
    private fun replayed(timestampNanos: Long, nowNanos: Long): Boolean =
        timestampNanos < startNanos &&
            (GnssTimeMath.pairedEpochNanos(timestampNanos, nowNanos) != null || nowNanos - startNanos < REPLAY_WINDOW_NANOS)

    private fun fixFresh(nowNanos: Long): Boolean = lastFixNanos.let { it != null && nowNanos - it <= STALE_NANOS }

    /** 芯片不给原始观测量，或者开始以后 / 上次有 GPS 时以后 10 秒都没有新的 GPS 时：改用定位时间。 */
    private fun coarseActive(nowNanos: Long): Boolean =
        rawStatus == GnssRawStatus.NOT_SUPPORTED || nowNanos - (lastGpsTimeNanos ?: startNanos) > COARSE_AFTER_NANOS

    private fun feed(next: Mode, ertNanos: Long, offsetNanos: Long, nowNanos: Long, jumpNanos: Long) {
        if (mode != next) {
            tracker.clear()
            mode = next
        }
        tracker.add(ertNanos, offsetNanos, jumpNanos)
        lastSampleNanos = nowNanos
    }

    /** [nowNanos] 时的读数。 */
    fun reading(nowNanos: Long): GnssTimeReading {
        val median = tracker.medianNanos
        val fresh = lastSampleNanos.let { it != null && nowNanos - it <= STALE_NANOS }
        // 已对上还要有卫星时间的钟差：对上的历元恰好没采到系统钟时，先别说「已对上」却给不出读数
        val phase = when {
            lastLockedNanos.let { it != null && nowNanos - it <= STALE_NANOS } && mode == Mode.FINE && median != null -> TimePhase.LOCKED
            mode == Mode.COARSE && fresh -> TimePhase.COARSE
            median != null -> TimePhase.LOST
            else -> TimePhase.WAITING
        }
        val fine = lastFine
        val coarse = mode == Mode.COARSE
        val satellite = anchor?.utcAt(nowNanos)?.let { Math.floorDiv(it, 1_000_000L) }
        val gpsNow = fine?.let { it.gpsNanos + (nowNanos - it.anchor.ertNanos) }
        return GnssTimeReading(
            phase = phase,
            coarse = coarse,
            offsetNanos = median,
            jitterNanos = tracker.jitterNanos,
            driftMsPerHour = tracker.driftMsPerHour(),
            waitedSeconds = ((nowNanos - startNanos).coerceAtLeast(0L) / NANOS_PER_SECOND).toInt(),
            lostSeconds = if (phase == TimePhase.LOST) {
                (((nowNanos - (lastSampleNanos ?: nowNanos)).coerceAtLeast(0L)) / NANOS_PER_SECOND).toInt()
            } else {
                0
            },
            satelliteUnixMillis = satellite,
            zoneOffsetSeconds = satellite?.let(zoneOffsetSeconds) ?: 0,
            leapSeconds = fine?.leapSeconds,
            leapReported = fine?.leapReported ?: false,
            gpsWeek = gpsNow?.let(::gpsWeekOf),
            towSeconds = gpsNow?.let(::gpsTowSecondsOf),
            biasUncertaintyNanos = fine?.biasUncertaintyNanos,
            paired = fine?.paired,
            pairUncertaintyNanos = fine?.pairUncertaintyNanos,
            receiverDriftPpb = fine?.driftPpb,
            networkDiffNanos = networkDiffNanos.takeIf { !coarse && fine?.paired != false },
            leapHint = !coarse && fine != null && !fine.leapReported && median != null && GnssTimeMath.suspectLeapMismatch(median),
            points = tracker.points,
        )
    }

    companion object {
        /** 超过这么久没有新的卫星时间（或定位）就算丢了，和 GPS 页一样是 5 秒。 */
        const val STALE_NANOS = 5_000_000_000L

        /** 这么久没有 GPS 时就退回定位时间。 */
        const val COARSE_AFTER_NANOS = 10_000_000_000L

        /** 共享流的重放在订阅时立刻送来：开始这么久以后才到的历元不是重放。 */
        const val REPLAY_WINDOW_NANOS = 2_000_000_000L
    }
}
