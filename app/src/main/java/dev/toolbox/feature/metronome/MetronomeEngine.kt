package dev.toolbox.feature.metronome

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import dev.toolbox.core.audio.AudioGenerator
import dev.toolbox.core.audio.AudioOutput
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport

/**
 * 节拍表的持有者，跨线程共享：页面改速度、拍号、轻重、细分（几个 request，任何线程），
 * 排拍子的那一条线程（有声音时是音频线程，只振动时是振动线程）在每个缓冲开头调用 [advance]，从下一拍起生效。
 * 页面、振动线程读 [schedule]（不可变的 [BeatSchedule]）。
 */
class MetronomeClock(
    val sampleRate: Int,
    bpm: Int,
    meter: Meter,
    accents: List<Accent> = meter.accents,
    division: Division = Division.NONE,
) {

    @Volatile
    var schedule: BeatSchedule = BeatSchedule.start(bpm.toDouble(), meter, sampleRate, accents = accents, ticks = division.ticks)
        private set

    private val pending = AtomicReference<BeatSchedule.Change?>(null)

    fun requestBpm(bpm: Int) = request(bpm = bpm.toDouble())

    /** 换拍号，或者只换这个拍号的轻重。先拍快照，避免发布后还跟着调用方的列表变化。 */
    fun requestMeter(meter: Meter, accents: List<Accent> = meter.accents) =
        request(meter = meter, accents = accents.toList())

    fun requestDivision(division: Division) = request(ticks = division.ticks)

    // 总把拍号和轻重一起替换。只在请求线程重试，音频线程一次取走整组改动。
    private fun request(
        bpm: Double? = null,
        meter: Meter? = null,
        accents: List<Accent>? = null,
        ticks: Int? = null,
    ) {
        do {
            val old = pending.get()
            val next = BeatSchedule.Change(
                bpm ?: old?.bpm, meter ?: old?.meter, accents ?: old?.accents, ticks ?: old?.ticks,
            )
        } while (!pending.compareAndSet(old, next))
    }

    /**
     * [nextFrame] 是还没排的第一帧（音频线程：这个缓冲的 `startFrame`；只振动时：此刻对应的帧）。
     * 有待生效的改动时，从 [nextFrame] 以后开始的第一拍起换上。
     */
    fun advance(nextFrame: Long) {
        if (pending.get() == null) return
        val request = pending.getAndSet(null) ?: return
        val s = schedule
        val at = s.beatAt(nextFrame - 1) + 1
        schedule = request.finish(s, at, sampleRate)
    }
}

/**
 * 节拍器的声音：按 [MetronomeClock] 的节拍表，在每一拍开始的那一帧叠上一声「嗒」（重拍高、轻拍低）；
 * 有细分时，一拍中间的那几下更轻更短。静音的拍子整拍不出声，细分的也不出。
 * 拍子的位置完全由采样位置决定（`startFrame + i`），和线程什么时候被调度无关。
 * [sound] 为 false 时只出静音（保留时钟）。
 */
class MetronomeGenerator(sampleRate: Int, private val clock: MetronomeClock) : AudioGenerator {

    @Volatile
    var sound: Boolean = true

    private val strong = MetronomeMath.click(STRONG_HZ, 0.9, sampleRate)
    private val medium = MetronomeMath.click(MEDIUM_HZ, 0.75, sampleRate)
    private val normal = MetronomeMath.click(NORMAL_HZ, 0.7, sampleRate)
    private val tick = MetronomeMath.click(NORMAL_HZ, TICK_AMPLITUDE, sampleRate, TICK_SECONDS, TICK_DECAY_SECONDS)
    private val clickFrames = (MetronomeMath.CLICK_SECONDS * sampleRate).toInt()

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        clock.advance(startFrame)
        out.fill(0f, 0, frames)
        if (!sound) return
        val s = clock.schedule
        val end = startFrame + frames
        // 主拍已经响完，三连音等细分仍可能在这个缓冲里。无细分时才直接跨到下一拍。
        val previous = s.beatAt(startFrame - clickFrames)
        var k = if (previous >= 0 && s.ticksOf(previous) > 1) previous else maxOf(0L, previous + 1)
        while (true) {
            val beatFrame = s.frameOf(k)
            if (beatFrame >= end) break
            val click = when (s.accentOf(k)) {
                Accent.STRONG -> strong
                Accent.MEDIUM -> medium
                Accent.NORMAL -> normal
                Accent.MUTE -> null
            }
            if (click != null) {
                if (beatFrame + click.size > startFrame) add(click, beatFrame, out, startFrame, end)
                for (j in 1 until s.ticksOf(k)) {
                    val at = s.frameOf(k, j)
                    if (at >= end) break
                    if (at + tick.size > startFrame) add(tick, at, out, startFrame, end)
                }
            }
            k++
        }
    }

    /** 把从第 [at] 帧开始的 [click] 叠进 [startFrame] 到 [end] 的缓冲里，只叠落在里面的那一段。 */
    private fun add(click: FloatArray, at: Long, out: FloatArray, startFrame: Long, end: Long) {
        val from = maxOf(startFrame, at)
        val to = minOf(end, at + click.size)
        for (f in from until to) out[(f - startFrame).toInt()] += click[(f - at).toInt()]
    }

    companion object {
        const val STRONG_HZ = 1760.0
        const val MEDIUM_HZ = 1320.0
        const val NORMAL_HZ = 880.0
        const val TICK_AMPLITUDE = 0.3
        const val TICK_SECONDS = 0.03
        const val TICK_DECAY_SECONDS = 0.007
    }
}

