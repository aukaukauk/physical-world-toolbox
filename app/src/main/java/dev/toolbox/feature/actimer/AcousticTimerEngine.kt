package dev.toolbox.feature.actimer

/** 声学秒表现在在哪一步。 */
enum class TimerPhase {
    /** 刚开始监听：先听 0.3 s 环境声，不触发。 */
    CALIBRATING,

    /** 等第一声。 */
    WAITING,

    /** 第一声已经响过，正在计时，等下一声。连续计时时一直在这一步。 */
    TIMING,

    /** 两声都响过，结果出来了；再响一声开始下一次。 */
    STOPPED,
}

/** 怎么计时。顺序和页面上的选项一样。 */
enum class TimerMode {
    /** 两声一组：第一声开始，第二声停止。 */
    SINGLE,

    /** 每一声都记下和上一声隔了多久，同时开始下一次。 */
    CONTINUOUS,
}

/** 一次计时为什么作废了。 */
enum class TimerNotice {
    /** 计时中麦克风断过（退到后台、丢了采样），采样序号不连续，这次不算。 */
    INTERRUPTED,

    /** 超过 [AcousticTimerEngine.MAX_SECONDS] 还没有第二声。 */
    TIMEOUT,
}

/**
 * 处理完一帧之后的样子（不可变，可以跨线程交给界面）。
 *
 * @property elapsedSeconds 计时中是从第一声到这一帧末尾的时间（按采样数算，每帧更新）；其余时候是这次监听里上一次的结果，
 *   还没有结果时为 null。
 * @property completed 这一帧里刚完成的计时，先后按时间；多数时候是空的。ViewModel 把它们加进历史。
 * @property levelDbfs 这一帧里 1 ms 均方的最大值（dBFS，高通之后），电平条用；还没听够环境声时为 null。
 *   整帧是数字静音（麦克风被系统关掉、模拟器没接麦克风）时也为 null：那不是一个很低的电平，是没有信号。
 * @property ambientDbfs 环境声（dBFS）；还没听够时为 null。
 * @property triggerDbfs 触发线（dBFS）；还没听够时为 null。
 * @property track 最近几秒的声音，主读数区里画。
 */
data class TimerSnapshot(
    val phase: TimerPhase,
    val elapsedSeconds: Double?,
    val completed: List<Double> = emptyList(),
    val notice: TimerNotice? = null,
    val noSignal: Boolean = false,
    val levelDbfs: Float? = null,
    val ambientDbfs: Float? = null,
    val triggerDbfs: Float? = null,
    val track: SoundTrack = SoundTrack.EMPTY,
)

/**
 * 声学秒表：采样序号轴（[SampleClock]）+ 响声检测（[ClapDetector]）+ 两声之间计时。纯 Kotlin，单元测试直接喂合成的帧。
 *
 * 第一声的起点到第二声的起点，按采样数 / 采样率算，不用帧的时间戳（它的抖动有几十毫秒）。
 * 计时中采样不连续（退到后台又回来、丢了采样）时这次作废，回到等第一声。
 *
 * 有状态、不是线程安全的：同一时间只能在一个线程里调用 [process]。
 *
 * @param recorder 攒最近几秒的声音；停下再开始时传同一个，画面接着往后走。
 * @param mode 每帧开始时读一次怎么计时。计时中也可以改：正在走的那次照常由下一声结束。
 * @param thresholdDb 每帧开始时读一次触发阈值（页面上可以随时改）。
 */
