package dev.toolbox.feature.dualfreq

import kotlin.math.abs
import kotlin.math.sqrt

/** 一颗卫星此刻的方向（来自卫星状态）：仰角、方位角，度。 */
data class SatDirection(val elevationDeg: Double, val azimuthDeg: Double)

/**
 * 一个历元交给 [TecTracker] 的东西。
 *
 * @property nanos 历元时刻（开机时钟纳秒）。
 * @property clockSerial 算伪距用的钟基准编号（`ClockReference.serial`）；变了说明芯片的钟重新开始，载波相位全部作废。
 */
data class TecEpoch(val nanos: Long, val clockSerial: Int?, val pairs: List<FreqPair>)

/**
 * 「双频卫星」列表的一行。
 *
 * @property deltaTecu 这段弧（载波相位连续的一段）里 TEC 从开头到现在的变化；没有连续的载波相位时为 null。
 * @property alignedTecu 载波相位算的 TEC，平移到伪距的平均水平；弧段不足 [TecTracker.MIN_ALIGN_EPOCHS] 个历元时为 null。
 * @property noiseTecu 这段弧里伪距法相对相位法的标准差；同样要够长的弧段。
 * @property arcSeconds 这段弧已经连续了多久；没有弧段时为 0。
 * @property slips 从开始跟踪起载波相位断了几次（周跳、重置、跳变、钟重启）。
 */
data class TecRow(
    val constellationType: Int,
    val svid: Int,
    val lowBand: String,
    val highBand: String,
    val elevationDeg: Double?,
    val codeTecu: Double,
    val deltaTecu: Double?,
    val alignedTecu: Double?,
    val noiseTecu: Double?,
    val arcSeconds: Long,
    val slips: Int,
) {
    val key: Int get() = satelliteKey(constellationType, svid)
}

/**
 * 参考卫星（主读数那一颗）：连续满 [TecTracker.MIN_REFERENCE_NANOS] 的弧段里仰角最高的。
 *
 * @property l1DelayMeters L1 上多走的路：有对齐值时用对齐值（伪距的平均水平），否则用这一历元的伪距差。
 */
data class TecReference(val row: TecRow, val l1DelayMeters: Double)

/** 曲线上的一点。没有值的那条线是 NaN（图上断开）。 */
data class TecPoint(val nanos: Long, val codeTecu: Float, val phaseTecu: Float)

/**
 * [TecTracker] 的一次输出。
 *
 * @property dualCount 这一历元配成双频对的卫星数。
 * @property rows 按仰角从高到低，最多 [TecTracker.MAX_ROWS] 行。
 * @property rowTotal 一共有几颗（可能多于 [rows]）。
 * @property chart 参考卫星最近 [TecTracker.CHART_WINDOW_NANOS] 的两条线；没有参考卫星时为空。
 */
data class TecSnapshot(
    val dualCount: Int = 0,
    val reference: TecReference? = null,
    val rows: List<TecRow> = emptyList(),
    val rowTotal: Int = 0,
    val chart: List<TecPoint> = emptyList(),
)

/**
 * 各颗双频卫星的弧段状态机：把每个历元的双频对接进各自的弧段，算 ΔTEC、对齐后的 TEC、伪距法的噪声，挑参考卫星。
 * 纯类，不是线程安全的，只在一个协程里用。
 *
 * 弧段接着上一段的条件：这一历元两条的载波相位都能用、离上一历元不超过 [MAX_GAP_NANOS]、钟基准没变、
 * 相位差和上一历元相比变化不到 [MAX_PHASE_STEP_METERS]。否则开新弧段（之前有弧段的算断了一次）。
 * 弧段里 `伪距差 − 相位差` 逐历元递推求均值和方差（Welford），均值把相位差平移到伪距的水平。
 */
class TecTracker {
    private class Arc(val id: Int, val startNanos: Long, val phase0: Double, val serial: Int?) {
        var epochs = 0
        var lastNanos = startNanos
        var lastPhase = phase0
        var mean = 0.0
        var m2 = 0.0

