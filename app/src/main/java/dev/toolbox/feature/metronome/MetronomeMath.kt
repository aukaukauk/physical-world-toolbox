package dev.toolbox.feature.metronome

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/** 拍号：每小节几拍。顺序即页面上选项组的顺序。6/8 按六个八分音符各算一拍，第 1 拍重、第 4 拍次重。 */
enum class Meter(val beats: Int) { TWO_FOUR(2), THREE_FOUR(3), FOUR_FOUR(4), SIX_EIGHT(6) }

/** 一拍的轻重。 */
enum class Accent { STRONG, MEDIUM, NORMAL }

/** 节拍从哪里出来。 */
enum class BeatOutput(val sound: Boolean, val vibrate: Boolean) {
    SOUND(true, false),
    VIBRATION(false, true),
    BOTH(true, true),
}

/**
 * 一段固定的速度和拍号：从第 [beat] 拍（帧号 [frame]）起每拍 [framesPerBeat] 帧（可以是小数，逐拍四舍五入到整帧，不累积误差），
 * 小节从第 [barStartBeat] 拍开始数。
 */
data class TempoSegment(
    val beat: Long,
    val frame: Long,
    val framesPerBeat: Double,
    val barStartBeat: Long,
    val meter: Meter,
) {
    fun frameOf(k: Long): Long = frame + ((k - beat) * framesPerBeat).roundToLong()
}

/**
 * 节拍表：第几拍在第几帧响、是不是重拍。按音频流里的采样位置排，不用墙上时间，所以不抖、不漂。
 *
 * 改速度、改拍号都从「下一拍」起生效（[withChange]）：已经排好的拍子位置不动，后面的拍子按新的间隔接着排；
 * 改拍号时小节从那一拍重新数。保留最近几段，生成器在缓冲里补画上一拍的尾巴、页面查「此刻是第几拍」时都查得到。
 * 不可变，跨线程交出去是安全的。纯计算，单元测试覆盖。
 */
class BeatSchedule private constructor(val segments: List<TempoSegment>) {

    // 音频线程上每个缓冲都要查好几次：按下标从后往前找，不建迭代器
    private fun segmentForBeat(k: Long): TempoSegment {
        for (i in segments.lastIndex downTo 1) if (segments[i].beat <= k) return segments[i]
        return segments[0]
    }

    private fun segmentForFrame(f: Long): TempoSegment {
        for (i in segments.lastIndex downTo 1) if (segments[i].frame <= f) return segments[i]
        return segments[0]
    }

    /** 第 [k] 拍开始的帧号。 */
    fun frameOf(k: Long): Long = segmentForBeat(k).frameOf(k)

    /** 第 [f] 帧时最近开始的是第几拍（第一拍之前为 −1 或更小）。 */
    fun beatAt(f: Long): Long {
        val s = segmentForFrame(f)
        var k = s.beat + floor((f - s.frame) / s.framesPerBeat).toLong()
        // 逐拍取整后边界可能差一帧，校正一下
        while (frameOf(k + 1) <= f) k++
        while (k > Long.MIN_VALUE / 2 && frameOf(k) > f) k--
        return k
    }

    /** 第 [f] 帧之后的第一拍从哪一帧开始。 */
    fun nextBeatFrame(f: Long): Long = frameOf(beatAt(f) + 1)

    /** 第 [k] 拍是小节里的第几拍（0 起）。 */
    fun beatInBar(k: Long): Int {
        val s = segmentForBeat(k)
        return Math.floorMod(k - s.barStartBeat, s.meter.beats.toLong()).toInt()
    }

    fun meterOf(k: Long): Meter = segmentForBeat(k).meter

    fun accentOf(k: Long): Accent = MetronomeMath.accent(beatInBar(k), meterOf(k))

    /** 第 [atBeat] 拍起换成 [bpm] / [meter]（为 null 的不变）。换拍号时小节从这一拍重新数。 */
    fun withChange(atBeat: Long, sampleRate: Int, bpm: Double? = null, meter: Meter? = null): BeatSchedule {
        val base = segmentForBeat(atBeat)
        val next = TempoSegment(
            beat = atBeat,
            frame = base.frameOf(atBeat),
            framesPerBeat = bpm?.let { MetronomeMath.framesPerBeat(it, sampleRate) } ?: base.framesPerBeat,
            barStartBeat = if (meter != null && meter != base.meter) atBeat else base.barStartBeat,
            meter = meter ?: base.meter,
        )
        val kept = segments.filter { it.beat < atBeat }.takeLast(KEEP - 1)
        return BeatSchedule(kept + next)
    }

