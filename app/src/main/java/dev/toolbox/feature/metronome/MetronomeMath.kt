package dev.toolbox.feature.metronome

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

/** 一拍的轻重；[MUTE] 是这一拍不出声。顺序即点拍块时换的顺序，存下来的也是序号。 */
enum class Accent {
    STRONG, MEDIUM, NORMAL, MUTE;

    /** 点一下换成哪种，到头了从重音重新来。 */
    val next: Accent get() = entries[(ordinal + 1) % entries.size]
}

/**
 * 拍号：每小节几拍、以几分音符为一拍（[unit]），和没改过时每拍的轻重。顺序即页面上选项组的顺序。
 * 八分音符为一拍的，按常见的分组给次重音：6/8 是 3+3，7/8 是 2+2+3；5/4 是 3+2。
 */
enum class Meter(val beats: Int, val unit: Int, private val medium: Set<Int> = emptySet()) {
    TWO_FOUR(2, 4),
    THREE_FOUR(3, 4),
    FOUR_FOUR(4, 4),
    FIVE_FOUR(5, 4, setOf(3)),
    SIX_EIGHT(6, 8, setOf(3)),
    SEVEN_EIGHT(7, 8, setOf(2, 4)),
    ;

    val accents: List<Accent> = List(beats) {
        when (it) {
            0 -> Accent.STRONG
            in medium -> Accent.MEDIUM
            else -> Accent.NORMAL
        }
    }
}

/** 细分：一拍里均匀地响几下，第一下就是拍子本身。 */
enum class Division(val ticks: Int) { NONE(1), TWO(2), THREE(3), FOUR(4) }

/** 节拍从哪里出来。 */
enum class BeatOutput(val sound: Boolean, val vibrate: Boolean) {
    SOUND(true, false),
    VIBRATION(false, true),
    BOTH(true, true),
    ;

    /** 点了声音的按钮（[tappedSound]）或振动的按钮以后。至少留一样：只开着它时再点，不变。 */
    fun toggled(tappedSound: Boolean): BeatOutput {
        val next = if (tappedSound) !sound to vibrate else sound to !vibrate
        return entries.firstOrNull { it.sound to it.vibrate == next } ?: this
    }
}

/**
 * 一段固定的速度和拍号：从第 [beat] 拍（帧号 [frame]）起每拍 [framesPerBeat] 帧（可以是小数，逐拍四舍五入到整帧，不累积误差），
 * 小节从第 [barStartBeat] 拍开始数，每拍的轻重按 [accents]，一拍里响 [ticks] 下。
 */
data class TempoSegment(
    val beat: Long,
    val frame: Long,
    val framesPerBeat: Double,
    val barStartBeat: Long,
    val meter: Meter,
    val accents: List<Accent> = meter.accents,
    val ticks: Int = 1,
) {
    fun frameOf(k: Long): Long = frame + ((k - beat) * framesPerBeat).roundToLong()

    /** 第 [k] 拍里第 [tick] 下（0 是拍子本身）的帧号。 */
    fun frameOf(k: Long, tick: Int): Long = frame + ((k - beat + tick.toDouble() / ticks) * framesPerBeat).roundToLong()
}

/**
 * 节拍表：第几拍在第几帧响、是不是重拍。按音频流里的采样位置排，不用墙上时间，所以不抖、不漂。
 *
 * 改速度、拍号、轻重、细分都从「下一拍」起生效（[withChange]）：已经排好的拍子位置不动，后面的拍子按新的间隔接着排；
 * 改拍号时小节从那一拍重新数。保留最近几段，生成器在缓冲里补画上一拍的尾巴、页面查「此刻是第几拍」时都查得到。
 * 不可变，跨线程交出去是安全的。纯计算，单元测试覆盖。
 */
class BeatSchedule private constructor() {
    // 只在发布前填最后一段，旧段此后只读。最多留四个独立的段，不反向引用旧节拍表。
    private class Part {
        var beat = 0L
        var frame = 0L
        var framesPerBeat = 0.0
        var barStartBeat = 0L
        var meter = Meter.FOUR_FOUR
        var accents = meter.accents
        var ticks = 1

        fun frameOf(k: Long): Long = frame + ((k - beat) * framesPerBeat).roundToLong()
        fun frameOf(k: Long, tick: Int): Long = frame + ((k - beat + tick.toDouble() / ticks) * framesPerBeat).roundToLong()
    }

    private val parts = ArrayList<Part>(KEEP)

    /** 显式导出时才展开，音频和振动线程只查下面的时间换算。 */
    val segments: List<TempoSegment>
        get() = parts.map { TempoSegment(it.beat, it.frame, it.framesPerBeat, it.barStartBeat, it.meter, it.accents, it.ticks) }

