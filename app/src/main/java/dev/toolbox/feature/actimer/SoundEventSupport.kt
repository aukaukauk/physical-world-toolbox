package dev.toolbox.feature.actimer

import dev.toolbox.feature.sound.Biquad
import dev.toolbox.feature.sound.SoundMath
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin

/*
 * 声音事件类工具（声学秒表、多普勒等）共用的纯计算：采样序号轴、数字静音、滤波器。
 * 放在声学秒表包里，别的包从这里 import。
 */

/** 采样序号轴为什么要从头起步：使用者（检测器、计时）要丢掉手里的状态。 */
enum class RestartReason {
    /** 第一帧。 */
    FIRST,

    /** 采样率变了（麦克风重新打开时退到了 44.1 kHz）。 */
    RATE_CHANGED,

    /** 两帧之间隔了太久：退到后台、麦克风重开。 */
    GAP,

    /** 帧没断，但时间戳显示中间丢了采样（处理太慢、系统缓冲溢出）。 */
    LOST_SAMPLES,
}

/**
 * 把麦克风的一帧帧采样排到一条连续的「采样序号」轴上。计时一律按采样序号除以采样率算：
 * 帧的时间戳是读到这一帧时的挂钟时间，抖动有几到几十毫秒，采样序号没有这个问题。
 *
 * 采样序号只有在采样真的连续时才可信，所以这里同时看时间戳，发现不连续就要求使用者从头起步（[restartReason]）：
 * - 重放的旧帧（时间戳不比上一帧新，例如共享流重新订阅时的 replay）：[advance] 返回 false，丢掉。
 * - 两帧隔了 [maxGapNanos] 以上：退到后台、麦克风重开。
 * - 丢了采样：每帧算「时间戳 − 采样序号对应的时间」（偏移）。读线程偶尔晚一点、再一口气读完，偏移只是暂时变大；
 *   真丢了采样，偏移会整体抬高一截、回不来。所以看最近 [lossWindowFrames] 帧偏移的 **最小值** 比基线高出
 *   [lossThresholdNanos] 才算丢了。基线跟着最小值往下走，往上每秒只放宽 1 ms（容许采样时钟和系统时钟有千分之一以内的偏差）。
 *
 * 有状态、不是线程安全的：同一时间只能在一个线程里调用。
 */