class AcousticTimerEngine(
    private val recorder: SoundTrackRecorder = SoundTrackRecorder(),
    private val mode: () -> TimerMode = { TimerMode.SINGLE },
    private val thresholdDb: () -> Double = { ClapDetector.DEFAULT_THRESHOLD_DB },
) {
    private val clock = SampleClock()
    private val silence = SilenceWatch()
    private var detector: ClapDetector? = null

    private var phase = TimerPhase.CALIBRATING
    private var startIndex = 0L
    private var lastResultSeconds: Double? = null

    // 采样时差可疑时先保留结果。确认连续后再一起发布，不让丢样产生的短间隔进入历史。
    private val pending = ArrayList<Double>()

    /**
     * 处理一帧麦克风采样。返回 null 表示这一帧是重放的旧帧，丢掉了（界面保持原样）。
     */
    fun process(samples: FloatArray, sampleRateHz: Int, timestampNanos: Long): TimerSnapshot? {
        if (!clock.advance(samples.size, sampleRateHz, timestampNanos)) return null
        var notice: TimerNotice? = null
        val restart = clock.restartReason
        if (restart != null) {
            val d = detector
            if (d == null || d.sampleRateHz != sampleRateHz) detector = ClapDetector(sampleRateHz) else d.reset()
            silence.reset()
            if (phase == TimerPhase.TIMING || pending.isNotEmpty()) notice = TimerNotice.INTERRUPTED
            pending.clear()
            phase = TimerPhase.CALIBRATING
        }
        val d = detector ?: return null
        d.thresholdDb = thresholdDb().coerceIn(ClapDetector.MIN_THRESHOLD_DB, ClapDetector.MAX_THRESHOLD_DB)
        val noSignal = silence.add(samples, sampleRateHz)
        d.process(samples, clock.frameStart)

        if (phase == TimerPhase.CALIBRATING && d.ready) {
            phase = if (lastResultSeconds != null) TimerPhase.STOPPED else TimerPhase.WAITING
        }
        val continuous = mode() == TimerMode.CONTINUOUS
        var timed = phase == TimerPhase.TIMING
        for (i in 0 until d.eventCount) {
            val onset = d.events[i]
            when (phase) {
                TimerPhase.WAITING, TimerPhase.STOPPED -> {
                    startIndex = onset
                    phase = TimerPhase.TIMING
                    timed = true
                }
                TimerPhase.TIMING -> {
                    val seconds = (onset - startIndex).toDouble() / sampleRateHz
                    if (seconds > MAX_SECONDS) {
                        // 同一缓冲里超时后的第一声属于下一轮。两种模式都从这一声重新计时。
                        notice = TimerNotice.TIMEOUT
                        startIndex = onset
                    } else {
                        pending.add(seconds)
                        if (continuous) startIndex = onset else phase = TimerPhase.STOPPED
                    }
                }
                TimerPhase.CALIBRATING -> Unit
            }
        }
        val completed = if (clock.pendingLoss || pending.isEmpty()) {
            emptyList()
        } else {
            lastResultSeconds = pending.last()
            pending.toList().also { pending.clear() }
        }
        val end = clock.position
        if (phase == TimerPhase.TIMING && (end - startIndex - d.lookbackSamples).toDouble() / sampleRateHz > MAX_SECONDS) {
            notice = TimerNotice.TIMEOUT
            phase = TimerPhase.WAITING
        }
        // 计时中断、超时后回到「等第一声」，但上一次的结果还留着：「已停止」照常显示它
        if (notice != null && phase == TimerPhase.WAITING && lastResultSeconds != null) phase = TimerPhase.STOPPED

        val elapsed = if (phase == TimerPhase.TIMING) (end - startIndex).toDouble() / sampleRateHz else lastResultSeconds
        val level = if (d.ready && d.framePeakMeanSquare > MIN_DISPLAY_POWER) powerDb(d.framePeakMeanSquare, MIN_DISPLAY_DB).toFloat() else null
        val ambient = if (d.ready) powerDb(d.ambientMeanSquare, MIN_DISPLAY_DB).toFloat() else null
        return TimerSnapshot(
            phase = if (phase == TimerPhase.STOPPED && lastResultSeconds == null) TimerPhase.WAITING else phase,
            elapsedSeconds = elapsed,
            completed = completed,
            notice = notice,
            noSignal = noSignal,
            levelDbfs = level,
            ambientDbfs = ambient,
            triggerDbfs = if (d.ready) powerDb(d.triggerMeanSquare, MIN_DISPLAY_DB).toFloat() else null,
            track = recorder.add(samples.size.toDouble() / sampleRateHz, if (level != null && ambient != null) level - ambient else null, timed),
        )
    }

    companion object {
        /** 最长计时 10 分钟，再长就当作没有第二声。 */
        const val MAX_SECONDS = 600.0

        private const val MIN_DISPLAY_DB = -120.0

        /** [MIN_DISPLAY_DB] 对应的均方。真实麦克风的底噪远在它之上，到不了这里的只有数字静音和滤波器的余响。 */
        private const val MIN_DISPLAY_POWER = 1e-12
    }
}