    // 音频线程上每个缓冲都要查好几次：按下标从后往前找，不建迭代器
    private fun segmentForBeat(k: Long): Part {
        for (i in parts.lastIndex downTo 1) if (parts[i].beat <= k) return parts[i]
        return parts[0]
    }

    private fun segmentForFrame(f: Long): Part {
        for (i in parts.lastIndex downTo 1) if (parts[i].frame <= f) return parts[i]
        return parts[0]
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

    fun accentOf(k: Long): Accent = segmentForBeat(k).accents[beatInBar(k)]

    /** 第 [k] 拍里响几下。 */
    fun ticksOf(k: Long): Int = segmentForBeat(k).ticks

    /** 第 [k] 拍里第 [tick] 下的帧号。 */
    fun frameOf(k: Long, tick: Int): Long = segmentForBeat(k).frameOf(k, tick)

    /** 第 [k] 拍里相邻两下隔多少帧。 */
    fun framesPerTick(k: Long): Double = segmentForBeat(k).let { it.framesPerBeat / it.ticks }

    /**
     * 第 [atBeat] 拍起换成给的这几样（为 null 的不变）。换拍号时小节从这一拍重新数，没给 [accents] 就用新拍号原本的轻重；
     * 只改轻重时小节照常数。
     */
    fun withChange(
        atBeat: Long,
        sampleRate: Int,
        bpm: Double? = null,
        meter: Meter? = null,
        accents: List<Accent>? = null,
        ticks: Int? = null,
    ): BeatSchedule = Change(bpm, meter, accents?.toList(), ticks).finish(this, atBeat, sampleRate)

    /** 请求线程分配下一张表。排拍的线程只计算生效帧和小节起点，不分配、也不修改已经发布的表。 */
    internal class Change(val bpm: Double?, val meter: Meter?, val accents: List<Accent>?, val ticks: Int?) {
        private val result = BeatSchedule()
        private val next = Part()

        fun finish(before: BeatSchedule, atBeat: Long, sampleRate: Int): BeatSchedule {
            val parts = result.parts
            check(parts.isEmpty())
            val base = before.segmentForBeat(atBeat)
            next.beat = atBeat
            next.frame = base.frameOf(atBeat)
            next.framesPerBeat = if (bpm == null) base.framesPerBeat else MetronomeMath.framesPerBeat(bpm, sampleRate)
            next.barStartBeat = if (meter != null && meter != base.meter) atBeat else base.barStartBeat
            next.meter = meter ?: base.meter
            next.accents = accents ?: if (meter != null && meter != base.meter) meter.accents else base.accents
            next.ticks = ticks ?: base.ticks
            // 同一拍被改多次，只保留最后一次。
            var count = before.parts.size
            while (count > 0 && before.parts[count - 1].beat >= atBeat) count--
            for (i in maxOf(0, count - KEEP + 1) until count) parts.add(before.parts[i])
            parts.add(next)
            return result
        }
    }

    companion object {
        private const val KEEP = 4

        /** 从第 [firstFrame] 帧开始的第 0 拍起，按 [bpm]、[meter] 走。 */
        fun start(
            bpm: Double,
            meter: Meter,
            sampleRate: Int,
            firstFrame: Long = 0,
            accents: List<Accent> = meter.accents,
            ticks: Int = 1,
        ): BeatSchedule =
            BeatSchedule().apply {
                val first = Part()
                first.frame = firstFrame
                first.framesPerBeat = MetronomeMath.framesPerBeat(bpm, sampleRate)
                first.meter = meter
                first.accents = accents.toList()
                first.ticks = ticks
                parts.add(first)
            }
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

    /** 一小节的轻重存成一串序号，例如 4/4 是「0222」。 */
    fun encodeAccents(accents: List<Accent>): String = accents.joinToString("") { it.ordinal.toString() }

    /** [encodeAccents] 存的；认不出、拍数对不上时为 null。 */
    fun decodeAccents(text: String?, meter: Meter): List<Accent>? {
        if (text == null || text.length != meter.beats) return null
        return text.map { Accent.entries.getOrNull(it - '0') ?: return null }
    }

    /** 细分的那几下要不要振：隔得太近时马达来不及停，连成一片，只振拍子。 */
    fun vibratesTicks(framesPerTick: Double, sampleRate: Int): Boolean = framesPerTick >= MIN_TICK_VIBRATION_SECONDS * sampleRate

    private const val MIN_TICK_VIBRATION_SECONDS = 0.12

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