class SampleClock(
    private val maxGapNanos: Long = MAX_GAP_NANOS,
    private val lossThresholdNanos: Long = LOSS_THRESHOLD_NANOS,
    private val lossWindowFrames: Int = LOSS_WINDOW_FRAMES,
) {
    /** 当前采样率；还没有帧时为 0。 */
    var sampleRateHz: Int = 0
        private set

    /** 下一个采样的序号（= 已经收到的采样总数）。从头起步时不归零，只是使用者要丢掉旧状态。 */
    var position: Long = 0L
        private set

    /** 最近一次 [advance] 那一帧第一个采样的序号。 */
    var frameStart: Long = 0L
        private set

    /** 最近一次 [advance] 要求从头起步的原因；连续时为 null。 */
    var restartReason: RestartReason? = null
        private set

    /** 偏移已经偏高，但还不能区分读线程迟到和真正丢样。回到底线或确认中断后解除。 */
    var pendingLoss: Boolean = false
        private set

    private var lastTimestamp = NO_TIMESTAMP
    private var baseline = 0.0
    private val recent = DoubleArray(lossWindowFrames)
    private var recentCount = 0
    private var recentPos = 0

    /**
     * 收下一帧（[frameSamples] 个采样，读完时的时间戳 [timestampNanos]）。
     * 返回 false 表示这是重放的旧帧或空帧，丢掉；返回 true 时看 [frameStart]、[restartReason]。
     */
    fun advance(frameSamples: Int, sampleRate: Int, timestampNanos: Long): Boolean {
        if (frameSamples <= 0 || sampleRate <= 0) return false
        val last = lastTimestamp
        if (last != NO_TIMESTAMP && timestampNanos <= last) return false
        var reason: RestartReason? = when {
            last == NO_TIMESTAMP -> RestartReason.FIRST
            sampleRate != sampleRateHz -> RestartReason.RATE_CHANGED
            timestampNanos - last > maxGapNanos -> RestartReason.GAP
            else -> null
        }
        lastTimestamp = timestampNanos
        sampleRateHz = sampleRate
        frameStart = position
        position += frameSamples
        val offset = timestampNanos.toDouble() - position.toDouble() * 1e9 / sampleRate
        if (reason == null) {
            baseline = min(baseline + (timestampNanos - last) * BASELINE_LEAK, offset)
            push(offset)
            pendingLoss = offset - baseline > lossThresholdNanos
            if (pendingLoss && recentCount >= lossWindowFrames && recentMin() - baseline > lossThresholdNanos) {
                reason = RestartReason.LOST_SAMPLES
            }
        }
        if (reason != null) {
            // 丢了采样：之后的偏移都抬高了，基线取最近这些帧的下限；其余情况从这一帧重新算
            baseline = if (reason == RestartReason.LOST_SAMPLES) recentMin() else offset
            pendingLoss = false
            recentCount = 0
            recentPos = 0
            push(baseline)
        }
        restartReason = reason
        return true
    }

    /** 采样序号 → 秒（按当前采样率）。 */
    fun seconds(samples: Long): Double = if (sampleRateHz > 0) samples.toDouble() / sampleRateHz else 0.0

    private fun push(offset: Double) {
        recent[recentPos] = offset
        recentPos = (recentPos + 1) % recent.size
        if (recentCount < recent.size) recentCount++
    }

    private fun recentMin(): Double {
        var m = Double.POSITIVE_INFINITY
        for (i in 0 until recentCount) if (recent[i] < m) m = recent[i]
        return m
    }

    companion object {
        /** 两帧隔了这么久就当作断了（每帧 20 ms，系统缓冲约 200 ms）。和声级计一致。 */
        const val MAX_GAP_NANOS = 300_000_000L

        /** 偏移的下限抬高这么多就算丢了采样：一帧 20 ms，留出读线程抖动的余量。 */
        const val LOSS_THRESHOLD_NANOS = 12_000_000L

        /** 看最近多少帧的偏移最小值（约 0.5 s）。读线程短暂卡住再追上，这么多帧里总有一帧回到下限。 */
        const val LOSS_WINDOW_FRAMES = 25

        /** 基线每纳秒往上放宽多少：千分之一，容许采样时钟和系统时钟有 1000 ppm 以内的偏差。 */
        const val BASELINE_LEAK = 1e-3

        private const val NO_TIMESTAMP = Long.MIN_VALUE
    }
}

/**
 * 数字静音（全 0 或一串不变的数）持续了多久。模拟器没接主机麦克风、系统的麦克风开关关着、
 * 被别的 app 占着时就是这样：这时不给读数，页面说明「没有收到声音信号」。判断和声级计一样（[SoundMath.hasSignal]）。
 */
class SilenceWatch(private val holdSeconds: Double = HOLD_SECONDS) {
    private var silentSamples = 0L

    /** 数字静音已经持续了 [holdSeconds] 以上。 */
    var silent: Boolean = false
        private set

    /** 加入一帧，返回 [silent]。 */
    fun add(samples: FloatArray, sampleRate: Int): Boolean {
        if (samples.isEmpty() || sampleRate <= 0) return silent
        var sum = 0.0
        var sumOfSquares = 0.0
        for (s in samples) {
            val x = s.toDouble()
            sum += x
            sumOfSquares += x * x
        }
        val mean = sum / samples.size
        val variance = (sumOfSquares / samples.size - mean * mean).coerceAtLeast(0.0)
        silentSamples = if (SoundMath.hasSignal(variance)) 0L else silentSamples + samples.size
        silent = silentSamples >= holdSeconds * sampleRate
        return silent
    }

    fun reset() {
        silentSamples = 0L
        silent = false
    }

    companion object {
        /** 和声级计一样：静音 0.5 s 以上才提示，刚打开麦克风时开头几帧的全 0 不算。 */
        const val HOLD_SECONDS = 0.5
    }
}

/** 按 RBJ 的 Audio EQ Cookbook 设计二阶高通、低通，返回声级计里的 [Biquad]（双精度、转置直接 II 型）。 */
object AudioFilters {
    /** 两节级联成 4 阶巴特沃斯时，两节各自的 Q。 */
    const val BUTTERWORTH4_Q1 = 0.5411961
    const val BUTTERWORTH4_Q2 = 1.3065630

    /** 一节二阶巴特沃斯的 Q。 */
    const val BUTTERWORTH2_Q = 0.7071068

