package dev.toolbox.feature.carperf

import dev.toolbox.core.measure.LowPass
import kotlin.math.max
import kotlin.math.min

/** 测什么。 */
internal enum class PerfMode { ACCEL, BRAKE, CORNER }

/** 测试进行到哪一步。 */
internal enum class PerfPhase {
    /** 未布置。 */
    IDLE,

    /** 布置了，还没有新鲜的卫星速度。 */
    WAIT_FIX,

    /** 布置了，支架姿态还没攒够。 */
    WAIT_REFERENCE,

    /** 加速：有姿态了，车还没停稳（或手机还在晃）。 */
    ACCEL_SETTLING,

    /** 加速：停稳了，起步后自动计时。 */
    ACCEL_READY,

    /** 加速：计时中。 */
    ACCEL_TIMING,

    /** 刹车：等刹车。 */
    BRAKE_READY,

    /** 刹车：刹车中。 */
    BRAKING,

    /** 过弯：记录中。 */
    CORNERING,

    /** 有结果（已解除布置）。 */
    RESULT,

    /** 没测成（已解除布置），原因见 [VoidReason]。 */
    VOID;

    /** 布置着：传感器在用、页面亮屏、不出触感。 */
    val armed: Boolean get() = this != IDLE && this != RESULT && this != VOID
}

/** 没测成的原因。 */
internal enum class VoidReason {
    /** 起步太缓，没测到起步时刻。 */
    TOO_GENTLE,

    /** 定位断了。 */
    FIX_LOST,

    /** 没有刹到停。 */
    NOT_STOPPED,

    /** 还没到 60 km/h 就松了油门。 */
    LIFTED_EARLY,

    /** 一分钟还没到 60 km/h。 */
    TIMEOUT,
}

/**
 * 一次加速的成绩。计时中是到目前为止的部分。
 *
 * @property t60 0–60 km/h 的秒数；没到为 null。
 * @property t100 0–100 km/h 的秒数；没到为 null。
 * @property peakG 纵向加速度（0.3 s 平滑）的峰值；计时中为 null。
 * @property quality 成绩所依据的过线两侧定位的速度精度；计时中为 null。
 * @property lagProbeSeconds 按起步后前两次定位倒推的零速时刻减去加速度计的起步时刻：卫星速度比真实速度晚多少的线索。
 */
internal data class AccelResult(
    val t60: Double? = null,
    val t100: Double? = null,
    val peakG: Double? = null,
    val quality: FixQuality? = null,
    val lagProbeSeconds: Double? = null,
)

/**
 * 过弯的峰值（g）。
 *
 * @property leftG 左弯峰值；还不知道车头方向时为 null。
 * @property rightG 右弯峰值；同上。
 */
internal data class CornerResult(val peakG: Double = 0.0, val leftG: Double? = null, val rightG: Double? = null)

/**
 * 引擎在某一刻的样子，给界面用。
 *
 * @property speedMps 新鲜的卫星速度（不超过 1.5 s）；没有为 null。
 * @property liveG 过弯模式当前的水平加速度（g，0.5 s 平滑）；别的模式、没有姿态时为 null。
 * @property elapsedSeconds 加速计时中，从起步到现在的秒数。
 * @property accel 加速：计时中是这一次的部分成绩，否则是上一次的成绩。
 * @property interrupted 刚才布置着时离开了这一页，那一次没测完。
 * @property headingKnown 知道车头方向（过弯能分左右）。
 */
internal data class PerfSnapshot(
    val mode: PerfMode = PerfMode.ACCEL,
    val phase: PerfPhase = PerfPhase.IDLE,
    val voidReason: VoidReason? = null,
    val interrupted: Boolean = false,
    val speedMps: Double? = null,
    val liveG: Double? = null,
    val elapsedSeconds: Double? = null,
    val accel: AccelResult? = null,
    val brake: BrakeResult? = null,
    val corner: CornerResult? = null,
    val headingKnown: Boolean = false,
)

