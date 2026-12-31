package dev.toolbox.feature.home

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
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
import dev.toolbox.feature.datasource.SensorListCsv
import dev.toolbox.feature.datasource.SourceExportState
import dev.toolbox.feature.datasource.rememberSourceExport
import dev.toolbox.feature.records.DeleteSheet
import dev.toolbox.feature.records.RecordsActions
import dev.toolbox.feature.records.RecordsListViewModel
import dev.toolbox.feature.records.RecordsTabState
import dev.toolbox.feature.records.RecordsUi
import dev.toolbox.feature.records.recordsTab
import dev.toolbox.ui.color
import dev.toolbox.ui.components.BottomNavBar
import dev.toolbox.ui.components.BottomNavItem
import dev.toolbox.ui.components.CategoryTile
import dev.toolbox.ui.components.CategoryTileDefaults
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.SearchButton
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.scrollEdgeFade
import dev.toolbox.ui.icon
import dev.toolbox.ui.rememberGaugeGlide
import dev.toolbox.ui.theme.LocalPageTransitions
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.pageBar
import dev.toolbox.ui.theme.rememberPagesStill
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

/** 首页入口。签名固定，导航图直接调用。 */
@Composable
fun HomeRoute(nav: AppNavigator) {
    // 页签要在进程被回收后恢复，所以要 SavedStateHandle
    val vm = appViewModelWithSavedState { container, saved ->
        HomeViewModel(container.catalog, container.sources, container.settings.preferences, saved)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val live = collectWhileStill(vm.live)
    // 「记录」页签：存储层的记录清单（第一次取在 IO 线程上读盘）。录着的时候每秒变一次，由写它的那几处自己读，整页不跟着重组
    val recordsVm = appViewModel { RecordsListViewModel({ it.records }, it.live, it.background) }
    val records = recordsVm.state.collectAsStateWithLifecycle()

    // 查权限要问好几次系统，只有「数据源」页签用得上，那一页还没搭时不查
    if (state.tab == HomeTab.SOURCES || state.sources.rows.isNotEmpty()) {
        val allowed = allowedPermissions()
        LaunchedEffect(allowed) { vm.setAllowed(allowed) }
    }

    // 不在「工具」页签时，返回键先回到「工具」，再按才退出
    val backTarget = state.tab.backTarget()
    BackHandler(enabled = backTarget != null) { backTarget?.let(vm::selectTab) }

    // 多选时返回键先退出多选
    val context = LocalContext.current
    var deleting by rememberSaveable { mutableStateOf(false) }
    val picking by rememberStructure(records) { records.value.selecting }
    val selecting = state.tab == HomeTab.RECORDS && picking
    BackHandler(enabled = selecting) { recordsVm.clearSelection() }

    // 换页签时这一份不变，记录那一页不用跟着重组
    val recordsActions = remember(nav, recordsVm, context) {
        RecordsActions(
            onOpen = nav::openRecord,
            onToggle = recordsVm::toggle,
            onCancelSelection = recordsVm::clearSelection,
            onShareSelected = {
                recordsVm.shareIntent(context)?.let {
                    try {
                        context.startActivity(Intent.createChooser(it, null))
                    } catch (_: ActivityNotFoundException) {
                        // 系统的分享面板总在；万一没有就当没点
                    }
                }
            },
            onDeleteSelected = { deleting = true },
            onNew = nav::openNewRecording,
            onStop = recordsVm::stop,
        )
    }

    val export = rememberSourceExport(vm.exporter, stringResource(R.string.sensorlist_export_chooser))
    val listName = stringResource(R.string.sensorlist_file_name)

    HomeScreen(
        state = state,
        live = { live.value },
        onSelectTab = {
            recordsVm.clearSelection()
            vm.selectTab(it)
        },
        onTool = nav::openTool,
        onCategory = nav::openCategory,
        onSource = nav::openDataSource,
        onSearch = nav::openSearch,
        onSettings = nav::openSettings,
        onEditTile = nav::openHomeTiles,
        onPrepare = vm::prepare,
        export = export,
        onExport = {
            val device = SensorListCsv.Device(Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT)
            vm.exportSensors(context, listName, device, context.applicationContext.resources::getString)
        },
        onDismissExport = vm.exporter::dismiss,
        records = { records.value },
        recordsActions = recordsActions,
        overlay = {
            val count by rememberStructure(records) { records.value.selected.size }
            DeleteSheet(
                visible = deleting && selecting,
                count = count,
                onDelete = {
                    deleting = false
                    recordsVm.deleteSelected()
                },
                onDismiss = { deleting = false },
            )
        },
    )
}

/**
 * 首页的读数。有页面在展开、收回时不刷新，停在最后的样子：读数一变就要重新排版、重画小仪表，会拖慢正在走的动画。
 * 停稳后传感器是一个个重新来数的，刚接上的 [REJOIN_MILLIS] 里还没来的先留着旧读数，不会空一下。
 */
@Composable
private fun collectWhileStill(live: StateFlow<HomeLive>): State<HomeLive> {
    val shown = remember(live) { mutableStateOf(live.value) }
    CollectWhileStill(live, shown)
    return shown
}

/** 单独一块：停稳、动起来时只有它重组，首页不跟着。 */
@Composable
private fun CollectWhileStill(live: StateFlow<HomeLive>, shown: MutableState<HomeLive>) {
    val still by rememberPagesStill()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (still) {
        LaunchedEffect(live, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val last = shown.value
                withTimeoutOrNull(REJOIN_MILLIS) { live.collect { shown.value = it.over(last) } }
                live.collect { shown.value = it }
            }
        }
    }
}

