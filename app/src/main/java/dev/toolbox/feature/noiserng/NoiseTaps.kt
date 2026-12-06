package dev.toolbox.feature.noiserng

import dev.toolbox.core.catalog.DataSourceId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 噪声随机数读的五个数据源和各自的固定参数（取值的来由见 [NoiseParams]）。
 *
 * @property lanes 通道数：麦克风 1 条，三轴传感器每轴 1 条，气压计 1 条。每条通道各有一份健康检测。
 * @property firstLaneTag 第一条通道的编号（1–11，各源不重叠）。进熵池的字节是 `(编号 << 4) | 符号`。
 * @property bitsPerSymbol 每个符号几位：麦克风取样本最低 2 位，传感器取计数的最低 1 位。
 * @property windowSize 攒满这么多个符号做一次估计和判定（传感器三轴的符号按到达顺序交错放在同一个窗口里）。
 * @property designMilli 健康检测门限按的每符号熵（千分之一位）；估计低于它的窗口判「熵不够」。
 * @property capMilli 每符号最多计入多少（千分之一位）；0 表示只观察、不计入。
 */
enum class NoiseSource(
    val dataSource: DataSourceId,
    val lanes: Int,
    val firstLaneTag: Int,
    val bitsPerSymbol: Int,
    val windowSize: Int,
    val designMilli: Int,
    val capMilli: Int,
) {
    MIC(DataSourceId.MICROPHONE, 1, 1, 2, 4096, 500, 1000),
    ACCELEROMETER(DataSourceId.ACCELEROMETER, 3, 2, 1, 1024, 250, 500),
    GYROSCOPE(DataSourceId.GYROSCOPE, 3, 5, 1, 1024, 250, 500),
    MAGNETOMETER(DataSourceId.MAGNETIC_FIELD, 3, 8, 1, 1024, 250, 500),

    /** 频率低、普遍做 IIR 滤波，相邻读数强相关：只显示它的估计，不计入。 */
    BAROMETER(DataSourceId.PRESSURE, 1, 11, 1, 1024, 250, 0),
    ;

    /** 它的熵会不会计入熵池。 */
    val counts: Boolean get() = capMilli > 0

    /** 健康检测用的窗口：二值符号 1024，非二值 512（SP 800-90B §4.4.2）。 */
    val aptWindow: Int get() = if (bitsPerSymbol == 1) NoiseParams.APT_WINDOW_BINARY else NoiseParams.APT_WINDOW_NON_BINARY
}

/**
 * 处理链上的常量。门限、估计、压缩的精确值有单元测试锁着，改这里要同时改测试。
 */
object NoiseParams {
    /** 麦克风每隔几个样本取一个（48 kHz → 每秒 12000 个，低于 16 kHz）。 */
    const val MIC_STRIDE = 4

    /** 麦克风帧的样本是 `int16 / 32768f`。 */
    const val MIC_SCALE = 32768f

    /** |样本| 到这个值当作削波，跳过不出符号。 */
    const val MIC_CLIP = 32767

    /** 削波比例按多少个取到的位置算一次。 */
    const val MIC_CLIP_WINDOW = 4096

    /** 每个传感器先收这么多条读数识别量化步长。 */
    const val STEP_TRAINING = 256

    /** 离最近的整数格这么近（以步长计）算落在格子上。 */
    const val ON_GRID_TOLERANCE = 0.05

    /** 至少这么多比例的读数落在格子上才算等间距。 */
    const val ON_GRID_FRACTION = 0.9

    /** 系统报的分辨率不超过最小差的几倍时才信它。 */
    const val RESOLUTION_MAX_STEPS = 4.0

    /** 相邻值的差在几个 float ulp 以内算同一个值。 */
    const val FLOAT_EPS_ULPS = 4

    /** 健康检测的误报率 α = 2^−30，按每条通道算。 */
    const val HEALTH_ALPHA_EXP = 30

    /** 适应比例检测的窗口（SP 800-90B §4.4.2）。 */
    const val APT_WINDOW_BINARY = 1024
    const val APT_WINDOW_NON_BINARY = 512

    /** 计入额取本窗口和此前最多几个计入窗口的估计里最小的。 */
    const val RECENT_WINDOWS = 4

    /** 熵估计置信上界用的 z 值（99%，SP 800-90B §6.3）。 */
    const val Z_ALPHA = 2.576

    /** 滞后预测看多远（SP 800-90B §6.3.8 的 D）。 */
    const val LAG_DEPTH = 128

    /** 熵池攒够这么多（千分之一位，即 512 位）出一块 256 位：输入熵是输出的两倍。 */
    const val POOL_CREDIT_MILLI = 512_000

    /** 一块输出的字节数（SHA-256）。 */
    const val BLOCK_BYTES = 32

    /** 输出缓冲：64 块，16384 位。 */
    const val BUFFER_BYTES = 2048

    /** 「产出」速率按最近这么长时间算。 */
    const val RATE_WINDOW_NANOS = 5_000_000_000L

