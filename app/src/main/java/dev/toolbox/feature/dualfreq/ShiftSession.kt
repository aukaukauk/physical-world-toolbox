package dev.toolbox.feature.dualfreq

import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.bandOf

/**
 * 每颗星固定用哪一路信号的载波相位：第一次有能用的载波相位时选定（优先 L1 档，再按载噪比），以后一直用同一个频段、
 * 同一种码（I / Q 两路的 ADR 不是同一个数，中途换路会出一个假台阶）。纯类，只在一个协程里用。
 */
class PhasePicker {
    private data class Signal(val band: String, val codeType: String?)

    private val chosen = HashMap<Int, Signal>()

    fun reset() = chosen.clear()

    /**
     * 这一历元每颗星选定那一路的载波相位。这一历元没有那一路的星不出现在结果里：
     * 同频段另一种码的那一路也不拿来顶替（ADR 差一个常数，顶上就是一个假台阶）。
     */
    fun pick(observations: List<GnssObservation>): Map<Int, PhaseObs> = pick(groupSignals(observations))

    internal fun pick(groups: Map<Int, List<GnssObservation>>): Map<Int, PhaseObs> {
        val result = HashMap<Int, PhaseObs>()
        groups.forEach { (key, list) ->
            val signal = chosen[key] ?: run {
                val best = list.maxWith(
                    compareBy<GnssObservation> { hasUsablePhase(it) }
                        .thenBy { isLowBand(bandOf(it.constellationType, it.carrierFrequencyHz)) }
                        .thenBy { it.cn0DbHz },
                )
                // 一路都不能用时先不定下来，不然这颗星以后一直算不上
                Signal(bandOf(best.constellationType, best.carrierFrequencyHz), best.codeType)
                    .also { if (hasUsablePhase(best)) chosen[key] = it }
            }
            val o = list.strongestSignal {
                it.codeType == signal.codeType && bandOf(it.constellationType, it.carrierFrequencyHz) == signal.band
            } ?: return@forEach
            result[key] = PhaseObs(o.adrMeters, hasUsablePhase(o))
        }
        return result
    }
}

/**
 * 「现在有几颗星的载波相位是连续的」：选定那一路的载波相位连着 [MIN_RUN] 个历元都能用、钟基准没变、
 * 中间没有隔太久。纯类。
 */
class PhaseContinuity {
    private val runs = HashMap<Int, Int>()
    private var lastNanos: Long? = null
    private var lastSerial: Int? = null

    fun reset() {
        runs.clear()
        lastNanos = null
        lastSerial = null
    }

    fun update(nanos: Long, clockSerial: Int?, phases: Map<Int, PhaseObs>) {
        val previous = lastNanos
        // 钟基准只比有的：null 说明不了钟变没变（和 [PhaseShift.usableSatellites] 一样），记住的是最后一个非 null 的
        val serialChanged = clockSerial != null && lastSerial.let { it != null && it != clockSerial }
        val broken = previous == null || nanos - previous > MAX_GAP_NANOS || serialChanged
        val next = HashMap<Int, Int>()
        for ((key, obs) in phases) {
            if (!obs.usable || !obs.adrMeters.isFinite()) continue
            next[key] = if (broken) 1 else (runs[key] ?: 0) + 1
        }
        runs.clear()
        runs.putAll(next)
        lastNanos = nanos
        if (clockSerial != null) lastSerial = clockSerial
    }

    /** 连续的、而且知道方向的星有几颗。 */
    fun count(directions: Map<Int, SatDirection>, nowNanos: Long = lastNanos ?: 0L): Int {
        val previous = lastNanos ?: return 0
        // 也可能一直收不到下一次 update。刷新提示和按下开始，都按同一段允许的间隔判断。
        if (nowNanos - previous > MAX_GAP_NANOS) return 0
        return runs.count { (key, run) -> run >= MIN_RUN && key in directions }
    }

    companion object {
        const val MIN_RUN: Int = 3
        private const val MAX_GAP_NANOS: Long = 3_000_000_000L
    }
}

/** 位移实验走到哪一步。 */
enum class ShiftStep { IDLE, STILL_BEFORE, MOVING, STILL_AFTER, RESULT, FAILED }