    companion object {
        private const val KEEP = 4

        /** 从第 [firstFrame] 帧开始的第 0 拍起，按 [bpm]、[meter] 走。 */
        fun start(bpm: Double, meter: Meter, sampleRate: Int, firstFrame: Long = 0): BeatSchedule =
            BeatSchedule(listOf(TempoSegment(0, firstFrame, MetronomeMath.framesPerBeat(bpm, sampleRate), 0, meter)))
    }
}

/** 点按测速：最近几次点按的间隔取中位数换成 BPM；停顿超过 [RESET_NANOS] 从头算。 */
class TapTempo {
    private val taps = ArrayDeque<Long>()

    /** 记一次点按（[nanos] 单调时钟），返回测出的 BPM（四舍五入、夹在范围内）；只点了一次时为 null。 */
    fun tap(nanos: Long): Int? {
        val last = taps.lastOrNull()
        if (last != null && (nanos - last > RESET_NANOS || nanos <= last)) taps.clear()
        taps.addLast(nanos)
        while (taps.size > MAX_TAPS) taps.removeFirst()
        if (taps.size < 2) return null
        val intervals = taps.zipWithNext { a, b -> b - a }.sorted()
        val mid = intervals.size / 2
        val median = if (intervals.size % 2 == 1) intervals[mid].toDouble() else (intervals[mid - 1] + intervals[mid]) / 2.0
        return MetronomeMath.clampBpm((60e9 / median).roundToInt())
    }

    /** 已经点了几次（这一轮）。 */
    val count: Int get() = taps.size

    fun reset() = taps.clear()

    companion object {
        const val RESET_NANOS = 2_000_000_000L
        const val MAX_TAPS = 5
    }
}

/** 节拍器的纯计算。单元测试覆盖。 */
object MetronomeMath {
    const val MIN_BPM = 30
    const val MAX_BPM = 260
    const val DEFAULT_BPM = 120

    fun clampBpm(bpm: Int): Int = bpm.coerceIn(MIN_BPM, MAX_BPM)

    fun framesPerBeat(bpm: Double, sampleRate: Int): Double = 60.0 * sampleRate / bpm

    /** 小节里第 [beatInBar] 拍的轻重：第一拍重；6/8 的第 4 拍次重。 */
    fun accent(beatInBar: Int, meter: Meter): Accent = when {
        beatInBar == 0 -> Accent.STRONG
        meter == Meter.SIX_EIGHT && beatInBar == 3 -> Accent.MEDIUM
        else -> Accent.NORMAL
    }

    /** 速度术语（按设计稿的分档）：下标对应 `metronome_tempo_names`。 */
    fun tempoIndex(bpm: Int): Int = when {
        bpm <= 60 -> 0
        bpm <= 76 -> 1
        bpm <= 108 -> 2
        bpm <= 120 -> 3
        bpm <= 168 -> 4
        else -> 5
    }

    /** 每拍多少毫秒：「500 ms」。 */
    fun formatBeatMillis(bpm: Int): String = "${(60_000.0 / bpm).roundToInt()} ms"

    /**
     * 一声「嗒」：[hz] 的正弦，1 ms 线性起音、时间常数 [decaySeconds] 的指数衰减，总长 [lengthSeconds]，峰值 [amplitude]。
     * 末尾 2 ms 再淡到 0，接下一拍时不会有台阶。
     */
    fun click(
        hz: Double,
        amplitude: Double,
        sampleRate: Int,
        lengthSeconds: Double = CLICK_SECONDS,
        decaySeconds: Double = 0.012,
    ): FloatArray {
        val n = (lengthSeconds * sampleRate).toInt()
        val attack = (0.001 * sampleRate).toInt().coerceAtLeast(1)
        val tail = (0.002 * sampleRate).toInt().coerceAtLeast(1)
        return FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            val env = when {
                i < attack -> i.toDouble() / attack
                else -> exp(-(t - attack.toDouble() / sampleRate) / decaySeconds)
            } * if (i >= n - tail) (n - 1 - i).toDouble() / tail else 1.0
            (amplitude * env * sin(2 * PI * hz * t)).toFloat()
        }
    }

    /** 一声「嗒」的长度。 */
    const val CLICK_SECONDS = 0.05
}
