package dev.toolbox.feature.noiserng

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 送进引擎的一条输入。数组只在 [NoiseEngine.accept] 里读，不留引用。 */
sealed interface NoiseInput {
    class Mic(val samples: FloatArray, val timestampNanos: Long) : NoiseInput

    class Sensor(val source: NoiseSource, val values: FloatArray, val timestampNanos: Long) : NoiseInput

    /** [grid] 是 [CameraGrid.read] 取的一帧。 */
    class Camera(val grid: ByteArray, val timestampNanos: Long) : NoiseInput

    /** 只掺入的源的一条读数。 */
    class Extra(val source: NoiseSource, val values: IntArray) : NoiseInput

    /** 没有数据，只让引擎看一眼时间：传感器都停了的时候，抽取也能按时收尾。 */
    data object Tick : NoiseInput
}

/**
 * 引擎的一次快照（不可变）。
 *
 * @property running 收到过数据的源。
 */
class NoiseSnapshot(val present: Set<NoiseSource>, val running: Set<NoiseSource>)

/**
 * 引擎现在还要什么。各源的块都满了就什么也不要，外面照着把传感器、相机、麦克风停掉；抽走一次又全都要。
 *
 * @property sources 还要数据的源。
 * @property gathering 正在为一次抽取采集：全部源都要，还要按时送 [NoiseInput.Tick]。
 */
data class NoiseDemand(val sources: Set<NoiseSource>, val gathering: Boolean)

/**
 * 页面上每个源的几个噪声格：最近的 [NoiseParams.TRACE] 位，下标是 [NoiseSource.ordinal]，还没有数据的源是空数组。
 * 计入熵的源，画出来的符号不进随机数，看屏幕推不出结果。
 */
class NoiseTraces(val bits: List<BooleanArray>) {
    companion object {
        val EMPTY = NoiseTraces(NoiseSource.entries.map { BooleanArray(0) })
    }
}

/**
 * 抽取的状态。
 *
 * @property history 最新的在前，最多 [NoiseParams.HISTORY_LIMIT] 条，只在内存里。
 * @property pending 正在采集的那次抽取。
 */
class DrawState(val history: List<DrawResult>, val pending: DrawRequest?) {
    companion object {
        val EMPTY = DrawState(emptyList(), null)
    }
}

/** 各源的健康检测门限：按 [NoiseSource.designMilli] 和 α = 2^−30 算一次。 */
private object Cutoffs {
    private val rct = NoiseSource.counted.associateWith { HealthCutoffs.rct(it.designMilli, NoiseParams.HEALTH_ALPHA_EXP) }
    private val apt = NoiseSource.counted.associateWith {
        HealthCutoffs.apt(it.aptWindow, it.designMilli, NoiseParams.HEALTH_ALPHA_EXP)
    }

    fun rct(source: NoiseSource) = rct.getValue(source)

    fun apt(source: NoiseSource) = apt.getValue(source)
}

/** 采满的一块。[trusted] 是通过了检测、估出来的熵也够；不可信的块按全零算，内容不留。 */
internal class SealedBlock(val data: ByteArray, val trusted: Boolean)

/**
 * 一个源的流水线：取位 → 健康检测 → 攒成固定长度的块 → 采满时估计、判定。
 *
 * 第几块就是第几块：判定没通过的块照样占着自己的位置，不会偷偷换成后面更好的一块。
 * 换的话，对手从「换过没有」里能多知道一点，和证明的模型也对不上。
 */
internal class SourcePipeline(val source: NoiseSource, resolution: Float) {
    private val micTap = if (source == NoiseSource.MIC) MicTap() else null
    private val cameraTap = if (source == NoiseSource.CAMERA) CameraTap() else null
    private val sensorTap =
        if (source.counts && micTap == null && cameraTap == null) SensorTap(source.lanes, resolution) else null
    private val rct = if (source.counts) Array(source.lanes) { RepetitionCountTest(Cutoffs.rct(source)) } else emptyArray()
    private val apt =
        if (source.counts) Array(source.lanes) { AdaptiveProportionTest(source.aptWindow, Cutoffs.apt(source)) } else emptyArray()

