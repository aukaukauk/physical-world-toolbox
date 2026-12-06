package dev.toolbox.feature.pairrange

import dev.toolbox.feature.sonar.StreamGapDetector
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** 测量进行到哪一步（[PairSession] 按顺序推出来）。 */
enum class PairPhase { BOOT, NOT_HEARD, SEARCHING, RANGING, LOST }

/**
 * 给页面的读数。
 *
 * @property recent 最近几次测量的 x（秒），旧的在前。
 * @property snrDb 最近一次测量时对方那一声的信噪比。
 * @property replyErrorSeconds 最近一次应答落地时比约定晚了多少。
 * @property replyBad 回应偏差连续几次超出容差（重新锁定那一下不算）。
 * @property lateStreak 连续几次来不及应答。
 */
data class PairReadout(
    val phase: PairPhase = PairPhase.BOOT,
    val recent: List<Double> = emptyList(),
    val snrDb: Double? = null,
    val replyErrorSeconds: Double? = null,
    val replyBad: Boolean = false,
    val lateStreak: Int = 0,
)

/** 一帧录音处理完的结果：要不要排一声（放音帧号），和给页面的读数。 */
data class PairStep(val emitAtFrame: Long?, val readout: PairReadout)

/**
 * 一次测量里的录音处理：检测（[ChirpDetector]）+ 定时应答（[PairProtocol]）+ 断档处理（纯计算，单元测试覆盖）。
 * 在计算线程上跑，一次只有一个调用。
 *
 * 检测器和协议里的时刻都从上一次重置起算；另记一个会话累计的 elapsed（收到的采样数 ÷ 采样率，重置不清零），
 * 测量的过期、「最后一次测量距今多久」按它算，所以断档重置不影响已经攒下的测量。
 *
 * @param random 探测间隔的随机数（测试里注入固定种子）。
 */
class PairSession(private val random: Random = Random.Default) {
    private var detector: ChirpDetector? = null
    private var protocol: PairProtocol? = null
    private var rate = 0
    private val gaps = StreamGapDetector()

    private var elapsed = 0.0
    private val recent = ArrayDeque<Pair<Double, Double>>()
    private var lastMeasureAt: Double? = null
    private var snrDb: Double? = null
    private var replyError: Double? = null
    private var badStreak = 0

    /**
     * 收进一帧录音。[timestampNanos] 只用来发现断档；[renderedFrames] 是生成器已经渲染到的放音帧，
     * [droppedFrame] 是生成器最近丢掉的那一声的帧号（没有为 -1），[playRate] 是放音采样率。
     */
    fun push(
        samples: FloatArray,
        sampleRate: Int,
        timestampNanos: Long,
        renderedFrames: Long,
        droppedFrame: Long,
        playRate: Int,
    ): PairStep {
        val p = protocol ?: PairProtocol(playRate, (PairMath.CHIRP_SECONDS * playRate).roundToInt(), random).also { protocol = it }
        var d = detector
        if (d == null || rate != sampleRate) {
            if (d != null) p.reset(renderedFrames)
            d = ChirpDetector(sampleRate)
            detector = d
            rate = sampleRate
            gaps.reset()
        }
        if (!gaps.accept(timestampNanos, samples.size, sampleRate)) {
            d.reset()
            p.reset(renderedFrames)
        }
        elapsed += samples.size.toDouble() / sampleRate
        val events = d.push(samples)
        val step = p.step(events, d.receivedSamples.toDouble() / sampleRate, renderedFrames, droppedFrame)

        for (m in step.measurements) {
            recent.addLast(m.x to elapsed)
            snrDb = m.snrDb
            lastMeasureAt = elapsed
        }
        while (recent.size > PairMath.RECENT) recent.removeFirst()
        while (recent.isNotEmpty() && elapsed - recent.first().second > PairMath.RECENT_MAX_AGE_SECONDS) recent.removeFirst()

        step.replyErrorSeconds?.let { error ->
            replyError = error
            // 重新锁定那一下是单独的一次大偏差，不算进「回应不准」
            if (!step.relocked) {
                badStreak = if (abs(error) > PairMath.REPLY_BAD_SAMPLES.toDouble() / sampleRate) badStreak + 1 else 0
            }
        }

        val phase = phaseOf(step)
        return PairStep(
            emitAtFrame = step.emitAtFrame,
            readout = PairReadout(
                phase = phase,
                recent = recent.map { it.first },
                snrDb = snrDb,
                replyErrorSeconds = replyError,
                replyBad = badStreak >= PairMath.REPLY_BAD_STREAK,
                lateStreak = step.lateStreak,
            ),
        )
    }

    private fun phaseOf(step: ProtocolStep): PairPhase {
        val last = lastMeasureAt
        return when {
            // 正在测距时即使协议在重新自举也不闪别的状态
            last != null && elapsed - last <= PairMath.LOST_SECONDS -> PairPhase.RANGING
            step.booting -> if (step.bootFailures >= 1) PairPhase.NOT_HEARD else PairPhase.BOOT
            last != null -> PairPhase.LOST
            else -> PairPhase.SEARCHING
        }
    }
}
