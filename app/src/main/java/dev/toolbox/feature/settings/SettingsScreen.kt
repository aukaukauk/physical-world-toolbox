package dev.toolbox.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.BuildConfig
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.feature.home.LiveTile
import dev.toolbox.ui.components.LinkRow
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.SettingGroupLabel
import dev.toolbox.ui.components.SwitchRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ValueRow
import dev.toolbox.ui.theme.Appearance
import dev.toolbox.ui.theme.ToolboxTheme

/** 设置页入口。首页右上角的齿轮打开这一页。 */
@Composable
fun SettingsRoute(nav: AppNavigator) {
    val vm = appViewModel { SettingsViewModel(it.catalog, it.sources, it.settings, it.options) }
    val state by vm.state.collectAsStateWithLifecycle()
    SettingsScreen(
        state = state,
        onBack = nav::back,
        onHomeTiles = { nav.openHomeTiles(0) },
        onTools = nav::openVisibleTools,
        onRememberOptions = vm::setRememberOptions,
        onHaptics = vm::setHaptics,
        onHighContrast = vm::setHighContrast,
        onReducedMotion = vm::setReducedMotion,
        onCheckup = { nav.openTool(ToolId.HARDWARE_CHECK) },
        onLicenses = nav::openLicenses,
    )
}

/** 设置页：记不记选项、首页显示什么、无障碍、关于，一屏放下。 */
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onBack: () -> Unit,
    onHomeTiles: () -> Unit,
    onTools: () -> Unit,
    onRememberOptions: (Boolean) -> Unit,
    onHaptics: (Boolean) -> Unit,
    onHighContrast: (Boolean) -> Unit,
    onReducedMotion: (Boolean) -> Unit,
    onCheckup: () -> Unit,
    onLicenses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val preferences = state.preferences
    ToolScaffold(
        title = stringResource(R.string.settings_title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
    ) {
        SettingGroup {
            SwitchRow(stringResource(R.string.settings_remember_options), preferences.rememberOptions, onRememberOptions)
            if (state.homeTiles.isNotEmpty()) {
                LinkRow(
                    title = stringResource(R.string.settings_home_tiles),
                    onClick = onHomeTiles,
                    value = state.homeTiles.map { stringResource(it.label) }
                        .joinToString(stringResource(R.string.settings_home_tiles_separator)),
                )
            }
            LinkRow(
                title = stringResource(R.string.settings_tools),
                onClick = onTools,
                value = stringResource(R.string.settings_tools_value, state.shownTools, state.totalTools),
                valueDescription = stringResource(R.string.settings_tools_description, state.shownTools, state.totalTools),
                numeric = true,
            )
        }
        SettingGroupLabel(stringResource(R.string.settings_accessibility))
        SettingGroup {
            SwitchRow(stringResource(R.string.settings_haptics), preferences.haptics, onHaptics)
            SwitchRow(stringResource(R.string.settings_high_contrast), preferences.highContrast, onHighContrast)
            SwitchRow(stringResource(R.string.settings_reduced_motion), preferences.reducedMotion, onReducedMotion)
        }
        SettingGroupLabel(stringResource(R.string.settings_about))
        SettingGroup {
            LinkRow(stringResource(R.string.tool_hardware_check), onCheckup)
            LinkRow(stringResource(R.string.settings_licenses), onLicenses)
            ValueRow(stringResource(R.string.settings_version), BuildConfig.VERSION_NAME, numeric = true)
        }
    }
}

// ── 预览 ──

@Composable
private fun PreviewSettings(preferences: AppPreferences) = ToolboxTheme(
    reducedMotion = true,
    appearance = Appearance(highContrast = preferences.highContrast),
) {
    SettingsScreen(
        state = SettingsUiState.of(preferences, ToolCatalog, HardwareInventory.EVERYTHING, LiveTile.entries),
        onBack = {}, onHomeTiles = {}, onTools = {}, onRememberOptions = {}, onHaptics = {}, onHighContrast = {},
        onReducedMotion = {}, onCheckup = {}, onLicenses = {},
    )
}

@Preview(name = "设置", widthDp = 412, heightDp = 892, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SettingsPreview() = PreviewSettings(AppPreferences(hiddenTools = setOf(ToolId.BARCODE, ToolId.DICE)))

@Preview(name = "设置 · 高对比度", widthDp = 412, heightDp = 892, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SettingsHighContrastPreview() = PreviewSettings(AppPreferences(haptics = false, highContrast = true, reducedMotion = true))

@Preview(name = "设置 · 窄屏大字", widthDp = 360, heightDp = 780, fontScale = 1.3f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun SettingsNarrowPreview() =
    PreviewSettings(AppPreferences(homeTiles = listOf("BATTERY_TEMPERATURE", "LIGHT", "COMPASS")))