/**
 * 车辆性能计的状态机：支架姿态、三个模式的判定、样本缓冲、结果。
 *
 * 输入是加速度计的原始读数（[onAccel]）和卫星定位（[onFix]），两者时间戳同一个基准（`elapsedRealtimeNanos`），
 * 可以直接比。[tick] 让超时、定位断了这些没有新读数也能发现。不碰 Android，不线程安全：由 ViewModel 在锁里调用。
 *
 * 所有阈值都是没在车上验证过的初值，集中在 [Companion]。
 */
internal class PerfEngine {

    var mode: PerfMode = PerfMode.ACCEL
        private set
    var phase: PerfPhase = PerfPhase.IDLE
        private set
    private var voidReason: VoidReason? = null
    private var interrupted = false

    private val gravity = GravityReference()
    private var reference: DoubleArray? = null
    private var up: DoubleArray? = null

    /** 车头方向（机身坐标里的单位向量）；成功起步或刹车一次后才知道。 */
    private var heading: DoubleArray? = null

    // ── 处理过的样本：水平加速度 aH 和平滑后的 |aH| ──
    private val ringT = LongArray(RING)
    private val ringX = DoubleArray(RING)
    private val ringY = DoubleArray(RING)
    private val ringZ = DoubleArray(RING)
    private val ringMag = DoubleArray(RING)
    private var ringHead = 0
    private var ringSize = 0

    private var lastAccelNanos = Long.MIN_VALUE
    private var smoothMag: Double? = null
    private val smoothH = LowPass(CORNER_TAU_SECONDS)
    private var liveG: Double? = null
    private var calmSince: Long? = null
    private val lin = DoubleArray(3)
    private val aH = DoubleArray(3)

    /** 这之前的定位是订阅时 replay 的旧值，丢掉。 */
    private var sinceNanos = Long.MIN_VALUE
    private var lastFix: SpeedFix? = null

    // ── 这一次的状态 ──
    private var armNanos = 0L

    // 加速
    private var highSince: Long? = null
    private var triggerNanos = 0L
    private var t0 = 0L
    private var runHeading: DoubleArray? = null
    private var runPrevFix: SpeedFix? = null
    private var runMaxSpeed = 0.0
    private var cross60: Long? = null
    private var cross100: Long? = null
    private var crossFixes: List<SpeedFix> = emptyList()
    private val runFixes = ArrayList<SpeedFix>()

    // 峰值 g 边走边算：一次加速可以比样本缓冲留得久，起步那一段到出结果时可能已经被覆盖
    private var peakSmooth: Double? = null
    private var peakLastT = 0L
    private var peakMax: Double? = null

    // 刹车
    private val brakeFixes = ArrayList<SpeedFix>()
    private var onset = -1
    private var brakeLowest = 0.0
    private var brakeStartNanos = 0L

    // ── 结果 ──
    private var accelResult: AccelResult? = null
    private var brakeResult: BrakeResult? = null
    private var cornerResult: CornerResult? = null
    private var pendingLagProbe: Double? = null

    /** 开始订阅：这之前时间戳的定位丢掉。 */
    fun activate(nowNanos: Long) {
        sinceNanos = nowNanos
    }

    /**
     * 停止订阅（离开页面、退后台、收回权限）：布置着的这一次作废（标「离开过」）；
     * 姿态和车头方向也清掉，回来时手机可能已经换了位置。
     */
    fun deactivate() {
        if (phase.armed) {
            phase = PerfPhase.IDLE
            interrupted = true
        }
        clearRun()
        gravity.reset()
        reference = null
        up = null
        heading = null
        lastFix = null
        ringHead = 0
        ringSize = 0
        lastAccelNanos = Long.MIN_VALUE
        resetSmoothing()
    }

    /** 换模式；布置着时不能换。 */
    fun selectMode(m: PerfMode) {
        if (phase.armed || m == mode) return
        mode = m
        phase = PerfPhase.IDLE
        voidReason = null
        interrupted = false
    }