    fun highPass(cutoffHz: Double, sampleRateHz: Int, q: Double = BUTTERWORTH2_Q): Biquad {
        val w0 = 2 * PI * cutoffHz / sampleRateHz
        val c = cos(w0)
        val alpha = sin(w0) / (2 * q)
        val a0 = 1 + alpha
        return Biquad(
            b0 = (1 + c) / 2 / a0,
            b1 = -(1 + c) / a0,
            b2 = (1 + c) / 2 / a0,
            a1 = -2 * c / a0,
            a2 = (1 - alpha) / a0,
        )
    }

    fun lowPass(cutoffHz: Double, sampleRateHz: Int, q: Double = BUTTERWORTH2_Q): Biquad {
        val w0 = 2 * PI * cutoffHz / sampleRateHz
        val c = cos(w0)
        val alpha = sin(w0) / (2 * q)
        val a0 = 1 + alpha
        return Biquad(
            b0 = (1 - c) / 2 / a0,
            b1 = (1 - c) / a0,
            b2 = (1 - c) / 2 / a0,
            a1 = -2 * c / a0,
            a2 = (1 - alpha) / a0,
        )
    }

    /** 4 阶巴特沃斯高通（两节）。 */
    fun highPass4(cutoffHz: Double, sampleRateHz: Int): List<Biquad> = listOf(
        highPass(cutoffHz, sampleRateHz, BUTTERWORTH4_Q1),
        highPass(cutoffHz, sampleRateHz, BUTTERWORTH4_Q2),
    )

    /** 4 阶巴特沃斯低通（两节）。 */
    fun lowPass4(cutoffHz: Double, sampleRateHz: Int): List<Biquad> = listOf(
        lowPass(cutoffHz, sampleRateHz, BUTTERWORTH4_Q1),
        lowPass(cutoffHz, sampleRateHz, BUTTERWORTH4_Q2),
    )
}

/**
 * 环境噪声电平（dB）的跟踪，按块喂：往下跟得快（每块走差值的 [fall]），往上每块最多 [riseDbPerBlock]
 * （一声响动只有几十毫秒到一两秒，抬不动它；持续变吵了，几秒内跟上）。
 *
 * - **数字静音的块不算**（低于 [silentDb]，一般是整块全 0）：麦克风刚打开时常先送来一段 0，丢数据时也会补 0。
 *   拿它当环境声，起点就是 −140 dB 这种不存在的电平，往上又走得慢，触发线会在好几秒里低于真实的底噪，底噪本身就会触发。
 * - **起步取中位数**：头 [warmupBlocks] 个有声的块不走「往上慢」，取它们的中位数，起点不受某一块的影响。
 *
 * 纯 Kotlin，声音事件类工具（经 [ClapDetector]）共用。
 */
class AmbientTracker(
    private val fall: Double,
    private val riseDbPerBlock: Double,
    private val warmupBlocks: Int,
    private val silentDb: Double = SILENT_DB,
) {
    private val warmup = DoubleArray(maxOf(1, warmupBlocks))

    /** 收到的有声的块数。 */
    var blocks: Int = 0
        private set

    /** 现在的环境电平（dB）；还没收到有声的块时为 NaN。 */
    var db: Double = Double.NaN
        private set

    /** 这一块的电平（dB）。返回这块算不算数（不是数字静音）。 */
    fun add(blockDb: Double): Boolean {
        if (blockDb.isNaN() || blockDb <= silentDb) return false
        if (blocks < warmup.size) {
            warmup[blocks] = blockDb
            blocks++
            val sorted = warmup.copyOf(blocks).also { it.sort() }
            db = if (blocks % 2 == 1) sorted[blocks / 2] else (sorted[blocks / 2 - 1] + sorted[blocks / 2]) / 2
            return true
        }
        blocks++
        val a = db
        db = if (blockDb < a) a + (blockDb - a) * fall else a + min(blockDb - a, riseDbPerBlock)
        return true
    }

    fun reset() {
        blocks = 0
        db = Double.NaN
    }

    companion object {
        /** 低于它的块算数字静音（16 位量化噪声一个最低位约 −100 dBFS，真实的麦克风底噪更高）。 */
        const val SILENT_DB = -130.0
    }
}

/** 均方 → dB（10·log10），非正数给 [floorDb]。 */
fun powerDb(meanSquare: Double, floorDb: Double = -150.0): Double =
    if (meanSquare > 0.0) (10.0 * log10(meanSquare)).coerceAtLeast(floorDb) else floorDb
