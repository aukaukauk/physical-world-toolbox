package dev.toolbox.feature.home

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.category.CategoryGlyph
import dev.toolbox.feature.datasource.SourceFormat
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CategoryTile
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.SearchButton
import dev.toolbox.ui.components.SectionLabel
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 首页入口。签名固定，导航图直接调用。 */
@Composable
fun HomeRoute(nav: AppNavigator) {
    val vm = appViewModel { HomeViewModel(it.catalog, it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    val live = vm.live.collectAsStateWithLifecycle()
    HomeScreen(
        state = state,
        live = { live.value },
        onSelectTab = vm::selectTab,
        onTool = nav::openTool,
        onCategory = nav::openCategory,
        onSource = nav::openDataSource,
        // 搜索这一版不做：按钮画出来，点了没反应（任务书「不做的」）
        onSearch = {},
    )
}

/**
 * 首页（原型 Main.dc.html）：标题和搜索、「工具 / 数据源」切换，
 * 工具标签下是三格常用读数和七个分类色块，数据源标签下是本机的数据源列表。整页可以滚动。
 *
 * @param live 实时读数。传函数而不是值：只有显示读数的那几格在读数变化时重组，标题、色块不动。
 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    live: () -> HomeLive,
    onSelectTab: (HomeTab) -> Unit,
    onTool: (ToolId) -> Unit,
    onCategory: (Category) -> Unit,
    onSource: (DataSourceId) -> Unit,
    onSearch: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ToolboxTheme.colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, top = 28.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(ToolboxDimens.HomeSectionGap),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.home_title),
                style = ToolboxTheme.typography.displayTitle,
                color = ToolboxTheme.colors.ink,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            SearchButton(onClick = onSearch, contentDescription = stringResource(R.string.home_search))
        }
        SegmentedToggle(
            labels = listOf(stringResource(R.string.home_tab_tools), stringResource(R.string.home_tab_sources)),
            selectedIndex = state.tab.ordinal,
            onSelect = { onSelectTab(HomeTab.entries[it]) },
        )
        when (state.tab) {
            HomeTab.TOOLS -> ToolsTab(state, live, onTool, onCategory)
            HomeTab.SOURCES -> SourcesTab(state.sources, live, onSource)
        }
    }
}

@Composable
private fun ToolsTab(
    state: HomeUiState,
    live: () -> HomeLive,
    onTool: (ToolId) -> Unit,
    onCategory: (Category) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.HomeSectionGap)) {
        if (state.liveTiles.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionLabel(stringResource(R.string.home_live_label), live = true)
                LiveTiles(state.liveTiles, live, onTool)
            }
        }
        CategoryGrid(state.categories, onCategory)
        RecordCard()
    }
}

/**
 * 「记录」入口（方案 A 底部的深色卡片）。v0.0.1 不做录制，所以是诚实的空状态：
 * 写明现在没有、以后会有；不可点、没有按压反馈；右边的竖条图形静止且变淡，一看就是未启用。
 * 原型里的「12 条 / 最近：声级计…」是示意数据，不照抄。
 */
@Composable
private fun RecordCard() {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val bars = Category.SOUND.color.container
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.ink)
            .semantics(mergeDescendants = true) { disabled() }
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.home_record_title), style = typography.primaryButton, color = colors.onInk)
            Text(stringResource(R.string.home_record_empty), style = typography.label, color = colors.onInkSecondary)
        }
        Canvas(
            Modifier
                .size(width = RecordBarWidth * RecordBarHeights.size + RecordBarGap * (RecordBarHeights.size - 1), height = 32.dp)
                .alpha(RecordGlyphAlpha),
        ) {
            val w = RecordBarWidth.toPx()
            val gap = RecordBarGap.toPx()
            RecordBarHeights.forEachIndexed { i, h ->
                val height = h.dp.toPx()
                drawRoundRect(
                    color = bars,
                    topLeft = Offset(i * (w + gap), size.height - height),
                    size = Size(w, height),
                    cornerRadius = CornerRadius(w / 2f),
                )
            }
        }
    }
}

/** 原型里八根竖条的高度（dp）。 */
private val RecordBarHeights = intArrayOf(12, 20, 16, 28, 32, 22, 14, 18)
private val RecordBarWidth = 5.dp
private val RecordBarGap = 3.dp

/** 未启用：竖条变淡。 */
private const val RecordGlyphAlpha = 0.4f

/** 三格常用读数。只有这里读 [live]，读数变化时只重组这一排。 */
@Composable
private fun LiveTiles(tiles: List<LiveTile>, live: () -> HomeLive, onTool: (ToolId) -> Unit) {
    val values = live()
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        tiles.forEach { tile ->
            val label = stringResource(ToolCatalog[tile.tool].name)
            val onClick = { onTool(tile.tool) }
            when (tile) {
                LiveTile.LIGHT -> ReadingCard(
                    label = label,
                    value = values.lux?.let(HomeFormat::lux) ?: missing,
                    caption = stringResource(R.string.unit_lux),
                    onClick = onClick,
                )
                LiveTile.LEVEL -> ReadingCard(
                    label = label,
                    value = values.tiltDegrees?.let(HomeFormat::tilt) ?: missing,
                    caption = stringResource(R.string.home_tile_level_caption),
                    onClick = onClick,
                )
                LiveTile.COMPASS -> {
                    val heading = values.headingDegrees
                    ReadingCard(
                        label = label,
                        value = heading?.let(HomeFormat::heading) ?: missing,
                        caption = heading?.let { stringResource(HomeFormat.compassPoint(it)) }
                            ?: stringResource(R.string.home_tile_compass_caption),
                        onClick = onClick,
                    )
                }
            }
        }
    }
}