    /** 布置：按当前模式开始等。 */
    fun arm(nowNanos: Long) {
        if (phase.armed) return
        voidReason = null
        interrupted = false
        armNanos = nowNanos
        clearRun()
        phase = PerfPhase.WAIT_FIX
        evaluate(nowNanos)
    }

    /** 停止：过弯模式记录中停下就出结果，其余回到未布置。 */
    fun stop() {
        if (!phase.armed) return
        phase = if (phase == PerfPhase.CORNERING) PerfPhase.RESULT else PerfPhase.IDLE
        clearRun()
    }

    /** 清空：解除布置，三个模式的成绩都清掉。支架姿态和车头方向留着。 */
    fun reset() {
        phase = PerfPhase.IDLE
        voidReason = null
        interrupted = false
        clearRun()
        accelResult = null
        brakeResult = null
        cornerResult = null
    }

    /** 取走上一次加速出结果时的延迟线索（每次结果只给一次）。 */
    fun takeLagProbe(): Double? = pendingLagProbe.also { pendingLagProbe = null }

    fun onAccel(nanos: Long, x: Float, y: Float, z: Float) {
        if (lastAccelNanos != Long.MIN_VALUE && (nanos < lastAccelNanos || nanos - lastAccelNanos > ACCEL_GAP_NANOS)) {
            // 时间倒退或断了一阵：平滑重新开始
            resetSmoothing()
        }
        gravity.onAccel(nanos, x, y, z)
        val ref = reference
        val upward = up
        if (ref == null || upward == null) {
            lastAccelNanos = nanos
            liveG = null
            calmSince = null
            evaluate(nanos)
            return
        }
        lin[0] = x - ref[0]
        lin[1] = y - ref[1]
        lin[2] = z - ref[2]
        PerfMath.horizontal(lin, upward, aH)
        val mag = PerfMath.norm(aH)
        val dt = if (lastAccelNanos == Long.MIN_VALUE) 0f else ((nanos - lastAccelNanos) / 1e9).toFloat()
        val prevMag = smoothMag
        val smoothed = if (prevMag == null || dt <= 0f) mag else prevMag + (mag - prevMag) * LowPass.alpha(dt, MAG_TAU_SECONDS)
        smoothMag = smoothed
        val h = smoothH.update(floatArrayOf(aH[0].toFloat(), aH[1].toFloat(), aH[2].toFloat()), nanos)
        liveG = PerfMath.toG(PerfMath.norm(doubleArrayOf(h[0].toDouble(), h[1].toDouble(), h[2].toDouble())))
        push(nanos, aH, smoothed)
        lastAccelNanos = nanos

        calmSince = if (smoothed < CALM_ACCEL) calmSince ?: nanos else null

        when (phase) {
            PerfPhase.ACCEL_READY -> {
                if (smoothed >= START_ACCEL) {
                    val since = highSince ?: nanos.also { highSince = it }
                    if (nanos - since >= START_HOLD_NANOS) startTiming(nanos, since)
                } else {
                    highSince = null
                }
            }
            PerfPhase.ACCEL_TIMING -> {
                val headingWasKnown = runHeading != null
                if (!headingWasKnown && nanos >= t0 + HEADING_WINDOW_NANOS) {
                    runHeading = meanDirection(t0, t0 + HEADING_WINDOW_NANOS)
                }
                if (!headingWasKnown && runHeading != null) {
                    // 刚知道车头方向：起步以来的样本改按纵向重算一遍（这一段还在缓冲里）
                    recomputePeak(nanos)
                } else {
                    updatePeak(nanos, longitudinal(ringIndexFromNewest(0)))
                }
            }
            PerfPhase.CORNERING -> trackCorner(h)
            else -> Unit
        }
        evaluate(nanos)
    }

