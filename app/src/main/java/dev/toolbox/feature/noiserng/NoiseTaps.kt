package dev.toolbox.feature.noiserng

import dev.toolbox.core.camera.PlaneView
import dev.toolbox.core.catalog.DataSourceId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 随机数页掺进去的全部数据源，顺序也是页面上的顺序（左边从上到下，再右边从上到下）。
 *
 * 前五个噪声大、采得快，每块测过熵，够了才算可信。后面的变化慢，一秒里给不了多少熵，只掺进去、不算数：
 * 对手要截获的东西多了几样，但不拿它们充数。
 *
 * @property dataSource 对应的数据源；相机、触摸、时钟不在数据层里，为 null。
 * @property lanes 通道数：三轴传感器每轴 1 条，每条通道各有一份健康检测。
 * @property bitsPerSymbol 每个符号几位：麦克风取样本最低 2 位，相机取前后两帧之差的最低 2 位，传感器取计数的最低 1 位。
 * @property blockSymbols 一块有多少个符号（三轴的符号按到达顺序交错）。
 * @property designMilli 每个符号至少要估出多少熵（千分之一位）块才可信，健康检测的门限也按它算；0 表示只掺入。
 * @property blocks 一次生成里最多用几块。
 * @property fast 不到半秒就采满一块：最后一块留给按下「生成」以后的数据。
 */
enum class NoiseSource(
    val dataSource: DataSourceId?,
    val lanes: Int,
    val bitsPerSymbol: Int,
    val blockSymbols: Int,
    val designMilli: Int,
    val blocks: Int,
    val fast: Boolean = false,
) {
    /** 两帧相减去掉画面内容，剩下光子散粒噪声和读出噪声。 */
    CAMERA(null, 1, 2, 8192, 100, 2, fast = true),
    MIC(DataSourceId.MICROPHONE, 1, 2, 4096, 500, 2, fast = true),
    ACCELEROMETER(DataSourceId.ACCELEROMETER, 3, 1, 2048, 250, 2),
    GYROSCOPE(DataSourceId.GYROSCOPE, 3, 1, 2048, 250, 2),
    MAGNETOMETER(DataSourceId.MAGNETIC_FIELD, 3, 1, 2048, 250, 2),
    BAROMETER(DataSourceId.PRESSURE),
    LIGHT(DataSourceId.LIGHT),
    PROXIMITY(DataSourceId.PROXIMITY),
    BATTERY(DataSourceId.BATTERY),
    WIFI(DataSourceId.WIFI),
    CELLULAR(DataSourceId.CELLULAR),

    /** 手指碰到方格的位置，还有按下按钮的时刻。 */
    TOUCH(null),

    /** 每条读数到达时系统时钟的零头：线程调度和中断的抖动。 */
    CLOCK(null),
    ;

    /** 只掺入的源：一个符号就是一个字节，写满了折回来接着异或。 */
    constructor(dataSource: DataSourceId?) : this(dataSource, 1, 8, NoiseParams.EXTRA_BLOCK_BYTES, 0, 1)

    /** 它的块能不能算可信。 */
    val counts: Boolean get() = designMilli > 0

    /** 一块占多少字节。 */
    val blockBytes: Int get() = blockSymbols * bitsPerSymbol / 8

    /** 健康检测用的窗口：二值符号 1024，非二值 512（SP 800-90B §4.4.2）。 */
    val aptWindow: Int get() = if (bitsPerSymbol == 1) NoiseParams.APT_WINDOW_BINARY else NoiseParams.APT_WINDOW_NON_BINARY

    companion object {
        val counted: List<NoiseSource> = entries.filter { it.counts }
    }
}

/**
 * 处理链上的常量。门限和估计的精确值有单元测试锁着，改这里要同时改测试。
 */
object NoiseParams {
    /** 麦克风每隔几个样本取一个（48 kHz → 每秒 12000 个，低于 16 kHz）。 */
    const val MIC_STRIDE = 4

    /** 麦克风帧的样本是 `int16 / 32768f`。 */
    const val MIC_SCALE = 32768f

    /** |样本| 到这个值当作削波，跳过不出符号。 */
    const val MIC_CLIP = 32767

    /** 麦克风每 20 ms 一帧，隔了这么久才来，当它关过又打开。只是来晚了也没关系：开头不是零，什么也不会丢。 */
    const val MIC_PAUSE_NANOS = 60_000_000L

    /** 重新打开以后，最多等这么久让它出声。 */
    const val MIC_WARM_NANOS = 300_000_000L

    /** 每个传感器先收这么多条读数识别量化步长。 */
    const val STEP_TRAINING = 128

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

    /** 熵估计置信上界用的 z 值（99%，SP 800-90B §6.3）。 */
    const val Z_ALPHA = 2.576

    /** 滞后预测看多远（SP 800-90B §6.3.8 的 D）。 */
    const val LAG_DEPTH = 128

    /** 每块可信数据至少要有多少熵（位）：证明的前提。各源的 `designMilli × blockSymbols` 都不低于它。 */
    const val BLOCK_ENTROPY_BITS = 512

