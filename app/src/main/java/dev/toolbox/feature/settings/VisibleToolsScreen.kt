package dev.toolbox.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.SettingGroupLabel
import dev.toolbox.ui.components.SwitchRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageSettled

/** 设置里的「显示的工具」。 */
@Composable
fun VisibleToolsRoute(nav: AppNavigator) {
    val vm = appViewModel { VisibleToolsViewModel(it.catalog, it.hardware, it.settings) }
    val state by vm.state.collectAsStateWithLifecycle()
    VisibleToolsScreen(state, onBack = nav::back, onShowUnsupported = vm::setShowUnsupported, onShown = vm::setShown)
}

/** 逐个打开、关掉工具。关掉的不在分类页里，也搜不到。 */
@Composable
fun VisibleToolsScreen(
    state: VisibleToolsUiState,
    onBack: () -> Unit,
    onShowUnsupported: (Boolean) -> Unit,
    onShown: (ToolId, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 五十几行开关一次建完要几十毫秒，正好卡在页面滑进来的时候：先建铺满一屏的，看不见的等页面停稳了再接在下面
    val settled by rememberPageSettled()
    val groups = if (settled) state.groups else state.firstGroups(rowsPerScreen())
    ToolScaffold(
        title = stringResource(R.string.settings_tools),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
    ) {
        if (state.unsupported > 0) {
            SettingGroup {
                SwitchRow(
                    title = stringResource(R.string.settings_unsupported),
                    checked = state.showUnsupported,
                    onCheckedChange = onShowUnsupported,
                    note = stringResource(R.string.settings_unsupported_note),
                )
            }
        }
        groups.forEach { group ->
            key(group.category) {
                SettingGroupLabel(stringResource(group.category.title))
                SettingGroup {
                    group.tools.forEach { item ->
                        // 缺硬件的工具打开时会插进来几行，键跟着工具走，别的行不用重建
                        key(item.tool.id) {
                            SwitchRow(stringResource(item.tool.name), item.shown, { onShown(item.tool.id, it) })
                        }
                    }
                }
            }
        }
    }
}

/** 一屏最多露出几行，往多里算：一行不会比触控区还矮。 */
@Composable
private fun rowsPerScreen(): Int =
    LocalWindowInfo.current.containerSize.height / with(LocalDensity.current) { ToolboxDimens.MinTouchTarget.roundToPx() } + 1

// ── 预览 ──

@Preview(name = "显示的工具", widthDp = 412, heightDp = 892, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "显示的工具 · 窄屏大字", widthDp = 360, heightDp = 780, fontScale = 1.3f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun VisibleToolsPreview() = ToolboxTheme(reducedMotion = true) {
    val hardware = HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.CONSUMER_IR - Hardware.TOF)
    VisibleToolsScreen(
        state = VisibleToolsUiState.of(AppPreferences(hiddenTools = setOf(ToolId.BARCODE)), ToolCatalog, hardware),
        onBack = {}, onShowUnsupported = {}, onShown = { _, _ -> },
    )
}

@Preview(name = "显示的工具 · 不缺硬件", widthDp = 412, heightDp = 892, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun VisibleToolsCompletePreview() = ToolboxTheme(reducedMotion = true) {
    VisibleToolsScreen(
        state = VisibleToolsUiState.of(AppPreferences(), ToolCatalog, HardwareInventory.EVERYTHING),
        onBack = {}, onShowUnsupported = {}, onShown = { _, _ -> },
    )
}