    /** 来了一次定位。[speed] 等是系统给的，没有为 null。 */
    fun onFix(nanos: Long, speed: Double?, accuracy: Double?, bearing: Double?) {
        if (nanos < sinceNanos) return
        val prev = lastFix
        if (prev != null && nanos <= prev.nanos) return
        val moved = gravity.onFix(nanos, speed, bearing)
        reference = gravity.vector
        up = reference?.let(PerfMath::normalized)
        if (moved) heading = null
        if (speed == null) {
            evaluate(nanos)
            return
        }
        val fix = SpeedFix(nanos, speed, accuracy)
        lastFix = fix
        when (phase) {
            PerfPhase.ACCEL_READY -> if (speed > CREEP_SPEED) finishVoid(VoidReason.TOO_GENTLE)
            PerfPhase.ACCEL_TIMING -> onTimingFix(fix)
            PerfPhase.WAIT_FIX, PerfPhase.BRAKE_READY -> if (mode == PerfMode.BRAKE && nanos >= armNanos) onBrakeReadyFix(fix)
            PerfPhase.BRAKING -> onBrakingFix(fix)
            else -> Unit
        }
        evaluate(nanos)
    }

    /** 没有新读数时也要发现超时、定位断了。 */
    fun tick(nowNanos: Long) = evaluate(nowNanos)

    fun snapshot(nowNanos: Long): PerfSnapshot = PerfSnapshot(
        mode = mode,
        phase = phase,
        voidReason = voidReason,
        interrupted = interrupted,
        speedMps = freshFix(nowNanos)?.speed,
        liveG = if (mode == PerfMode.CORNER && reference != null) liveG else null,
        elapsedSeconds = if (phase == PerfPhase.ACCEL_TIMING) ((nowNanos - t0) / 1e9).coerceAtLeast(0.0) else null,
        accel = if (phase == PerfPhase.ACCEL_TIMING) AccelResult(t60 = cross60?.let(::split)) else accelResult,
        brake = brakeResult,
        corner = cornerResult,
        headingKnown = heading != null,
    )

    // ── 状态转换 ──

    private fun evaluate(now: Long) {
        if (!phase.armed) return
        when (mode) {
            PerfMode.ACCEL -> when (phase) {
                PerfPhase.ACCEL_TIMING -> {
                    val prev = runPrevFix
                    when {
                        prev != null && now - prev.nanos > MAX_FIX_GAP_NANOS -> finishVoid(VoidReason.FIX_LOST)
                        now - triggerNanos >= FALSE_START_NANOS && runMaxSpeed < CREEP_SPEED -> {
                            // 触发了却没走起来（支架上一下颠簸）：回到就绪继续等
                            clearRun()
                            phase = PerfPhase.ACCEL_READY
                        }
                        now - t0 > ACCEL_TIMEOUT_NANOS -> finishAccel(timeout = true)
                    }
                }
                else -> evaluateAccelWaiting(now)
            }
            PerfMode.BRAKE -> when (phase) {
                PerfPhase.BRAKING -> {
                    val last = brakeFixes.lastOrNull()
                    when {
                        last != null && now - last.nanos > MAX_FIX_GAP_NANOS -> finishVoid(VoidReason.FIX_LOST)
                        now - brakeStartNanos > BRAKE_TIMEOUT_NANOS -> finishVoid(VoidReason.NOT_STOPPED)
                    }
                }
                else -> phase = if (freshFix(now) != null) PerfPhase.BRAKE_READY else PerfPhase.WAIT_FIX
            }
            PerfMode.CORNER -> {
                // 姿态只在两次带速度的定位之间攒：没有定位时说「等定位」，不让用户以为停稳就行
                if (phase != PerfPhase.CORNERING) {
                    phase = when {
                        reference != null -> {
                            // 真开始记录了才从零记起：等定位、稍等时格子里还是上一次的结果，这时停下也不丢
                            val zero = if (heading != null) 0.0 else null
                            cornerResult = CornerResult(peakG = 0.0, leftG = zero, rightG = zero)
                            PerfPhase.CORNERING
                        }
                        freshFix(now) == null -> PerfPhase.WAIT_FIX
                        else -> PerfPhase.WAIT_REFERENCE
                    }
                }
            }
        }
    }

