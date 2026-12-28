package dev.toolbox.feature.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.appViewModelWithSavedState
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.Routes
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorEntry
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.feature.records.RecordsListViewModel
import dev.toolbox.feature.records.RecordsTabState
import dev.toolbox.feature.records.recordsTab
import dev.toolbox.ui.color
import dev.toolbox.ui.components.BottomNavBar
import dev.toolbox.ui.components.BottomNavItem
import dev.toolbox.ui.components.CategoryTile
import dev.toolbox.ui.components.CategoryTileDefaults
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.DataSourceRow
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.SearchButton
import dev.toolbox.ui.components.SectionLabel
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.Sparkline
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.leavingHidden
import dev.toolbox.ui.components.motionItem
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.scrollEdgeFade
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.sharedCard
import kotlinx.coroutines.delay

/** 首页入口。签名固定，导航图直接调用。 */
@Composable
fun HomeRoute(nav: AppNavigator) {
    // 页签要在进程被回收后恢复，所以要 SavedStateHandle
    val vm = appViewModelWithSavedState { container, saved ->
        HomeViewModel(container.catalog, container.sources, container.settings.showUnsupported, saved)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val live = vm.live.collectAsStateWithLifecycle()
    // 「记录」页签：存储层的记录清单（第一次取在 IO 线程上读盘）
    val recordsVm = appViewModel { RecordsListViewModel({ it.records }) }
    val records by recordsVm.state.collectAsStateWithLifecycle()

    // 麦克风：只看有没有权限（回到前台时重查），首页从不申请
    val microphone = rememberPermissionGate(AppPermission.MICROPHONE)
    val microphoneReady = microphone.state.isReady
    LaunchedEffect(microphoneReady) { vm.setMicrophoneAllowed(microphoneReady) }
    // GNSS 原始观测量：同样只看精确位置权限和系统定位开关，首页从不申请
    val preciseLocation = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    val preciseLocationReady = preciseLocation.state.isReady
    LaunchedEffect(preciseLocationReady) { vm.setPreciseLocationAllowed(preciseLocationReady) }

    // 不在「工具」页签时，返回键先回到「工具」，再按才退出
    val backTarget = state.tab.backTarget()
    BackHandler(enabled = backTarget != null) { backTarget?.let(vm::selectTab) }

    HomeScreen(
        state = state,
        live = { live.value },
        onSelectTab = vm::selectTab,
        onTool = nav::openTool,
        onCategory = nav::openCategory,
        onSource = nav::openDataSource,
        onSearch = nav::openSearch,
        // 设置页还没做：齿轮先占好位置，点了没有反应
        onSettings = {},
        records = records,
        onRecord = nav::openRecord,
    )
}

/**
 * 首页（新稿 HomeD / DataList）：大标题和右边的设置按钮，下面一整行搜索入口（「记录」页签没有这一行，搜索是设置左边的圆按钮），
 * 再下面是当前页签的内容，底部浮着「工具 / 数据源 / 记录」导航栏。
 *
 * 整页是一个懒加载列表：「数据源」页签下的全部传感器在真机上可能有五六十项。
 *
 * @param live 实时读数。传函数而不是值：只有显示读数的那几小块在读数变化时重组，标题、色块、列表不动。
 * @param records 「记录」页签的内容（feature/records 的 [recordsTab]）。
 * @param onRecord 点了一条记录：打开详情页。
 */
@Composable
fun HomeScreen(
    state: HomeUiState,
    live: () -> HomeLive,
    onSelectTab: (HomeTab) -> Unit,
    onTool: (ToolId) -> Unit,
    onCategory: (Category) -> Unit,
    onSource: (SourceKey) -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit = {},
    records: RecordsTabState = RecordsTabState.Loading,
    onRecord: (String) -> Unit = {},
) {
    val tab = state.tab
    // 每个页签一个滚动位置，切回来时停在原处
    val listStates = HomeTab.entries.map { rememberLazyListState() }
    val sparklines = remember(state.sourceRows) {
        state.sourceRows.filter { it.live }.associate { it.source to TimeSeriesBuffer(SPARKLINE_POINTS) }
    }
    if (tab == HomeTab.SOURCES) {
        // 迷你曲线：按固定时间（不是按读数刷新的节奏）取一次当前读数添一个点，读数没变也往前走；
        // 只重画曲线，不重组列表。页面不可见时停。
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(sparklines, lifecycle) {
            sparklines.values.forEach { it.clear() }
            var tick = 0L
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(SPARKLINE_INTERVAL_MILLIS)
                    val values = live().sources
                    if (values.isEmpty()) continue
                    tick++
                    values.forEach { (id, v) -> sparklines[id]?.add(tick, v) }
                }
            }
        }
    }

    // 顶部状态栏那一条不放内容（列表在它下面收住，滚动时不压住时间和电量），收住的地方是柔和过渡、不是一条直线；
    // 底部和两侧放进列表的内边距，列表可以滚到浮动导航栏和手势条后面
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val padding = PaddingValues(
        start = insets.calculateStartPadding(direction) + ToolboxDimens.ScreenPadding,
        top = TopPadding,
        end = insets.calculateEndPadding(direction) + ToolboxDimens.ScreenPadding,
        bottom = insets.calculateBottomPadding() + ToolboxDimens.ScreenPadding + ToolboxDimens.BottomNavClearance,
    )
    val missing = stringResource(R.string.value_missing)
    val motion = ToolboxTheme.motion
    // 每个列表停没停在最顶上：只在「是 / 否」变的时候通知，滚动时不让首页重组
    val atTop = listStates.map { s ->
        remember(s) { derivedStateOf { s.firstVisibleItemIndex == 0 && s.firstVisibleItemScrollOffset == 0 } }
    }
    val tabs = updateTransition(tab, label = "home-tab")

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(ToolboxTheme.colors.background),
    ) {
        // 「工具」页签一屏放下：列表里能放内容的高度（去掉状态栏和上下内边距），色块按它伸缩
        val fitHeight = maxHeight - insets.calculateTopPadding() - padding.calculateTopPadding() - padding.calculateBottomPadding()
        // 切换页签：每个页签一个列表（各自的滚动位置），旧列表的正文先淡出、新列表的正文再淡入（contentSwap 的节奏）。
        // 过渡由各项自己做（animateEnterExit），外层不做：标题和搜索入口在两个列表里位置相同时原地不动，
        // 不会跟着正文闪一下
        tabs.AnimatedContent(
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
            contentKey = { it },
        ) { shown ->
            val listState = listStates[shown.ordinal]
            val swap = remember(motion) { motion.contentSwap() }
            val bodyMotion = Modifier.animateEnterExit(swap.targetContentEnter, swap.initialContentExit, "home-tab-body")
            // 切换前的页签（过渡结束前一直是它）
            val from = tabs.currentState
            val to = tabs.targetState
            // 标题和搜索入口只有在涉及的列表标题区一样、都停在最顶上时才原地不动（两份叠在一起看不出来）；
            // 否则（换到「记录」、某个列表滚下去了）跟正文一起淡出淡入，不会在新内容上留下一个旧标题
            val headerStill = remember(from, to) {
                Snapshot.withoutReadObservation {
                    HomeTabMotion.headerStill(listOf(from, to, shown)) { atTop[it.ordinal].value }
                }
            }
            val headerMotion = if (headerStill) Modifier else bodyMotion
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .leavingHidden(this)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    // 标题、搜索入口跟着列表滚；滚上去时在状态栏下面 24 dp 里淡进底色。静止时标题离这里还有 28，不画
                    .scrollEdgeFade(listState, ToolboxTheme.colors.background),
                contentPadding = padding,
            ) {
                if (shown == HomeTab.TOOLS) {
                    // 整页是一项：标题、搜索入口的位置和别的页签一样，色块的高度要看前面几块占了多少才能定
                    item(key = "tools") {
                        ToolsPage(state, live, onTool, onCategory, onSearch, onSettings, fitHeight, TabMotion(headerMotion, bodyMotion))
                    }
                } else {
                    item(key = "title") {
                        TitleRow(
                            title = stringResource(if (shown == HomeTab.RECORDS) R.string.home_records_title else R.string.home_title),
                            // 有一整行搜索入口的页签，标题右边不再放搜索按钮
                            onSearch = onSearch.takeUnless { shown.showsSearchBar },
                            onSettings = onSettings,
                            modifier = headerMotion,
                        )
                    }
                    if (shown.showsSearchBar) {
                        item(key = "search") {
                            SearchBar(onSearch, headerMotion.padding(top = ToolboxDimens.HomeSectionGap))
                        }
                    }
                    when (shown) {
                        HomeTab.TOOLS -> Unit
                        HomeTab.SOURCES -> sourcesTab(state, live, sparklines, missing, onSource, bodyMotion)
                        HomeTab.RECORDS -> recordsTab(records, onRecord, bodyMotion)
                    }
                }
            }
        }
        BottomNavBar(
            items = listOf(
                BottomNavItem(stringResource(R.string.home_tab_tools), ToolboxIcons.NavTools),
                BottomNavItem(stringResource(R.string.home_tab_sources), ToolboxIcons.NavSources),
                BottomNavItem(stringResource(R.string.home_tab_records), ToolboxIcons.NavRecords),
            ),
            selectedIndex = tab.ordinal,
            onSelect = { onSelectTab(HomeTab.entries[it]) },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** 稿里首页顶部留白 28（工具页是 20）。 */
private val TopPadding = 28.dp

/** 列表行之间 8（新稿 DataList `gap: 8px`）。 */
private val RowGap = 8.dp

/** 迷你曲线画最近几个点：每 [SPARKLINE_INTERVAL_MILLIS] 一个，约 4 秒。 */
private const val SPARKLINE_POINTS = 16

/**
 * 迷你曲线多久取一个点。和读数文字的刷新（每秒 10 次，`LIST_REFRESH_HZ`）分开：曲线的时间跨度固定是
 * 16 × 250 ms ≈ 4 秒，不随文字的刷新节奏变。
 */
private const val SPARKLINE_INTERVAL_MILLIS = 250L

@Composable
private fun TitleRow(title: String, onSearch: (() -> Unit)?, onSettings: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = title,
            style = ToolboxTheme.typography.displayTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        if (onSearch != null) SearchButton(onClick = onSearch, contentDescription = stringResource(R.string.home_search))
        CircleIconButton(ToolboxIcons.Settings, onSettings, stringResource(R.string.home_settings))
    }
}