/**
 * 位移实验的计时和收数。时间都是开机时钟纳秒；历元的时间戳也是这个基准。纯类，只在一个协程里用。
 *
 * - [start] 以后 [PhaseShift.STILL_BEFORE_SECONDS] 秒是「放稳」，接着 [PhaseShift.MOVING_SECONDS] 秒「平移」，
 *   再 [PhaseShift.STILL_AFTER_SECONDS] 秒「放稳」。
 * - 时间戳早于开始时刻的历元（共享流重放的旧值）不收。
 * - 平移开始那一刻记下各颗星的方向。
 * - 收到时间戳过了结束时刻的历元，或者结束后又过了 [FINISH_GRACE_NANOS] 还没有，就收尾求解。
 */
class ShiftSession {
    private var startNanos: Long? = null
    private val epochs = ArrayList<ShiftEpoch>()
    private var geometry: Map<Int, SatDirection>? = null

    /** 上一次的结果；开始新的一次或取消时清掉。 */
    var outcome: ShiftOutcome? = null
        private set

    val running: Boolean get() = startNanos != null

    fun start(nanos: Long) {
        startNanos = nanos
        epochs.clear()
        geometry = null
        outcome = null
    }

    /** 取消（或页面停止接收）：回到开始前。 */
    fun cancel() {
        startNanos = null
        epochs.clear()
        geometry = null
        outcome = null
    }

    private fun moveStart(start: Long) = start + PhaseShift.STILL_BEFORE_SECONDS * NANOS
    private fun end(start: Long) =
        moveStart(start) + (PhaseShift.MOVING_SECONDS + PhaseShift.STILL_AFTER_SECONDS) * NANOS

    /** 收一个历元。[directions] 是此刻各颗星的方向。 */
    fun epoch(nanos: Long, clockSerial: Int?, phases: Map<Int, PhaseObs>, directions: Map<Int, SatDirection>) {
        val start = startNanos ?: return
        if (nanos < start) return
        val move = moveStart(start)
        if (geometry == null && nanos >= move && directions.isNotEmpty()) geometry = directions
        epochs += ShiftEpoch((nanos - move) / 1e9, clockSerial, phases)
        if (nanos >= end(start)) finish(directions)
    }

    /** 时间往前走（定时节拍）：记方向、到点收尾。 */
    fun tick(nanos: Long, directions: Map<Int, SatDirection>) {
        val start = startNanos ?: return
        if (geometry == null && nanos >= moveStart(start) && directions.isNotEmpty()) geometry = directions
        if (nanos >= end(start) + FINISH_GRACE_NANOS) finish(directions)
    }

    private fun finish(directions: Map<Int, SatDirection>) {
        val dirs = geometry ?: directions
        outcome = PhaseShift.solve(epochs.sortedBy { it.tSeconds }, dirs)
        startNanos = null
        epochs.clear()
        geometry = null
    }

    fun step(nanos: Long): ShiftStep {
        val start = startNanos
        if (start == null) {
            return when (outcome) {
                is ShiftOutcome.Success -> ShiftStep.RESULT
                is ShiftOutcome.Failed -> ShiftStep.FAILED
                null -> ShiftStep.IDLE
            }
        }
        return when {
            nanos < moveStart(start) -> ShiftStep.STILL_BEFORE
            nanos < moveStart(start) + PhaseShift.MOVING_SECONDS * NANOS -> ShiftStep.MOVING
            else -> ShiftStep.STILL_AFTER
        }
    }

    /** 这一步还剩几秒（向上取整，最少 0）；不在进行中时为 0。 */
    fun secondsLeft(nanos: Long): Int {
        val start = startNanos ?: return 0
        val boundary = when (step(nanos)) {
            ShiftStep.STILL_BEFORE -> moveStart(start)
            ShiftStep.MOVING -> moveStart(start) + PhaseShift.MOVING_SECONDS * NANOS
            else -> end(start)
        }
        val left = boundary - nanos
        return if (left <= 0) 0 else ((left + NANOS - 1) / NANOS).toInt()
    }

    companion object {
        private const val NANOS = 1_000_000_000L

        /** 结束以后最多再等这么久，等最后一个历元。 */
        const val FINISH_GRACE_NANOS: Long = 1_500_000_000L
    }
}