    /** 加速模式还没开始计时：等定位 → 等姿态 → 停稳 → 就绪（就绪以后不再回头，除非定位断了或姿态没了）。 */
    private fun evaluateAccelWaiting(now: Long) {
        val fix = freshFix(now)
        if (fix == null) {
            phase = PerfPhase.WAIT_FIX
            highSince = null
            return
        }
        if (reference == null) {
            phase = PerfPhase.WAIT_REFERENCE
            highSince = null
            return
        }
        if (phase == PerfPhase.ACCEL_READY) return
        val calm = calmSince?.let { now - it >= CALM_NANOS } == true
        val still = fix.speed < max(STILL_SPEED, fix.accuracy ?: 0.0)
        phase = if (calm && still) PerfPhase.ACCEL_READY else PerfPhase.ACCEL_SETTLING
    }

    /**
     * 起步：`|aH|` 不低于 [START_ACCEL] 持续了 [START_HOLD_NANOS]。起步时刻 t0 从缓冲往回找（最多 1 s），
     * 取最后一次低于 [START_FLOOR] 的样本。
     */
    private fun startTiming(now: Long, since: Long) {
        var start = since - LOOKBACK_NANOS
        var k = 0
        while (k < ringSize) {
            val i = ringIndexFromNewest(k)
            val t = ringT[i]
            if (t < since - LOOKBACK_NANOS) break
            if (t <= since && ringMag[i] < START_FLOOR) {
                start = t
                break
            }
            k++
        }
        val fix = lastFix
        clearRun()
        t0 = start
        triggerNanos = now
        runPrevFix = fix
        phase = PerfPhase.ACCEL_TIMING
        recomputePeak(now)
    }

    /** 峰值从头算：对缓冲里 `[t0, to]` 的样本重放一遍平滑。 */
    private fun recomputePeak(to: Long) {
        peakSmooth = null
        peakLastT = 0L
        peakMax = null
        forEachBetween(t0, to) { i -> updatePeak(ringT[i], longitudinal(i)) }
    }

    /** 纵向加速度做 0.3 s 平滑，记最大值。 */
    private fun updatePeak(t: Long, a: Double) {
        val s = peakSmooth
        val next = if (s == null) a else s + (a - s) * LowPass.alpha(((t - peakLastT) / 1e9).toFloat(), PEAK_TAU_SECONDS)
        peakSmooth = next
        peakLastT = t
        peakMax = max(peakMax ?: next, next)
    }

    private fun onTimingFix(fix: SpeedFix) {
        val prev = runPrevFix
        if (prev != null && fix.nanos - prev.nanos > MAX_FIX_GAP_NANOS) {
            finishVoid(VoidReason.FIX_LOST)
            return
        }
        if (prev != null && fix.nanos > prev.nanos) {
            if (cross60 == null && prev.speed < PerfMath.SPEED_60 && fix.speed >= PerfMath.SPEED_60) {
                cross60 = crossing(prev, fix, PerfMath.SPEED_60)
                crossFixes = listOf(prev, fix)
            }
            if (cross100 == null && prev.speed < PerfMath.SPEED_100 && fix.speed >= PerfMath.SPEED_100) {
                cross100 = crossing(prev, fix, PerfMath.SPEED_100)
                crossFixes = listOf(prev, fix)
            }
        }
        runPrevFix = fix
        runMaxSpeed = max(runMaxSpeed, fix.speed)
        if (runFixes.size < LAG_PROBE_FIXES) runFixes += fix
        when {
            cross100 != null -> finishAccel(timeout = false)
            fix.speed < runMaxSpeed - LIFT_DROP -> finishAccel(timeout = false)
        }
    }