/**
 * 标题下面的一整行搜索入口：样子是搜索框（浅灰底、全圆角、48 高，左边放大镜），其实是个按钮，点了进搜索页。
 * 浅灰底让页面顶部有点分量，不至于上面一片白、下面全是色块。
 */
@Composable
private fun SearchBar(onSearch: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .pressable(onClick = onSearch)
            .clip(ToolboxTheme.shapes.pill)
            .background(colors.track)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(ToolboxIcons.Search, contentDescription = null, tint = colors.inkSecondary, modifier = Modifier.size(20.dp))
        Text(stringResource(R.string.home_search), style = ToolboxTheme.typography.segment, color = colors.inkSecondary)
    }
}

// ── 工具页签 ──

/**
 * 「工具」页签的全部内容：标题、搜索入口、三格常用读数、分类色块，从上到下排。
 *
 * 一屏放下：前三块按自己的高度排，剩下的高度都给色块（[CategoryGrid] 按比例分给各行）。色块压到最矮还放不下时
 * （很矮的屏幕、很大的字），这一项比屏幕高，列表照常滚动。
 *
 * @param fitHeight 列表里一屏能放多高的内容。
 */
@Composable
private fun ToolsPage(
    state: HomeUiState,
    live: () -> HomeLive,
    onTool: (ToolId) -> Unit,
    onCategory: (Category) -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    fitHeight: Dp,
    motion: TabMotion,
) {
    val headerMotion = motion.header
    val bodyMotion = motion.body
    Layout(
        content = {
            TitleRow(stringResource(R.string.home_title), onSearch = null, onSettings = onSettings, modifier = headerMotion)
            SearchBar(onSearch, headerMotion.padding(top = ToolboxDimens.HomeSectionGap))
            if (state.liveTiles.isNotEmpty()) {
                LiveTiles(state.liveTiles, live, onTool, bodyMotion.padding(top = ToolboxDimens.HomeSectionGap))
            }
            // 色块放在最后一个：下面的排法按这个顺序找它
            CategoryGrid(state.categories, onCategory, bodyMotion.padding(top = ToolboxDimens.HomeSectionGap))
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val fixed = measurables.dropLast(1).map { it.measure(Constraints(minWidth = width, maxWidth = width)) }
        val used = fixed.sumOf { it.height }
        // 少算 1 px：dp 换像素各处取整不一样，宁可留一条看不见的缝，也不要多出 1 px 变成能滚
        val left = (fitHeight.toPx().toInt() - 1 - used).coerceAtLeast(0)
        val grid = measurables.last().measure(Constraints(minWidth = width, maxWidth = width, minHeight = left))
        layout(width, used + grid.height) {
            var y = 0
            (fixed + grid).forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
    }
}

/** 切换页签时的过渡：[header] 给标题和搜索入口，[body] 给正文。 */
private class TabMotion(val header: Modifier, val body: Modifier)

/** 三格常用读数。只有这里读 [live]，读数变化时只重组这一排。 */
@Composable
private fun LiveTiles(tiles: List<LiveTile>, live: () -> HomeLive, onTool: (ToolId) -> Unit, modifier: Modifier = Modifier) {
    val values = live()
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow(modifier) {
        tiles.forEach { tile ->
            val label = stringResource(ToolCatalog[tile.tool].name)
            val onClick = { onTool(tile.tool) }
            val sharedKey = Routes.tool(tile.tool)
            when (tile) {
                LiveTile.LIGHT -> ReadingCard(
                    label = label,
                    value = values.lux?.let { HomeFormat.liveNumber(tile, it) } ?: missing,
                    caption = stringResource(R.string.unit_lux),
                    onClick = onClick,
                    sharedKey = sharedKey,
                )
                LiveTile.LEVEL -> ReadingCard(
                    label = label,
                    value = values.tiltDegrees?.let { HomeFormat.liveNumber(tile, it) } ?: missing,
                    caption = stringResource(R.string.home_tile_level_caption),
                    onClick = onClick,
                    sharedKey = sharedKey,
                )
                LiveTile.COMPASS -> {
                    val heading = values.headingDegrees
                    ReadingCard(
                        label = label,
                        value = heading?.let { HomeFormat.liveNumber(tile, it) } ?: missing,
                        caption = heading?.let { stringResource(HomeFormat.compassPoint(it)) }
                            ?: stringResource(R.string.home_tile_compass_caption),
                        onClick = onClick,
                        sharedKey = sharedKey,
                    )
                }
            }
        }
    }
}

/**
 * 七个分类色块，两列；设备本体单独一行横跨两列（新稿的最后一块），排法见 [CategoryRowUi.of]。
 *
 * 高度跟着外面给的最低高度走：各行按标准高度（110、矮色块 74）的比例分，最矮压到
 * [CategoryTileDefaults.CompactHeight] / [CategoryTileDefaults.CompactWideHeight]，最高放大到 [MaxTileScale] 倍
 * （很高的屏幕上不把色块拉得太空）。外面没给最低高度时就是标准高度。
 */
@Composable
private fun CategoryGrid(tiles: List<CategoryTileUi>, onCategory: (Category) -> Unit, modifier: Modifier = Modifier) {
    val rows = remember(tiles) { CategoryRowUi.of(tiles) }
    Layout(
        content = {
            // 一行一个子项，顺序和 rows 一样
            rows.forEach { row ->
                if (row.wide) {
                    HomeCategoryTile(row.tiles.single(), onCategory, wide = true, modifier = Modifier.fillMaxWidth())
                } else {
                    ReadingCardRow {
                        row.tiles.forEach { HomeCategoryTile(it, onCategory, wide = false) }
                    }
                }
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val gap = ToolboxDimens.GridGap.roundToPx()
        val gaps = gap * (measurables.size - 1).coerceAtLeast(0)
        val standard = rows.map { (if (it.wide) CategoryTileDefaults.WideHeight else CategoryTileDefaults.Height).toPx() }
        val scale = when {
            constraints.minHeight == 0 || standard.isEmpty() -> 1f
            else -> ((constraints.minHeight - gaps) / standard.sum()).coerceIn(0f, MaxTileScale)
        }
        // 每行向下取整：加起来不超过给的高度。行里的色块有自己的最低高度，给得再小也不会比它矮
        val placeables = measurables.mapIndexed { i, row ->
            row.measure(Constraints(minWidth = width, maxWidth = width, minHeight = (standard[i] * scale).toInt()))
        }
        layout(width, placeables.sumOf { it.height } + gaps) {
            var y = 0
            placeables.forEach {
                it.placeRelative(0, y)
                y += it.height + gap
            }
        }
    }
}

/** 数据源列表里不写的量词：行名已经说了数的是什么，「步」「条」「个」「台」跟在数字后面只是多余。 */
private val COUNT_UNITS = setOf(R.string.unit_steps, R.string.unit_entries, R.string.unit_sensors, R.string.unit_devices)

/** 色块最高放大到标准高度的多少倍。 */
private const val MaxTileScale = 1.25f

@Composable
private fun HomeCategoryTile(
    tile: CategoryTileUi,
    onCategory: (Category) -> Unit,
    wide: Boolean,
    modifier: Modifier = Modifier,
) {
    CategoryTile(
        title = stringResource(tile.category.title),
        subtitle = stringResource(R.string.home_category_tools, tile.toolCount),
        color = tile.category.color,
        icon = tile.category.icon,
        onClick = { onCategory(tile.category) },
        modifier = modifier,
        wide = wide,
        sharedKey = Routes.category(tile.category),
        minHeight = if (wide) CategoryTileDefaults.CompactWideHeight else CategoryTileDefaults.CompactHeight,
    )
}

// ── 数据源页签 ──

private fun LazyListScope.sourcesTab(
    state: HomeUiState,
    live: () -> HomeLive,
    sparklines: Map<DataSourceId, TimeSeriesBuffer>,
    missing: String,
    onSource: (SourceKey) -> Unit,
    tabMotion: Modifier,
) {
    item(key = "sources-label") {
        SectionLabel(
            stringResource(R.string.home_sources_label),
            Modifier
                .motionItem(this, ToolboxTheme.motion)
                .then(tabMotion)
                .padding(top = ToolboxDimens.HomeSectionGap, bottom = RowGap),
        )
    }
    items(state.sourceRows, key = { "source-" + it.source.name }) { row ->
        val modifier = Modifier
            .motionItem(this, ToolboxTheme.motion)
            .then(tabMotion)
            .padding(bottom = RowGap)
        val count = row.count
        if (row.kind == HomeSourceRow.Kind.STATIC && count != null) {
            // 厂商私有这一组：本机有几个，不订阅、没有迷你曲线；点开是组的列表
            val id = row.source
            DataSourceRow(
                name = stringResource(id.shortTitle),
                value = { count.toString() },
                unit = id.unit?.takeUnless { it in COUNT_UNITS }?.let { stringResource(it) },
                dotColor = id.color.container,
                onClick = { onSource(id.key) },
                modifier = modifier,
                icon = id.icon,
                sharedKey = Routes.dataSource(id.key),
            )
        } else if (row.clickable) {
            val id = row.source
            DataSourceRow(
                name = stringResource(id.shortTitle),
                value = { live().sources[id]?.let { HomeFormat.source(id, it) } ?: missing },
                unit = id.unit?.takeUnless { it in COUNT_UNITS }?.let { stringResource(it) },
                dotColor = id.color.container,
                onClick = { onSource(id.key) },
                modifier = modifier,
                icon = id.icon,
                sparkline = sparklines[id]?.let { buffer -> { Sparkline(buffer) } },
                sharedKey = Routes.dataSource(id.key),
            )
        } else {
            DataSourceRow(
                name = stringResource(row.source.shortTitle),
                statusLabel = stringResource(R.string.home_source_pending),
                dotColor = row.source.color.container,
                modifier = modifier,
                icon = row.source.icon,
            )
        }
    }
    val sensors = state.sensors
    if (sensors.total > 0) {
        item(key = "sensors-header") {
            SensorsHeader(
                sensors,
                Modifier
                    .motionItem(this, ToolboxTheme.motion)
                    .then(tabMotion)
                    .padding(top = ToolboxDimens.HomeSectionGap - RowGap, bottom = RowGap),
            )
        }
        items(sensors.entries, key = { "sensor-" + it.key.encode() }) { entry ->
            SensorRow(
                entry,
                onClick = { onSource(entry.key) },
                modifier = Modifier
                    .motionItem(this, ToolboxTheme.motion)
                    .then(tabMotion)
                    .padding(bottom = RowGap),
            )
        }
    }
}

/** 「全部传感器 · N 个」：标题旁用标签写其中几个是厂商私有、几个只在变化时上报；下面一句说明上面列过的不重复。 */
@Composable
private fun SensorsHeader(sensors: SensorListUi, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.home_all_sensors, sensors.total),
                style = ToolboxTheme.typography.secondaryButton,
                color = ToolboxTheme.colors.ink,
                modifier = Modifier
                    .heightIn(min = 26.dp)
                    .semantics { heading() },
            )
            if (sensors.vendorCount > 0) Tag(stringResource(R.string.home_all_sensors_vendor, sensors.vendorCount))
            if (sensors.onChangeCount > 0) Tag(stringResource(R.string.home_all_sensors_on_change, sensors.onChangeCount))
        }
        if (sensors.listedAbove > 0) {
            Text(
                text = stringResource(R.string.home_all_sensors_listed_above, sensors.listedAbove),
                style = ToolboxTheme.typography.label,
                color = ToolboxTheme.colors.inkSecondary,
            )
        }
    }
}

