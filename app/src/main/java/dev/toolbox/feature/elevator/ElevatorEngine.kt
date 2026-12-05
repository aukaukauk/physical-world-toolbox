package dev.toolbox.feature.elevator

import dev.toolbox.core.measure.LowPass
import dev.toolbox.feature.altitude.BaroMath
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/** 页面上的阶段。 */
enum class ElevatorPhase {
    /** 待机（还没开始、取消了、被打断了、出错了）。 */
    IDLE,

    /** 拿稳别动，正在记静止时的读数。 */
    CALIBRATING,

    /** 等电梯启动。 */
    ARMED,

    /** 电梯在走。 */
    MOVING,

    /** 出结果了。 */
    RESULT,
}

/** 上一次为什么没测完。 */
enum class ElevatorInterruption {
    /** 离开过这一页（退到后台、锁屏、被别的页面盖住）。 */
    PAGE_HIDDEN,

    /** 页面一直开着，但加速度读数断了一截（或时间戳倒退）。 */
    READINGS_GAP,
}

/**
 * 引擎此刻的样子（纯数据）。
 *
 * @property direction 运动中、有结果时的方向；其余为 null。
 * @property liveSpeed 运动中的实时速度（m/s，带符号，用静止基线直接积分，会漂）；等启动时为 0；其余为 null。
 * @property liveHeight 运动中的实时高度（米，带符号，同样会漂）。
 * @property result 最近一次结果（[ElevatorPhase.RESULT] 时）。
 * @property floorTenths 层高（十分之一米）。
 * @property interruption 上一次没测完的原因；没被打断为 null。
 * @property unsteady 校准超过 [ElevatorEngine.UNSTEADY_NANOS] 还没稳。
 * @property vetoed 刚才那一下太短、太少，没算。
 * @property failed 开始以后加速度计一直没有读数（或系统报告读不到数）。
 */
data class ElevatorSnapshot(
    val phase: ElevatorPhase = ElevatorPhase.IDLE,
    val direction: RideDirection? = null,
    val liveSpeed: Double? = null,
    val liveHeight: Double? = null,
    val result: RideResult? = null,
    val floorTenths: Int = ElevatorMath.FLOOR_DEFAULT_TENTHS,
    val interruption: ElevatorInterruption? = null,
    val unsteady: Boolean = false,
    val vetoed: Boolean = false,
    val failed: Boolean = false,
) {
    /** 上一次被打断了，没测完。 */
    val interrupted: Boolean get() = interruption != null

    /** 楼层数（按当前层高重算）；没有结果时为 null。 */
    val floors: Int? get() = result?.let { ElevatorMath.floors(it.height, floorTenths) }

    /** 传感器要开着的阶段。 */
    val running: Boolean get() = phase == ElevatorPhase.CALIBRATING || phase == ElevatorPhase.ARMED || phase == ElevatorPhase.MOVING
}

/**
 * 曲线快照：速度（m/s）和竖直加速度（m/s²）两条线，时间是毫秒（读数时间戳的基准）。最多 [ElevatorEngine.TRACE_POINTS] 个点。
 */
class ElevatorTrace(val timesMillis: LongArray, val speed: FloatArray, val accel: FloatArray) {
    val size: Int get() = timesMillis.size

    /** 覆盖的时长（毫秒）。 */
    val spanMillis: Long get() = if (size < 2) 0L else timesMillis.last() - timesMillis.first()

    /** 图表的时间窗：至少 10 秒，整段更长时放得下整段。 */
    val windowMillis: Long get() = maxOf(ElevatorEngine.TRACE_MIN_WINDOW_MILLIS, spanMillis)

    companion object {
        val EMPTY = ElevatorTrace(LongArray(0), FloatArray(0), FloatArray(0))
    }
}

/**
 * 电梯测速的引擎：把校准、在线分段（[RideDetector]）、样本缓冲、气压缓冲和事后重算（[ElevatorMath.analyze]）串起来。
 * 纯 Kotlin，不线程安全：ViewModel 用一把锁包住，所有传感器事件在同一条流里顺序喂进来。
 * 时间一律用读数自带的时间戳（`elapsedRealtimeNanos` 基准）；[start]、[tick] 给的「现在」也要是同一个基准。
 *
 * @param hasGravity 本机有重力传感器：竖直方向用它的方向；没有时（或它还没给读数时）用加速度计一阶低通。
 */
