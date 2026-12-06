package dev.toolbox.feature.noiserng

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 引擎眼里一个源的状态（权限、硬件、打不开这些由界面另外合并）。 */
enum class EngineSourceState {
    /** 刚开始、在识别步长，或者第一个窗口还没满。 */
    PREPARING,

    /** 上一个窗口计入了。 */
    COUNTING,

    /** 上一个窗口的估计低于检测按的熵。 */
    LOW_ENTROPY,

    /** 计入中健康检测失败，或上一个窗口里失败过。 */
    HEALTH_FAILED,

    /** 麦克风窗口里取到的样本全是 0。 */
    SILENT,

    /** 传感器所有轴的读数都不变；计入中的源好几秒没出一个符号时快照里也报这个。 */
    FROZEN,

    /** 只观察的源（气压计）窗口合格，但不计入。 */
    OBSERVING,
}

/** 送进引擎的一条输入。数组只在 [NoiseEngine.accept] 里读，不留引用。 */
sealed interface NoiseInput {
    class Mic(val samples: FloatArray, val timestampNanos: Long) : NoiseInput

    class Sensor(val source: NoiseSource, val values: FloatArray, val timestampNanos: Long) : NoiseInput
}

/**
 * 一个源此刻的样子（不可变）。
 *
 * @property running 自上次重新开始以来收到过数据。
 * @property estimateMilli 最近一个窗口的每符号估计（千分之一位）。
 * @property noise 最近一个窗口的噪声大小：相邻计数差的标准差 ÷ √2，单位是一个量化步长（麦克风是 LSB）。
 * @property creditedMilli 一共计入了多少（千分之一位，撤销的已减掉）。
 * @property clipShare 麦克风削波跳过的比例。
 * @property frozenLanes 读数不变、不出符号的轴数。
 */
class SourceSnapshot(
    val source: NoiseSource,
    val state: EngineSourceState,
    val running: Boolean,
    val estimateMilli: Int?,
    val noise: Double?,
    val creditedMilli: Long,
    val clipShare: Double?,
    val frozenLanes: Int,
)

/** 位图卡看哪一份位。 */
enum class BitViewKind { RAW, DEBIASED, SHA, SECURE }

/** 原始位、纠偏后看哪个源：选的那个不在运行时退回第一个在运行的。 */
internal fun viewSourceOf(wanted: NoiseSource?, running: List<NoiseSource>): NoiseSource? =
    wanted?.takeIf { it in running } ?: running.firstOrNull()

/**
 * 引擎的一次快照（不可变，数组都是副本）。
 *
 * @property blocks 一共压出了多少块（缓冲满了丢掉的也算）。
 * @property rateBitsPerSecond 最近 5 秒进了输出缓冲的位数折成每秒（缓冲满了丢掉的块不算，这时是 0）；
 *   重新开始以来还没压出过块时为 null。
 * @property symbols 一共取了多少个符号。
 * @property usedBits 抽取一共从缓冲取了多少位。
 * @property viewSources 正在运行的源：原始位、纠偏后可以选的。
 * @property bitView 拿快照时选的那一份位（见 [NoiseEngine.snapshot]）。
 */
class NoiseSnapshot(
    val sources: Map<NoiseSource, SourceSnapshot>,
    val availableBits: Int,
    val bufferFull: Boolean,
    val blocks: Long,
    val rateBitsPerSecond: Double?,
    val symbols: Long,
    val creditedMilli: Long,
    val usedBits: Long,
    val viewSources: List<NoiseSource>,
    val bitView: BitView,
) {
    companion object {
        /** 刚进页面、还没有任何数据时。 */
        fun initial(present: Set<NoiseSource>) = NoiseSnapshot(
            sources = present.associateWith {
                SourceSnapshot(it, EngineSourceState.PREPARING, false, null, null, 0, null, 0)
            },
            availableBits = 0,
            bufferFull = false,
            blocks = 0,
            rateBitsPerSecond = null,
            symbols = 0,
            creditedMilli = 0,
            usedBits = 0,
            viewSources = emptyList(),
            bitView = BitView.EMPTY,
        )
    }
}

/**
 * 抽取的状态。
 *
 * @property history 最新的在前，最多 [NoiseParams.HISTORY_LIMIT] 条，只在内存里。
 * @property pending 正在等位的那次抽取。
 * @property shortfall 等位时还差多少位。
 */
class DrawState(val history: List<DrawResult>, val pending: DrawRequest?, val shortfall: Int) {
    companion object {
        val EMPTY = DrawState(emptyList(), null, 0)
    }
}