/** 节拍和时间的换算：第几帧什么时候出来、此刻是第几帧（`System.nanoTime()` 时基）。 */
interface BeatTimebase {
    fun nanosOf(frame: Long): Long?
    fun frameAt(nanos: Long): Long?
}

/** 有声音时的时基：按 `AudioTrack` 的时间戳，和耳朵听到的对齐。还没开始出声时为 null。 */
class AudioTimebase(private val output: AudioOutput) : BeatTimebase {
    override fun nanosOf(frame: Long): Long? = output.frameToNanos(frame)
    override fun frameAt(nanos: Long): Long? = output.presentedFrame(nanos)
}

/** 只振动、没有音频流时的时基：从 [anchorNanos] 起按 [sampleRate] 推（绝对时间，不累积误差）。 */
class VirtualTimebase(private val anchorNanos: Long, private val sampleRate: Int) : BeatTimebase {
    override fun nanosOf(frame: Long): Long = anchorNanos + (frame * 1e9 / sampleRate).toLong()
    override fun frameAt(nanos: Long): Long = ((nanos - anchorNanos) * sampleRate / 1e9).toLong()
}

/** 振动马达。没有马达的机器 [available] 为 false。 */
class BeatVibrator(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Vibrator::class.java)
    }

    val available: Boolean = vibrator?.hasVibrator() == true

    private val strong = VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
    private val normal = VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
    private val tick = VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)

    fun pulse(accent: Accent) {
        if (accent != Accent.MUTE) play(if (accent == Accent.STRONG) strong else normal)
    }

    /** 细分的那几下，比拍子轻。 */
    fun tick() = play(tick)

    private fun play(effect: VibrationEffect) {
        runCatching { vibrator?.vibrate(effect) }
    }

    fun cancel() {
        runCatching { vibrator?.cancel() }
    }
}

/**
 * 振动线程：逐拍算出这一拍从扬声器出来的时刻（有声音时按 `AudioTrack` 的时间戳，只振动时按 [VirtualTimebase]），
 * 睡到那一刻再振一下。目标时刻每拍都从节拍表重新算，所以不会越积越晚；线程被耽误时晚了超过 [LATE_NANOS] 的那一拍跳过，不补振。
 * 振动本身比声音多十几毫秒的机械延迟，不补偿。细分的那几下隔得够开才振（[MetronomeMath.vibratesTicks]）。
 *
 * @param drivesClock 只振动时为 true：这条线程负责调用 [MetronomeClock.advance]（没有音频线程）。
 */
class VibrationLoop(
    private val clock: MetronomeClock,
    private val timebase: BeatTimebase,
    private val vibrator: BeatVibrator,
    private val drivesClock: Boolean,
) {
    @Volatile
    private var running = true
    private val thread = Thread(::run, "metronome-vibration")

    fun start() = thread.start()

    fun stop() {
        running = false
        LockSupport.unpark(thread)
        vibrator.cancel()
    }

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY)
        // 从此刻正在放的那一拍开始（中途打开振动时不从第 0 拍一路跳过来）
        var next = -1L
        var tick = 0
        while (running) {
            val now = System.nanoTime()
            if (drivesClock) timebase.frameAt(now)?.let { clock.advance(it + 1) }
            val schedule = clock.schedule
            if (next < 0) {
                val frameNow = timebase.frameAt(now)
                if (frameNow == null) {
                    LockSupport.parkNanos(WAIT_NANOS)
                    continue
                }
                next = maxOf(0L, schedule.beatAt(frameNow))
            }
            val target = timebase.nanosOf(schedule.frameOf(next, tick))
            if (target == null) {
                // 音频还没开始出声：等一下再看
                LockSupport.parkNanos(WAIT_NANOS)
                continue
            }
            val wait = target - now
            if (wait > 0) {
                LockSupport.parkNanos(minOf(wait, MAX_PARK_NANOS))
            } else {
                if (-wait < LATE_NANOS) {
                    if (tick == 0) vibrator.pulse(schedule.accentOf(next)) else vibrator.tick()
                }
                tick = nextTick(schedule, next, tick)
                if (tick == 0) next++
            }
        }
        Log.i(TAG, "振动线程结束")
    }

    /** 这一拍里接下来振第几下；这一拍振完了为 0。 */
    private fun nextTick(schedule: BeatSchedule, beat: Long, tick: Int): Int {
        val more = tick + 1 < schedule.ticksOf(beat) && schedule.accentOf(beat) != Accent.MUTE &&
            MetronomeMath.vibratesTicks(schedule.framesPerTick(beat), clock.sampleRate)
        return if (more) tick + 1 else 0
    }

    private companion object {
        const val TAG = "Metronome"
        const val WAIT_NANOS = 5_000_000L

        /** 最多睡这么久就醒来重算一次：速度改了、拍子提前了也能跟上。 */
        const val MAX_PARK_NANOS = 50_000_000L
        const val LATE_NANOS = 60_000_000L
    }
}