class ElevatorEngine(private val hasGravity: Boolean) {

    private var phase = ElevatorPhase.IDLE
    private var interruption: ElevatorInterruption? = null
    private var unsteady = false
    private var vetoed = false
    private var failed = false
    private var floorTenths = ElevatorMath.FLOOR_DEFAULT_TENTHS
    private var result: RideResult? = null

    /** 本次开始的时刻：早于它的读数是数据源留下的旧读数，丢掉。 */
    private var startedNanos = 0L
    private var lastAccelNanos: Long? = null

    // 竖直方向
    private val up = DoubleArray(3)
    private var gravityNanos: Long? = null
    private val upLowPass = LowPass(UP_LOW_PASS_SECONDS)

    // 校准
    private var calibrationStartNanos: Long? = null
    private val calibration = Samples()
    private var baseline = 0.0

    // 等启动时最近 TRACE_ARMED_NANOS 的 (t, a)，启动时补前面那一秒
    private val armed = Samples()

    // 一段行程的样本和实时积分
    private val ride = Samples()
    private val rideSpeed = Samples()
    private var liveSpeed = 0.0
    private var liveHeight = 0.0

    private val detector = RideDetector()

    // 气压高度（标准大气，只看相对变化）
    private val baro = Samples()

    // 曲线
    private var resultTrace: ElevatorTrace = ElevatorTrace.EMPTY
    private var traceDirty = true
    private var lastTraceNanos: Long? = null

    val isRunning: Boolean
        get() = phase == ElevatorPhase.CALIBRATING || phase == ElevatorPhase.ARMED || phase == ElevatorPhase.MOVING

    fun snapshot(): ElevatorSnapshot = ElevatorSnapshot(
        phase = phase,
        direction = when (phase) {
            ElevatorPhase.MOVING -> directionOf(detector.sign)
            ElevatorPhase.RESULT -> result?.direction
            else -> null
        },
        liveSpeed = when (phase) {
            ElevatorPhase.MOVING -> liveSpeed
            ElevatorPhase.ARMED -> 0.0
            else -> null
        },
        liveHeight = if (phase == ElevatorPhase.MOVING) liveHeight else null,
        result = if (phase == ElevatorPhase.RESULT) result else null,
        floorTenths = floorTenths,
        interruption = interruption,
        unsteady = unsteady,
        vetoed = vetoed,
        failed = failed,
    )

    // ── 用户操作 ──

    /**
     * 主按钮：待机、有结果时开始；校准、等启动时取消；运行中手动结束。[nowNanos] 是此刻（读数时间戳的基准）。
     *
     * [shown] 是用户点下去时页面上的阶段。页面状态比引擎慢一拍：电梯停稳、自动出结果的那一刻，页面可能还显示「手动结束」。
     * 按钮的动作按用户看到的标签算；引擎此刻的阶段已经对应另一个动作时，这一下不算，免得把刚出的结果当成「再测一次」丢掉。
     */
    fun primary(nowNanos: Long, shown: ElevatorPhase = phase) {
        if (actionOf(shown) != actionOf(phase)) return
        when (phase) {
            ElevatorPhase.IDLE, ElevatorPhase.RESULT -> start(nowNanos)
            ElevatorPhase.CALIBRATING, ElevatorPhase.ARMED -> cancel()
            ElevatorPhase.MOVING -> finishNow()
        }
    }

    /** 开始：先校准静止基线。 */
    fun start(nowNanos: Long) {
        clearRun()
        phase = ElevatorPhase.CALIBRATING
        startedNanos = nowNanos
        interruption = null
        failed = false
        result = null
        markTrace()
    }

    /** 校准中、等启动时取消，回到待机。 */
    fun cancel() {
        if (phase != ElevatorPhase.CALIBRATING && phase != ElevatorPhase.ARMED) return
        clearRun()
        phase = ElevatorPhase.IDLE
        markTrace()
    }

    /** 运行中手动结束：以最后一条读数为结束时刻，按此刻已停稳算。 */
    fun finishNow() {
        if (phase != ElevatorPhase.MOVING) return
        val end = lastAccelNanos ?: return
        if (detector.finishNow(end)) finishRide(RideEnding.MANUAL)
    }

