package dev.toolbox.feature.actimer

/** 声学秒表现在在哪一步。 */
enum class TimerPhase {
    /** 刚开始监听：先听 0.3 s 环境声，不触发。 */
    CALIBRATING,

    /** 等第一声。 */
    WAITING,

    /** 第一声已经响过，正在计时，等第二声。 */
    TIMING,

    /** 两声都响过，结果出来了；再响一声开始下一次。 */
    STOPPED,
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
 * @property completedSeconds 这一帧里刚完成的一次计时；没有为 null。ViewModel 把它加进历史。
 * @property levelDbfs 这一帧里 1 ms 均方的最大值（dBFS，高通之后），电平条用；还没听够环境声时为 null。
 *   整帧是数字静音（麦克风被系统关掉、模拟器没接麦克风）时也为 null：那不是一个很低的电平，是没有信号。
 * @property ambientDbfs 环境声（dBFS）；还没听够时为 null。
 * @property triggerDbfs 触发线（dBFS）；还没听够时为 null。
 */
data class TimerSnapshot(
    val phase: TimerPhase,
    val elapsedSeconds: Double?,
    val completedSeconds: Double? = null,
    val notice: TimerNotice? = null,
    val noSignal: Boolean = false,
    val levelDbfs: Float? = null,
    val ambientDbfs: Float? = null,
    val triggerDbfs: Float? = null,
    /** 同一帧确认了多次计时，除最后一条以外的结果，按发生先后排列。 */
    val earlierSeconds: List<Double> = emptyList(),
)

/**
 * 声学秒表：采样序号轴（[SampleClock]）+ 响声检测（[ClapDetector]）+ 两声计时。纯 Kotlin，单元测试直接喂合成的帧。
 *
 * 第一声的起点到第二声的起点，按采样数 / 采样率算，不用帧的时间戳（它的抖动有几十毫秒）。
 * 计时中采样不连续（退到后台又回来、丢了采样）时这次作废，回到等第一声。
 *
 * 有状态、不是线程安全的：同一时间只能在一个线程里调用 [process]。
 *
 * @param thresholdDb 每帧开始时读一次触发阈值（页面上可以随时改）。
 */
class AcousticTimerEngine(private val thresholdDb: () -> Double = { ClapDetector.DEFAULT_THRESHOLD_DB }) {
    private val clock = SampleClock()
    private val silence = SilenceWatch()
    private var detector: ClapDetector? = null

    private var phase = TimerPhase.CALIBRATING
    private var startIndex = 0L
    private var lastResultSeconds: Double? = null

    // 只有检测到可疑的采样时差才跨帧等待，确认连续前不能把结果写进历史。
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
        for (i in 0 until d.eventCount) {
            val onset = d.events[i]
            when (phase) {
                TimerPhase.WAITING, TimerPhase.STOPPED -> {
                    startIndex = onset
                    phase = TimerPhase.TIMING
                }
                TimerPhase.TIMING -> {
                    val seconds = (onset - startIndex).toDouble() / sampleRateHz
                    if (seconds > MAX_SECONDS) {
                        // 超时后的第一声属于下一轮，不能因为两者在同一帧里就把它算作上一轮的第二声。
                        notice = TimerNotice.TIMEOUT
                        startIndex = onset
                    } else {
                        pending.add(seconds)
                        phase = TimerPhase.STOPPED
                    }
                }
                TimerPhase.CALIBRATING -> Unit
            }
        }
        val completed = if (clock.pendingLoss || pending.isEmpty()) null else pending.removeAt(pending.lastIndex)
        val earlier = if (completed != null && pending.isNotEmpty()) pending.toList().also { pending.clear() } else emptyList()
        if (completed != null) lastResultSeconds = completed
        val end = clock.position
        if (phase == TimerPhase.TIMING && (end - startIndex - d.lookbackSamples).toDouble() / sampleRateHz > MAX_SECONDS) {
            notice = TimerNotice.TIMEOUT
            phase = TimerPhase.WAITING
        }
        // 计时中断、超时后回到「等第一声」，但上一次的结果还留着：「已停止」照常显示它
        if (notice != null && phase == TimerPhase.WAITING && lastResultSeconds != null) phase = TimerPhase.STOPPED

        val elapsed = if (phase == TimerPhase.TIMING) (end - startIndex).toDouble() / sampleRateHz else lastResultSeconds
        return TimerSnapshot(
            phase = if (phase == TimerPhase.STOPPED && lastResultSeconds == null) TimerPhase.WAITING else phase,
            earlierSeconds = earlier,
            elapsedSeconds = elapsed,
            completedSeconds = completed,
            notice = notice,
            noSignal = noSignal,
            levelDbfs = if (d.ready && d.framePeakMeanSquare > MIN_DISPLAY_POWER) {
                powerDb(d.framePeakMeanSquare, MIN_DISPLAY_DB).toFloat()
            } else {
                null
            },
            ambientDbfs = if (d.ready) powerDb(d.ambientMeanSquare, MIN_DISPLAY_DB).toFloat() else null,
            triggerDbfs = if (d.ready) powerDb(d.triggerMeanSquare, MIN_DISPLAY_DB).toFloat() else null,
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