/** 七个分类色块，两列；设备本体单独一行横跨两列（原型的最后一块）。 */
@Composable
private fun CategoryGrid(tiles: List<CategoryTileUi>, onCategory: (Category) -> Unit) {
    val (wide, normal) = tiles.partition { it.category == Category.DEVICE }
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
        normal.chunked(2).forEach { row ->
            ReadingCardRow {
                row.forEach { HomeCategoryTile(it, onCategory, wide = false) }
                if (row.size == 1) Spacer(Modifier)
            }
        }
        wide.forEach { HomeCategoryTile(it, onCategory, wide = true, modifier = Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun HomeCategoryTile(
    tile: CategoryTileUi,
    onCategory: (Category) -> Unit,
    wide: Boolean,
    modifier: Modifier = Modifier,
) {
    val subtitle = if (tile.hasEmit) {
        stringResource(R.string.home_category_tools_emit, tile.toolCount)
    } else {
        stringResource(R.string.home_category_tools, tile.toolCount)
    }
    CategoryTile(
        title = stringResource(tile.category.title),
        subtitle = subtitle,
        color = tile.category.color,
        onClick = { onCategory(tile.category) },
        modifier = modifier,
        wide = wide,
    ) {
        CategoryGlyph(tile.category)
    }
}

@Composable
private fun SourcesTab(
    sources: List<DataSourceId>,
    live: () -> HomeLive,
    onSource: (DataSourceId) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.home_sources_label))
        sources.forEach { id ->
            SourceRow(
                source = id,
                // 麦克风不在列表里采集，也就没有读数
                value = { if (id == DataSourceId.MICROPHONE) null else live().sources[id] },
                showValue = id != DataSourceId.MICROPHONE,
                onClick = { onSource(id) },
            )
        }
    }
}

/** 数据源列表的一行（原型：白底圆角 18，高 52）：分类色圆点、名称、读数、单位。 */
@Composable
private fun SourceRow(
    source: DataSourceId,
    value: () -> Float?,
    showValue: Boolean,
    onClick: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .pressable(onClick = onClick)
            .clip(ToolboxTheme.shapes.row)
            .background(colors.card)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(source.color.container),
        )
        Text(
            text = stringResource(source.title),
            style = typography.segment,
            color = colors.ink,
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 8.dp),
        )
        if (showValue) {
            SourceValue(source, value)
            Text(
                text = source.unit?.let { stringResource(it) }.orEmpty(),
                style = typography.label,
                color = colors.inkSecondary,
                maxLines = 1,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .widthIn(min = 44.dp),
            )
        }
    }
}

/** 读数单独一个可重组的范围：读数变化时只有这一小块重组。 */
@Composable
private fun SourceValue(source: DataSourceId, value: () -> Float?) {
    val v = value()
    NumericText(
        text = v?.let { SourceFormat.format(source, it) } ?: stringResource(R.string.value_missing),
        style = ToolboxTheme.typography.readingRow,
        color = ToolboxTheme.colors.ink,
    )
}

@Preview(name = "首页 · 工具", widthDp = 390, heightDp = 844)
@Composable
private fun HomeToolsPreview() {
    ToolboxTheme(reducedMotion = true) {
        HomeScreen(
            state = previewState(HomeTab.TOOLS),
            live = { HomeLive(lux = 318f, tiltDegrees = 0.6f, headingDegrees = 247f) },
            onSelectTab = {}, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
        )
    }
}

@Preview(name = "首页 · 数据源", widthDp = 390, heightDp = 844)
@Composable
private fun HomeSourcesPreview() {
    ToolboxTheme(reducedMotion = true) {
        HomeScreen(
            state = previewState(HomeTab.SOURCES),
            live = {
                HomeLive(
                    sources = mapOf(
                        DataSourceId.ACCELEROMETER to 9.81f,
                        DataSourceId.GYROSCOPE to 0.021f,
                        DataSourceId.MAGNETIC_FIELD to 47.3f,
                        DataSourceId.LIGHT to 318f,
                        DataSourceId.PRESSURE to 1013.2f,
                    ),
                )
            },
            onSelectTab = {}, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
        )
    }
}

@Preview(name = "首页 · 窄屏大字", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun HomeLargeFontPreview() {
    ToolboxTheme(reducedMotion = true) {
        var tab by remember { mutableStateOf(HomeTab.TOOLS) }
        HomeScreen(
            state = previewState(tab),
            live = { HomeLive(lux = 12_345f, tiltDegrees = 12.3f, headingDegrees = 359.6f) },
            onSelectTab = { tab = it }, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
        )
    }
}

private fun previewState(tab: HomeTab) = HomeUiState(
    tab = tab,
    liveTiles = LiveTile.entries,
    categories = CategoryTileUi.all(ToolCatalog),
    sources = DataSourceId.dataLayer,
)
