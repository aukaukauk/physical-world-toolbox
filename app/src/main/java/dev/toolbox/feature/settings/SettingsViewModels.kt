package dev.toolbox.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.settings.AppSettings
import dev.toolbox.core.settings.ToolOptionStore
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.home.HomeTiles
import dev.toolbox.feature.home.LiveReadings
import dev.toolbox.feature.home.LiveTile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** 设置页。选项改了立即生效、立即存。 */
class SettingsViewModel(
    catalog: ToolCatalog,
    sources: DataSources,
    private val settings: AppSettings,
    private val options: ToolOptionStore,
) : ViewModel() {
    private val tiles = LiveTile.available(LiveReadings.present(sources))

    val state: StateFlow<SettingsUiState> = settings.preferences
        .map { SettingsUiState.of(it, catalog, sources.hardware, tiles) }
        .stateInScreen(viewModelScope, SettingsUiState.of(settings.preferences.value, catalog, sources.hardware, tiles))

    /** 关掉时把记下的都忘掉，再打开从头记起。 */
    fun setRememberOptions(on: Boolean) {
        settings.update { it.copy(rememberOptions = on) }
        if (!on) options.clear()
    }

    fun setHaptics(on: Boolean) = settings.update { it.copy(haptics = on) }

    fun setHighContrast(on: Boolean) = settings.update { it.copy(highContrast = on) }

    fun setReducedMotion(on: Boolean) = settings.update { it.copy(reducedMotion = on) }
}

/** 「显示的工具」。 */
class VisibleToolsViewModel(
    catalog: ToolCatalog,
    hardware: HardwareInventory,
    private val settings: AppSettings,
) : ViewModel() {
    val state: StateFlow<VisibleToolsUiState> = settings.preferences
        .map { VisibleToolsUiState.of(it, catalog, hardware) }
        .stateInScreen(viewModelScope, VisibleToolsUiState.of(settings.preferences.value, catalog, hardware))

    fun setShowUnsupported(show: Boolean) = settings.update { it.copy(showUnsupported = show) }

    fun setShown(id: ToolId, shown: Boolean) = settings.update { it.withTool(id, shown) }
}

/** 「首页读数」。这一页开着时全部候选的传感器都开着，好让每一行显示现在的值；离开就停。 */
class HomeTilesViewModel(
    sources: DataSources,
    private val settings: AppSettings,
) : ViewModel() {
    private val present = LiveReadings.present(sources)

    /** 本机能显示的读数，就是下面的候选。 */
    val available: List<LiveTile> = LiveTile.available(present)

    val tiles: StateFlow<List<LiveTile>> = settings.preferences
        .map { HomeTiles.resolve(it.homeTiles, available) }
        .stateInScreen(viewModelScope, HomeTiles.resolve(settings.preferences.value.homeTiles, available))

    val live: StateFlow<Map<LiveTile, Float>> = LiveReadings.of(available, sources, present)
        .flowOn(Dispatchers.Default)
        .stateInScreen(viewModelScope, emptyMap())

    fun choose(slot: Int, tile: LiveTile) = settings.update { prefs ->
        prefs.copy(homeTiles = HomeTiles.put(HomeTiles.resolve(prefs.homeTiles, available), slot, tile).map { it.name })
    }
}
