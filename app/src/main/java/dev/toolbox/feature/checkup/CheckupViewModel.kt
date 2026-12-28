package dev.toolbox.feature.checkup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.settings.AppSettings
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.HardwareInventory
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 设备本体里的「硬件体检」页：报告是启动时查好的，另外看一眼缺硬件的工具现在显示不显示。
 * 「声音」那一栏的测量在 `AudioCheckViewModel`。
 *
 * @param openSound 从电波钟对时进来：直接打开「声音」，不改记住的那一栏。
 */
class CheckupViewModel(
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    settings: AppSettings,
    private val options: ToolOptions = ToolOptions.None,
    openSound: Boolean = false,
) : ViewModel() {
    val report: CheckupReport = buildCheckupReport(catalog, hardware.present)

    val preferences: StateFlow<AppPreferences> = settings.preferences

    /** 有扬声器和麦克风才有「声音」那一栏。 */
    val hasSound: Boolean = hardware.has(Hardware.SPEAKER) && hardware.has(Hardware.MICROPHONE)

    private val _tab = MutableStateFlow(
        when {
            !hasSound -> CheckupTab.HARDWARE
            openSound -> CheckupTab.SOUND
            else -> options.choice(OptionKey.VIEW, CheckupTab.HARDWARE)
        },
    )
    val tab: StateFlow<CheckupTab> = _tab.asStateFlow()

    fun selectTab(tab: CheckupTab) {
        if (!hasSound) return
        _tab.value = tab
        options.put(OptionKey.VIEW, tab)
    }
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
