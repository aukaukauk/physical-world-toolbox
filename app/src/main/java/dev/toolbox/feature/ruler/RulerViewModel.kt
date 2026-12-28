package dev.toolbox.feature.ruler

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 正在校准：横线离零线 [linePx] 像素，要对上 [reference]（自定长度时是 [customMm]）。
 *
 * @property rejected 点了保存但结果不可信（和系统报告差太多），页面提示检查参照物和横线。
 */
data class CalibrationDraft(
    val reference: CalibrationReference,
    val linePx: Float,
    val customMm: Float = RulerMath.DEFAULT_CUSTOM_MM,
    val rejected: Boolean = false,
) {
    /** 参照物的长度（毫米）。 */
    val referenceMm: Float get() = reference.mm ?: customMm

    /** 照现在的横线位置算出来的比例（每毫米多少像素）。 */
    val pxPerMm: Float get() = linePx / referenceMm
}

/**
 * 直尺页面的状态。
 *
 * @property cursorMm 测量横线离零线多远（毫米）。页面按直尺区的长度再夹一次。
 * @property scale 换算比例；屏幕信息或存着的校准还没读到时为 null（直尺区先不画刻度）。
 * @property calibration 正在校准时不为 null。
 */
data class RulerUiState(
    val unit: RulerUnit = RulerUnit.MM,
    val cursorMm: Float = DEFAULT_CURSOR_MM,
    val locked: Boolean = false,
    val scale: RulerScale? = null,
    val calibration: CalibrationDraft? = null,
) {
    companion object {
        /** 打开时横线在 5 cm。 */
        const val DEFAULT_CURSOR_MM = 50f
    }
}

/**
 * 直尺：屏幕信息由页面在进入时给（[onDisplay]），校准值存在本包的 SharedPreferences 里（[RulerCalibrationStore]），
 * 每块屏幕、每个分辨率档位各一个。不用任何硬件。
 */
