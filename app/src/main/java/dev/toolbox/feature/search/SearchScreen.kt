package dev.toolbox.feature.search

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModelWithSavedState
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.nav.Routes
import dev.toolbox.core.search.SearchEntry
import dev.toolbox.core.search.catalogSearchEntries
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.ui.color
import dev.toolbox.ui.components.BackButton
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.SectionLabel
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolPill
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.scrollEdgeFade
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.rememberPageSettled
import dev.toolbox.ui.theme.sharedCard

/** 搜索页入口。签名固定，导航图直接调用；首页右上角的搜索按钮打开这一页。 */
@Composable
fun SearchRoute(nav: AppNavigator) {
    val app = LocalContext.current.applicationContext
    val vm = appViewModelWithSavedState { container, saved ->
        SearchViewModel({ catalogSearchEntries(app::getString) }, container.hardware, saved)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    // 输入框的字随页面保存（进工具页再回来还在）；ViewModel 另存一份，进程被回收后也能恢复
    val field = rememberTextFieldState(vm.initialQuery)
    LaunchedEffect(field, vm) {
        snapshotFlow { field.text.toString() }.collect(vm::setQuery)
    }
    SearchScreen(
        state = state,
        field = field,
        onBack = nav::back,
        onResult = { target ->
            when (target) {
                is SearchTarget.Tool -> nav.openTool(target.id)
                is SearchTarget.Source -> nav.openDataSource(target.id)
            }
        },
        onCategory = nav::openCategory,
    )
}

/**
 * 搜索页：顶上返回按钮和输入框（固定），下面是可滚动的列表。
 *
 * - 进页面、转场走完后自动聚焦输入框、弹出键盘，只在第一次进来时；从工具页回来不再弹。
 *   输入框有焦点时，系统返回键先收键盘、放掉焦点，再按才退出。
 * - 列表底部按 safe drawing 留白，它包含键盘：键盘弹出时最后一行也能滚到键盘上面。拖动列表时收起键盘。
 * - 空输入：「可以这样搜」示例（点了填入）和七个分类入口。没有结果：说明没找到，提示换拼音 / 英文。
 * - 结果行：分类色圆里的图标（工具用分类图标，数据源用数据源图标）、标题（命中的字用分类色底高亮）、
 *   「工具 / 数据源」小标签和说明。本机不支持、没做完、本机没有的和分类页一样画成浅灰、不可点，右边写明原因。
 */
@Composable
fun SearchScreen(
    state: SearchUiState,
    field: TextFieldState,
    onBack: () -> Unit,
    onResult: (SearchTarget) -> Unit,
    onCategory: (Category) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    // 结果列表的滚动位置（从工具页回来时保住）；空输入、没有结果各自一个，过渡期间新旧两个列表同时在场，不能共用
    val listState = rememberLazyListState()
    val idleListState = rememberLazyListState()
    val emptyListState = rememberLazyListState()

    // 第一次进来时聚焦、弹键盘；等转场走完，不在页面展开途中弹
    var autoFocused by rememberSaveable { mutableStateOf(false) }
    val settled by rememberPageSettled()
    LaunchedEffect(settled) {
        if (settled && !autoFocused) {
            autoFocused = true
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    // 输入框有焦点（键盘弹着）时，返回键先收键盘、放掉焦点，再按才退出这一页。
    // 不只看 IME 的 inset：浮动键盘、手写工具条不占 inset，返回键会直接退出
    var fieldFocused by remember { mutableStateOf(false) }
    BackHandler(enabled = fieldFocused) {
        keyboard?.hide()
        focusManager.clearFocus()
    }
    // 用手拖动列表时收起键盘，看得到更多结果
    for (s in listOf(listState, idleListState, emptyListState)) {
        LaunchedEffect(s) {
            s.interactionSource.interactions.collect { if (it is DragInteraction.Start) keyboard?.hide() }
        }
    }
    // 搜索词变了回到列表顶上；从工具页回来（词没变）保持原来的位置
    var listedQuery by rememberSaveable { mutableStateOf(state.query) }
    LaunchedEffect(state.query) {
        if (state.query != listedQuery) {
            listedQuery = state.query
            listState.scrollToItem(0)
        }
    }

    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val start = insets.calculateStartPadding(direction) + ToolboxDimens.ScreenPadding
    val end = insets.calculateEndPadding(direction) + ToolboxDimens.ScreenPadding

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Row(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(start = ToolboxDimens.ScreenPadding, top = ToolboxDimens.ScreenPadding, end = ToolboxDimens.ScreenPadding),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton(onClick = onBack, contentDescription = stringResource(R.string.search_back))
            SearchField(
                state = field,
                placeholder = stringResource(R.string.search_placeholder),
                clearContentDescription = stringResource(R.string.search_clear),
                onClear = {
                    field.clearText()
                    focusRequester.requestFocus()
                    keyboard?.show()
                },
                onSearchAction = { keyboard?.hide() },
                focusRequester = focusRequester,
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { fieldFocused = it.isFocused },
            )
        }
        // 空输入、没有结果、有结果之间换内容：旧的先淡出，新的再淡入（contentSwap）。只按阶段换，
        // 打字时结果变了（阶段没变）不整块换，由结果行自己淡入淡出、补位（searchItem）
        AnimatedContent(
            targetState = state,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it.phase },
            label = "search-phase",
        ) { shown ->
            val phaseState = when (shown.phase) {
                SearchPhase.IDLE -> idleListState
                SearchPhase.NO_RESULTS -> emptyListState
                SearchPhase.RESULTS -> listState
                SearchPhase.SEARCHING -> null
            }
            // 进程恢复后的第一帧（还没算出结果）：什么也不显示，也不占用结果列表的滚动位置
            if (phaseState == null) Spacer(Modifier.fillMaxSize()) else LazyColumn(
                state = phaseState,
                modifier = Modifier
                    .fillMaxSize()
                    .leavingHidden(this)
                    .scrollEdgeFade(phaseState, colors.background),
                // 底部的 safe drawing 包含键盘：键盘弹出时内容也能滚到键盘上方
                contentPadding = PaddingValues(
                    start = start,
                    top = ToolboxDimens.SectionGapCompact,
                    end = end,
                    bottom = insets.calculateBottomPadding() + ToolboxDimens.ScreenPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(RowGap),
            ) {
                when (shown.phase) {
                    SearchPhase.IDLE -> idleContent(
                        onExample = { field.setTextAndPlaceCursorAtEnd(it) },
                        onCategory = { category ->
                            keyboard?.hide()
                            focusManager.clearFocus()
                            onCategory(category)
                        },
                    )
                    SearchPhase.SEARCHING -> Unit
                    SearchPhase.NO_RESULTS -> item(key = "empty") {
                        EmptyState(
                            title = stringResource(R.string.search_empty_title, shown.query.trim()),
                            message = stringResource(R.string.search_empty_message),
                            icon = ToolboxIcons.Search,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    SearchPhase.RESULTS -> {
                        item(key = "count") {
                            SectionLabel(
                                text = stringResource(R.string.search_result_count, shown.results.size),
                                modifier = Modifier
                                    .searchItem(this)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        items(shown.results, key = { it.id }) { result ->
                            SearchResultRow(
                                result = result,
                                onClick = {
                                    keyboard?.hide()
                                    focusManager.clearFocus()
                                    onResult(result.target)
                                },
                                modifier = Modifier.searchItem(this),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 结果行的增删和补位：补位同 [dev.toolbox.ui.theme.motionItem] 的弹簧；淡入淡出用 contentSwap 的节奏（去掉的 90 ms 淡出，
 * 新出现的等它淡完再用 180 ms 淡入）。打字时结果连着变，同时淡入淡出的话，正在淡出的旧行会和滑过来的行叠在一起，
 * 看着乱；错开以后旧行先走、新行后到。「减少动态效果」打开时什么也不做。
 */
@Composable
private fun Modifier.searchItem(scope: LazyItemScope): Modifier {
    val motion = ToolboxTheme.motion
    if (motion.reduced) return this
    return with(scope) {
        this@searchItem.animateItem(
            fadeInSpec = tween(
                ToolboxDurations.ContentFadeIn,
                delayMillis = ToolboxDurations.ContentFadeOut,
                easing = ToolboxEasing.EaseOut,
            ),
            placementSpec = motion.itemPlacement(),
            fadeOutSpec = tween(ToolboxDurations.ContentFadeOut, easing = ToolboxEasing.Ease),
        )
    }
}

/**
 * 过渡中正在离开的那一份内容：读屏不再念它（新旧两份同时在场时只念新的）。
 * 只在进出状态变的时候重组一次。
 */
@Composable
private fun Modifier.leavingHidden(scope: AnimatedVisibilityScope): Modifier =
    if (scope.transition.targetState == EnterExitState.PostExit) clearAndSetSemantics { } else this

/** 行与行之间 8（和首页数据源列表一样）。 */
private val RowGap = 8.dp

private fun LazyListScope.idleContent(
    onExample: (String) -> Unit,
    onCategory: (Category) -> Unit,
) {
    item(key = "examples") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SectionLabel(stringResource(R.string.search_examples_label))
            Text(
                text = stringResource(R.string.search_examples_note),
                style = ToolboxTheme.typography.note,
                color = ToolboxTheme.colors.inkSecondary,
            )
            PillRow {
                SearchExample.all.forEach { example ->
                    val query = stringResource(example.query)
                    SmallPillButton(
                        text = stringResource(R.string.search_example_pill, query, stringResource(example.kind)),
                        onClick = { onExample(query) },
                    )
                }
            }
        }
    }
    item(key = "categories") {
        Column(
            modifier = Modifier.padding(top = ToolboxDimens.SectionGapCompact),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            SectionLabel(stringResource(R.string.search_categories_label))
            PillRow {
                Category.entries.forEach { category ->
                    ToolPill(
                        text = stringResource(category.title),
                        containerColor = category.color.container,
                        onClick = { onCategory(category) },
                    )
                }
            }
        }
    }
}

/**
 * 一条结果。可点的是白底（和首页数据源行一样，圆角 18），点开的页面从这一行展开；
 * 不可点的是浅灰底、右边白底状态标签，读屏把整行合成一项、念出原因。
 */
@Composable
private fun SearchResultRow(result: SearchResultUi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val categoryColor = result.category.color.container
    val ready = result.status.clickable
    val statusLabel = result.status.label?.let { stringResource(it) }
    val kind = stringResource(
        when (result.target) {
            is SearchTarget.Tool -> R.string.search_kind_tool
            is SearchTarget.Source -> R.string.search_kind_source
        },
    )
    val interaction = if (ready) {
        Modifier
            .sharedCard(result.target.route, ToolboxTheme.shapes.row)
            .pressable(onClick = onClick)
    } else {
        Modifier.semantics(mergeDescendants = true) { if (statusLabel != null) stateDescription = statusLabel }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(interaction)
            .clip(ToolboxTheme.shapes.row)
            .background(if (ready) colors.card else colors.track)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconDot(result.target.icon, categoryColor)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                // 浅灰行上分类色（设备本体的灰蓝）可能看不出来，用白底高亮
                text = highlightedTitle(result.title, result.highlights, if (ready) categoryColor else colors.card),
                style = typography.segment.headingLineBreak(),
                color = colors.ink,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                // 浅灰行上的标签用白底，否则看不见
                if (ready) Tag(kind, compact = true) else WhiteTag(kind)
                // 大字下说明挤到标签下一行时平均分行，不让最后一个字（分类名的半个）单独成行
                result.subtitle?.let { Text(it, style = typography.label.headingLineBreak(), color = colors.inkSecondary) }
            }
        }
        if (statusLabel != null) WhiteTag(statusLabel)
    }
}

/** 命中的字用所属分类色做底，像荧光笔划过。 */
private fun highlightedTitle(title: String, highlights: List<IntRange>, color: Color): AnnotatedString =
    buildAnnotatedString {
        titleSegments(title, highlights).forEach { segment ->
            if (segment.highlighted) withStyle(SpanStyle(background = color)) { append(segment.text) } else append(segment.text)
        }
    }

/** 白底小标签：和不可点工具卡、数据源行上的状态标签同一个样子（设计系统里那个是 internal）。 */
@Composable
private fun WhiteTag(text: String) {
    Text(
        text = text,
        style = ToolboxTheme.typography.tag.headingLineBreak(),
        color = ToolboxTheme.colors.ink,
        modifier = Modifier
            .clip(ToolboxTheme.shapes.pill)
            .background(ToolboxTheme.colors.card)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** 28 dp 分类色圆里一个 18 dp 线条图标，和首页带图标的数据源行一样。装饰，读屏跳过。 */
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

/** 工具用所属分类的图标（工具本身没有图标），数据源用自己的图标。 */
private val SearchTarget.icon: ImageVector
    get() = when (this) {
        is SearchTarget.Tool -> category.icon
        is SearchTarget.Source -> id.icon
    }

/** 点开的页面的路由，给卡片展开转场配对用。 */
private val SearchTarget.route: String?
    get() = when (this) {
        is SearchTarget.Tool -> Routes.tool(id)
        is SearchTarget.Source -> Routes.dataSource(id)
    }

// ── 预览 ──

private fun previewEntries(): List<SearchEntry> = listOf(
    SearchEntry("tool:${ToolId.SOUND_LEVEL.name}", "声级计", "测环境噪声 · 声音", listOf("分贝")),
    SearchEntry("tool:${ToolId.PITCH.name}", "音调侦测", "唱歌、调音 · 声音", emptyList()),
    SearchEntry("tool:${ToolId.AR_MEASURE.name}", "AR 测量", "尺寸与角度", emptyList()),
    SearchEntry("source:${DataSourceId.MICROPHONE.name}", "麦克风", "声音", emptyList()),
    SearchEntry("source:${DataSourceId.PRESSURE.name}", "气压计", "位置与导航", emptyList()),
)

@Composable
private fun SearchPreview(query: String, hardware: HardwareInventory = HardwareInventory.EVERYTHING) {
    val catalog = remember(hardware) { SearchCatalog(previewEntries(), hardware) }
    val results = if (query.isBlank()) emptyList() else catalog.search(query)
    val state = SearchUiState(
        query = query,
        phase = when {
            query.isBlank() -> SearchPhase.IDLE
            results.isEmpty() -> SearchPhase.NO_RESULTS
            else -> SearchPhase.RESULTS
        },
        results = results,
    )
    ToolboxTheme(reducedMotion = true) {
        SearchScreen(state, rememberTextFieldState(query), onBack = {}, onResult = {}, onCategory = {})
    }
}

@Preview(name = "搜索 · 空输入", widthDp = 390, heightDp = 844)
@Composable
private fun SearchIdlePreview() = SearchPreview("")

@Preview(name = "搜索 · 结果", widthDp = 390, heightDp = 844)
@Composable
private fun SearchResultsPreview() = SearchPreview(
    "s",
    HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.BAROMETER),
)

@Preview(name = "搜索 · 没有结果（窄屏大字）", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun SearchEmptyPreview() = SearchPreview("xyzzy")