    private fun crossing(prev: SpeedFix, fix: SpeedFix, target: Double): Long {
        val n = countBetween(prev.nanos, fix.nanos)
        val times = LongArray(n)
        val values = DoubleArray(n)
        var j = 0
        forEachBetween(prev.nanos, fix.nanos) { i ->
            if (j < n) {
                times[j] = ringT[i]
                values[j] = longitudinal(i)
                j++
            }
        }
        return PerfMath.crossingNanos(prev.nanos, prev.speed, fix.nanos, fix.speed, target, times, values, j)
    }

    /** 样本 [i] 的纵向加速度：知道这一次的车头方向时投影上去，还不知道时（起步头 1.5 s）用水平加速度的大小。 */
    private fun longitudinal(i: Int): Double {
        val f = runHeading
        return if (f != null) ringX[i] * f[0] + ringY[i] * f[1] + ringZ[i] * f[2] else magnitudeAt(i)
    }

    private fun magnitudeAt(i: Int): Double = PerfMath.norm(doubleArrayOf(ringX[i], ringY[i], ringZ[i]))

    private fun finishAccel(timeout: Boolean) {
        val c60 = cross60
        if (c60 == null) {
            finishVoid(if (timeout) VoidReason.TIMEOUT else VoidReason.LIFTED_EARLY)
            return
        }
        accelResult = AccelResult(
            t60 = split(c60),
            t100 = cross100?.let(::split),
            peakG = peakMax?.let(PerfMath::toG),
            quality = FixQuality.of(crossFixes),
            lagProbeSeconds = lagProbe(),
        )
        pendingLagProbe = accelResult?.lagProbeSeconds
        runHeading?.let { heading = it }
        phase = PerfPhase.RESULT
        clearRun()
    }

    private fun split(cross: Long): Double = (cross - t0 - GNSS_SPEED_LAG_NANOS) / 1e9

    /** 起步后头两次在加速的定位倒推出的零速时刻，减去加速度计的起步时刻（秒）。 */
    private fun lagProbe(): Double? {
        for (i in 1 until runFixes.size) {
            val a = runFixes[i - 1]
            val b = runFixes[i]
            if (a.speed > STILL_SPEED && b.speed > a.speed && b.nanos > a.nanos) {
                val zero = a.nanos - (a.speed * (b.nanos - a.nanos) / (b.speed - a.speed)).toLong()
                return (zero - t0) / 1e9
            }
        }
        return null
    }

    private fun onBrakeReadyFix(fix: SpeedFix) {
        val last = brakeFixes.lastOrNull()
        if (last != null && fix.nanos - last.nanos > MAX_FIX_GAP_NANOS) brakeFixes.clear()
        brakeFixes += fix
        while (brakeFixes.size > BRAKE_HISTORY) brakeFixes.removeAt(0)
        val k = brakeFixes.size - 2
        if (BrakeMath.isOnset(brakeFixes, k) && BrakeMath.cruiseSpeed(brakeFixes, k) >= BrakeMath.MIN_START_SPEED) {
            onset = k
            brakeLowest = fix.speed
            brakeStartNanos = fix.nanos
            phase = PerfPhase.BRAKING
            // 一两秒就刹停时，判出起点的这一次定位已经停了：当场出结果，不等下一次（停着时速度抖一下会被当成回升）
            if (fix.speed < BrakeMath.STOP_SPEED) finishStoppedBrake()
        }
    }

    private fun onBrakingFix(fix: SpeedFix) {
        val last = brakeFixes.last()
        if (fix.nanos - last.nanos > MAX_FIX_GAP_NANOS) {
            finishVoid(VoidReason.FIX_LOST)
            return
        }
        if (fix.speed > brakeLowest + BrakeMath.REBOUND) {
            finishVoid(VoidReason.NOT_STOPPED)
            return
        }
        brakeFixes += fix
        brakeLowest = min(brakeLowest, fix.speed)
        if (fix.speed < BrakeMath.STOP_SPEED) finishStoppedBrake()
    }