/**
 * 全部传感器列表的一行：图标、名称（长名称换行）、「类型 · 厂商」，一次性 / 变化时 / 要权限的再加小标签。
 * 只有静态信息，不订阅；点开数据源页。
 */
@Composable
private fun SensorRow(entry: SensorEntry, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val type = when (val t = SensorTypeText.of(entry)) {
        is SensorTypeText.Known -> stringResource(t.title)
        is SensorTypeText.Raw -> t.text
        is SensorTypeText.Number -> stringResource(R.string.home_sensor_type_number, t.type)
    }
    val subtitle = if (entry.vendor.isBlank()) type else stringResource(R.string.home_sensor_subtitle, type, entry.vendor)
    val tags = buildList {
        if (entry.reportingMode == ReportingMode.ONE_SHOT || entry.reportsOnChange) add(stringResource(entry.reportingMode.label))
        entry.requiredPermission?.let { add(stringResource(R.string.home_sensor_needs_permission, stringResource(it.label))) }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .sharedCard(Routes.dataSource(entry.key), ToolboxTheme.shapes.row)
            .pressable(onClick = onClick)
            .clip(ToolboxTheme.shapes.row)
            .background(colors.card)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconDot(entry.dataSource?.icon ?: SourceIcons.Sensor, entry.category.color.container)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.name, style = typography.segment, color = colors.ink)
            Text(subtitle, style = typography.label, color = colors.inkSecondary)
            if (tags.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    tags.forEach { Tag(it, compact = true) }
                }
            }
        }
    }
}

