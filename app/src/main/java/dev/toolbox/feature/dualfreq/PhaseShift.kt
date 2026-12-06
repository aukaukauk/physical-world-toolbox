package dev.toolbox.feature.dualfreq

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * 「放稳 → 平移 → 再放稳」求手机的位移。
 *
 * 每颗星的载波相位（ADR，米）= 卫星到手机的距离 + 接收机钟 + 常数。两颗星相减（星间差）钟就没了；
 * 三十几秒里卫星运动带来的距离变化用三次多项式吃掉（不需要星历）；平移前后多出来的那一截就是台阶：
 * 台阶 = −(e_i − e_ref) · d，e 是指向卫星的单位向量（东、北、天），d 是位移。四颗以上非参考星就能用最小二乘解 d。
 */

/** 一颗星一个历元的载波相位。 */
data class PhaseObs(val adrMeters: Double, val usable: Boolean)

/**
 * 实验里收到的一个历元。
 *
 * @property tSeconds 相对「开始平移」那一刻的秒数（平移之前为负）。
 * @property clockSerial 钟基准编号；整个实验里变过，所有星作废。
 * @property phases 按 [satelliteKey] 的每颗星的载波相位。
 */
data class ShiftEpoch(val tSeconds: Double, val clockSerial: Int?, val phases: Map<Int, PhaseObs>)

/** 一颗非参考星的台阶：测到的、按解出的位移算回去的（米）。 */
data class StepRow(val key: Int, val measuredMeters: Double, val predictedMeters: Double) {
    val differenceMeters: Double get() = measuredMeters - predictedMeters
}

/** 没测成的原因。 */
sealed interface ShiftFailure {
    /** 收到的历元太少（芯片中途停了，或者平移前后的历元不够拟合）。 */
    data object TooFewEpochs : ShiftFailure

    /** 全程载波相位连续、方向已知的卫星只有 [count] 颗，不到 [PhaseShift.MIN_SATELLITES]。 */
    data class NotEnoughSatellites(val count: Int) : ShiftFailure

    /** 卫星都挤在一个方向，法方程奇异或条件太差。 */
    data object BadGeometry : ShiftFailure

    /** 各颗星的台阶对不上：拟合残差 [rmsMeters] 超过 [PhaseShift.MAX_RMS_METERS]。 */
    data class Inconsistent(val rmsMeters: Double) : ShiftFailure
}

/** 位移实验的结果。[rows] 是各颗非参考星的台阶，残差太大时也给出来，让人看是哪颗对不上。 */
sealed interface ShiftOutcome {
    val rows: List<StepRow>

    /**
     * @property eastMeters 向东为正。
     * @property northMeters 向北为正。
     * @property upMeters 向上为正。
     * @property rmsMeters 台阶拟合的残差。
     * @property satellites 用了几颗星（含参考星）。
     * @property referenceKey 参考星。
     */
    data class Success(
        val eastMeters: Double,
        val northMeters: Double,
        val upMeters: Double,
        val rmsMeters: Double,
        val satellites: Int,
        val referenceKey: Int,
        override val rows: List<StepRow>,
    ) : ShiftOutcome {
        val horizontalMeters: Double get() = sqrt(eastMeters * eastMeters + northMeters * northMeters)
    }

    data class Failed(val reason: ShiftFailure, val referenceKey: Int? = null, override val rows: List<StepRow> = emptyList()) :
        ShiftOutcome
}

/** 求位移的纯函数。 */
object PhaseShift {
    /** 放稳（平移之前）的秒数。 */
    const val STILL_BEFORE_SECONDS: Int = 20

    /** 留给平移的秒数。 */
    const val MOVING_SECONDS: Int = 4

    /** 平移之后再放稳的秒数。 */
    const val STILL_AFTER_SECONDS: Int = 10

    /** 至少这么多颗星（一颗参考星加四颗）。 */
    const val MIN_SATELLITES: Int = 5

    /** 平移之前、之后至少要这么多个历元才拟合。 */
    const val MIN_EPOCHS_BEFORE: Int = 10
    const val MIN_EPOCHS_AFTER: Int = 5

    /** 法方程的主元小于这个就认为卫星方向太集中。 */
    const val MIN_PIVOT: Double = 1e-6

    /** 台阶拟合的残差超过 2 cm 就不给结果。 */
    const val MAX_RMS_METERS: Double = 0.02

    /** 指向卫星的单位向量（东、北、天）。 */
    fun lineOfSight(direction: SatDirection): DoubleArray {
        val el = Math.toRadians(direction.elevationDeg)
        val az = Math.toRadians(direction.azimuthDeg)
        return doubleArrayOf(cos(el) * sin(az), cos(el) * cos(az), sin(el))
    }

