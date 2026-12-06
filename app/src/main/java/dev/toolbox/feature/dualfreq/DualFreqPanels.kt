package dev.toolbox.feature.dualfreq

import kotlin.math.abs

/*
 * 读数区该显示哪一块、状态标签写什么：从界面状态到种类的纯映射，页面按种类取文案和过渡。
 */

/** 读数区里页签下面那一块的种类（过渡按它，不按读数）。 */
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

/** 状态标签。 */
internal enum class PanelChip { UNSUPPORTED, STARTING, WAITING, CODE_ONLY, TRACKING, MEASURING, RESULT, FAILED, READY }

/** 位移出了结果或没测成以后，下面那句提示。 */
internal enum class RetryHint {
    /** 这台手机不给载波相位，重来也没用。 */
    NO_PHASE,

    /** 连续的卫星不到 [PhaseShift.MIN_SATELLITES] 颗，开始按钮是灰的：给出现在的颗数。 */
    FEW_SATELLITES,

    /** 可以直接重来。 */
    RETRY,
}

/** 电离层页签只有伪距的估计：整台手机不给载波相位，或者没有一对两个频点的载波相位都能用。 */
private val DualFreqUiState.ionoCodeOnly: Boolean get() = noPhase || codeOnly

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

internal fun chipOf(state: DualFreqUiState): PanelChip = when (state.tab) {
    DualFreqTab.IONO -> when {
        state.singleFrequency -> PanelChip.UNSUPPORTED
        !state.everRunning -> PanelChip.STARTING
        state.iono.reference != null -> PanelChip.TRACKING
        state.ionoCodeOnly -> PanelChip.CODE_ONLY
        else -> PanelChip.WAITING
    }
    DualFreqTab.SHIFT -> when {
        state.shift.running -> PanelChip.MEASURING
        state.shift.step == ShiftStep.RESULT -> PanelChip.RESULT
        state.shift.step == ShiftStep.FAILED -> PanelChip.FAILED
        state.noPhase -> PanelChip.UNSUPPORTED
        else -> PanelChip.READY
    }
}

internal fun retryHintOf(state: DualFreqUiState): RetryHint = when {
    state.noPhase -> RetryHint.NO_PHASE
    state.shift.continuous < PhaseShift.MIN_SATELLITES -> RetryHint.FEW_SATELLITES
    else -> RetryHint.RETRY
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