    /** 页面不在前台了：传感器已经注销，样本断了。没测完的这一次作废。配置变化重建页面时不调用。 */
    fun hide() {
        if (!isRunning) return
        interrupt(ElevatorInterruption.PAGE_HIDDEN)
    }

    /** 读数出错了（系统报告读不到数）。 */
    fun fail() {
        if (!isRunning) return
        clearRun()
        phase = ElevatorPhase.IDLE
        failed = true
        markTrace()
    }

    /** 出错后重试：重新开始。 */
    fun retry(nowNanos: Long) = start(nowNanos)

    /** 层高加减一格（十分之一米）；已有结果的楼层跟着重算。 */
    fun stepFloor(delta: Int) {
        floorTenths = ElevatorMath.stepFloor(floorTenths, delta)
    }

    /** 时钟：开始以后 [NO_DATA_NANOS] 内一条加速度读数都没来（或来了又断了这么久），算读不到数。 */
    fun tick(nowNanos: Long) {
        if (!isRunning) return
        val last = lastAccelNanos ?: startedNanos
        if (nowNanos - last > NO_DATA_NANOS) fail()
    }

    // ── 传感器 ──

    fun onGravity(nanos: Long, x: Float, y: Float, z: Float) {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        up[0] = x.toDouble()
        up[1] = y.toDouble()
        up[2] = z.toDouble()
        gravityNanos = nanos
    }

    fun onPressure(nanos: Long, hpa: Float) {
        if (!isRunning || nanos < startedNanos) return
        val h = BaroMath.altitude(hpa.toDouble()) ?: return
        val last = baro.lastTime
        if (last != null && nanos < last) baro.clear()
        if (last != null && nanos >= last && nanos - last < BARO_MIN_INTERVAL_NANOS) return
        baro.add(nanos, h)
        baro.dropBefore(nanos - BARO_KEEP_NANOS)
    }

    fun onAccel(nanos: Long, x: Float, y: Float, z: Float) {
        if (!isRunning || nanos < startedNanos) return
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
        val prev = lastAccelNanos
        if (prev != null && (nanos < prev || nanos - prev > MAX_GAP_NANOS)) {
            interrupt(ElevatorInterruption.READINGS_GAP)
            return
        }
        lastAccelNanos = nanos
        val lp = upLowPass.update(floatArrayOf(x, y, z), nanos)
        val g = gravityNanos
        val useGravity = hasGravity && g != null && abs(nanos - g) <= GRAVITY_FRESH_NANOS
        val p = if (useGravity) {
            ElevatorMath.vertical(x.toDouble(), y.toDouble(), z.toDouble(), up[0], up[1], up[2])
        } else {
            ElevatorMath.vertical(x.toDouble(), y.toDouble(), z.toDouble(), lp[0].toDouble(), lp[1].toDouble(), lp[2].toDouble())
        } ?: return
        when (phase) {
            ElevatorPhase.CALIBRATING -> calibrate(nanos, p)
            ElevatorPhase.ARMED -> armedSample(nanos, p)
            ElevatorPhase.MOVING -> movingSample(nanos, p - baseline)
            else -> Unit
        }
    }

    /** 曲线该更新了就给一份新的（阶段变了、或离上次满 [TRACE_INTERVAL_NANOS]），否则 null。 */
    fun takeTrace(): ElevatorTrace? {
        val now = lastAccelNanos
        val due = traceDirty ||
            ((phase == ElevatorPhase.ARMED || phase == ElevatorPhase.MOVING) && now != null &&
                (lastTraceNanos.let { it == null || now - it >= TRACE_INTERVAL_NANOS }))
        if (!due) return null
        traceDirty = false
        lastTraceNanos = now
        return buildTrace()
    }

    // ── 内部 ──

    private fun calibrate(nanos: Long, p: Double) {
        val since = calibrationStartNanos ?: nanos.also { calibrationStartNanos = it }
        unsteady = nanos - since > UNSTEADY_NANOS
        calibration.add(nanos, p)
        calibration.dropBefore(nanos - CAL_NANOS)
        val first = calibration.firstTime ?: return
        // 窗口攒满了才判断（相邻读数的间隔不到 1 帧，允许差一点）
        if (nanos - first < CAL_NANOS - CAL_SLACK_NANOS) return
        val (mean, std) = meanStd(calibration)
        if (std >= STILL_STD) return
        baseline = mean
        phase = ElevatorPhase.ARMED
        unsteady = false
        detector.reset()
        armed.clear()
        markTrace()
    }