    /**
     * 哪些星全程可用：每个历元都在、载波相位都能用，而且整个实验里钟基准没变过（变过就一颗都不剩）。
     * 还要知道方向（[directions] 里有）。
     *
     * 只比有钟基准的历元：钟基准为 null（芯片还没定时、没有伪距，或者这一历元暂时没有）说明不了钟变没变，
     * 中途第一次出现（null → 0）或者断一下又回来（0 → null → 0）都不算变。这里只用载波相位，只在乎前后有没有换过。
     */
    fun usableSatellites(epochs: List<ShiftEpoch>, directions: Map<Int, SatDirection>): Set<Int> {
        if (epochs.isEmpty()) return emptySet()
        if (epochs.mapNotNull { it.clockSerial }.distinct().size > 1) return emptySet()
        return epochs[0].phases.keys.filterTo(HashSet()) { key ->
            key in directions && epochs.all { e -> e.phases[key]?.let { it.usable && it.adrMeters.isFinite() } == true }
        }
    }

    /**
     * 求位移。[epochs] 按时间排好；[directions] 是平移开始时各颗星的方向。
     * 平移那几秒（`0 < t < MOVING_SECONDS`）的历元只用来检查连续，不进拟合。
     */
    fun solve(
        epochs: List<ShiftEpoch>,
        directions: Map<Int, SatDirection>,
        movingSeconds: Double = MOVING_SECONDS.toDouble(),
    ): ShiftOutcome {
        val fitted = epochs.filter { it.tSeconds <= 0.0 || it.tSeconds >= movingSeconds }
        val before = fitted.count { it.tSeconds <= 0.0 }
        val after = fitted.size - before
        if (before < MIN_EPOCHS_BEFORE || after < MIN_EPOCHS_AFTER) return ShiftOutcome.Failed(ShiftFailure.TooFewEpochs)
        val usable = usableSatellites(epochs, directions)
        if (usable.size < MIN_SATELLITES) return ShiftOutcome.Failed(ShiftFailure.NotEnoughSatellites(usable.size))
        val reference = usable.maxWith(
            compareBy<Int> { directions.getValue(it).elevationDeg }.thenByDescending { it },
        )
        val others = usable.filter { it != reference }.sorted()

        // 归一化时间：τ = (t − 中点) / 半跨度，三次多项式的法方程才不病态
        val t0 = fitted.first().tSeconds
        val t1 = fitted.last().tSeconds
        val mid = (t0 + t1) / 2
        val half = ((t1 - t0) / 2).coerceAtLeast(1e-9)
        val design = fitted.map { e ->
            val tau = (e.tSeconds - mid) / half
            doubleArrayOf(1.0, tau, tau * tau, tau * tau * tau, if (e.tSeconds >= movingSeconds) 1.0 else 0.0)
        }

        val steps = HashMap<Int, Double>()
        for (key in others) {
            // 减掉第一个值，免得两千万米的大数吃掉毫米
            val first = fitted[0].phases.getValue(key).adrMeters - fitted[0].phases.getValue(reference).adrMeters
            val y = DoubleArray(fitted.size) { i ->
                val p = fitted[i].phases
                p.getValue(key).adrMeters - p.getValue(reference).adrMeters - first
            }
            val coefficients = leastSquares(design, y) ?: return ShiftOutcome.Failed(ShiftFailure.TooFewEpochs, reference)
            steps[key] = coefficients[4]
        }

        val eRef = lineOfSight(directions.getValue(reference))
        val rows = others.map { key ->
            val e = lineOfSight(directions.getValue(key))
            doubleArrayOf(-(e[0] - eRef[0]), -(e[1] - eRef[1]), -(e[2] - eRef[2]))
        }
        val measured = DoubleArray(others.size) { steps.getValue(others[it]) }
        val d = leastSquares(rows, measured, MIN_PIVOT)
            ?: return ShiftOutcome.Failed(ShiftFailure.BadGeometry, reference)
        val stepRows = others.mapIndexed { i, key ->
            val h = rows[i]
            StepRow(key, measured[i], h[0] * d[0] + h[1] * d[1] + h[2] * d[2])
        }
        val dof = (others.size - 3).coerceAtLeast(1)
        val rms = sqrt(stepRows.sumOf { it.differenceMeters * it.differenceMeters } / dof)
        if (rms > MAX_RMS_METERS) return ShiftOutcome.Failed(ShiftFailure.Inconsistent(rms), reference, stepRows)
        return ShiftOutcome.Success(d[0], d[1], d[2], rms, usable.size, reference, stepRows)
    }
}