    /**
     * 计入中的源（按它自己输入的时间戳）连着这么久没出一个符号，就不再报「计入中」。
     * 正常时传感器每条读数都出符号，最慢的也远不到一秒一条。
     */
    const val STALL_NANOS = 3_000_000_000L

    /** 位图和统计看最近多少位。 */
    const val RING_BITS = 4096

    /** 位图画多少位（32 列 × 8 行）。 */
    const val MAP_BITS = 256

    /** 统计至少要这么多位。 */
    const val STATS_MIN_BITS = 1024

    /** 三个 z 值都小于它算「看不出偏差」。 */
    const val Z_LIMIT = 4.0

    /** 每出一次快照，「SecureRandom」那个视图追加多少字节。 */
    const val SECURE_BYTES_PER_SNAPSHOT = 32

    /** 结果历史最多留几条（只在内存里）。 */
    const val HISTORY_LIMIT = 50

    /** 整数范围 ±10 亿。 */
    const val INT_LIMIT = 1_000_000_000

    /** 整数输入框最多几个字符（负号加 10 位数字）。 */
    const val INT_MAX_CHARS = 11

    /** 名单最多几行。 */
    const val LIST_MAX = 200

    /** 骰子最多几颗。 */
    const val DICE_MAX = 6

    /** 运动传感器请求的采样间隔：200 Hz。 */
    const val SAMPLE_PERIOD_MICROS = 5_000
}

/**
 * 一帧麦克风采样 → 每 [NoiseParams.MIC_STRIDE] 个取 1 个、取最低 2 位。
 *
 * 共享麦克风源发的是 `int16 / 32768f`：除以 2 的幂，16 位整数放得进 float 的尾数，乘回来就是原来的整数。
 * 隔 4 个取 1 个是为了压掉抗混叠滤波（和原生 16 kHz 再上采样）带来的相邻样本相关；相位跨帧连续。
 * 只读 [tap] 传进来的数组，不改、不留引用（它在几个订阅者之间共享）。
 */
class MicTap {
    private var phase = 0
    private var seen = 0
    private var clipped = 0

    /** 最近一段（[NoiseParams.MIC_CLIP_WINDOW] 个取到的位置）里削波跳过的比例；还没攒满一段时为 null。 */
    var clipShare: Double? = null
        private set

    /** 对每个取到的样本调用 [sink]：符号（0..3）和样本的整数值（只给噪声大小的统计用，调用方不要存）。 */
    fun tap(samples: FloatArray, sink: (symbol: Int, count: Int) -> Unit) {
        for (x in samples) {
            if (phase == 0) {
                val s = toInt16(x)
                seen++
                if (s >= NoiseParams.MIC_CLIP || s <= -NoiseParams.MIC_CLIP) clipped++ else sink(symbolOf(s), s)
                if (seen == NoiseParams.MIC_CLIP_WINDOW) {
                    clipShare = clipped.toDouble() / seen
                    seen = 0
                    clipped = 0
                }
            }
            phase++
            if (phase == NoiseParams.MIC_STRIDE) phase = 0
        }
    }

    fun reset() {
        phase = 0
        seen = 0
        clipped = 0
        clipShare = null
    }

    companion object {
        /** 归一化样本还原成 int16。 */
        fun toInt16(sample: Float): Int = (sample * NoiseParams.MIC_SCALE).toInt()

        /** 最低 2 位；负数按补码（−1 → 3）。 */
        fun symbolOf(s: Int): Int = s and 3
    }
}

/** 一条传感器通道的量化步长识别结果。 */
sealed interface StepResult {
    /** 读数落在等间距的格子上：步长 [q]、原点 [x0]。 */
    data class OnGrid(val q: Double, val x0: Double) : StepResult

    /** 不在一套等间距格子上（校准后的磁力计常这样）；照样按 [q] 取计数，靠熵估计把关。 */
    data class OffGrid(val q: Double, val x0: Double) : StepResult

    /** 识别期间只有一个值：这条通道不出符号。 */
    data object Frozen : StepResult
}

/** 读数换成格子上的计数；[StepResult.Frozen] 为 null。 */
fun StepResult.count(x: Double): Long? = when (this) {
    is StepResult.OnGrid -> Math.round((x - x0) / q)
    is StepResult.OffGrid -> Math.round((x - x0) / q)
    StepResult.Frozen -> null
}

/**
 * 从数据里识别量化步长。系统报的 `resolution` 不一定是真实步长，所以先看数据：
 * 去重排序后最小的相邻差当步长（再用整个跨度除以格数校准），然后看读数里有多少落在这套格子上。
 */
