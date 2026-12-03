package dev.toolbox.feature.category

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.feature.home.LiveTile
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CategoryBanner
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.SectionTitle
import dev.toolbox.ui.components.SourcePill
import dev.toolbox.ui.components.ToolTopBar
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 分类页入口。签名固定，导航图直接调用。 */
@Composable
fun CategoryRoute(category: Category, nav: AppNavigator) {
    val vm = appViewModel(key = category.name) { CategoryViewModel(category, it.catalog, it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    val live = vm.live.collectAsStateWithLifecycle()
    CategoryScreen(
        state = state,
        live = { live.value },
        onBack = nav::back,
        onTool = nav::openTool,
        onSource = { nav.openDataSource(it) },
    )
}

/**
 * 分类页（新稿 Category.dc.html 和 Cat*.dc.html，七个分类共用）：
 * 顶栏返回和面包屑「工具 / 分类」；分类色头部（名称、统计、分类图标）；按目录分栏的两列工具卡，
 * 栏标题旁是权限标签；最后是「背后的数据源」药丸。顶栏固定，下面的内容可以滚动。
 *
 * @param live 深色实时卡的读数。传函数：读数变化时只重组卡片里显示读数的那一行。
 */
@Composable
fun CategoryScreen(
    state: CategoryUiState,
    live: () -> Float?,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    onSource: (DataSourceId) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val categoryName = stringResource(state.category.title)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(ToolboxDimens.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact),
    ) {
        ToolTopBar(
            title = stringResource(R.string.category_breadcrumb, categoryName),
            onBack = onBack,
            backContentDescription = stringResource(R.string.category_back),
            titleStyle = ToolboxTheme.typography.sectionLabel,
            titleColor = colors.inkSecondary,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact),
        ) {
            val resources = LocalResources.current
            CategoryBanner(
                title = categoryName,
                subtitle = state.header.format { id, args -> resources.getString(id, *args) },
                color = state.category.color,
                icon = state.category.icon,
            )
            val liveText = liveTextOf(state.liveTile, live)
            state.sections.forEach { section ->
                Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.TileGap)) {
                    SectionTitle(
                        text = stringResource(section.title),
                        tag = section.note?.let { stringResource(it) },
                    )
                    ToolCardGrid(
                        cards = section.cards,
                        onTool = onTool,
                        liveValue = { card -> liveText.takeIf { state.liveTile?.tool == card.tool.id } },
                    )
                }
            }
            if (state.sources.isNotEmpty()) {
                // 药丸自带上下各 4 dp 的透明触控边，标题和药丸之间看起来还是 8
                Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.TileGap - 4.dp)) {
                    SectionTitle(
                        text = stringResource(R.string.category_sources_title),
                        tag = stringResource(R.string.category_sources_tag),
                    )
                    SourcePills(state.sources, state.category, onSource)
                }
            }
        }
    }
}

/** 深色实时卡上的文字：「318 lux」「0.6°」「247°」；还没有读数时「—」。 */
@Composable
private fun liveTextOf(tile: LiveTile?, live: () -> Float?): () -> String {
    val luxUnit = stringResource(R.string.unit_lux)
    val missing = stringResource(R.string.value_missing)
    return { live()?.let { v -> tile?.let { CategoryLiveFormat.text(it, v, luxUnit) } } ?: missing }
}

/**
 * 「背后的数据源」。圆点用本页分类色（新稿如此：尺寸页的加速度计也是绿点）。
 * 本机没有的、这一轮不接的画成灰的、不可点；`SourcePill` 没有不可点的状态，这里按它的尺寸另画。
 */
@Composable
private fun SourcePills(pills: List<SourcePillUi>, category: Category, onSource: (DataSourceId) -> Unit) {
    val dot = category.color.container
    PillRow {
        pills.forEach { pill ->
            val name = stringResource(pill.source.title)
            when (pill.status) {
                SourcePillStatus.AVAILABLE -> SourcePill(name, onClick = { onSource(pill.source) }, dotColor = dot)
                SourcePillStatus.PENDING -> InactiveSourcePill(name, stringResource(R.string.category_source_pending))
                SourcePillStatus.ABSENT -> InactiveSourcePill(name, stringResource(R.string.category_source_absent))
            }
        }
    }
}

/** 灰的数据源药丸：浅灰底、次要文字色、灰圆点，不可点。读屏念「名称，待做 / 本机没有」。 */
@Composable
private fun InactiveSourcePill(text: String, reason: String) {
    val colors = ToolboxTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .semantics(mergeDescendants = true) { stateDescription = reason },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .padding(vertical = 4.dp)
                .clip(ToolboxTheme.shapes.pill)
                .background(colors.track)
                .heightIn(min = 40.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(colors.barInactive),
            )
            Text(text, style = ToolboxTheme.typography.sectionLabel, color = colors.inkSecondary)
        }
    }
}

// ── 预览 ──

@Preview(name = "分类页 · 声音", widthDp = 390, heightDp = 844)
@Composable
private fun CategoryScreenSoundPreview() {
    ToolboxTheme(reducedMotion = true) {
        CategoryScreen(
            buildCategoryUiState(Category.SOUND, ToolCatalog, HardwareInventory.EVERYTHING, LiveTile.entries),
            live = { null },
            onBack = {},
            onTool = {},
            onSource = {},
        )
    }
}

@Preview(name = "分类页 · 光与色", widthDp = 390, heightDp = 844)
@Composable
private fun CategoryScreenLightPreview() {
    ToolboxTheme(reducedMotion = true) {
        CategoryScreen(
            buildCategoryUiState(Category.LIGHT_COLOR, ToolCatalog, HardwareInventory.EVERYTHING, LiveTile.entries),
            live = { 318f },
            onBack = {},
            onTool = {},
            onSource = {},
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
                HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.BAROMETER),
                LiveTile.entries,
            ),
            live = { 247f },
            onBack = {},
            onTool = {},
            onSource = {},
        )
    }
}

@Preview(name = "分类页 · 设备本体", widthDp = 390, heightDp = 844)
@Composable
private fun CategoryScreenDevicePreview() {
    ToolboxTheme(reducedMotion = true) {
        CategoryScreen(
            buildCategoryUiState(Category.DEVICE, ToolCatalog, HardwareInventory.EVERYTHING),
            live = { null },
            onBack = {},
            onTool = {},
            onSource = {},
        )
    }
}