class RulerViewModel(
    private val store: RulerCalibrationStore,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private data class Controls(
        val unit: RulerUnit = RulerUnit.MM,
        val cursorMm: Float = RulerUiState.DEFAULT_CURSOR_MM,
        val locked: Boolean = false,
        val calibration: CalibrationDraft? = null,
    )

    private val display = MutableStateFlow<RulerDisplay?>(null)

    /** 存着的校准，按屏幕的键；还没读出来时为 null。 */
    private val calibrations = MutableStateFlow<Map<String, Float>?>(null)
    private val controls = MutableStateFlow(Controls(unit = options.choice(OptionKey.UNIT, RulerUnit.MM)))

    init {
        viewModelScope.launch(io) {
            val stored = store.load()
            calibrations.update { it ?: stored }
        }
    }

    val state: StateFlow<RulerUiState> =
        combine(display, calibrations, controls) { d, c, k ->
            RulerUiState(
                unit = k.unit,
                cursorMm = k.cursorMm,
                locked = k.locked,
                scale = if (d != null && c != null) RulerMath.scaleFor(d, c[d.key]) else null,
                calibration = k.calibration,
            )
        }.stateInScreen(viewModelScope, RulerUiState(unit = controls.value.unit))

    /** 页面拿到的屏幕信息（进入时、换屏或换分辨率时）。 */
    fun onDisplay(info: RulerDisplay) {
        display.value = info
    }

    fun selectUnit(unit: RulerUnit) {
        controls.update { it.copy(unit = unit) }
        options.put(OptionKey.UNIT, unit)
    }

    /** 移动测量横线（锁定时不动）。 */
    fun setCursor(mm: Float) {
        if (!mm.isFinite()) return
        controls.update { if (it.locked || it.calibration != null) it else it.copy(cursorMm = mm.coerceAtLeast(0f)) }
    }

    fun toggleLock() = controls.update { if (it.calibration != null) it else it.copy(locked = !it.locked) }

    /**
     * 开始校准。默认用直尺区放得下的最长参照物，横线先放在照现在的比例算出的位置上。
     *
     * @param usablePx 直尺区从零线往下能用的长度（像素）。
     */
    fun startCalibration(usablePx: Float) {
        val scale = currentScale() ?: return
        val reference = RulerMath.defaultReference(usablePx, scale.pxPerMm)
        val customMm = fittingCustom(usablePx, scale.pxPerMm)
        val draft = CalibrationDraft(reference, linePx = 0f, customMm = customMm)
        controls.update {
            it.copy(locked = false, calibration = draft.copy(linePx = expectedLine(draft.referenceMm, scale.pxPerMm, usablePx)))
        }
    }

    /** 换参照物：横线挪到照现在的比例算出的位置。 */
    fun selectReference(reference: CalibrationReference, usablePx: Float) {
        val scale = currentScale() ?: return
        controls.update { c ->
            val draft = c.calibration ?: return@update c
            val next = draft.copy(reference = reference, rejected = false)
            c.copy(calibration = next.copy(linePx = expectedLine(next.referenceMm, scale.pxPerMm, usablePx)))
        }
    }

    /** 拖动校准横线（页面已经夹在直尺区里）。 */
    fun setCalibrationLine(px: Float) {
        if (!px.isFinite()) return
        updateDraft { it.copy(linePx = px.coerceAtLeast(MIN_LINE_PX), rejected = false) }
    }

    /** 校准横线微调 [steps] 个像素。 */
    fun nudgeCalibrationLine(steps: Int, usablePx: Float) =
        updateDraft { it.copy(linePx = (it.linePx + steps).coerceIn(MIN_LINE_PX, usablePx.coerceAtLeast(MIN_LINE_PX)), rejected = false) }

    /** 自定长度加减一步；横线按现在对出来的比例跟着挪，已经对好的比例不丢。 */
    fun stepCustomLength(steps: Int, usablePx: Float) = updateDraft { d ->
        val nextMm = RulerMath.stepCustom(d.customMm, steps)
        val line = if (d.reference == CalibrationReference.CUSTOM) {
            (d.linePx / d.customMm * nextMm).coerceIn(MIN_LINE_PX, usablePx.coerceAtLeast(MIN_LINE_PX))
        } else {
            d.linePx
        }
        d.copy(customMm = nextMm, linePx = line, rejected = false)
    }

    /** 保存校准。结果不可信时不保存，留在校准里并标记 [CalibrationDraft.rejected]。 */
    fun saveCalibration() {
        val info = display.value ?: return
        val draft = controls.value.calibration ?: return
        val pxPerMm = RulerMath.calibrate(draft.linePx, draft.referenceMm, info)
        if (pxPerMm == null) {
            updateDraft { it.copy(rejected = true) }
            return
        }
        calibrations.update { (it ?: emptyMap()) + (info.key to pxPerMm) }
        store.save(info.key, pxPerMm)
        controls.update { it.copy(calibration = null) }
    }

    fun cancelCalibration() = controls.update { it.copy(calibration = null) }

    /** 删掉这块屏幕的校准，回到系统报告的密度。 */
    fun resetCalibration() {
        val info = display.value ?: return
        calibrations.update { (it ?: emptyMap()) - info.key }
        store.save(info.key, null)
        controls.update { it.copy(calibration = null) }
    }

    private fun currentScale(): RulerScale? {
        val info = display.value ?: return null
        val stored = calibrations.value ?: return null
        return RulerMath.scaleFor(info, stored[info.key])
    }

    private fun updateDraft(transform: (CalibrationDraft) -> CalibrationDraft) =
        controls.update { c -> c.calibration?.let { c.copy(calibration = transform(it)) } ?: c }

    /** 照现在的比例，[mm] 应该在离零线多少像素处；放不下时放到直尺区底。 */
    private fun expectedLine(mm: Float, pxPerMm: Float, usablePx: Float): Float =
        (mm * pxPerMm).coerceIn(MIN_LINE_PX, usablePx.coerceAtLeast(MIN_LINE_PX))

    /** 自定长度的初值：50 mm，直尺区放不下时取放得下的整厘米。 */
    private fun fittingCustom(usablePx: Float, pxPerMm: Float): Float {
        val maxMm = RulerMath.maxLengthMm(usablePx, pxPerMm) / RulerMath.FIT_MARGIN
        val whole = (maxMm / 10f).toInt() * 10f
        return whole.coerceIn(RulerMath.MIN_CUSTOM_MM, RulerMath.DEFAULT_CUSTOM_MM)
    }

    private companion object {
        /** 校准横线离零线至少这么多像素（太短的参照物没法校准）。 */
        const val MIN_LINE_PX = 1f
    }
}