    private val slots = BlockLayout.of(source)
    private val sealed = arrayOfNulls<SealedBlock>(slots.size)

    /** 正在攒的块，一个符号一个字节（估计要逐个看）；采满才压紧。 */
    private val block = ByteArray(source.blockSymbols)
    private var size = 0
    private var failedInBlock = false

    private val shown = BooleanArray(NoiseParams.TRACE)
    private var shownCount = 0

    /** 按过「生成」了：留给按下以后的那一块可以收了。 */
    private var pressed = false

    var running = false
        private set

    /** 重新开始以来取了多少个符号。 */
    var symbolCount = 0L
        private set

    private var since = Long.MIN_VALUE
    private var lastTimestamp = Long.MIN_VALUE

    /** 麦克风停过又打开时，这个时刻以前还等着它出声。 */
    private var warmUntil = Long.MIN_VALUE

    /** 下一块放哪儿；都满了，或者剩下的要等按下以后，为 null。每个符号都要看，变的时候（[findNext]）才算。 */
    private var next: BlockSlot? = findNext()

    private fun findNext() = slots.firstOrNull { sealed[it.index] == null && (pressed || !it.afterPress) }

    /** 还收得下：计入熵的有空着的块，只掺入的还没写满一圈。收不下时再来的数据，抽取也用不上。 */
    val wanting: Boolean get() = if (source.counts) next != null else size < block.size

    /** 还在攒、也攒得动：全部读数都不变的传感器不算。 */
    val filling: Boolean get() = running && source.counts && next != null && sensorTap?.frozen != true

    /** 有通过检测的块。 */
    val trusted: Boolean get() = sealed.any { it?.trusted == true }

    /** 早于 [since] 的、时间戳不比上一条新的输入都丢掉；重放的旧帧、同一帧发两次都不会算两次。 */
    private fun fresh(timestampNanos: Long): Boolean {
        if (timestampNanos < since || timestampNanos <= lastTimestamp) return false
        lastTimestamp = timestampNanos
        running = true
        return true
    }

    /** 离上一条这么久了，中间停过。 */
    private fun paused(timestampNanos: Long, gapNanos: Long) =
        lastTimestamp != Long.MIN_VALUE && timestampNanos - lastTimestamp > gapNanos

    /**
     * 停过又打开的麦克风，开头常有一小段是系统垫的零，还不是声音。这段算进去，重复检测一定不过，按下以后那一块就白采了，
     * 所以从第一个不是零的样本收起。一直是零的（系统关掉了麦克风）只等 [NoiseParams.MIC_WARM_NANOS]，之后照样判不过。
     */
    fun acceptMic(samples: FloatArray, timestampNanos: Long) {
        val tap = micTap ?: return
        val reopened = paused(timestampNanos, NoiseParams.MIC_PAUSE_NANOS)
        if (!fresh(timestampNanos)) return
        if (reopened) warmUntil = timestampNanos + NoiseParams.MIC_WARM_NANOS
        var from = 0
        if (timestampNanos < warmUntil) {
            from = samples.indexOfFirst { it != 0f }
            if (from < 0) return
        }
        warmUntil = Long.MIN_VALUE
        tap.tap(samples, from) { symbol, _ -> onSymbol(0, symbol) }
    }

    fun acceptCamera(grid: ByteArray, timestampNanos: Long) {
        val tap = cameraTap ?: return
        // 停过再开：手里那一帧是停之前的，画面也许已经换了，不拿它来减
        if (paused(timestampNanos, NoiseParams.CAMERA_PAUSE_NANOS)) tap.reset()
        if (fresh(timestampNanos)) tap.tap(grid) { onSymbol(0, it) }
    }

    fun acceptSensor(values: FloatArray, timestampNanos: Long) {
        val tap = sensorTap ?: return
        if (fresh(timestampNanos)) tap.tap(values) { lane, bit, _ -> onSymbol(lane, bit) }
    }