        fun add(nanos: Long, phase: Double, code: Double) {
            epochs++
            lastNanos = nanos
            lastPhase = phase
            val d = code - phase
            val delta = d - mean
            mean += delta / epochs
            m2 += delta * (d - mean)
        }

        val seconds: Long get() = (lastNanos - startNanos) / NANOS_PER_SECOND
        val aligned: Boolean get() = epochs >= MIN_ALIGN_EPOCHS
        val noiseMeters: Double get() = if (epochs > 1) sqrt(m2 / (epochs - 1)) else 0.0
    }

    private class Sample(val nanos: Long, val code: Double, val phase: Double, val arcId: Int)

    private class Track(val constellationType: Int, val svid: Int) {
        var lowBand = ""
        var highBand = ""
        var lastNanos = Long.MIN_VALUE
        var lastCode = 0.0
        var arc: Arc? = null
        var slips = 0
        val history = ArrayDeque<Sample>()
    }

    private val tracks = HashMap<Int, Track>()
    private var arcSeq = 0
    private var referenceKey: Int? = null
    private var latestNanos = Long.MIN_VALUE
    private var latestKeys: Set<Int> = emptySet()
    private var directions: Map<Int, SatDirection> = emptyMap()

    /** 丢掉全部弧段、历史和参考卫星（「重新开始」、重新订阅时）。 */
    fun reset() {
        tracks.clear()
        referenceKey = null
        latestNanos = Long.MIN_VALUE
        latestKeys = emptySet()
    }

    /** 收一个历元。[directions] 是此刻各颗星的方向（按 [satelliteKey]），挑参考卫星、排序用。 */
    fun update(epoch: TecEpoch, directions: Map<Int, SatDirection>) {
        this.directions = directions
        for (pair in epoch.pairs) {
            val track = tracks.getOrPut(pair.key) { Track(pair.constellationType, pair.svid) }
            track.lowBand = pair.lowBand
            track.highBand = pair.highBand
            accept(track, epoch, pair)
        }
        latestNanos = epoch.nanos
        latestKeys = epoch.pairs.mapTo(HashSet()) { it.key }
        // 很久没出现的星不再留着
        tracks.values.removeAll { epoch.nanos - it.lastNanos > CHART_WINDOW_NANOS }
        pickReference()
    }

    private fun accept(track: Track, epoch: TecEpoch, pair: FreqPair) {
        val now = epoch.nanos
        val phase = pair.gfPhaseMeters
        val previous = track.arc
        if (phase == null) {
            if (previous != null) {
                track.slips++
                track.arc = null
            }
        } else {
            val continues = previous != null &&
                now - track.lastNanos <= MAX_GAP_NANOS &&
                epoch.clockSerial == previous.serial &&
                abs(phase - previous.lastPhase) < MAX_PHASE_STEP_METERS
            if (!continues) {
                if (previous != null) track.slips++
                track.arc = Arc(++arcSeq, now, phase, epoch.clockSerial)
            }
            track.arc?.add(now, phase, pair.gfCodeMeters)
        }
        track.lastNanos = now
        track.lastCode = pair.gfCodeMeters
        track.history.addLast(Sample(now, pair.gfCodeMeters, phase ?: Double.NaN, track.arc?.id ?: 0))
        while (track.history.isNotEmpty() && now - track.history.first().nanos > CHART_WINDOW_NANOS) track.history.removeFirst()
    }

    private fun elevationOf(key: Int): Double? = directions[key]?.elevationDeg?.takeIf { it.isFinite() }

