package dev.toolbox.feature.exposure

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.measure.OneEuroState
import dev.toolbox.core.measure.Smoothing
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SmoothedFrame
import dev.toolbox.core.source.oneEuro
import dev.toolbox.core.source.smoothPerFrame
import dev.toolbox.core.stateInScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/**
 * 曝光计算的界面状态（纯数据）。
 *
 * @property available 有没有光线传感器。
 * @property lux 用来算的照度：锁定时是锁定那一刻的值；还没有读数时为 null。
 * @property locked 锁定测光：照度不再跟着变，方便调 ISO 和光圈。
 */
data class ExposureUiState(
    val available: Boolean = true,
    val lux: Float? = null,
    val locked: Boolean = false,
    val isoIndex: Int = 0,
    val apertureIndex: Int = ExposureMath.DEFAULT_APERTURE_INDEX,
) {
    val iso: Int get() = ExposureMath.ISO_OPTIONS[isoIndex]
    val apertureLabel: String get() = ExposureMath.APERTURE_LABELS[apertureIndex]
    val ev100: Double? get() = lux?.let(ExposureMath::ev100)
    val shutter: StandardShutter? get() = lux?.let { ExposureMath.shutter(it, iso, apertureIndex) }
    val canOpenAperture: Boolean get() = apertureIndex > 0
    val canCloseAperture: Boolean get() = apertureIndex < ExposureMath.APERTURE_LABELS.lastIndex
}

class ExposureViewModel(sources: DataSources) : ViewModel() {

    private val source = sources.sensor(DataSourceId.LIGHT)

    private data class Controls(
        val locked: Boolean = false,
        val lockedLux: Float? = null,
        val isoIndex: Int = 0,
        val apertureIndex: Int = ExposureMath.DEFAULT_APERTURE_INDEX,
    )

    private val controls = MutableStateFlow(Controls())

    @Volatile
    private var lastLux: Float? = null

    /**
     * 平滑后的照度（和测光表同一组参数 [Smoothing.LUX]），每秒最多刷新 60 次，快门速度跟着走。每条读数都进滤波器
     * （在 Default 上）；读数停下来后照样每帧发，直到走到最后一条读数。锁定时锁的是当时显示的值。
     */
    private val lux = (source?.readings ?: emptyFlow())
        .smoothPerFrame(oneEuro<SensorReading>(Smoothing.LUX) { r -> r.x.takeIf { it.isFinite() } })
        .map<SmoothedFrame<OneEuroState>, Float?> { f -> f.state.at(f.nanos).also { lastLux = it } }
        .flowOn(Dispatchers.Default)
        .onStart { emit(lastLux) }

    val state: StateFlow<ExposureUiState> = combine(lux, controls) { live, c ->
        ExposureUiState(
            available = source != null,
            lux = if (c.locked) c.lockedLux else live,
            locked = c.locked,
            isoIndex = c.isoIndex,
            apertureIndex = c.apertureIndex,
        )
    }.stateInScreen(viewModelScope, ExposureUiState(available = source != null))

    fun selectIso(index: Int) = controls.update { it.copy(isoIndex = index.coerceIn(0, ExposureMath.ISO_OPTIONS.lastIndex)) }

    fun openAperture() = controls.update { it.copy(apertureIndex = (it.apertureIndex - 1).coerceAtLeast(0)) }

    fun closeAperture() = controls.update {
        it.copy(apertureIndex = (it.apertureIndex + 1).coerceAtMost(ExposureMath.APERTURE_LABELS.lastIndex))
    }

    /** 锁定 / 继续。还没有读数时不锁。 */
    fun toggleLock() = controls.update {
        when {
            it.locked -> it.copy(locked = false, lockedLux = null)
            lastLux != null -> it.copy(locked = true, lockedLux = lastLux)
            else -> it
        }
    }
}