object QuantStep {
    /**
     * @param values 一条通道的 [NoiseParams.STEP_TRAINING] 个读数。
     * @param resolution 系统报的分辨率；只在数据不在一套格子上、它又和最小差差不多时才用。
     */
    fun detect(values: DoubleArray, resolution: Float): StepResult {
        if (values.isEmpty()) return StepResult.Frozen
        val sorted = values.copyOf()
        sorted.sort()
        val first = sorted[0]
        // 比这还小的差当成 float 的舍入，不算两个值
        val eps = tolerance(max(abs(sorted.first()), abs(sorted.last())))
        var distinct = 1
        var minDiff = Double.POSITIVE_INFINITY
        var last = first
        for (i in 1 until sorted.size) {
            val d = sorted[i] - last
            if (d > eps) {
                distinct++
                minDiff = min(minDiff, d)
                last = sorted[i]
            }
        }
        sorted.fill(0.0)
        if (distinct == 1) return StepResult.Frozen
        // 最小差受 float 舍入影响（相对误差可到 1e-4 量级）；用整个跨度除以格数再算一次，误差小一两个数量级
        val span = last - first
        val q = span / Math.rint(span / minDiff)
        var near = 0
        for (x in values) {
            val r = (x - first) / q
            if (abs(r - Math.rint(r)) <= NoiseParams.ON_GRID_TOLERANCE) near++
        }
        if (near >= NoiseParams.ON_GRID_FRACTION * values.size) return StepResult.OnGrid(q, first)
        val r = resolution.toDouble()
        val step = if (r > 0 && r.isFinite() && r <= NoiseParams.RESOLUTION_MAX_STEPS * minDiff) r else minDiff
        return StepResult.OffGrid(step, first)
    }

    /** [a]、[b] 的差在 float 的舍入以内：和 [detect] 一样当成同一个值。 */
    fun same(a: Double, b: Double): Boolean = abs(a - b) <= tolerance(max(abs(a), abs(b)))

    private fun tolerance(maxAbs: Double): Double = NoiseParams.FLOAT_EPS_ULPS * Math.ulp(maxAbs.toFloat()).toDouble()
}

/**
 * 一个传感器的取位：先收 [NoiseParams.STEP_TRAINING] 条读数识别每轴的步长（这几条不出符号），
 * 之后每条读数每个在用的轴出 1 位：计数的奇偶。
 *
 * - 识别完以后，和上一条逐位相等的读数（同一次采样被系统重发、读数没变）整条丢掉，不出符号。
 * - 识别用的读数识别完就清零；之后只留上一条的位模式用来判重复，和「读数不变」的轴当时的值。
 * - 识别成「读数不变」的轴后来变了（手机被拿起来了）：整个传感器重新识别，不管别的轴在不在出位。
 *   不然这条轴一直不用，熵源行也一直说它读数不变。
 *
 * @param lanes 用前几个分量。
 */
class SensorTap(private val lanes: Int, private val resolution: Float) {
    private val training = Array(lanes) { DoubleArray(NoiseParams.STEP_TRAINING) }
    private var trained = 0
    private val last = IntArray(lanes)
    private var hasLast = false

    /**
     * 识别成「读数不变」的轴识别时的值，别的轴不用。取绝对值最大的那个：识别时这条轴的每个值离它都在
     * [QuantStep.same] 的容差以内，之后同样的值不会被当成「变了」。
     */
    private val frozenAt = DoubleArray(lanes)

    /** 每轴的识别结果；还在识别时为 null。 */
    var steps: List<StepResult>? = null
        private set

    /** 识别完、全部轴都不变。 */
    val frozen: Boolean get() = steps?.all { it == StepResult.Frozen } == true

    /** 对每个在用的轴调用 [sink]：通道（0 起）、这一位、计数（只给噪声大小的统计用，调用方不要存）。 */
    fun tap(values: FloatArray, sink: (lane: Int, bit: Int, count: Long) -> Unit) {
        val n = min(lanes, values.size)
        if (n == 0) return
        val repeated = hasLast && (0 until n).all { values[it].toRawBits() == last[it] }
        for (i in 0 until n) last[i] = values[i].toRawBits()
        hasLast = true
        // 「读数不变」的轴变了：重新识别，这一条算新一轮的第一条
        if (moved(values, n)) restartTraining()
        val s = steps
        if (s == null) {
            // 识别时重复的也收：一直不变的传感器这样才能识别成「读数不变」
            for (i in 0 until n) training[i][trained] = values[i].toDouble()
            trained++
            if (trained == NoiseParams.STEP_TRAINING) {
                val result = List(lanes) { QuantStep.detect(training[it], resolution) }
                for (i in 0 until lanes) {
                    frozenAt[i] = if (result[i] == StepResult.Frozen) training[i].maxBy { abs(it) } else 0.0
                }
                steps = result
                training.forEach { it.fill(0.0) }
            }
            return
        }
        if (repeated) return
        for (i in 0 until n) {
            val c = s[i].count(values[i].toDouble()) ?: continue
            sink(i, (c and 1L).toInt(), c)
        }
    }

    /** 有「读数不变」的轴离识别时的值超出了 float 的舍入。 */
    private fun moved(values: FloatArray, n: Int): Boolean {
        val s = steps ?: return false
        return (0 until n).any { s[it] == StepResult.Frozen && !QuantStep.same(values[it].toDouble(), frozenAt[it]) }
    }

    private fun restartTraining() {
        steps = null
        trained = 0
        frozenAt.fill(0.0)
    }

    fun reset() {
        restartTraining()
        training.forEach { it.fill(0.0) }
        last.fill(0)
        hasLast = false
    }
}