    private fun armedSample(nanos: Long, p: Double) {
        val a = p - baseline
        armed.add(nanos, a)
        armed.dropBefore(nanos - TRACE_ARMED_NANOS)
        val event = detector.update(nanos, a)
        // 静止时基线跟着慢慢走（温漂、手的姿势慢慢变）
        val prev = armed.previousTime
        if (abs(detector.smoothed) < BASELINE_FOLLOW_QUIET && prev != null) {
            baseline += (p - baseline) * LowPass.alpha(((nanos - prev) / 1e9).toFloat(), BASELINE_FOLLOW_SECONDS)
        }
        if (event == RideEvent.STARTED) beginRide()
    }

    private fun beginRide() {
        val start = detector.startNanos ?: return
        ride.clear()
        rideSpeed.clear()
        liveSpeed = 0.0
        liveHeight = 0.0
        for (i in 0 until armed.size) {
            val t = armed.timeAt(i)
            if (t >= start) integrateLive(t, armed.valueAt(i))
        }
        vetoed = false
        phase = ElevatorPhase.MOVING
        markTrace()
    }

    private fun movingSample(nanos: Long, a: Double) {
        integrateLive(nanos, a)
        when (detector.update(nanos, a)) {
            RideEvent.ENDED -> finishRide(RideEnding.NORMAL)
            RideEvent.TIMEOUT -> finishRide(RideEnding.TIMEOUT)
            RideEvent.RESET -> interrupt(ElevatorInterruption.READINGS_GAP)
            else -> Unit
        }
    }

    private fun integrateLive(nanos: Long, a: Double) {
        val prevT = ride.lastTime
        if (prevT != null) {
            val dt = (nanos - prevT) / 1e9
            val v = liveSpeed + (a + ride.lastValue) * 0.5 * dt
            liveHeight += (v + liveSpeed) * 0.5 * dt
            liveSpeed = v
        }
        ride.add(nanos, a)
        rideSpeed.add(nanos, liveSpeed)
    }

    private fun finishRide(ending: RideEnding) {
        val start = detector.startNanos
        val end = detector.endNanos
        val duration = detector.durationSeconds
        // 走不到：结束、超时、手动结束时起止时刻都已经有了。万一缺了，按读数出了问题处理
        if (start == null || end == null || duration == null) {
            interrupt(ElevatorInterruption.READINGS_GAP)
            return
        }
        val t = ArrayList<Double>()
        val a = ArrayList<Double>()
        for (i in 0 until ride.size) {
            val ti = ride.timeAt(i)
            if (ti in start..end) {
                t += (ti - start) / 1e9
                a += ride.valueAt(i)
            }
        }
        if (t.size < 3) {
            backToArmed(vetoed = true)
            return
        }
        val times = t.toDoubleArray()
        val analysis = ElevatorMath.analyze(times, a.toDoubleArray(), detector.sign, baroHeight(start, end))
        if (ending == RideEnding.NORMAL && ElevatorMath.isVetoed(duration, analysis.height)) {
            backToArmed(vetoed = true)
            return
        }
        result = RideResult(
            direction = directionOf(detector.sign) ?: RideDirection.UP,
            maxSpeed = analysis.maxSpeed,
            startAccel = analysis.startAccel,
            brakeAccel = analysis.brakeAccel,
            height = analysis.height,
            heightAccel = analysis.heightAccel,
            durationSeconds = duration,
            quality = analysis.quality,
            ending = ending,
        )
        phase = ElevatorPhase.RESULT
        // 修正后的整段：下一次 takeTrace 原样给出（buildTrace 在出结果的阶段不再重算）
        resultTrace = decimate(LongArray(times.size) { start / NANOS_PER_MILLI + (times[it] * 1000).toLong() }, analysis.speed, analysis.accel)
        markTrace()
    }

    private fun backToArmed(vetoed: Boolean) {
        this.vetoed = vetoed
        detector.reset()
        // 等启动的缓冲也要清：否则回来后的第一条读数拿否决前那条当上一条，dt 是整段被否决的时长，
        // 基线跟随的系数一下子到 0.5 以上，一条手抖读数就把基线拉偏
        armed.clear()
        ride.clear()
        rideSpeed.clear()
        liveSpeed = 0.0
        liveHeight = 0.0
        phase = ElevatorPhase.ARMED
        markTrace()
    }