private const val REJOIN_MILLIS = 600L

/** 要权限的数据源里现在能读的。只看有没有权限（回到前台时重查），首页从不申请。 */
@Composable
private fun allowedPermissions(): Set<AppPermission> {
    val microphone = rememberPermissionGate(AppPermission.MICROPHONE).state
    val location = rememberPermissionGate(AppPermission.LOCATION_PRECISE).state
    val activity = rememberPermissionGate(AppPermission.ACTIVITY_RECOGNITION).state
    return listOf(microphone, location, activity).filter { it.isReady }.map { it.permission }.toSet()
}

/**
 * 首页（新稿 HomeD / DataList）：大标题和右边的设置按钮，「工具」页签下面有一整行搜索入口，
 * 另两个页签的搜索是设置左边的圆按钮，
 * 再下面是当前页签的内容，底部浮着「工具 / 数据源 / 记录」导航栏。
 *
 * 整页是一个懒加载列表：「数据源」页签的格子在真机上可能有二三十个。
 *
 * @param live 实时读数。传函数而不是值：由写数字、画仪表的地方自己读，标题、色块、列表不动。
 * @param onEditTile 长按第几格常用读数：去设置里换这一格。
 * @param onPrepare 首页闲着，要先搭好这个页签：它的数据可以准备了。
 * @param export 「数据源」页签底下「导出清单」走到哪一步了。
 * @param records 「记录」页签的内容（feature/records 的 [recordsTab]）。传函数，同 [live]：只有那一页的列表跟着变。
 * @param overlay 盖在整页（连同导航栏）上面的卡片。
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
    onEditTile: (slot: Int) -> Unit = {},
    onPrepare: (HomeTab) -> Unit = {},
    export: SourceExportState = SourceExportState.Idle,
    onExport: () -> Unit = {},
    onDismissExport: () -> Unit = {},
    records: () -> RecordsUi = { RecordsUi() },
    recordsActions: RecordsActions = RecordsActions(),
    overlay: @Composable () -> Unit = {},
) {
    val tab = state.tab
    // 每个页签一个滚动位置，切回来时停在原处
    val listStates = HomeTab.entries.map { rememberLazyListState() }
    // 小仪表：读数一秒来十次，中间每帧往读数靠，都走到了就停；不在这个页签、页面不可见、有页面在动时也停
    val still by rememberPagesStill()
    val gauges = remember(state.sources) { state.sources.rows.associate { it.key to it.gauge } }
    val tabs = updateTransition(tab, label = "home-tab")
    val source by rememberUpdatedState(live)
    val toolsLive = remember(tabs) { TabReadings(HomeLive(), { tabs.targetState == HomeTab.TOOLS }, { it.tiles.isNotEmpty() }) { source() } }
    val sourcesLive = remember(tabs) { TabReadings(HomeLive(), { tabs.targetState == HomeTab.SOURCES }, { it.sources.isNotEmpty() }) { source() } }
    val recordsUi by rememberUpdatedState(records)
    // 藏着时不跟着变（录着的时候每秒变一次）；清单还没读出来时要等它
    val shownRecords = remember(tabs) {
        var loading = true
        TabReadings(RecordsUi(), { loading || tabs.targetState == HomeTab.RECORDS }, { true }) {
            recordsUi().also { loading = it.tab == RecordsTabState.Loading }
        }
    }
    val glide = rememberGaugeGlide(running = { tabs.targetState == HomeTab.SOURCES && still }, gauges = gauges) { sourcesLive().sources }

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
    val liveTiles = state.liveTiles
    val categories = state.categories
    val sources = state.sources
    val slots = remember { HomeTab.entries.map { TabSlot() } }
    PrepareTabs(slots, idle = { still }, busy = { tabs.isRunning || listStates.any { it.isScrollInProgress } }, onPrepare)

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(ToolboxTheme.colors.background),
    ) {
        // 「工具」页签一屏放下：列表里能放内容的高度（去掉状态栏和上下内边距），色块按它伸缩
        val fitHeight = maxHeight - insets.calculateTopPadding() - padding.calculateTopPadding() - padding.calculateBottomPadding()
        // 切换页签：每个页签一个列表（各自的滚动位置），旧的淡出、新的淡入。搭过的都留着，见 [KeptTab]
        Box(Modifier.fillMaxSize()) {
            HomeTab.entries.forEach { shown ->
                key(shown) {
                    // 下面这一份只带着用得到的东西：换页签时别的都没变，三页都不用重组
                    val listState = listStates[shown.ordinal]
                    KeptTab(tabs, shown, slots[shown.ordinal]) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                                // 标题、搜索入口跟着列表滚；滚上去时在状态栏下面 24 dp 里淡进底色。静止时标题离这里还有 28，不画
                                .scrollEdgeFade(listState, ToolboxTheme.colors.background),
                            contentPadding = padding,
                        ) {
                            if (shown == HomeTab.TOOLS) {
                                // 整页是一项：色块的高度要看前面几块占了多少才能定
                                item(key = "tools") {
                                    ToolsPage(liveTiles, categories, toolsLive, onTool, onSource, onEditTile, onCategory, onSearch, onSettings, fitHeight)
                                }
                            } else {
                                item(key = "title") {
                                    TitleRow(
                                        title = stringResource(if (shown == HomeTab.RECORDS) R.string.home_records_title else R.string.home_tab_sources),
                                        onSearch = onSearch,
                                        onSettings = onSettings,
                                    )
                                }
                                if (shown == HomeTab.SOURCES) {
                                    sourcesTab(sources, sourcesLive, glide, onSource, export, onExport, onDismissExport)
                                } else {
                                    recordsTab(shownRecords(), recordsActions)
                                }
                            }
                        }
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
            modifier = Modifier.align(Alignment.BottomCenter).pageBar(),
        )
        overlay()
    }
}

/** 稿里首页顶部留白 28（工具页是 20）。 */
private val TopPadding = 28.dp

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
            .background(colors.track, ToolboxTheme.shapes.pill)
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
    liveTiles: List<LiveTile>,
    categories: List<CategoryTileUi>,
    live: () -> HomeLive,
    onTool: (ToolId) -> Unit,
    onSource: (SourceKey) -> Unit,
    onEditTile: (slot: Int) -> Unit,
    onCategory: (Category) -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
    fitHeight: Dp,
) {
    Layout(
        content = {
            TitleRow(stringResource(R.string.home_title), onSearch = null, onSettings = onSettings)
            SearchBar(onSearch, Modifier.padding(top = ToolboxDimens.HomeSectionGap))
            if (liveTiles.isNotEmpty()) {
                LiveTiles(liveTiles, live, onTool, onSource, onEditTile, Modifier.padding(top = ToolboxDimens.HomeSectionGap))
            }
            // 色块放在最后一个：下面的排法按这个顺序找它
            CategoryGrid(categories, onCategory, Modifier.padding(top = ToolboxDimens.HomeSectionGap))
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

/** 三格常用读数。数字由卡片自己从 [live] 里读，读数变了这一排不重组。点一下打开对应的工具，长按去换读数。 */
@Composable
private fun LiveTiles(
    tiles: List<LiveTile>,
    live: () -> HomeLive,
    onTool: (ToolId) -> Unit,
    onSource: (SourceKey) -> Unit,
    onEdit: (slot: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val missing = stringResource(R.string.value_missing)
    val editLabel = stringResource(R.string.home_tile_edit)
    val transitions = LocalPageTransitions.current
    ReadingCardRow(modifier) {
        tiles.forEachIndexed { i, tile ->
            val tool = tile.tool
            // 指南针那一格下面写的是方位，转到另一个方位才变；别的几格是单位，一直不变
            val caption by rememberStructure(live, tile) { HomeFormat.liveCaption(tile, live().tiles[tile]) }
            // 方位当时就换，度数得和它一起换（换一个 lambda 就不等节奏）；方位没变时照旧放慢
            val number = remember(live, tile, caption, missing) { { live().tiles[tile]?.let { HomeFormat.liveNumber(tile, it) } ?: missing } }
            // 电量和电池温度打开的是同一个工具，同一页里不能有两个一样的键：两格都在时后一格用自己的键，点的时候说一声是哪一格
            val route = tile.route
            val cardKey = if (tiles.indexOfFirst { it.route == route } == i) route else route?.let { "$it#$i" }
            ReadingCard(
                label = stringResource(tile.label),
                value = number,
                caption = stringResource(caption),
                onClick = {
                    if (route != null && cardKey != null) transitions?.openFrom(route, cardKey)
                    if (tool != null) onTool(tool) else onSource(SourceKey.Builtin(DataSourceId.MAGNETIC_FIELD))
                },
                onLongClick = { onEdit(i) },
                onLongClickLabel = editLabel,
                sharedKey = cardKey,
            )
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
        subtitle = pluralStringResource(R.plurals.home_category_tools, tile.toolCount, tile.toolCount),
        color = tile.category.color,
        icon = tile.category.icon,
        onClick = { onCategory(tile.category) },
        modifier = modifier,
        wide = wide,
        sharedKey = Routes.category(tile.category),
        minHeight = if (wide) CategoryTileDefaults.CompactWideHeight else CategoryTileDefaults.CompactHeight,
    )
}

// ── 预览 ──

@Preview(name = "首页 · 工具", widthDp = 390, heightDp = 844)
@Composable
private fun HomeToolsPreview() = ToolsPreview()

// 常见手机去掉状态栏和手势条以后的大小：一屏放下，色块压矮
@Preview(name = "首页 · 工具 · 矮一些的屏幕", widthDp = 360, heightDp = 740, device = "spec:width=360dp,height=740dp,dpi=320")
@Composable
private fun HomeToolsShortPreview() = ToolsPreview()

// 很高的屏幕：色块放大到上限，下面留空
@Preview(name = "首页 · 工具 · 很高的屏幕", widthDp = 412, heightDp = 1000)
@Composable
private fun HomeToolsTallPreview() = ToolsPreview()

@Composable
private fun ToolsPreview() {
    ToolboxTheme(reducedMotion = true) {
        HomeScreen(
            state = previewState(HomeTab.TOOLS),
            live = { HomeLive(tiles = mapOf(LiveTile.LIGHT to 318f, LiveTile.LEVEL to 0.6f, LiveTile.COMPASS to 247f)) },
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
                        DataSourceId.ACCELEROMETER.key to floatArrayOf(0.21f, 5.2f, 8.31f),
                        DataSourceId.GYROSCOPE.key to floatArrayOf(0.3f, 0.2f, -0.9f),
                        DataSourceId.MAGNETIC_FIELD.key to floatArrayOf(21.3f, 18.2f, -38.2f),
                        DataSourceId.LIGHT.key to floatArrayOf(318f),
                        backKey(0) to floatArrayOf(264f),
                        backKey(1) to floatArrayOf(264f, 4_870f),
                        backKey(2) to floatArrayOf(843f),
                        DataSourceId.PRESSURE.key to floatArrayOf(1013.2f),
                        DataSourceId.CELLULAR.key to floatArrayOf(-97f),
                        DataSourceId.WIFI.key to floatArrayOf(-58f),
                        DataSourceId.GRAVITY.key to floatArrayOf(0.2f, 5.1f, 8.38f),
                        DataSourceId.PROXIMITY.key to floatArrayOf(5f),
                        DataSourceId.ROTATION_VECTOR.key to floatArrayOf(0.1f, 0.05f, 0.38f, 0.91f, 0f),
                    ),
                )
            },
            onSelectTab = {}, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
        )
    }
}

// 传感器少的手机：看得到底下的「导出清单」
@Preview(name = "首页 · 数据源 · 传感器少", widthDp = 390, heightDp = 844)
@Composable
private fun HomeSourcesFewPreview() = FewSourcesPreview(SourceExportState.Idle)

@Preview(name = "首页 · 数据源 · 导出失败", widthDp = 390, heightDp = 844)
@Composable
private fun HomeSourcesExportFailedPreview() = FewSourcesPreview(SourceExportState.Failed)

@Composable
private fun FewSourcesPreview(export: SourceExportState) {
    ToolboxTheme(reducedMotion = true) {
        val state = previewState(HomeTab.SOURCES)
        HomeScreen(
            state = state.copy(sources = state.sources.copy(rows = state.sources.rows.take(6))),
            live = { HomeLive(sources = mapOf(DataSourceId.LIGHT.key to floatArrayOf(318f))) },
            onSelectTab = {}, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
            export = export,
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
            records = { RecordsUi(RecordsTabState.Ready(emptyList(), "0 B")) },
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
            live = { HomeLive(tiles = mapOf(LiveTile.LIGHT to 12_345f, LiveTile.LEVEL to 12.3f, LiveTile.COMPASS to 359.6f)) },
            onSelectTab = { tab = it }, onTool = {}, onCategory = {}, onSource = {}, onSearch = {},
        )
    }
}

private val backTypes = listOf(SensorTypes.BACK_LIGHT, SensorTypes.BACK_CCT, SensorTypes.TOF)

private fun backKey(i: Int) = SourceKey.Sensor(65_600 + i, backTypes[i], "Vendor", false)

private fun previewState(tab: HomeTab): HomeUiState {
    // 常见的一套：九个带默认实例的，几个别的标准类型，十二个厂商私有的
    val standard = listOf(1, 4, 2, 5, 6, 10, 9, 11, 15, 20, 8, 19, 35, 16, 14).map { type ->
        val id = SensorTypes[type]?.dataSource
        previewSensor(id?.key ?: SourceKey.Sensor(type, "Sensor $type", "AOSP", false), type, "android.sensor.$type", "Sensor $type")
    }
    val vendor = List(12) { i ->
        previewSensor(SourceKey.Sensor(65_571 + i, "Vendor $i", "Vendor", false), 65_571 + i, "com.vendor.sensor.v$i", "Vendor $i")
    }
    val back = backTypes.mapIndexed { i, type -> previewSensor(backKey(i), 65_600 + i, type, type) }
    val inventory = HardwareInventory(present = HardwareInventory.EVERYTHING.present, sensors = standard + back + vendor)
    return HomeUiState(
        tab = tab,
        liveTiles = HomeTiles.resolve(emptyList(), LiveTile.entries),
        categories = CategoryTileUi.all(ToolCatalog, HardwareInventory.EVERYTHING),
        sources = HomeSourcesUi.of(inventory),
    )
}

private fun previewSensor(
    key: SourceKey,
    type: Int,
    stringType: String,
    name: String,
) = SensorEntry(
    key = key,
    type = type,
    stringType = stringType,
    name = name,
    vendor = "Qualcomm",
    typeInfo = SensorTypes.of(type, stringType),
    isVendorPrivate = SensorTypes.isVendorType(type),
    reportingMode = ReportingMode.CONTINUOUS,
    isWakeUp = false,
    hasWakeUpVariant = false,
    isDefault = key is SourceKey.Builtin,
    info = SensorHardwareInfo(
        name = name, vendor = "Qualcomm", version = 1, maximumRange = 1f, resolution = 1f,
        powerMilliAmps = 0.1f, minDelayMicros = 0, reportingMode = ReportingMode.CONTINUOUS, isWakeUp = false,
        requestedPeriodMicros = 20_000, type = type, stringType = stringType,
    ),
)