/** 28 dp 分类色圆里一个 18 dp 线条图标，和带图标的 `DataSourceRow` 一样。装饰，读屏跳过。 */
@Composable
private fun IconDot(icon: ImageVector, color: Color) {
    Box(
        Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(color),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = ToolboxTheme.colors.ink, modifier = Modifier.size(18.dp))
    }
}

// ── 预览 ──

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

// 常见手机去掉状态栏和手势条以后的大小：一屏放下，色块压矮
@Preview(name = "首页 · 工具 · 矮一些的屏幕", widthDp = 360, heightDp = 740, device = "spec:width=360dp,height=740dp,dpi=320")
@Composable
private fun HomeToolsShortPreview() {
    ToolboxTheme(reducedMotion = true) {
        HomeScreen(
            state = previewState(HomeTab.TOOLS),
            live = { HomeLive(lux = 318f, tiltDegrees = 0.6f, headingDegrees = 247f) },
            onSelectTab = {}, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
        )
    }
}

// 很高的屏幕：色块放大到上限，下面留空
@Preview(name = "首页 · 工具 · 很高的屏幕", widthDp = 412, heightDp = 1000)
@Composable
private fun HomeToolsTallPreview() {
    ToolboxTheme(reducedMotion = true) {
        HomeScreen(
            state = previewState(HomeTab.TOOLS),
            live = { HomeLive(lux = 318f, tiltDegrees = 0.6f, headingDegrees = 247f) },
            onSelectTab = {}, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
        )
    }
}