    /** 最后一次定位已经停下：按折线算距离出结果，算不出来就作废。 */
    private fun finishStoppedBrake() {
        val result = BrakeMath.analyzeFrom(brakeFixes, onset)
        if (result == null) finishVoid(VoidReason.NOT_STOPPED) else finishBrake(result)
    }

    /** 刹车出结果：加速度计只给峰值减速度和车头方向（刹车时明显减速的样本，水平加速度平均取反）。 */
    private fun finishBrake(result: BrakeResult) {
        var peak: Double? = null
        val sum = DoubleArray(3)
        var n = 0
        forEachBetween(result.onsetNanos, result.stopNanos) { i ->
            val m = ringMag[i]
            peak = max(peak ?: m, m)
            if (m >= HEADING_BRAKE_ACCEL) {
                sum[0] -= ringX[i]
                sum[1] -= ringY[i]
                sum[2] -= ringZ[i]
                n++
            }
        }
        if (n >= HEADING_MIN_SAMPLES) PerfMath.normalized(sum)?.let { heading = it }
        brakeResult = result.copy(peakDecelG = peak?.let(PerfMath::toG))
        phase = PerfPhase.RESULT
        clearRun()
    }

    private fun trackCorner(h: FloatArray) {
        val g = liveG ?: return
        val c = cornerResult ?: CornerResult()
        val f = heading
        val upward = up
        val right = if (f != null && upward != null) PerfMath.rightOf(f, upward) else null
        cornerResult = if (right == null) {
            c.copy(peakG = max(c.peakG, g))
        } else {
            val lat = PerfMath.toG(h[0] * right[0] + h[1] * right[1] + h[2] * right[2])
            CornerResult(
                peakG = max(c.peakG, g),
                leftG = max(c.leftG ?: 0.0, -lat),
                rightG = max(c.rightG ?: 0.0, lat),
            )
        }
    }

    private fun finishVoid(reason: VoidReason) {
        voidReason = reason
        phase = PerfPhase.VOID
        clearRun()
    }

    private fun clearRun() {
        highSince = null
        triggerNanos = 0L
        t0 = 0L
        runHeading = null
        runPrevFix = null
        runMaxSpeed = 0.0
        cross60 = null
        cross100 = null
        crossFixes = emptyList()
        runFixes.clear()
        peakSmooth = null
        peakLastT = 0L
        peakMax = null
        brakeFixes.clear()
        onset = -1
        brakeLowest = 0.0
        brakeStartNanos = 0L
    }

    private fun resetSmoothing() {
        smoothMag = null
        smoothH.reset()
        liveG = null
        calmSince = null
        highSince = null
    }

    private fun freshFix(now: Long): SpeedFix? = lastFix?.takeIf { now - it.nanos <= FRESH_FIX_NANOS }

    // ── 样本缓冲 ──

    private fun push(nanos: Long, h: DoubleArray, mag: Double) {
        ringT[ringHead] = nanos
        ringX[ringHead] = h[0]
        ringY[ringHead] = h[1]
        ringZ[ringHead] = h[2]
        ringMag[ringHead] = mag
        ringHead = (ringHead + 1) % RING
        if (ringSize < RING) ringSize++
    }

    private fun ringIndexFromNewest(k: Int): Int = (ringHead - 1 - k + 2 * RING) % RING

    /** 按时间先后，对 `[from, to]` 里的样本调用 [block]（参数是缓冲下标）。 */
    private inline fun forEachBetween(from: Long, to: Long, block: (Int) -> Unit) {
        for (k in ringSize - 1 downTo 0) {
            val i = ringIndexFromNewest(k)
            val t = ringT[i]
            if (t < from) continue
            if (t > to) break
            block(i)
        }
    }

    private fun countBetween(from: Long, to: Long): Int {
        var n = 0
        forEachBetween(from, to) { n++ }
        return n
    }

