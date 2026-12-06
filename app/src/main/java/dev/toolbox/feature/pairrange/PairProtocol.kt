package dev.toolbox.feature.pairrange

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.random.Random

/** 一次测量：x = t_AB − t_AA − R（秒），和对方那一声的信噪比。 */
data class PairMeasurement(val x: Double, val snrDb: Double)

/**
 * [PairProtocol.step] 一次调用的结果。
 *
 * @property emitAtFrame 这次排定的发声帧号（放音帧计数）；没有为 null。
 * @property measurements 这次报出的测量。
 * @property replyErrorSeconds 这次落地的应答比约定晚了多少（秒）；这次没有应答落地为 null。
 * @property relocked 那一声是靠「重新锁定」认回来的（偏差会有几毫秒，不算进「回应不准」）。
 * @property booting 本机放音和录音之间的偏移还不知道（正在自举）。
 * @property bootFailures 连续几次自举没听到自己。
 * @property lateStreak 连续几次来不及应答（排不上，或排上了被生成器丢掉）。
 */
data class ProtocolStep(
    val emitAtFrame: Long? = null,
    val measurements: List<PairMeasurement> = emptyList(),
    val replyErrorSeconds: Double? = null,
    val relocked: Boolean = false,
    val booting: Boolean = true,
    val bootFailures: Int = 0,
    val lateStreak: Int = 0,
)

/**
 * 定时应答的状态机（纯计算，只依赖事件时刻和帧号，不碰任何系统时钟，单元测试直接喂事件）。
 *
 * 两条时间轴：录音时刻（秒，从上次重置起，采样数 ÷ 录音采样率）和放音帧号（÷ [playRate] 是秒）。
 * 两者之间有一个固定偏移 O：第 f 帧在录音里的落点 = f / playRate + O。O 靠发一声、在录音里找到它量出来（自举），
 * 之后每发一声都重新量一次。
 *
 * - 听到对方一声（时刻 t）：排一声应答，让它在自己的录音里落在 t + [PairMath.REPLY_SECONDS]；
 *   上一声自己的落点 lastOwn 已知时，x = t − lastOwn − R 在量程窗内就报一次测量。
 *   应答排不上、或排上了却被生成器丢掉（交过去时那一帧已经渲染了），都算一次来不及；放出去了才清零。
 * - 空闲太久（两台都还没接上，或对方不见了）发一声探测，等对方应答。
 * - 自己的声音连着几声没在预期的位置听到，偏移作废，重新自举。
 *
 * @param playRate 放音采样率。
 * @param chirpFrames 一声 chirp 有多少放音帧。
 * @param random 探测间隔的随机数（测试里注入固定种子）。
 */