    private fun interrupt(reason: ElevatorInterruption) {
        clearRun()
        phase = ElevatorPhase.IDLE
        interruption = reason
        markTrace()
    }

    private fun clearRun() {
        lastAccelNanos = null
        calibrationStartNanos = null
        calibration.clear()
        armed.clear()
        ride.clear()
        rideSpeed.clear()
        baro.clear()
        liveSpeed = 0.0
        liveHeight = 0.0
        detector.reset()
        upLowPass.reset()
        gravityNanos = null
        unsteady = false
        vetoed = false
    }

    /** 当前的静止基线（m/s²），给测试看。 */
    internal val baselineValue: Double get() = baseline

    private fun markTrace() {
        traceDirty = true
    }

    /**
     * 气压高度差：结束前 1 秒的平均减去起点前 1 秒的平均。任一窗口不足 [BARO_MIN_POINTS] 个点时为 null。
     */
    internal fun baroHeight(startNanos: Long, endNanos: Long): Double? {
        val before = baro.meanIn(startNanos - BARO_WINDOW_NANOS, startNanos) ?: return null
        val after = baro.meanIn(endNanos - BARO_WINDOW_NANOS, endNanos) ?: return null
        return after - before
    }

    private fun buildTrace(): ElevatorTrace = when (phase) {
        ElevatorPhase.ARMED -> {
            val n = armed.size
            decimate(LongArray(n) { armed.timeAt(it) / NANOS_PER_MILLI }, DoubleArray(n), DoubleArray(n) { armed.valueAt(it) })
        }
        ElevatorPhase.MOVING -> {
            val n = ride.size
            decimate(
                LongArray(n) { ride.timeAt(it) / NANOS_PER_MILLI },
                DoubleArray(n) { rideSpeed.valueAt(it) },
                DoubleArray(n) { ride.valueAt(it) },
            )
        }
        ElevatorPhase.RESULT -> resultTrace
        else -> ElevatorTrace.EMPTY
    }