    /** 只掺入的源：一个字节。写满了折回来接着异或，不丢。 */
    fun mix(byte: Int) {
        if (source.counts) return
        running = true
        val i = (symbolCount++ % block.size).toInt()
        block[i] = (block[i].toInt() xor byte).toByte()
        size = minOf(size + 1, block.size)
        show(byte and 1 == 1)
    }

    private fun onSymbol(lane: Int, symbol: Int) {
        symbolCount++
        // 两种检测对每个符号都跑，块都攒满了也不停
        val rctFailed = rct[lane].add(symbol)
        val aptFailed = apt[lane].add(symbol)
        if (rctFailed || aptFailed) failedInBlock = true
        if (symbolCount % NoiseParams.SHOWN_EVERY == 0L) {
            show(symbol and 1 == 1)
            return
        }
        val slot = next ?: return
        block[size++] = symbol.toByte()
        if (size == block.size) seal(slot)
    }

    private fun seal(slot: BlockSlot) {
        val trusted = !failedInBlock &&
            EntropyEstimate.minEntropyMilli(block, size, source.bitsPerSymbol) >= source.designMilli
        sealed[slot.index] = SealedBlock(if (trusted) pack() else ByteArray(0), trusted)
        next = findNext()
        clearBlock()
    }

    /** 每个字节里靠前的符号放在高位。 */
    private fun pack(): ByteArray {
        val perByte = 8 / source.bitsPerSymbol
        return ByteArray(source.blockBytes) { n ->
            var v = 0
            for (k in 0 until perByte) v = (v shl source.bitsPerSymbol) or block[n * perByte + k].toInt()
            v.toByte()
        }
    }

    private fun clearBlock() {
        block.fill(0)
        size = 0
        failedInBlock = false
    }

    private fun show(bit: Boolean) {
        shown[shownCount++ % shown.size] = bit
    }

    val hasShown: Boolean get() = shownCount > 0

    fun shownBits(): BooleanArray = BooleanArray(minOf(shownCount, shown.size)) {
        shown[Math.floorMod(shownCount - minOf(shownCount, shown.size) + it, shown.size)]
    }

    /** 按下「生成」：最后一块从现在开始攒，之前攒了一半的不要了。 */
    fun press() {
        pressed = true
        next = findNext()
        if (next?.afterPress == true) clearBlock()
    }

    /** 按固定位置取走这一轮的块，然后开始下一轮。没采满、没通过的不给，按全零算。 */
    fun takeTo(out: MutableMap<BlockSlot, ByteArray>) {
        if (source.counts) {
            for (slot in slots) sealed[slot.index]?.let { if (it.trusted) out[slot] = it.data }
        } else if (size > 0) {
            out[slots.single()] = block.copyOf()
        }
        nextRound()
    }

    /** 下一轮从头攒：这一轮的数据不留。取位和健康检测接着跑，不用重新识别步长。 */
    fun nextRound() {
        sealed.fill(null)
        pressed = false
        next = findNext()
        clearBlock()
    }

    /** 重新开始：步长识别、检测、相位都重来，攒着的也清掉。 */
    fun restart(sinceNanos: Long) {
        since = sinceNanos
        lastTimestamp = Long.MIN_VALUE
        warmUntil = Long.MIN_VALUE
        running = false
        symbolCount = 0
        micTap?.reset()
        cameraTap?.reset()
        sensorTap?.reset()
        rct.forEach { it.reset() }
        apt.forEach { it.reset() }
        shown.fill(false)
        shownCount = 0
        nextRound()
    }
}