/** 各源的健康检测门限：按 [NoiseSource.designMilli] 和 α = 2^−30 算一次。 */
private object Cutoffs {
    private val rct = NoiseSource.entries.map { HealthCutoffs.rct(it.designMilli, NoiseParams.HEALTH_ALPHA_EXP) }
    private val apt = NoiseSource.entries.map { HealthCutoffs.apt(it.aptWindow, it.designMilli, NoiseParams.HEALTH_ALPHA_EXP) }

    fun rct(source: NoiseSource) = rct[source.ordinal]

    fun apt(source: NoiseSource) = apt[source.ordinal]
}

/**
 * 一个源的流水线：取位 → 每条通道的健康检测 → 窗口 → 估计和判定。计入的窗口交给 [onCounted]；
 * 计入中检测失败时调 [onRevoke] 撤掉这个源在池子里还没出块的计入额（返回撤了多少）。
 *
 * 窗口缓冲里只有 1–2 位的符号，判定完就清零。
 */
internal class SourcePipeline(
    val source: NoiseSource,
    resolution: Float,
    private val onCounted: (symbols: ByteArray, lanes: ByteArray, size: Int, creditMilli: Int) -> Unit,
    private val onRevoke: () -> Long,
) {
    private val micTap = if (source == NoiseSource.MIC) MicTap() else null
    private val sensorTap = if (source == NoiseSource.MIC) null else SensorTap(source.lanes, resolution)
    private val rct = Array(source.lanes) { RepetitionCountTest(Cutoffs.rct(source)) }
    private val apt = Array(source.lanes) { AdaptiveProportionTest(source.aptWindow, Cutoffs.apt(source)) }
    private val symbols = ByteArray(source.windowSize)
    private val lanes = ByteArray(source.windowSize)
    private var size = 0
    private var failedInWindow = false
    private var nonZero = false

    /** 此前最多 3 个计入窗口的估计。 */
    private val recent = IntArray(NoiseParams.RECENT_WINDOWS - 1)
    private var recentCount = 0

    // 噪声大小：每条通道相邻两次计数的差，按窗口累加
    private val lastCount = LongArray(source.lanes)
    private val hasLast = BooleanArray(source.lanes)
    private var diffCount = 0
    private var diffSum = 0.0
    private var diffSquares = 0.0

    private val vonNeumann = Array(source.lanes) { VonNeumann() }
    val raw = BitRing()
    val debiased = BitRing()

    var state = EngineSourceState.PREPARING
        private set
    var running = false
        private set
    private var estimateMilli: Int? = null
    private var noise: Double? = null
    var creditedMilli = 0L
        private set
    var symbolCount = 0L
        private set

    /** 重新开始以来重复计数检测、适应比例检测各失败了几次（不管当时在不在计入）。 */
    var rctFailures = 0L
        private set
    var aptFailures = 0L
        private set

    private var since = Long.MIN_VALUE
    private var lastTimestamp = Long.MIN_VALUE

    /** 上一次出符号（或者还在识别步长）时那条输入的时间戳。 */
    private var lastSymbolNanos = Long.MIN_VALUE

    /** 早于 [sinceNanos] 的、时间戳不比上一条新的输入都丢掉；重放的旧帧、同一帧发两次都不会算两次。 */
    private fun fresh(timestampNanos: Long): Boolean {
        if (timestampNanos < since || timestampNanos <= lastTimestamp) return false
        lastTimestamp = timestampNanos
        running = true
        return true
    }

    fun acceptMic(samples: FloatArray, timestampNanos: Long) {
        val tap = micTap ?: return
        if (!fresh(timestampNanos)) return
        tap.tap(samples) { symbol, count -> onSymbol(0, symbol, count.toLong()) }
    }

    fun acceptSensor(values: FloatArray, timestampNanos: Long) {
        val tap = sensorTap ?: return
        if (!fresh(timestampNanos)) return
        tap.tap(values) { lane, bit, count -> onSymbol(lane, bit, count) }
        if (tap.steps == null) {
            // 重新识别后原点可能变了：识别前后两次计数的差不是噪声
            hasLast.fill(false)
            // 识别步长时本来就不出符号，不算停住
            lastSymbolNanos = timestampNanos
        }
        if (tap.frozen) {
            state = EngineSourceState.FROZEN
        } else if (state == EngineSourceState.FROZEN) {
            state = EngineSourceState.PREPARING
        }
    }

    private fun onSymbol(lane: Int, symbol: Int, count: Long) {
        symbolCount++
        lastSymbolNanos = lastTimestamp
        val bit = symbol and 1
        raw.add(bit)
        vonNeumann[lane].add(bit)?.let(debiased::add)
        if (hasLast[lane]) {
            val d = (count - lastCount[lane]).toDouble()
            diffCount++
            diffSum += d
            diffSquares += d * d
        }
        lastCount[lane] = count
        hasLast[lane] = true
        if (count != 0L) nonZero = true
        // 两种检测对每个符号都跑，包括最后会判「熵不够」的窗口
        val rctFailed = rct[lane].add(symbol)
        val aptFailed = apt[lane].add(symbol)
        if (rctFailed) rctFailures++
        if (aptFailed) aptFailures++
        if (rctFailed || aptFailed) {
            failedInWindow = true
            if (state == EngineSourceState.COUNTING) {
                creditedMilli -= onRevoke()
                state = EngineSourceState.HEALTH_FAILED
                recentCount = 0
            }
        }
        symbols[size] = symbol.toByte()
        lanes[size] = lane.toByte()
        size++
        if (size == symbols.size) closeWindow()
    }

    /** 窗口满了：先看静音，再看估计，再看检测；都过了才计入。 */
    private fun closeWindow() {
        noise = if (diffCount >= 2) {
            val variance = (diffSquares - diffSum * diffSum / diffCount) / (diffCount - 1)
            sqrt(max(0.0, variance) / 2)
        } else {
            null
        }
        if (micTap != null && !nonZero) {
            state = EngineSourceState.SILENT
            estimateMilli = 0
            recentCount = 0
        } else {
            val h = EntropyEstimate.minEntropyMilli(symbols, size, source.bitsPerSymbol)
            estimateMilli = h
            when {
                h < source.designMilli -> {
                    state = EngineSourceState.LOW_ENTROPY
                    recentCount = 0
                }
                failedInWindow -> {
                    state = EngineSourceState.HEALTH_FAILED
                    recentCount = 0
                }
                !source.counts -> state = EngineSourceState.OBSERVING
                else -> {
                    var credit = min(source.capMilli, h)
                    for (i in 0 until recentCount) credit = min(credit, recent[i])
                    onCounted(symbols, lanes, size, credit)
                    creditedMilli += credit.toLong() * size
                    pushRecent(h)
                    state = EngineSourceState.COUNTING
                }
            }
        }
        clearWindow()
    }

    private fun pushRecent(h: Int) {
        if (recentCount < recent.size) {
            recent[recentCount++] = h
        } else {
            for (i in 1 until recent.size) recent[i - 1] = recent[i]
            recent[recent.size - 1] = h
        }
    }

    private fun clearWindow() {
        symbols.fill(0)
        lanes.fill(0)
        size = 0
        failedInWindow = false
        nonZero = false
        diffCount = 0
        diffSum = 0.0
        diffSquares = 0.0
    }

    /** 重新开始：窗口、检测、步长识别、相位都重来；已计入的数、位环保留。 */
    fun restart(sinceNanos: Long) {
        since = sinceNanos
        lastTimestamp = Long.MIN_VALUE
        lastSymbolNanos = Long.MIN_VALUE
        running = false
        state = EngineSourceState.PREPARING
        estimateMilli = null
        noise = null
        recentCount = 0
        rctFailures = 0
        aptFailures = 0
        micTap?.reset()
        sensorTap?.reset()
        rct.forEach { it.reset() }
        apt.forEach { it.reset() }
        vonNeumann.forEach { it.reset() }
        lastCount.fill(0)
        hasLast.fill(false)
        clearWindow()
    }

    /**
     * 上一个窗口计入了，可之后 [NoiseParams.STALL_NANOS] 里一个符号也没出：传感器的读数一直和上一条逐位相同
     * （当成重发整条丢掉），或者麦克风取到的样本全削波。窗口攒不满，[state] 会一直停在「计入中」。
     * 只比本源自己输入的时间戳；计入中说明重新开始以后出过符号，两个时间戳都是这以后的，不会溢出。
     */
    private val stalled: Boolean
        get() = state == EngineSourceState.COUNTING && lastTimestamp - lastSymbolNanos >= NoiseParams.STALL_NANOS

    /** 停住了就报「读数不变」，[state] 本身不改：来了新符号马上又是「计入中」。 */
    fun snapshot() = SourceSnapshot(
        source = source,
        state = if (stalled) EngineSourceState.FROZEN else state,
        running = running,
        estimateMilli = estimateMilli,
        noise = noise,
        creditedMilli = creditedMilli,
        clipShare = micTap?.clipShare,
        frozenLanes = sensorTap?.steps?.count { it == StepResult.Frozen } ?: 0,
    )

    fun wipe() {
        restart(Long.MIN_VALUE)
        raw.clear()
        debiased.clear()
        creditedMilli = 0
        symbolCount = 0
    }
}

