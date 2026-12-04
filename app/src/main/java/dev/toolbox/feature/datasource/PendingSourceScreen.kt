package dev.toolbox.feature.datasource

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.ViewModel
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 还没有自己详情页的数据源。现在只剩 GNSS 状态（卫星列表，天空图读它；目录的列表里不出现，
 * 只可能从工具页的「背后的数据源」点进来）。以后目录里加了数据源、还没接上时也落到这里。
 */
data class PendingSourceUiState(
    val id: DataSourceId,
    val tools: List<ToolChip> = emptyList(),
)

/** 内容都是静态的，构造时定好。 */
class PendingSourceViewModel(id: DataSourceId, catalog: ToolCatalog, hardware: HardwareInventory) : ViewModel() {
    val state = PendingSourceUiState(
        id = id,
        tools = toolChips(catalog.usingSource(id)) { hardware.supports(it) },
    )
}

@Composable
internal fun PendingSourceRoute(id: DataSourceId, nav: AppNavigator) {
    val vm = appViewModel(key = "pending:" + id.name) { PendingSourceViewModel(id, it.catalog, it.hardware) }
    PendingSourceScreen(vm.state, onBack = nav::back, onTool = nav::openTool)
}

/** 没有详情页的数据源：名称、说明（这一版还没接入）、参照、用到它的工具。不订阅、不申请权限，没有曲线和按钮。 */
@Composable
fun PendingSourceScreen(
    state: PendingSourceUiState,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
) {
    ToolScaffold(
        title = stringResource(state.id.title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        sectionGap = ToolboxDimens.SectionGapCompact,
    ) {
        StatusPanel(stringResource(R.string.datasource_blocked_title), stringResource(R.string.datasource_pending))
        state.id.reference?.let { NoteBar(stringResource(it), label = stringResource(R.string.ui_note_reference)) }
        UsedByRow(state.tools, onTool)
    }
}

// ── 预览 ──

@Preview(name = "数据源 · 待接入（GNSS 状态）", widthDp = 390, heightDp = 700)
@Composable
private fun PendingGnssPreview() {
    ToolboxTheme(reducedMotion = true) {
        PendingSourceScreen(
            PendingSourceUiState(DataSourceId.GNSS, toolChips(ToolCatalog.usingSource(DataSourceId.GNSS)) { true }),
            onBack = {},
            onTool = {},
        )
    }
}