    /**
     * 弧段满 30 秒、知道仰角的星里挑最高的；已有的参考星还合格时，新的要高出 [REFERENCE_HYSTERESIS_DEG] 才换。
     * 候选不只看这一历元配出来的：缺席不超过 [MAX_GAP_NANOS] 的弧段没断（回来能接上），照样算，
     * 免得参考星缺一个历元就被换掉、之后又因为回差换不回来，或者一对都没配出来的历元把参考星清空。
     */
    private fun pickReference() {
        val candidates = tracks.mapNotNull { (key, track) ->
            val arc = track.arc ?: return@mapNotNull null
            if (latestNanos - track.lastNanos > MAX_GAP_NANOS) return@mapNotNull null
            val el = elevationOf(key) ?: return@mapNotNull null
            if (arc.lastNanos - arc.startNanos < MIN_REFERENCE_NANOS) null else key to el
        }
        val best = candidates.maxWithOrNull(compareBy<Pair<Int, Double>> { it.second }.thenByDescending { it.first })
        val current = candidates.firstOrNull { it.first == referenceKey }
        referenceKey = when {
            best == null -> null
            current == null -> best.first
            best.second > current.second + REFERENCE_HYSTERESIS_DEG -> best.first
            else -> current.first
        }
    }

    private fun rowOf(key: Int, track: Track): TecRow {
        val arc = track.arc
        return TecRow(
            constellationType = track.constellationType,
            svid = track.svid,
            lowBand = track.lowBand,
            highBand = track.highBand,
            elevationDeg = elevationOf(key),
            codeTecu = DualFreqMath.tecu(track.lastCode),
            deltaTecu = arc?.let { DualFreqMath.tecu(it.lastPhase - it.phase0) },
            alignedTecu = arc?.takeIf { it.aligned }?.let { DualFreqMath.tecu(it.lastPhase + it.mean) },
            noiseTecu = arc?.takeIf { it.aligned }?.let { DualFreqMath.tecu(it.noiseMeters) },
            arcSeconds = arc?.seconds ?: 0L,
            slips = track.slips,
        )
    }

    /** 当前的输出。 */
    fun snapshot(): TecSnapshot {
        val present = latestKeys.mapNotNull { key -> tracks[key]?.let { rowOf(key, it) } }
        val sorted = present.sortedWith(
            compareByDescending<TecRow> { it.elevationDeg ?: Double.NEGATIVE_INFINITY }.thenBy { it.key },
        )
        val refKey = referenceKey
        val refTrack = refKey?.let { tracks[it] }
        val reference = refTrack?.let { track ->
            val row = rowOf(refKey, track)
            val arc = track.arc
            val level = if (arc != null && arc.aligned) arc.lastPhase + arc.mean else track.lastCode
            TecReference(row, DualFreqMath.l1DelayMeters(level))
        }
        val chart = refTrack?.let { track ->
            val arc = track.arc?.takeIf { it.aligned }
            track.history.map { s ->
                val phase = if (arc != null && s.arcId == arc.id) DualFreqMath.tecu(s.phase + arc.mean) else Double.NaN
                TecPoint(s.nanos, DualFreqMath.tecu(s.code).toFloat(), phase.toFloat())
            }
        }.orEmpty()
        return TecSnapshot(
            dualCount = present.size,
            reference = reference,
            rows = sorted.take(MAX_ROWS),
            rowTotal = sorted.size,
            chart = chart,
        )
    }

    companion object {
        private const val NANOS_PER_SECOND = 1_000_000_000L

        /** 弧段里至少这么多个历元，均值才算稳，才给对齐值和噪声。 */
        const val MIN_ALIGN_EPOCHS: Int = 30

        /** 弧段连续满这么久才能当参考卫星。 */
        const val MIN_REFERENCE_NANOS: Long = 30L * NANOS_PER_SECOND

        /** 换参考卫星的回差（度）。 */
        const val REFERENCE_HYSTERESIS_DEG: Double = 5.0

        /** 相邻历元相位差变化超过这个（米）算断了：电离层一秒钟变不了这么多。 */
        const val MAX_PHASE_STEP_METERS: Double = 0.05

        /** 隔了这么久没收到这颗星就不接着算。 */
        const val MAX_GAP_NANOS: Long = 3L * NANOS_PER_SECOND

        /** 曲线的时间窗：最近 10 分钟。 */
        const val CHART_WINDOW_NANOS: Long = 600L * NANOS_PER_SECOND

        /** 列表最多几行。 */
        const val MAX_ROWS: Int = 12
    }
}