    /** `[from, to]` 里水平加速度的平均方向；太少或几乎为 0 时为 null。 */
    private fun meanDirection(from: Long, to: Long): DoubleArray? {
        val sum = DoubleArray(3)
        var n = 0
        forEachBetween(from, to) { i ->
            sum[0] += ringX[i]
            sum[1] += ringY[i]
            sum[2] += ringZ[i]
            n++
        }
        return if (n >= HEADING_MIN_SAMPLES) PerfMath.normalized(sum) else null
    }

    companion object {
        /**
         * 卫星速度比真实速度晚多少（纳秒），从成绩里扣掉。芯片内部有滤波，晚多少只能在车上标定；先按 0。
         * 标定办法：看日志里每次加速结束时的「零速时刻 − 起步时刻」。
         */
        const val GNSS_SPEED_LAG_NANOS = 0L

        /** 最近一次定位不超过这么久（纳秒）才算新鲜。 */
        const val FRESH_FIX_NANOS = 1_500_000_000L

        /** 相邻两次定位隔得比这久：定位断了。 */
        const val MAX_FIX_GAP_NANOS = 2_500_000_000L

        /** 加速度计两条读数隔得比这久：平滑重新开始。 */
        const val ACCEL_GAP_NANOS = 500_000_000L

        /** `|aH|` 的平滑时间常数（秒）。 */
        const val MAG_TAU_SECONDS = 0.15f

        /** 过弯读数的平滑时间常数（秒）。 */
        const val CORNER_TAU_SECONDS = 0.5f

        /** 峰值 g 的平滑时间常数（秒）。 */
        const val PEAK_TAU_SECONDS = 0.3f

        /** 就绪：车速低于它（m/s，或低于速度精度）。 */
        const val STILL_SPEED = 0.5

        /** 就绪：`|aH|` 低于它（m/s²）持续 [CALM_NANOS]。怠速抖动下能不能满足待真机定。 */
        const val CALM_ACCEL = 0.3
        const val CALM_NANOS = 1_000_000_000L

        /** 起步：`|aH|` 不低于它（m/s²）持续 [START_HOLD_NANOS]。支架振动会不会误触发待真机定。 */
        const val START_ACCEL = 1.2
        const val START_HOLD_NANOS = 250_000_000L

        /** 起步时刻往回找：最后一次低于它（m/s²），最多找 [LOOKBACK_NANOS]。 */
        const val START_FLOOR = 0.4
        const val LOOKBACK_NANOS = 1_000_000_000L

        /** 没触发而卫星速度已超过它（m/s）：起步太缓；触发后 [FALSE_START_NANOS] 还不到它：没走起来。 */
        const val CREEP_SPEED = 2.0
        const val FALSE_START_NANOS = 3_000_000_000L

        /** 起步后这么久里的水平加速度平均方向就是车头方向。 */
        const val HEADING_WINDOW_NANOS = 1_500_000_000L

        /** 卫星速度比本次最高低了这么多（m/s）：松了油门，以已有的分段出结果。 */
        const val LIFT_DROP = 1.5

        /** 加速最多计这么久。 */
        const val ACCEL_TIMEOUT_NANOS = 60_000_000_000L

        /** 刹车最多等这么久停下。 */
        const val BRAKE_TIMEOUT_NANOS = 30_000_000_000L

        /** 刹车时 `|aH|` 不低于它（m/s²）的样本用来求车头方向。 */
        const val HEADING_BRAKE_ACCEL = 2.0

        /** 求方向至少要这么多个样本。 */
        const val HEADING_MIN_SAMPLES = 5

        /** 刹车就绪时留最近几次定位（找起点要往回看三次）。 */
        private const val BRAKE_HISTORY = 6

        /** 倒推零速时刻只看起步后头几次定位。 */
        private const val LAG_PROBE_FIXES = 6

        /**
         * 处理过的样本留这么多：60 Hz 时约 34 秒。往回看的只有起步时刻、车头方向、两次定位之间的插值和一次刹车，
         * 都远短于这个长度；加速的峰值边走边算，不靠它。
         */
        private const val RING = 2048
    }
}