    companion object {
        /** 校准窗口：攒满这么久的竖直分量。 */
        const val CAL_NANOS = 2_000_000_000L
        private const val CAL_SLACK_NANOS = 50_000_000L

        /** 校准窗口的标准差小于这个才算拿稳了（m/s²）。待真机定。 */
        const val STILL_STD = 0.2

        /** 校准超过这么久还没稳，提示贴墙或放地板。 */
        const val UNSTEADY_NANOS = 6_000_000_000L

        /** 等启动时，|s| 小于这个（m/s²）基线才跟着走。 */
        const val BASELINE_FOLLOW_QUIET = 0.08

        /** 基线跟着走的时间常数（秒）。 */
        const val BASELINE_FOLLOW_SECONDS = 3f

        /** 没有重力传感器时，用加速度计低通求竖直方向的时间常数（秒）。 */
        const val UP_LOW_PASS_SECONDS = 1f

        /** 重力读数比加速度读数旧这么多就不用它。 */
        const val GRAVITY_FRESH_NANOS = 500_000_000L

        /** 相邻两条加速度读数隔得比这久，按打断处理（0.5 秒以内的丢帧照梯形积分）。 */
        const val MAX_GAP_NANOS = 500_000_000L

        /** 开始以后这么久一条加速度读数都没有，算读不到数。 */
        const val NO_DATA_NANOS = 3_000_000_000L

        /** 气压高度：相邻两点至少隔这么久，留这么久，窗口这么长，窗口里至少这么多点。 */
        const val BARO_MIN_INTERVAL_NANOS = 100_000_000L
        const val BARO_KEEP_NANOS = 240_000_000_000L
        const val BARO_WINDOW_NANOS = 1_000_000_000L
        const val BARO_MIN_POINTS = 3

        /** 等启动时曲线显示最近这么久。 */
        const val TRACE_ARMED_NANOS = 10_000_000_000L

        /** 曲线约每秒更新一次。 */
        const val TRACE_INTERVAL_NANOS = 1_000_000_000L

        /** 曲线最多这么多个点。 */
        const val TRACE_POINTS = 600

        /** 图表的时间窗至少这么长（毫秒）。 */
        const val TRACE_MIN_WINDOW_MILLIS = 10_000L

        private const val NANOS_PER_MILLI = 1_000_000L

        /** 主按钮在各阶段做的事：开始、取消、手动结束。 */
        private fun actionOf(phase: ElevatorPhase): PrimaryAction = when (phase) {
            ElevatorPhase.IDLE, ElevatorPhase.RESULT -> PrimaryAction.START
            ElevatorPhase.CALIBRATING, ElevatorPhase.ARMED -> PrimaryAction.CANCEL
            ElevatorPhase.MOVING -> PrimaryAction.FINISH
        }

        private fun directionOf(sign: Int): RideDirection? = when {
            sign > 0 -> RideDirection.UP
            sign < 0 -> RideDirection.DOWN
            else -> null
        }

        private fun meanStd(s: Samples): Pair<Double, Double> {
            var sum = 0.0
            for (i in 0 until s.size) sum += s.valueAt(i)
            val mean = sum / s.size
            var sq = 0.0
            for (i in 0 until s.size) {
                val d = s.valueAt(i) - mean
                sq += d * d
            }
            return mean to sqrt(sq / s.size)
        }

        /** 抽稀到最多 [TRACE_POINTS] 个点（等间隔取，保留最后一个）。 */
        internal fun decimate(times: LongArray, speed: DoubleArray, accel: DoubleArray): ElevatorTrace {
            val n = times.size
            if (n == 0) return ElevatorTrace.EMPTY
            val step = ceil(n / TRACE_POINTS.toDouble()).toInt().coerceAtLeast(1)
            val idx = ArrayList<Int>()
            var i = 0
            while (i < n) {
                idx += i
                i += step
            }
            if (idx.last() != n - 1) idx += n - 1
            return ElevatorTrace(
                LongArray(idx.size) { times[idx[it]] },
                FloatArray(idx.size) { speed[idx[it]].toFloat() },
                FloatArray(idx.size) { accel[idx[it]].toFloat() },
            )
        }
    }
}

private enum class PrimaryAction { START, CANCEL, FINISH }

/** 按时间递增的 (纳秒, 值) 序列：从尾部追加、从头部丢弃，不逐个挪动。 */
internal class Samples {
    private var times = LongArray(256)
    private var values = DoubleArray(256)
    private var head = 0
    private var tail = 0

    val size: Int get() = tail - head
    val firstTime: Long? get() = if (size == 0) null else times[head]
    val lastTime: Long? get() = if (size == 0) null else times[tail - 1]
    val lastValue: Double get() = values[tail - 1]

    fun timeAt(i: Int): Long = times[head + i]
    fun valueAt(i: Int): Double = values[head + i]

    fun add(t: Long, v: Double) {
        if (tail == times.size) grow()
        times[tail] = t
        values[tail] = v
        tail++
    }

    /** 丢掉时间早于 [t] 的。 */
    fun dropBefore(t: Long) {
        while (head < tail && times[head] < t) head++
    }

    /** 倒数第二条的时间；不足两条时为 null。 */
    val previousTime: Long? get() = if (size < 2) null else times[tail - 2]

    /** `[from, to]` 里的平均值；不足 [ElevatorEngine.BARO_MIN_POINTS] 个点时为 null。 */
    fun meanIn(from: Long, to: Long): Double? {
        var sum = 0.0
        var n = 0
        for (i in head until tail) {
            if (times[i] in from..to) {
                sum += values[i]
                n++
            }
        }
        return if (n >= ElevatorEngine.BARO_MIN_POINTS) sum / n else null
    }

    fun clear() {
        head = 0
        tail = 0
    }

    private fun grow() {
        val n = size
        // 前面丢掉的够多就挪回开头，不扩容；否则容量翻倍
        val capacity = if (head > 0 && n <= times.size / 2) times.size else times.size * 2
        val newTimes = if (capacity == times.size) times else LongArray(capacity)
        val newValues = if (capacity == values.size) values else DoubleArray(capacity)
        System.arraycopy(times, head, newTimes, 0, n)
        System.arraycopy(values, head, newValues, 0, n)
        times = newTimes
        values = newValues
        head = 0
        tail = n
    }
}
