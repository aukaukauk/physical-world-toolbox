package dev.toolbox.feature.category

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.SectionTitle
import dev.toolbox.ui.components.ToolTopBar
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 分类页入口。签名固定，导航图直接调用。 */
@Composable
fun CategoryRoute(category: Category, nav: AppNavigator) {
    val vm = appViewModel(key = category.name) { CategoryViewModel(category, it.catalog, it.hardware) }
    val state by vm.state.collectAsStateWithLifecycle()
    CategoryScreen(state, onBack = nav::back, onTool = nav::openTool)
}

/**
 * 分类页（原型 Category.dc.html，七个分类共用）：
 * 顶栏面包屑「工具 / 分类」，分类色头部（名称、工具数、大号循环图形），
 * 然后按「测量 / 发出」分栏的两列工具卡。整页内容可以滚动。
 */
@Composable
fun CategoryScreen(
    state: CategoryUiState,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val categoryName = stringResource(state.category.title)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(ToolboxDimens.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGap),
    ) {
        ToolTopBar(
            title = stringResource(R.string.category_breadcrumb, categoryName),
            onBack = onBack,
            backContentDescription = stringResource(R.string.action_back),
            titleStyle = ToolboxTheme.typography.sectionLabel,
            titleColor = colors.inkSecondary,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGap),
        ) {
            CategoryHeader(state, categoryName)
            state.groups.forEach { group ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle(
                        text = stringResource(group.direction.title),
                        tag = group.permissionNote?.let { permissionNoteText(it) },
                    )
                    ToolCardGrid(group.cards, onTool)
                }
            }
        }
    }
}

@Composable
private fun CategoryHeader(state: CategoryUiState, categoryName: String) {
    val color = state.category.color
    val counts = state.directionCounts
    val subtitle = if (counts != null) {
        stringResource(R.string.category_tool_count_split, state.toolCount, counts.first, counts.second)
    } else {
        stringResource(R.string.category_tool_count, state.toolCount)
    }
    InstrumentPanel(
        containerColor = color.container,
        contentPadding = PaddingValues(horizontal = ToolboxDimens.PanelPadding, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = categoryName,
                    style = ToolboxTheme.typography.displayTitle,
                    color = color.content,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = subtitle,
                    style = ToolboxTheme.typography.sectionLabel,
                    color = color.onContainerSecondary,
                )
            }
            Box(Modifier.padding(start = 12.dp)) {
                CategoryGlyph(state.category, large = true)
            }
        }
    }
}

@Composable
private fun permissionNoteText(note: GroupPermissionNote): String = when (note) {
    GroupPermissionNote.None -> stringResource(R.string.category_no_permission)
    is GroupPermissionNote.Requires -> stringResource(
        R.string.category_needs_permission,
        note.permissions.map { stringResource(it.label) }
            .joinToString(stringResource(R.string.category_permission_separator)),
    )
}

@Preview(name = "分类页 · 声音", widthDp = 390, heightDp = 844)
@Composable
private fun CategoryScreenSoundPreview() {
    ToolboxTheme(reducedMotion = true) {
        CategoryScreen(
            buildCategoryUiState(Category.SOUND, ToolCatalog, HardwareInventory.EVERYTHING),
            onBack = {},
            onTool = {},
        )
    }
}

@Preview(name = "分类页 · 位置（窄屏大字）", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun CategoryScreenPositionPreview() {
    ToolboxTheme(reducedMotion = true) {
        CategoryScreen(
            buildCategoryUiState(
                Category.POSITION,
                ToolCatalog,
                HardwareInventory(HardwareInventory.EVERYTHING.present - dev.toolbox.core.catalog.Hardware.BAROMETER),
            ),
            onBack = {},
            onTool = {},
        )
    }
}

@Preview(name = "分类页 · 设备本体", widthDp = 390, heightDp = 844)
@Composable
private fun CategoryScreenDevicePreview() {
    ToolboxTheme(reducedMotion = true) {
        CategoryScreen(
            buildCategoryUiState(Category.DEVICE, ToolCatalog, HardwareInventory.EVERYTHING),
            onBack = {},
            onTool = {},
        )
    }
}
