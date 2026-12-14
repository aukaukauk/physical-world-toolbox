package dev.toolbox.feature.category

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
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
import dev.toolbox.ui.components.TileGrid
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 分类页入口。签名固定，导航图直接调用。 */
@Composable
fun CategoryRoute(category: Category, nav: AppNavigator) {
    val vm = appViewModel(key = category.name) { CategoryViewModel(category, it.catalog, it.sources, it.settings.showUnsupported) }
    val state by vm.state.collectAsStateWithLifecycle()
    // 深色实时卡的传感器等页面展开完再订阅：转场里卡片写「—」，不在容器变换中间打开传感器、刷新读数
    val live = vm.live.collectAsStateWhenSettled()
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
 * 栏标题旁是权限标签，一栏是单数张时最后一张横跨整行；最后是「背后的数据源」药丸。
 * 骨架用 [ToolScaffold]（没有底部操作行）：顶栏固定，下面的内容可以滚动，一直滚到屏幕底边（手势条后面）。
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
    ToolScaffold(
        title = stringResource(R.string.category_breadcrumb, categoryName),
        onBack = onBack,
        backContentDescription = stringResource(R.string.category_back),
        sectionGap = ToolboxDimens.SectionGapCompact,
        titleStyle = ToolboxTheme.typography.sectionLabel,
        titleColor = colors.inkSecondary,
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
                SectionTitle(text = stringResource(section.title))
                // 一栏是单数张时，最后一张横跨整行（横排版式），不在半行里孤零零地放一张
                TileGrid(itemCount = section.cards.size, widenLast = true) { i ->
                    val card = section.cards[i]
                    CatalogToolTile(
                        card = card,
                        onTool = onTool,
                        liveValue = liveText.takeIf { state.liveTile?.tool == card.tool.id },
                        wide = isWide,
                    )
                }
            }
        }
        if (state.sources.isNotEmpty()) {
            // 药丸自带上下各 4 dp 的透明触控边，标题和药丸之间看起来还是 8
            Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.TileGap - 4.dp)) {
                SectionTitle(text = stringResource(R.string.category_sources_title))
                SourcePills(state.sources, state.category, onSource)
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
 * 「背后的数据源」。圆点用本页分类色（新稿如此：数据源属于别的分类时也用本页的颜色）。
 * 本机没有的、这一轮不接的画成灰的、不可点，读屏念「名称，待做 / 本机没有」。
 */
@Composable
private fun SourcePills(pills: List<SourcePillUi>, category: Category, onSource: (DataSourceId) -> Unit) {
    val dot = category.color.container
    PillRow {
        pills.forEach { pill ->
            SourcePill(
                text = stringResource(pill.source.title),
                onClick = { onSource(pill.source) },
                dotColor = dot,
                enabled = pill.status == SourcePillStatus.AVAILABLE,
                disabledReason = when (pill.status) {
                    SourcePillStatus.AVAILABLE -> null
                    SourcePillStatus.PENDING -> stringResource(R.string.category_source_pending)
                    SourcePillStatus.ABSENT -> stringResource(R.string.category_source_absent)
                },
            )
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

@Preview(name = "分类页 · 光学", widthDp = 390, heightDp = 1500)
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

// 正常字号下最窄的常见屏幕：每个分类里每张卡的说明都只占一行
@Preview(name = "分类页 · 光学 · 360 dp", widthDp = 360, heightDp = 1100, device = "spec:width=360dp,height=1100dp,dpi=320")
@Composable
private fun CategoryScreenLightNarrowPreview() = NarrowPreview(Category.LIGHT_COLOR)

@Preview(name = "分类页 · 声学 · 360 dp", widthDp = 360, heightDp = 1000, device = "spec:width=360dp,height=1000dp,dpi=320")
@Composable
private fun CategoryScreenSoundNarrowPreview() = NarrowPreview(Category.SOUND)

@Preview(name = "分类页 · 惯性 · 360 dp", widthDp = 360, heightDp = 1000, device = "spec:width=360dp,height=1000dp,dpi=320")
@Composable
private fun CategoryScreenMotionNarrowPreview() = NarrowPreview(Category.MOTION)

@Preview(name = "分类页 · 定位 · 360 dp", widthDp = 360, heightDp = 1100, device = "spec:width=360dp,height=1100dp,dpi=320")
@Composable
private fun CategoryScreenPositionNarrowPreview() = NarrowPreview(Category.POSITION)

@Preview(name = "分类页 · 射频 · 360 dp", widthDp = 360, heightDp = 1700, device = "spec:width=360dp,height=1700dp,dpi=320")
@Composable
private fun CategoryScreenWirelessNarrowPreview() = NarrowPreview(Category.WIRELESS)

@Preview(name = "分类页 · 综合 · 360 dp", widthDp = 360, heightDp = 700, device = "spec:width=360dp,height=700dp,dpi=320")
@Composable
private fun CategoryScreenOtherNarrowPreview() = NarrowPreview(Category.OTHER)

@Preview(name = "分类页 · 设备本体 · 360 dp", widthDp = 360, heightDp = 700, device = "spec:width=360dp,height=700dp,dpi=320")
@Composable
private fun CategoryScreenDeviceNarrowPreview() = NarrowPreview(Category.DEVICE)

@Composable
private fun NarrowPreview(category: Category) {
    ToolboxTheme(reducedMotion = true) {
        CategoryScreen(
            buildCategoryUiState(category, ToolCatalog, HardwareInventory.EVERYTHING, LiveTile.entries),
            live = { null },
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

@Preview(name = "分类页 · 惯性", widthDp = 390, heightDp = 1100)
@Composable
private fun CategoryScreenMotionPreview() {
    ToolboxTheme(reducedMotion = true) {
        CategoryScreen(
            buildCategoryUiState(Category.MOTION, ToolCatalog, HardwareInventory.EVERYTHING, LiveTile.entries),
            live = { 0.6f },
            onBack = {},
            onTool = {},
            onSource = {},
        )
    }
}

@Preview(name = "分类页 · 综合", widthDp = 390, heightDp = 844)
@Composable
private fun CategoryScreenOtherPreview() {
    ToolboxTheme(reducedMotion = true) {
        CategoryScreen(
            buildCategoryUiState(Category.OTHER, ToolCatalog, HardwareInventory.EVERYTHING),
            live = { null },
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