/**
 * 把所有输入串起来：各源的流水线各攒各的块 → 抽取时一起取走 → [Fusion] 算出密钥 → [NoiseDraws] 取余。
 * 只吃数组和数字，不碰 Android。
 *
 * 页面一打开就在攒，按下以后只要再采 [NoiseParams.MIN_GATHER_NANOS]。每次抽取把攒的全部取走，两次抽取不共用一个符号。
 * 攒满以后再来的数据用不上，[demand] 里就没有那个源了，等抽走一次再要；接着送也可以，只是白算。
 *
 * 不是线程安全的，也不挂起：页面把所有调用放在同一个单线程调度器上，天然串行。[demand]、[snapshots] 可以在别处收。
 *
 * @param sources 本机有的源和各自系统报的分辨率（只有运动传感器用）。
 * @param hash 公开种子的哈希，第一次抽取时才读。
 * @param secureBytes 系统安全随机数。
 * @param onDraw 抽取的状态变了（开始采集、出结果）。
 */
class NoiseEngine(
    sources: Map<NoiseSource, Float>,
    hash: () -> ToeplitzHash,
    private val secureBytes: (ByteArray) -> Unit,
    private val onDraw: (DrawState) -> Unit = {},
) {
    private class Gather(val request: DrawRequest, val startNanos: Long)

    private val hash by lazy(LazyThreadSafetyMode.NONE, hash)

    private val pipelines: Map<NoiseSource, SourcePipeline> = NoiseSource.entries
        .filter { it in sources }
        .associateWith { SourcePipeline(it, sources.getValue(it)) }

    /** 同 [pipelines]，每条读数都要从头看一遍的地方用。 */
    private val all = pipelines.values.toTypedArray()

    private var gather: Gather? = null
    private var history: List<DrawResult> = emptyList()
    private var drawCount = 0

    private val _demand = MutableStateFlow(NoiseDemand(pipelines.keys, gathering = false))

    /** 还要什么，变了才换一份。 */
    val demand: StateFlow<NoiseDemand> = _demand.asStateFlow()

    private val _snapshots = MutableStateFlow(NoiseSnapshot(pipelines.keys, emptySet()))

    /** 给界面的快照，收到过数据的源变了才换一份。 */
    val snapshots: StateFlow<NoiseSnapshot> = _snapshots.asStateFlow()

    /** 上次公布的 [demand] 和 [snapshots] 里有哪些源，一个源一位。 */
    private var wantedBits = 0
    private var runningBits = 0

    /** 每次调用的最后都来一次：和上次公布的不一样才换。 */
    private fun publish() {
        val gathering = gather != null
        var wanted = 0
        var running = 0
        for (p in all) {
            val bit = 1 shl p.source.ordinal
            if (gathering || p.wanting) wanted = wanted or bit
            if (p.running) running = running or bit
        }
        if (wanted != wantedBits || gathering != _demand.value.gathering) {
            wantedBits = wanted
            _demand.value = NoiseDemand(sourcesIn(wanted), gathering)
        }
        if (running != runningBits) {
            runningBits = running
            _snapshots.value = NoiseSnapshot(pipelines.keys, sourcesIn(running))
        }
    }

    private fun sourcesIn(bits: Int): Set<NoiseSource> = pipelines.keys.filterTo(LinkedHashSet()) { bits and (1 shl it.ordinal) != 0 }

    /** 页面开始收数据时调用：各源从头来；历史和没做完的抽取保留（抽取重新计时）。 */
    fun restart(nowNanos: Long) {
        pipelines.values.forEach { it.restart(nowNanos) }
        gather = gather?.let {
            pipelines.values.forEach(SourcePipeline::press)
            Gather(it.request, nowNanos)
        }
        publish()
    }

    /** 只让一个源重新开始（开关相机、麦克风时）。 */
    fun resetSource(source: NoiseSource, sinceNanos: Long) {
        val pipeline = pipelines[source] ?: return
        pipeline.restart(sinceNanos)
        if (gather != null) pipeline.press()
        publish()
    }

    /** 收一条输入。[nowNanos] 是它到达的时刻：低 8 位掺进「时钟」，也用来给抽取计时。 */
    fun accept(input: NoiseInput, nowNanos: Long) {
        when (input) {
            is NoiseInput.Mic -> pipelines[NoiseSource.MIC]?.acceptMic(input.samples, input.timestampNanos)
            is NoiseInput.Camera -> pipelines[NoiseSource.CAMERA]?.acceptCamera(input.grid, input.timestampNanos)
            is NoiseInput.Sensor -> pipelines[input.source]?.acceptSensor(input.values, input.timestampNanos)
            is NoiseInput.Extra -> pipelines[input.source]?.let { p ->
                for (v in input.values) for (shift in 24 downTo 0 step 8) p.mix((v ushr shift) and 0xFF)
            }
            NoiseInput.Tick -> Unit
        }
        if (input != NoiseInput.Tick) pipelines[NoiseSource.CLOCK]?.mix((nowNanos and 0xFF).toInt())
        step(nowNanos)
        publish()
    }

    /** 抽一次；已经有一次在采集时不接。 */
    fun draw(request: DrawRequest, nowNanos: Long): Boolean {
        if (gather != null) return false
        gather = Gather(request, nowNanos)
        pipelines.values.forEach(SourcePipeline::press)
        onDraw(drawState())
        publish()
        return true
    }

    private val trustedSources: Set<NoiseSource> get() = pipelines.filterValues { it.trusted }.keys

    private fun step(nowNanos: Long) {
        val filling = all.any { it.filling }
        val enough = all.count { it.trusted } >= NoiseParams.TRUSTED_SOURCES
        val g = gather
        if (g == null) {
            // 这一轮攒完了，可信的源还是不够：整轮作废重来，不拣着留
            if (!filling && !enough && all.any { it.running && it.source.counts }) {
                for (p in all) if (p.source.counts) p.nextRound()
            }
            return
        }
        val elapsed = nowNanos - g.startNanos
        val done = when {
            elapsed < NoiseParams.MIN_GATHER_NANOS -> false
            elapsed >= NoiseParams.MAX_GATHER_NANOS -> true
            enough -> elapsed >= NoiseParams.SOFT_GATHER_NANOS || all.none { it.source.fast && it.filling }
            else -> !filling
        }
        if (done) complete(g)
    }

    private fun complete(g: Gather) {
        val trusted = trustedSources
        val blocks = LinkedHashMap<BlockSlot, ByteArray>()
        pipelines.values.forEach { it.takeTo(blocks) }
        val trace = Fusion.run(hash, blocks, secureBytes)
        blocks.values.forEach { it.fill(0) }
        drawCount++
        val result = DrawResult(
            number = drawCount,
            request = g.request,
            values = NoiseDraws.decode(g.request, trace.key.toBigInteger()),
            trusted = trusted,
            mixed = blocks.keys.mapTo(LinkedHashSet()) { it.source },
            trace = if (g.request.mode.secret) trace.standIn(::freshBits) else trace,
        )
        history = (listOf(result) + history).take(NoiseParams.HISTORY_LIMIT)
        gather = null
        onDraw(drawState())
    }

    private fun freshBits(): Bits256 {
        val bytes = ByteArray(Bits256.BYTES)
        secureBytes(bytes)
        return Bits256.of(bytes).also { bytes.fill(0) }
    }

    fun drawState(): DrawState = DrawState(history, gather?.request)

    /** 页面上的噪声格。 */
    fun traces() = NoiseTraces(NoiseSource.entries.map { pipelines[it]?.shownBits() ?: BooleanArray(0) })

    /** 有几个源已经有位可以画了。 */
    val shownSources: Int get() = all.count { it.hasShown }

    /** [source] 重新开始以来取了多少个符号（测试用）。 */
    internal fun symbols(source: NoiseSource): Long = pipelines.getValue(source).symbolCount

    /** 现在有可信块的源（测试用）。 */
    internal fun trustedNow(): Set<NoiseSource> = trustedSources

    /** 离开时清零：各源攒着的块、历史。 */
    fun wipe() {
        gather = null
        history = emptyList()
        pipelines.values.forEach { it.restart(Long.MIN_VALUE) }
        publish()
    }
}