/**
 * 把所有输入串起来：各源的流水线 → 熵池 → SHA-256 → 输出缓冲 → 抽取。只吃数组和数字，不碰 Android。
 *
 * 不是线程安全的，也不挂起：页面把所有调用放在同一个单线程调度器上，天然串行。
 *
 * @param sources 本机有的源和各自系统报的分辨率（麦克风的不用）。
 * @param secureBytes 给「SecureRandom」对照视图取字节；只用在那个视图，不进任何输出。
 * @param onDraw 抽取的状态变了（出结果、开始等位、还差的位数变了、取消）。
 */
class NoiseEngine(
    sources: Map<NoiseSource, Float>,
    private val secureBytes: (ByteArray) -> Unit,
    private val onDraw: (DrawState) -> Unit = {},
) {
    private val pool = EntropyPool()
    private val buffer = BitBuffer()
    private val pipelines: Map<NoiseSource, SourcePipeline> = NoiseSource.entries
        .filter { it in sources }
        .associateWith { s ->
            SourcePipeline(
                source = s,
                resolution = sources.getValue(s),
                onCounted = { symbols, lanes, size, credit -> absorb(s, symbols, lanes, size, credit) },
                onRevoke = { pool.revoke(s) },
            )
        }

    /** 当前输入的时间戳：块进缓冲时记下来算速率。 */
    private var now = 0L
    private var restartedAt = Long.MIN_VALUE
    private var blocks = 0L

    /** 重新开始以来压出过块（进没进缓冲都算）：之前速率是 null，之后缓冲满着就是 0。 */
    private var produced = false

    /** 进了缓冲的块的时刻。 */
    private val blockTimes = LongArray(BLOCK_TIMES)
    private var blockTimeCount = 0
    private var blockTimeNext = 0
    private val sha = BitRing()
    private val secure = BitRing()
    private var usedBits = 0L

    private var pending: PendingDraw? = null
    private var history: List<DrawResult> = emptyList()
    private var drawCount = 0

    /** 抽取从这里取位：顺便记下一共用了多少。 */
    private val bits = object : BitSource {
        override val availableBits: Int get() = buffer.availableBits

        override fun take(bits: Int): Long? = buffer.take(bits)?.also { usedBits += bits }
    }

    /** 本机有的源。 */
    val present: Set<NoiseSource> get() = pipelines.keys

    /** 页面开始收数据时调用：各源从头识别、攒窗口；熵池、缓冲、历史保留。 */
    fun restart(sinceNanos: Long) {
        restartedAt = sinceNanos
        produced = false
        blockTimeCount = 0
        blockTimeNext = 0
        pipelines.values.forEach { it.restart(sinceNanos) }
    }

    /** 只让一个源重新开始（开关麦克风时）。 */
    fun resetSource(source: NoiseSource, sinceNanos: Long) {
        pipelines[source]?.restart(sinceNanos)
    }

    fun accept(input: NoiseInput) = when (input) {
        is NoiseInput.Mic -> acceptMic(input.samples, input.timestampNanos)
        is NoiseInput.Sensor -> acceptSensor(input.source, input.values, input.timestampNanos)
    }

    fun acceptMic(samples: FloatArray, timestampNanos: Long) {
        now = timestampNanos
        pipelines[NoiseSource.MIC]?.acceptMic(samples, timestampNanos)
    }

    fun acceptSensor(source: NoiseSource, values: FloatArray, timestampNanos: Long) {
        if (source == NoiseSource.MIC) return
        now = timestampNanos
        pipelines[source]?.acceptSensor(values, timestampNanos)
    }

    private fun absorb(source: NoiseSource, symbols: ByteArray, lanes: ByteArray, size: Int, creditMilli: Int) {
        for (i in 0 until size) {
            pool.absorb(((source.firstLaneTag + lanes[i]) shl 4) or symbols[i].toInt(), creditMilli, source)
            if (pool.ready) emitBlock()
        }
    }

    private fun emitBlock() {
        val digest = pool.finish()
        val out = NoiseBlocks.derive(NoiseBlocks.OUT, digest, blocks)
        val vis = NoiseBlocks.derive(NoiseBlocks.VIS, digest, blocks)
        digest.fill(0)
        blocks++
        produced = true
        // 缓冲满了丢掉的块照样算压出来的块，但不是产出：速率只数进了缓冲的
        if (buffer.offer(out)) {
            blockTimes[blockTimeNext] = now
            blockTimeNext = (blockTimeNext + 1) % blockTimes.size
            if (blockTimeCount < blockTimes.size) blockTimeCount++
        }
        sha.addBytes(vis)
        vis.fill(0)
        pending?.let { p ->
            if (p.advance(bits)) complete(p) else onDraw(drawState())
        }
    }

    /** 抽一次；已经有一次在等位时不接。 */
    fun draw(request: DrawRequest): Boolean {
        if (pending != null) return false
        val p = PendingDraw(request)
        if (p.advance(bits)) {
            complete(p)
        } else {
            pending = p
            onDraw(drawState())
        }
        return true
    }

    /** 取消等位：已经取出的位作废，不放回。 */
    fun cancelDraw() {
        val p = pending ?: return
        p.discard()
        pending = null
        onDraw(drawState())
    }

    private fun complete(p: PendingDraw) {
        drawCount++
        history = (listOf(p.result(drawCount)) + history).take(NoiseParams.HISTORY_LIMIT)
        pending = null
        onDraw(drawState())
    }

    fun drawState(): DrawState {
        val p = pending
        return DrawState(history, p?.request, p?.shortfall(buffer.availableBits) ?: 0)
    }

    /**
     * 给界面的快照。[nowNanos] 用来算最近 5 秒的速率。
     *
     * 位图卡一次只显示一份位，每份都要复制整个环、跑一遍统计，所以只算选中的那一份：[view]，
     * 原始位、纠偏后再按 [viewSource] 选源（见 [viewSourceOf]）。
     * 「SecureRandom」视图不管选没选都追加一些字节：切过去时环里已经有够统计的位。
     */
    fun snapshot(nowNanos: Long, view: BitViewKind = BitViewKind.RAW, viewSource: NoiseSource? = null): NoiseSnapshot {
        val extra = ByteArray(NoiseParams.SECURE_BYTES_PER_SNAPSHOT)
        secureBytes(extra)
        secure.addBytes(extra)
        extra.fill(0)
        val running = pipelines.values.filter { it.running }.map { it.source }
        val shown = viewSourceOf(viewSource, running)?.let(pipelines::getValue)
        val bitView = when (view) {
            BitViewKind.RAW -> shown?.raw?.view()
            BitViewKind.DEBIASED -> shown?.debiased?.view()
            BitViewKind.SHA -> sha.view()
            BitViewKind.SECURE -> secure.view()
        } ?: BitView.EMPTY
        return NoiseSnapshot(
            sources = pipelines.mapValues { it.value.snapshot() },
            availableBits = buffer.availableBits,
            bufferFull = buffer.full,
            blocks = blocks,
            rateBitsPerSecond = rate(nowNanos),
            symbols = pipelines.values.sumOf { it.symbolCount },
            creditedMilli = pipelines.values.sumOf { it.creditedMilli },
            usedBits = usedBits,
            viewSources = running,
            bitView = bitView,
        )
    }

    private fun rate(nowNanos: Long): Double? {
        if (!produced) return null
        val span = min(NoiseParams.RATE_WINDOW_NANOS, max(nowNanos - restartedAt, MIN_RATE_SPAN_NANOS))
        var n = 0
        for (i in 0 until blockTimeCount) if (blockTimes[i] > nowNanos - span) n++
        return n * BLOCK_BITS / (span / 1e9)
    }

    /** 熵池里 [source] 还没出块的计入额（测试用）。 */
    internal fun pendingMilli(source: NoiseSource): Long = pool.pendingOf(source)

    /** [source] 重新开始以来重复计数检测、适应比例检测各失败了几次（测试用）。 */
    internal fun healthFailures(source: NoiseSource): Pair<Long, Long> =
        pipelines.getValue(source).let { it.rctFailures to it.aptFailures }

    /** 离开时清零：缓冲、池子、窗口、位环、历史。 */
    fun wipe() {
        pending?.discard()
        pending = null
        history = emptyList()
        pool.wipe()
        buffer.wipe()
        sha.clear()
        secure.clear()
        blockTimes.fill(0)
        pipelines.values.forEach { it.wipe() }
    }

    private companion object {
        /** 速率按块进缓冲的时刻算；5 秒里最多进这么多块（麦克风满速约 23 块/秒）。 */
        const val BLOCK_TIMES = 256
        const val BLOCK_BITS = NoiseParams.BLOCK_BYTES * 8
        const val MIN_RATE_SPAN_NANOS = 1_000_000_000L
    }
}