    /** 至少几个不同的传感器有可信的块，结果才算有传感器这道保险：整个截获其中一个，还剩一个。 */
    const val TRUSTED_SOURCES = 2

    /** 按下以后至少采这么久，动画走得完，也给相机、麦克风采满一块新的。 */
    const val MIN_GATHER_NANOS = 900_000_000L

    /** 可信的源够了，就最多等到这个时候，不再等没采满的块。 */
    const val SOFT_GATHER_NANOS = 1_500_000_000L

    /** 不管够不够，到这个时候都出结果。 */
    const val MAX_GATHER_NANOS = 4_000_000_000L

    /** 只掺入的源一块多少字节。 */
    const val EXTRA_BLOCK_BYTES = 256

    /** 相机每帧取 64 × 64 个点。 */
    const val CAMERA_GRID = 64

    /** 相机隔了这么久才来下一帧，当它停过；帧率再低也不会隔这么久。 */
    const val CAMERA_PAUSE_NANOS = 500_000_000L

    /** 亮度到这两头就当作全黑、过曝，跳过。 */
    const val CAMERA_DARK = 2
    const val CAMERA_BRIGHT = 253

    /** 每个源给屏幕留最近多少位。 */
    const val TRACE = 16

    /** 计入熵的源每这么多个符号分出一个来画，分出来的不进随机数。 */
    const val SHOWN_EVERY = 16

    /** 结果历史最多留几条（只在内存里）。 */
    const val HISTORY_LIMIT = 50

    /** 整数范围 ±10 亿。 */
    const val INT_LIMIT = 1_000_000_000

    /** 一次最多抽几个整数。 */
    const val INT_COUNT_MAX = 10

    /** 一次抽几个整数时，全部可能不超过 2 的这么多次方：离 256 位留 64 位，取余的偏差仍然小到不用管。 */
    const val OUTCOME_BITS = 192

    /** 密码长度。最长的 24 个字符、70 种字符也只有 147 位。 */
    const val PASSWORD_MIN = 6
    const val PASSWORD_MAX = 24

    /** 运动传感器请求的采样间隔：400 Hz。清单里有高采样率权限；硬件没这么快就按它自己的最快。 */
    const val SAMPLE_PERIOD_MICROS = 2_500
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

    /**
     * 从第 [from] 个样本起，对每个取到的样本调用 [sink]：符号（0..3）和样本的整数值（只用来认出全静音，调用方不要存）；
     * 削波的样本跳过。
     */
    fun tap(samples: FloatArray, from: Int = 0, sink: (symbol: Int, count: Int) -> Unit) {
        for (i in from until samples.size) {
            if (phase == 0) {
                val s = toInt16(samples[i])
                if (s < NoiseParams.MIC_CLIP && s > -NoiseParams.MIC_CLIP) sink(symbolOf(s), s)
            }
            phase++
            if (phase == NoiseParams.MIC_STRIDE) phase = 0
        }
    }

    fun reset() {
        phase = 0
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
    var frozen = false
        private set

    /** 对每个在用的轴调用 [sink]：通道（0 起）、这一位、计数（这一位就是它的奇偶，调用方不要存）。 */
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
                frozen = result.all { it == StepResult.Frozen }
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
        frozen = false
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

/**
 * 相机取位。每两帧为一组，同一个点相减、取差的最低 2 位。
 *
 * 相减是为了把画面本身去掉：对手也许知道镜头对着什么，但知道不了每个像素这一刻多收了几个光子。各组不共用帧，
 * 不然相邻两个差里有同一帧的噪声，会前后相关。全黑和过曝的点读数贴在边上，跳过。
 */
class CameraTap {
    private val size = NoiseParams.CAMERA_GRID * NoiseParams.CAMERA_GRID
    private val held = ByteArray(size)
    private var holding = false

    /** [grid] 是 [CameraGrid.read] 取的一帧。对每个点调用 [sink]：符号（0..3）。 */
    fun tap(grid: ByteArray, sink: (symbol: Int) -> Unit) {
        require(grid.size == size) { "点数不对" }
        if (!holding) {
            grid.copyInto(held)
            holding = true
            return
        }
        for (i in 0 until size) {
            val a = held[i].toInt() and 0xFF
            val b = grid[i].toInt() and 0xFF
            if (a.usable() && b.usable()) sink((b - a) and 3)
        }
        reset()
    }

    private fun Int.usable() = this in NoiseParams.CAMERA_DARK..NoiseParams.CAMERA_BRIGHT

    fun reset() {
        held.fill(0)
        holding = false
    }
}

/** 从亮度平面上均匀取 64 × 64 个点。在相机的分析线程上调用；返回的是拷贝，不留相机的缓冲区。 */
object CameraGrid {
    fun read(y: PlaneView): ByteArray {
        val n = NoiseParams.CAMERA_GRID
        val out = ByteArray(n * n)
        for (row in 0 until n) {
            val py = (row * 2 + 1) * y.height / (n * 2)
            for (col in 0 until n) out[row * n + col] = y.at((col * 2 + 1) * y.width / (n * 2), py).toByte()
        }
        return out
    }
}
