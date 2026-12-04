package dev.toolbox.feature.steps

import java.util.Locale
import kotlin.math.roundToLong

/** 页面在数哪一段。 */
enum class StepMode {
    /** 从打开这一页（或清零）算起。 */
    FREE,

    /** 「记录一次步行」进行中：从按下那一刻算起。 */
    WALKING,

    /** 一次步行记录完了：停在结果上。 */
    DONE,
}

/**
 * 计步页要显示的一份快照。
 *
 * @property hasReading 这次打开以来收到过计步器的读数（第一条是基准）。没有时步数显示「—」。
 * @property steps 大数字：[StepMode.FREE] 是打开（或清零）以来，[StepMode.WALKING] 是这次步行到现在，
 *   [StepMode.DONE] 是这次步行的结果。
 * @property elapsedNanos 和 [steps] 同一段的用时。
 * @property cadence 步频（步 / 分）：进行中是最近 [StepTracker.CADENCE_WINDOW_NANOS] 的，结果是整段的平均；
 *   数据不够时为 null。
 * @property minuteBars 最近 [StepTracker.MINUTE_BARS] 分钟每分钟的步数，旧的在前、最后一个是当前这一分钟；
 *   这次打开以前的分钟为 null。
 */
data class StepSnapshot(
    val hasReading: Boolean = false,
    val mode: StepMode = StepMode.FREE,
    val steps: Int = 0,
    val elapsedNanos: Long = 0L,
    val cadence: Float? = null,
    val minuteBars: List<Int?> = List(StepTracker.MINUTE_BARS) { null },
)

/**
 * 计步的会话逻辑（纯 Kotlin，单元测试覆盖）。不是线程安全的，调用方加锁。
 *
 * 系统计步器（TYPE_STEP_COUNTER）报的是**开机以来**的总步数，这里把这次打开后收到的第一条当基准，之后的差就是
 * 这次的步数。计步器的数字往回走（极少见：传感器服务重启）时重新取基准，不算负数。
 *
 * 步频优先用步伐检测（TYPE_STEP_DETECTOR，每走一步报一次）：最近 20 秒内的步数换成每分钟；没有步伐检测的读数时，
 * 用计步器在这 20 秒里的增量。
 *
 * 没有后台服务：页面离开前台时注销传感器。回到前台重新注册时，计步器会报一个新的总数，期间走的步数一次补上
 * （记在回来的那一分钟里，不计入步频）。进程被系统回收后这次的数据就没了。
 */
class StepTracker {

    private var start: Long? = null
    private var observedSince = 0L
    private var lastCounter: Long? = null
    private var total = 0
    private var catchUp = false

    /** (时刻, 这一刻的 [total])，步频用。 */
    private val history = ArrayDeque<Pair<Long, Int>>()
    private val detectorTimes = ArrayDeque<Long>()
    private val minutes = HashMap<Long, Int>()

    private var mode = StepMode.FREE
    private var walkStart = 0L
    private var walkBase = 0
    private var walkSteps = 0
    private var walkDuration = 0L

    /**
     * 开始（或在后台之后重新开始）接收读数。第一次调用时起算这次打开的时间；之后每次调用表示传感器重新注册了，
     * 下一条计步器读数里包含不在前台期间走的步数。
     */
    fun activate(nanos: Long) {
        if (start == null) {
            start = nanos
        } else {
            catchUp = true
        }
        observedSince = nanos
        detectorTimes.clear()
    }

    /** 计步器的一条读数：[value] 是开机以来的总步数。 */
    fun onCounter(value: Float, nanos: Long) {
        if (!value.isFinite() || value < 0f) return
        if (start == null) activate(nanos)
        val v = value.roundToLong()
        val last = lastCounter
        lastCounter = v
        if (last == null || v < last) {
            // 第一条是基准；往回走时重新取基准
            history.clear()
            history.addLast(nanos to total)
            catchUp = false
            return
        }
        val delta = (v - last).toInt()
        if (delta > 0) {
            total += delta
            val m = minuteOf(nanos)
            minutes[m] = (minutes[m] ?: 0) + delta
        }
        if (catchUp) {
            // 补上的是不在前台期间的步数：不进步频的窗口
            history.clear()
            catchUp = false
        }
        history.addLast(nanos to total)
        while (history.size > 2 && history[1].first < nanos - HISTORY_NANOS) history.removeFirst()
    }

    /** 步伐检测报了一步。 */
    fun onDetector(nanos: Long) {
        if (start == null) return
        detectorTimes.addLast(nanos)
        while (detectorTimes.isNotEmpty() && detectorTimes.first() < nanos - HISTORY_NANOS) detectorTimes.removeFirst()
    }

