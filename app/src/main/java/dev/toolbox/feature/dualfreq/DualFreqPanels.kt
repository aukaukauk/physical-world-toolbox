package dev.toolbox.feature.dualfreq

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * 读数区该显示哪一块、图上画在哪里：从界面状态算出来的纯函数，页面按种类取文案和过渡。
 */

/** 读数区里那一块的种类（过渡按它，不按读数）。 */
internal enum class PanelBody {
    IONO_SINGLE,
    IONO_NO_PHASE,
    IONO_WAIT,
    IONO_READING,
    SHIFT_NO_PHASE,
    SHIFT_IDLE,
    SHIFT_COUNTDOWN,
    SHIFT_RESULT,
    SHIFT_FAILED,
}

/** 电离层页签只有伪距的估计：整台手机不给载波相位，或者没有一对两个频点的载波相位都能用。 */
internal val DualFreqUiState.ionoCodeOnly: Boolean get() = noPhase || codeOnly

internal fun bodyOf(state: DualFreqUiState): PanelBody = when (state.tab) {
    DualFreqTab.IONO -> when {
        state.singleFrequency -> PanelBody.IONO_SINGLE
        state.iono.reference != null -> PanelBody.IONO_READING
        // 没有两个频点都能用的载波相位就永远选不出参考星：别再说「等」
        state.ionoCodeOnly -> PanelBody.IONO_NO_PHASE
        else -> PanelBody.IONO_WAIT
    }
    DualFreqTab.SHIFT -> when {
        state.shift.running -> PanelBody.SHIFT_COUNTDOWN
        state.shift.step == ShiftStep.RESULT -> PanelBody.SHIFT_RESULT
        state.shift.step == ShiftStep.FAILED -> PanelBody.SHIFT_FAILED
        state.noPhase -> PanelBody.SHIFT_NO_PHASE
        else -> PanelBody.SHIFT_IDLE
    }
}

/**
 * 没有载波相位时代替参考星的那一颗：列表里仰角最高、知道仰角的（列表本来就按仰角从高到低排）。
 * 只有伪距，读数是伪距算的 TEC。
 */
internal fun codeOnlyReference(iono: TecSnapshot): TecRow? = iono.rows.firstOrNull { it.elevationDeg != null }

/**
 * 「L1 多走的路」那一格：有参考星用参考星的；只有伪距的估计时（[DualFreqUiState.ionoCodeOnly]）用
 * [codeOnlyReference] 的伪距差；都没有为 null。
 */
internal fun l1DelayMeters(state: DualFreqUiState): Double? {
    state.iono.reference?.let { return it.l1DelayMeters }
    if (!state.ionoCodeOnly) return null
    val row = codeOnlyReference(state.iono) ?: return null
    return DualFreqMath.l1DelayMeters(row.codeTecu / DualFreqMath.TECU_PER_METER)
}

/** 台阶卡最多列几行。 */
internal const val MAX_STEP_ROWS: Int = 12

/** 台阶卡列哪几行：差得最多的排前面，最多 [MAX_STEP_ROWS] 行。 */
internal fun visibleSteps(rows: List<StepRow>): List<StepRow> =
    rows.sortedWith(compareByDescending<StepRow> { abs(it.differenceMeters) }.thenBy { it.key }).take(MAX_STEP_ROWS)

/** 上一次测成的位移；没测过、正在测、没测成时为 null。 */
internal fun resultOf(shift: ShiftView): ShiftOutcome.Success? =
    if (shift.step == ShiftStep.RESULT) shift.outcome as? ShiftOutcome.Success else null

/** 示意图里卫星相对手机的位置：往右、往上多少。 */
internal data class SignalSpot(val right: Float, val up: Float)

/**
 * 示意图里仰角 [elevationDeg] 的卫星画在哪里：沿着这个方向尽量远，但往右不超过 [right]、往上不超过 [up]。
 * 太低的按 [MIN_DRAWN_ELEVATION_DEG] 画，不然会碰到地面。
 */
internal fun satelliteSpot(elevationDeg: Float, right: Float, up: Float): SignalSpot {
    val elevation = Math.toRadians(elevationDeg.coerceIn(MIN_DRAWN_ELEVATION_DEG, 90f).toDouble())
    val x = cos(elevation).toFloat()
    val y = sin(elevation).toFloat()
    val distance = min(if (x > 1e-3f) right / x else Float.MAX_VALUE, up / y)
    return SignalSpot(x * distance, y * distance)
}

internal const val MIN_DRAWN_ELEVATION_DEG = 15f

/**
 * 结果图里面那圈是几厘米：1、2、5、10、20、50…… 里最小的那个，使外面那圈（两倍大）装得下 [distanceCentimeters]。
 */
internal fun ringStepCentimeters(distanceCentimeters: Double): Int {
    var decade = 1
    while (true) {
        for (m in intArrayOf(1, 2, 5)) if (m * decade * 2 >= distanceCentimeters) return m * decade
        if (decade >= MAX_RING_DECADE) return 5 * decade
        decade *= 10
    }
}

private const val MAX_RING_DECADE = 1_000

/** 位移实验的一步：从第 [startSecond] 秒开始，持续 [seconds] 秒。 */
internal data class ShiftPhase(val step: ShiftStep, val startSecond: Int, val seconds: Int)

/** 三步，按先后。 */
internal val ShiftPhases: List<ShiftPhase> = listOf(
    ShiftPhase(ShiftStep.STILL_BEFORE, 0, PhaseShift.STILL_BEFORE_SECONDS),
    ShiftPhase(ShiftStep.MOVING, PhaseShift.STILL_BEFORE_SECONDS, PhaseShift.MOVING_SECONDS),
    ShiftPhase(ShiftStep.STILL_AFTER, PhaseShift.STILL_BEFORE_SECONDS + PhaseShift.MOVING_SECONDS, PhaseShift.STILL_AFTER_SECONDS),
)

/** 实验已经走了几秒；不在进行中时为 0。 */
internal fun shiftElapsedSeconds(shift: ShiftView): Int {
    val phase = ShiftPhases.firstOrNull { it.step == shift.step } ?: return 0
    return phase.startSecond + (phase.seconds - shift.secondsLeft).coerceIn(0, phase.seconds)
}