@Preview(name = "首页 · 数据源", widthDp = 390, heightDp = 1400)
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
                        DataSourceId.CELLULAR to -97f,
                        DataSourceId.WIFI to -58f,
                    ),
                )
            },
            onSelectTab = {}, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
        )
    }
}

@Preview(name = "首页 · 记录", widthDp = 390, heightDp = 844)
@Composable
private fun HomeRecordsPreview() {
    ToolboxTheme(reducedMotion = true) {
        HomeScreen(
            state = previewState(HomeTab.RECORDS),
            live = { HomeLive() },
            onSelectTab = {}, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
            records = RecordsTabState.Ready(emptyList(), "0 B"),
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

private fun previewState(tab: HomeTab): HomeUiState {
    val inventory = HardwareInventory(
        present = HardwareInventory.EVERYTHING.present,
        sensors = listOf(
            previewSensor(SourceKey.Builtin(DataSourceId.ACCELEROMETER), 1, "android.sensor.accelerometer", "BMI260 Accelerometer"),
            previewSensor(SourceKey.Builtin(DataSourceId.GRAVITY), 9, "android.sensor.gravity", "Gravity Sensor"),
            previewSensor(
                SourceKey.Sensor(65_571, "qti.sensor.amd_lite Wakeup Significant Motion Detector", "Qualcomm", false),
                65_571, "qti.sensor.amd_lite", "qti.sensor.amd_lite Wakeup Significant Motion Detector",
                mode = ReportingMode.ON_CHANGE,
            ),
        ),
    )
    val rows = HomeSourceRow.of(inventory.homeSources, inventory.vendorSensorCount)
    return HomeUiState(
        tab = tab,
        liveTiles = LiveTile.entries,
        categories = CategoryTileUi.all(ToolCatalog, HardwareInventory.EVERYTHING, showUnsupported = false),
        sourceRows = rows,
        sensors = SensorListUi.of(inventory, rows),
    )
}

private fun previewSensor(
    key: SourceKey,
    type: Int,
    stringType: String,
    name: String,
    mode: ReportingMode = ReportingMode.CONTINUOUS,
) = SensorEntry(
    key = key,
    type = type,
    stringType = stringType,
    name = name,
    vendor = "Qualcomm",
    typeInfo = SensorTypes[type],
    isVendorPrivate = SensorTypes.isVendorType(type),
    reportingMode = mode,
    isWakeUp = false,
    hasWakeUpVariant = false,
    isDefault = key is SourceKey.Builtin,
    info = SensorHardwareInfo(
        name = name, vendor = "Qualcomm", version = 1, maximumRange = 1f, resolution = 1f,
        powerMilliAmps = 0.1f, minDelayMicros = 0, reportingMode = mode, isWakeUp = false,
        requestedPeriodMicros = 20_000, type = type, stringType = stringType,
    ),
)