    /** 清零：从现在重新算，柱状图也清空；进行中或停住的步行记录作废。 */
    fun reset(nanos: Long) {
        start = nanos
        observedSince = nanos
        total = 0
        minutes.clear()
        detectorTimes.clear()
        history.clear()
        if (lastCounter != null) history.addLast(nanos to 0)
        catchUp = false
        mode = StepMode.FREE
    }

    /** 开始记录一次步行（之前停住的结果作废）。 */
    fun startWalk(nanos: Long) {
        if (start == null) activate(nanos)
        mode = StepMode.WALKING
        walkStart = nanos
        walkBase = total
    }

    /** 停止记录：停在这次步行的结果上。 */
    fun stopWalk(nanos: Long) {
        if (mode != StepMode.WALKING) return
        walkSteps = total - walkBase
        walkDuration = (nanos - walkStart).coerceAtLeast(0L)
        mode = StepMode.DONE
    }

    fun snapshot(nanos: Long): StepSnapshot {
        val s = start ?: return StepSnapshot()
        val bars = minuteBars(s, nanos)
        val hasReading = lastCounter != null
        return when (mode) {
            StepMode.FREE -> StepSnapshot(hasReading, mode, total, (nanos - s).coerceAtLeast(0L), cadence(nanos), bars)
            StepMode.WALKING ->
                StepSnapshot(hasReading, mode, total - walkBase, (nanos - walkStart).coerceAtLeast(0L), cadence(nanos), bars)
            StepMode.DONE -> StepSnapshot(hasReading, mode, walkSteps, walkDuration, averageCadence(walkSteps, walkDuration), bars)
        }
    }

    /** 最近 [CADENCE_WINDOW_NANOS]（开始不久时按已经过去的时间）里的步频；不足 [MIN_CADENCE_WINDOW_NANOS] 时为 null。 */
    private fun cadence(nanos: Long): Float? {
        if (lastCounter == null && detectorTimes.isEmpty()) return null
        val window = minOf(CADENCE_WINDOW_NANOS, nanos - observedSince)
        if (window < MIN_CADENCE_WINDOW_NANOS) return null
        val from = nanos - window
        val steps = if (detectorTimes.isNotEmpty()) {
            detectorTimes.count { it > from && it <= nanos }
        } else {
            total - totalAt(from)
        }
        return (steps * 60e9 / window).toFloat()
    }

    /** [nanos] 时刻（或之前最近一条）的 [total]；没有更早的记录时取最早那条。 */
    private fun totalAt(nanos: Long): Int {
        var result = history.firstOrNull()?.second ?: total
        for ((t, v) in history) {
            if (t <= nanos) result = v else break
        }
        return result
    }

    private fun averageCadence(steps: Int, duration: Long): Float? =
        if (duration < MIN_CADENCE_WINDOW_NANOS) null else (steps * 60e9 / duration).toFloat()

    private fun minuteOf(nanos: Long): Long = ((nanos - (start ?: nanos)) / MINUTE_NANOS).coerceAtLeast(0L)

    private fun minuteBars(start: Long, nanos: Long): List<Int?> {
        val current = ((nanos - start) / MINUTE_NANOS).coerceAtLeast(0L)
        return List(MINUTE_BARS) { i ->
            val m = current - (MINUTE_BARS - 1) + i
            if (m < 0) null else minutes[m] ?: 0
        }
    }

    companion object {
        const val MINUTE_BARS = 24
        const val MINUTE_NANOS = 60_000_000_000L

        /** 步频看最近 20 秒。 */
        const val CADENCE_WINDOW_NANOS = 20_000_000_000L

        /** 不足 5 秒的数据不给步频。 */
        const val MIN_CADENCE_WINDOW_NANOS = 5_000_000_000L

        private const val HISTORY_NANOS = 60_000_000_000L

        /** 步长的范围和默认值（厘米）。 */
        const val MIN_STRIDE_CM = 40
        const val MAX_STRIDE_CM = 120
        const val DEFAULT_STRIDE_CM = 70

        /** 步数，千位分隔。 */
        fun formatSteps(steps: Int): String = String.format(Locale.ROOT, "%,d", steps)

        /** 步长（米），两位小数。 */
        fun formatStride(cm: Int): String = String.format(Locale.ROOT, "%d.%02d", cm / 100, cm % 100)

        /** 用时：不到一小时 m:ss，否则 h:mm:ss。 */
        fun formatDuration(nanos: Long): String {
            val total = nanos / 1_000_000_000L
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
        }

        /** 估算距离（米）。 */
        fun distanceMeters(steps: Int, strideCm: Int): Double = steps * strideCm / 100.0
    }
}
