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

/** 量什么：两条线夹住的长度，或者套住一个圆量直径。 */
enum class RulerMode { LENGTH, CIRCLE }

/**
 * 直尺页面的状态。
 *
 * @property topMm / bottomMm 两条测量线离零刻度多远（毫米），上面的不会越过下面的。页面按直尺区的长度再夹一次。
 * @property circleMm 圆的直径（毫米）。
 * @property scale 换算比例；屏幕信息或存着的校准还没读到时为 null（先不画刻度）。
 * @property draftPxPerMm 正在校准时，照现在卡片框的大小算出的「每毫米多少像素」；没在校准时为 null。
 */
data class RulerUiState(
    val mode: RulerMode = RulerMode.LENGTH,
    val topMm: Float = DEFAULT_TOP_MM,
    val bottomMm: Float = DEFAULT_BOTTOM_MM,
    val circleMm: Float = DEFAULT_CIRCLE_MM,
    val scale: RulerScale? = null,
    val draftPxPerMm: Float? = null,
) {
    val lengthMm: Float get() = bottomMm - topMm

    companion object {
        /** 打开时夹着 5 cm。 */
        const val DEFAULT_TOP_MM = 20f
        const val DEFAULT_BOTTOM_MM = 70f

        /** 比一元硬币（25 mm）大一点。 */
        const val DEFAULT_CIRCLE_MM = 30f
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

    private val display = MutableStateFlow<RulerDisplay?>(null)

    /** 存着的校准，按屏幕的键；还没读出来时为 null。 */
    private val calibrations = MutableStateFlow<Map<String, Float>?>(null)

    /** 页面上能改的部分；[RulerUiState.scale] 不在这里填。 */
    private val controls = MutableStateFlow(RulerUiState(mode = options.choice(OptionKey.MODE, RulerMode.LENGTH)))

    init {
        viewModelScope.launch(io) {
            val stored = store.load()
            calibrations.update { it ?: stored }
        }
    }

    val state: StateFlow<RulerUiState> =
        combine(display, calibrations, controls) { d, c, k ->
            k.copy(scale = if (d != null && c != null) RulerMath.scaleFor(d, c[d.key]) else null)
        }.stateInScreen(viewModelScope, controls.value)

    /** 页面拿到的屏幕信息（进入时、换屏或换分辨率时）。 */
    fun onDisplay(info: RulerDisplay) {
        display.value = info
    }

    fun selectMode(mode: RulerMode) {
        controls.update { it.copy(mode = mode) }
        options.put(OptionKey.MODE, mode)
    }

    /** 移动一条测量线；碰到另一条就停住。 */
    fun moveEdge(edge: RulerEdge, mm: Float) {
        if (!mm.isFinite()) return
        controls.update {
            when (edge) {
                RulerEdge.TOP -> it.copy(topMm = mm.coerceIn(0f, it.bottomMm))
                RulerEdge.BOTTOM -> it.copy(bottomMm = mm.coerceAtLeast(it.topMm))
            }
        }
    }

    /** 改圆的直径（页面已经按屏幕放得下的大小夹过）。 */
    fun setCircle(mm: Float) {
        if (!mm.isFinite()) return
        controls.update { it.copy(circleMm = mm.coerceAtLeast(RulerMath.MIN_CIRCLE_MM)) }
    }

    /** 开始校准：卡片框先按现在的比例画。 */
    fun startCalibration() {
        val scale = currentScale() ?: return
        controls.update { it.copy(draftPxPerMm = scale.pxPerMm) }
    }

    /** 拖动卡片框的下边：照它的大小算出的比例，夹在可信的范围里。 */
    fun setDraft(pxPerMm: Float) {
        val info = display.value ?: return
        if (!pxPerMm.isFinite()) return
        controls.update { if (it.draftPxPerMm == null) it else it.copy(draftPxPerMm = pxPerMm.coerceIn(RulerMath.calibrationRange(info))) }
    }

    fun saveCalibration() {
        val info = display.value ?: return
        val pxPerMm = controls.value.draftPxPerMm ?: return
        store(info, pxPerMm)
    }

    fun cancelCalibration() = controls.update { it.copy(draftPxPerMm = null) }

    /** 删掉这块屏幕的校准，回到系统报告的密度。 */
    fun resetCalibration() {
        store(display.value ?: return, null)
    }

    private fun store(info: RulerDisplay, pxPerMm: Float?) {
        calibrations.update { (it ?: emptyMap()).let { all -> if (pxPerMm == null) all - info.key else all + (info.key to pxPerMm) } }
        store.save(info.key, pxPerMm)
        controls.update { it.copy(draftPxPerMm = null) }
    }

    private fun currentScale(): RulerScale? {
        val info = display.value ?: return null
        val stored = calibrations.value ?: return null
        return RulerMath.scaleFor(info, stored[info.key])
    }
}
