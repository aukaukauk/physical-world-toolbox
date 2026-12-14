package dev.toolbox.feature.checkup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.settings.AppSettings
import dev.toolbox.core.source.HardwareInventory
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 设备本体里的「硬件体检」页：报告是启动时查好的，这一页只负责「缺硬件的工具显示不显示」。 */
class CheckupViewModel(
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    private val settings: AppSettings,
) : ViewModel() {
    val report: CheckupReport = buildCheckupReport(catalog, hardware.present)

    val showUnsupported: StateFlow<Boolean> = settings.showUnsupported

    fun setShowUnsupported(show: Boolean) = settings.setShowUnsupported(show)
}

/**
 * 首次启动的体检流程：说明 → 体检中 → 报告。
 *
 * 硬件清单启动时已经查好（只读系统声明，毫秒级），「体检中」这一步是把结果一组一组亮出来，每组隔 [stepMillis]。
 *
 * @param stepMillis 每组之间的间隔；单元测试里传 0。
 */
class OnboardingViewModel(
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    private val settings: AppSettings,
    private val stepMillis: Long = 380L,
) : ViewModel() {
    private val report = buildCheckupReport(catalog, hardware.present)

    private val _state = MutableStateFlow(OnboardingUiState(OnboardingPhase.INTRO, report))
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    /** 开始体检。已经开始或做完了再点不起作用。 */
    fun start() {
        if (_state.value.phase != OnboardingPhase.INTRO) return
        _state.update { it.copy(phase = OnboardingPhase.CHECKING, checkedGroups = 0) }
        viewModelScope.launch {
            for (done in 1..report.groups.size) {
                delay(stepMillis)
                _state.update { it.copy(checkedGroups = done) }
            }
            delay(stepMillis)
            _state.update { it.copy(phase = OnboardingPhase.REPORT) }
        }
    }

    /** 看完报告：记下来，以后启动直接进首页。 */
    fun finish() = settings.markOnboarded()
}