class PairProtocol(
    private val playRate: Int,
    private val chirpFrames: Int,
    private val random: Random,
) {
    private enum class Kind { BOOT, PROBE, REPLY }

    /**
     * 已排定、还没落地的一声。
     *
     * @property expected 预期在录音里的落点；自举声不知道偏移，为 null。
     * @property trigger 应答：对方那一声的时刻。
     * @property armedAt 自举：排这一声时的录音时刻，它的落点一定比这晚。
     * @property renderedAt 自举：录音时刻走到多少时这一声已经全部渲染完。
     */
    private class Pending(
        val frame: Long,
        val kind: Kind,
        val expected: Double? = null,
        val trigger: Double = 0.0,
        val armedAt: Double = 0.0,
    ) {
        var renderedAt: Double? = null
        var bootTime: Double? = null
        var bootAmplitude = 0.0
    }

    private var offset: Double? = null
    private var pending: Pending? = null
    private var lastOwn: Double? = null
    private var lastOwnAmplitude = 0.0
    private var lastEmit: Double? = null
    private var lastPartner: Double? = null
    private var lastScheduledFrame: Long? = null
    private var quietUntilFrame = 0L
    private var misses = 0
    private var bootFailures = 0
    private var lateStreak = 0
    private var idleLimit = drawIdle()

    /**
     * 处理这一段录音里听到的 [events]（按时间排好），[recNow] 是录音已经走到的时刻，[renderedFrames] 是已经渲染到的放音帧，
     * [droppedFrame] 是生成器最近丢掉的那一声的帧号（[ReplyGenerator.dropped]，没有为 -1）。
     */
    fun step(events: List<ChirpEvent>, recNow: Double, renderedFrames: Long, droppedFrame: Long): ProtocolStep {
        var emit: Long? = null
        val measurements = mutableListOf<PairMeasurement>()
        var replyError: Double? = null
        var relocked = false

        // 排出去的那一声被生成器丢掉了：它不会落地，不再等它，也不算没等到；应答算一次来不及
        val dropped = pending
        if (dropped != null && dropped.frame == droppedFrame) {
            pending = null
            if (dropped.kind == Kind.REPLY) lateStreak++
        }

        for (e in events) {
            val t = e.timeSeconds
            val p = pending
            val expected = p?.expected
            // ①、①′ 自己的一声落地（含重新锁定）
            if (p != null && expected != null) {
                val d = abs(t - expected)
                val relock = d > PairMath.OWN_TOLERANCE && d <= PairMath.OWN_RELOCK &&
                    e.amplitude >= PairMath.OWN_RELOCK_AMPLITUDE * lastOwnAmplitude
                if (d <= PairMath.OWN_TOLERANCE || relock) {
                    offset = t - p.frame.toDouble() / playRate
                    lastOwn = t
                    lastEmit = t
                    lastOwnAmplitude = e.amplitude
                    if (p.kind == Kind.REPLY) {
                        replyError = (t - p.trigger) - PairMath.REPLY_SECONDS
                        relocked = relock
                        lateStreak = 0
                    }
                    pending = null
                    misses = 0
                    continue
                }
            }
            // ② 自举中：自举窗里最响的一声当作自己的
            if (offset == null) {
                if (p != null && p.kind == Kind.BOOT && t >= p.armedAt && e.amplitude > p.bootAmplitude) {
                    p.bootTime = t
                    p.bootAmplitude = e.amplitude
                }
                continue
            }
            // ③ 对方的一声
            if (p != null || t - (lastEmit ?: Double.NEGATIVE_INFINITY) < PairMath.ACCEPT_AFTER_OWN ||
                t - (lastPartner ?: Double.NEGATIVE_INFINITY) < PairMath.ACCEPT_AFTER_OWN
            ) {
                continue
            }
            lastPartner = t
            lastOwn?.let { own ->
                val x = t - own - PairMath.REPLY_SECONDS
                if (PairMath.inRange(x)) measurements += PairMeasurement(x, e.snrDb)
            }
            val o = offset ?: continue
            val frame = ((t + PairMath.REPLY_SECONDS - o) * playRate).roundToLong()
            if (frame >= renderedFrames + (PairMath.REPLY_MARGIN_SECONDS * playRate).roundToLong()) {
                pending = Pending(frame, Kind.REPLY, expected = t + PairMath.REPLY_SECONDS, trigger = t)
                lastScheduledFrame = frame
                emit = frame
            } else {
                lateStreak++
            }
        }

        // 没等到自己的一声
        val p = pending
        val expected = p?.expected
        if (p != null && expected != null && recNow > expected + PairMath.MISS_SECONDS) {
            // 生成器没丢它，应答是放出去了的：不算来不及
            if (p.kind == Kind.REPLY) lateStreak = 0
            misses++
            lastEmit = expected
            lastOwn = null
            pending = null
            if (misses >= PairMath.MAX_MISSES) {
                offset = null
                misses = 0
            }
        }

        // 自举结算：这一声放完以后再等一会儿（检测要时间），有候选就量出偏移
        if (p != null && p.kind == Kind.BOOT && pending === p) {
            if (p.renderedAt == null && renderedFrames >= p.frame + chirpFrames) p.renderedAt = recNow
            val renderedAt = p.renderedAt
            if (renderedAt != null && recNow >= renderedAt + PairMath.BOOT_SETTLE_SECONDS) {
                val time = p.bootTime
                if (time != null) {
                    offset = time - p.frame.toDouble() / playRate
                    lastOwn = time
                    lastEmit = time
                    lastOwnAmplitude = p.bootAmplitude
                    misses = 0
                    bootFailures = 0
                } else {
                    bootFailures++
                }
                pending = null
            }
        }

        // 空闲：没有偏移就自举，接不上对方就隔一阵探测一声
        if (pending == null && renderedFrames >= quietUntilFrame) {
            val o = offset
            if (o == null) {
                val frame = renderedFrames + (PairMath.BOOT_LEAD_SECONDS * playRate).roundToLong()
                pending = Pending(frame, Kind.BOOT, armedAt = recNow)
                lastScheduledFrame = frame
                emit = frame
            } else if (recNow - (lastEmit ?: 0.0) > idleLimit) {
                val frame = renderedFrames + (PairMath.PROBE_LEAD_SECONDS * playRate).roundToLong()
                pending = Pending(frame, Kind.PROBE, expected = frame.toDouble() / playRate + o)
                lastScheduledFrame = frame
                emit = frame
                idleLimit = drawIdle()
            }
        }

        return ProtocolStep(
            emitAtFrame = emit,
            measurements = measurements,
            replyErrorSeconds = replyError,
            relocked = relocked,
            booting = offset == null,
            bootFailures = bootFailures,
            lateStreak = lateStreak,
        )
    }

    /**
     * 录音断档或换了采样率：录音时刻从 0 重新数，之前量的偏移和落点都作废。
     * 已经排出去的那一声还会照常放出来，等它放完再过 [PairMath.RESET_QUIET_SECONDS] 才自举，
     * 免得它落进新的自举窗被当成自举声。
     */
    fun reset(renderedFrames: Long) {
        offset = null
        pending = null
        lastOwn = null
        lastOwnAmplitude = 0.0
        lastEmit = null
        lastPartner = null
        misses = 0
        bootFailures = 0
        lateStreak = 0
        val lastEnd = lastScheduledFrame?.let { it + chirpFrames } ?: renderedFrames
        quietUntilFrame = maxOf(renderedFrames, lastEnd) + (PairMath.RESET_QUIET_SECONDS * playRate).roundToLong()
    }

    private fun drawIdle(): Double =
        PairMath.PROBE_IDLE_MIN_SECONDS + random.nextDouble() * (PairMath.PROBE_IDLE_MAX_SECONDS - PairMath.PROBE_IDLE_MIN_SECONDS)
}
