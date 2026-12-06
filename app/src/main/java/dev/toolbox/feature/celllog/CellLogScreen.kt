package dev.toolbox.feature.celllog

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.export.Exports
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.cellular.CellFrequencies
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.feature.track.TrackFormat
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers

/** 基站收集簿入口。签名固定，导航图直接调用。 */
@Composable
fun CellLogRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val vm = appViewModel { c ->
        CellLogViewModel(
            simCells = c.sources.cellular?.simCells,
            fixes = c.sources.location.gnssFixes,
            approximate = { c.sources.location.currentApproximate(timeoutMillis = 8_000, maxAgeMillis = 20_000) },
            store = FileCellLogStore.of(appContext),
            io = Dispatchers.IO,
            finishScope = c.appScope,
            wallClock = System::currentTimeMillis,
            clockNanos = SystemClock::elapsedRealtimeNanos,
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    // 详情里返回键先回到列表
    BackHandler(enabled = state.detail != null) { vm.select(null) }
    // 退到后台、锁屏：数据源这时会停，先把收集簿写下去。配置变化重建 Activity 时也走 ON_STOP，那时不用写
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = LocalActivity.current
    DisposableEffect(lifecycleOwner, vm, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) vm.onBackground()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // 收集中保持亮屏：一锁屏就不记了
    KeepScreenOn(state.running)
    TransitionHaptic(state.sessionNew, origin = "celllog") { from, to -> discoveryHaptic(from, to) }
    // 导出：写好的 CSV 交给系统分享面板
    val chooserTitle = stringResource(R.string.celllog_export_chooser)
    LaunchedEffect(vm, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            vm.exports.collect { file ->
                try {
                    val share = Exports.shareIntent(context, file, CellLogCsv.MIME_TYPE)
                    context.startActivity(Intent.createChooser(share, chooserTitle))
                } catch (_: ActivityNotFoundException) {
                    vm.onShareFailed()
                } catch (_: IllegalArgumentException) {
                    // FileProvider 不认这个位置
                    vm.onShareFailed()
                }
            }
        }
    }
    val toolName = stringResource(R.string.tool_cell_log)
    CellLogScreen(
        state = state,
        permission = gate.state,
        actions = CellLogActions(
            onPermissionAction = gate::performNextAction,
            onBack = { if (state.detail != null) vm.select(null) else nav.back() },
            onToggle = vm::toggleCollecting,
            onRawData = { nav.openDataSource(DataSourceId.CELLULAR) },
            onSort = vm::setSort,
            onScope = vm::setScope,
            onSelect = vm::select,
            onClear = vm::clear,
            onExport = { vm.export(newFile = { Exports.newFile(appContext, it) }, title = toolName) },
            onDelete = vm::deleteSelected,
        ),
    )
}

/** 页面上的操作。 */
internal class CellLogActions(
    val onPermissionAction: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onToggle: () -> Unit = {},
    val onRawData: () -> Unit = {},
    val onSort: (CellLogSort) -> Unit = {},
    val onScope: (MapScope) -> Unit = {},
    val onSelect: (String?) -> Unit = {},
    val onClear: () -> Unit = {},
    val onExport: () -> Unit = {},
    val onDelete: () -> Unit = {},
)

private enum class BodyKind { LIST, DETAIL }

/**
 * 基站收集簿页面（无状态）。
 *
 * 列表模式：小区总数和现在连着哪个、三格统计、足迹图、小区列表（点一行进详情）、频段和运营商、导出 / 清空。
 * 详情模式：这个小区的全部事实和它的记录点。没有权限时读数区换成权限提示，已有的记录照常显示在下面。
 */
@Composable
internal fun CellLogScreen(state: CellLogUiState, permission: PermissionUiState, actions: CellLogActions) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    ToolScaffold(
        title = stringResource(R.string.tool_cell_log),
        onBack = actions.onBack,
        backContentDescription = stringResource(if (state.detail != null) R.string.celllog_back_to_list else R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.celllog_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.present) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(if (state.collecting) R.string.celllog_pause else R.string.celllog_resume),
                            onClick = actions.onToggle,
                            modifier = Modifier.fillMaxWidth(),
                            active = !state.collecting,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = permission.isReady && state.canToggle,
                        )
                    },
                    secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), actions.onRawData) },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.celllog_info_title),
                closeContentDescription = stringResource(R.string.celllog_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.celllog_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.celllog_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.celllog_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.celllog_info_failure)),
                ),
            )
        },
    ) {
        if (!state.present) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.celllog_status_unsupported))
                Text(
                    stringResource(R.string.celllog_unsupported_text),
                    style = ToolboxTheme.typography.bodyStrong,
                    color = colors.ink,
                )
            }
            NoteBar(text = stringResource(R.string.celllog_note_reference), label = stringResource(R.string.ui_note_reference))
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        // 详情退出的过渡期间 state.detail 已经是 null，退出的那一份画最后一次的详情
        val shownDetail = rememberLastNonNull(state.detail)
        AnimatedContent(
            targetState = if (state.detail != null) BodyKind.DETAIL else BodyKind.LIST,
            transitionSpec = { motion.contentSwap() },
            label = "celllog-body",
        ) { kind ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (kind) {
                    BodyKind.LIST -> ListContent(state, permission, actions)
                    BodyKind.DETAIL -> shownDetail?.let { DetailContent(it, state, actions.onDelete) }
                }
            }
        }
    }
}

// ── 列表模式 ──

@Composable
private fun ListContent(state: CellLogUiState, permission: PermissionUiState, actions: CellLogActions) {
    val category = Category.WIRELESS.color
    val missing = stringResource(R.string.value_missing)
    val problem = state.storageProblem
    Column {
        // 权限提示和计数面板之间换，只按种类换
        PanelSwap(target = permission.isReady to permission, key = { it.first }) { (ready, shownPermission) ->
            if (ready) {
                CountPanel(state)
            } else {
                PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.celllog_rationale),
                    onAction = actions.onPermissionAction,
                    containerColor = category.container,
                )
            }
        }
        ExpandingBelow(visible = problem != null, gap = ToolboxDimens.SectionGapCompact) {
            val last = remember { arrayOfNulls<StorageProblem>(1) }
            if (problem != null) last[0] = problem
            last[0]?.let { NoteBar(text = stringResource(storageText(it)), tone = NoteTone.Caution) }
        }
    }
    val loaded = state.ready
    ReadingCardRow {
        ReadingCard(
            stringResource(R.string.celllog_card_today),
            if (loaded) state.newToday.toString() else missing,
            dark = true,
            size = ReadingCardSize.Small,
        )
        ReadingCard(stringResource(R.string.celllog_card_located), if (loaded) state.located.toString() else missing, size = ReadingCardSize.Small)
        ReadingCard(stringResource(R.string.celllog_card_nr), if (loaded) state.nrCells.toString() else missing, size = ReadingCardSize.Small)
    }
    MapCard(state, actions.onScope)
    ListCard(state, actions)
    BandsCard(state)
    ActionsCard(state, actions)
    NoteBar(stringResource(R.string.celllog_note_limit), label = stringResource(R.string.ui_note_limit))
    NoteBar(stringResource(R.string.celllog_note_reference), label = stringResource(R.string.ui_note_reference))
}

@StringRes
private fun storageText(problem: StorageProblem): Int = when (problem) {
    StorageProblem.TOO_NEW -> R.string.celllog_too_new
    StorageProblem.UNREADABLE -> R.string.celllog_unreadable
    StorageProblem.WRITE_FAILED -> R.string.celllog_write_failed
}

@Composable
private fun CountPanel(state: CellLogUiState) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val secondary = category.onContainerSecondary
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(chipText(state)))
        val count = if (state.ready) state.total.toString() else stringResource(R.string.value_missing)
        val description = stringResource(R.string.celllog_count_description, count)
        HeroReading(
            value = count,
            unit = stringResource(R.string.celllog_unit_cells),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        if (state.ready) {
            Text(stringResource(R.string.celllog_summary, state.lteSites, state.newToday), style = typography.bodyStrong, color = secondary)
        }
        state.now?.let { now ->
            Text(nowText(now), style = typography.bodyStrong, color = secondary)
        }
        if (state.running) {
            val fix = when {
                !state.hasFix -> stringResource(R.string.celllog_fix_none)
                state.accuracyM != null -> stringResource(R.string.celllog_fix_accuracy, CellLogFormat.meters(state.accuracyM))
                else -> stringResource(R.string.celllog_fix_unknown_accuracy)
            }
            Text(fix, style = typography.bodyStrong, color = secondary)
        }
        if (state.unidentified > 0) {
            Text(stringResource(R.string.celllog_unidentified, state.unidentified), style = typography.bodyStrong, color = secondary)
        }
    }
}

@StringRes
private fun chipText(state: CellLogUiState): Int = when {
    state.phase == LoadPhase.LOADING -> R.string.celllog_chip_loading
    !state.ready -> R.string.celllog_chip_blocked
    !state.collecting -> R.string.celllog_chip_paused
    state.full -> R.string.celllog_chip_full
    else -> R.string.celllog_chip_collecting
}

@Composable
private fun nowText(now: NowLine): String = when (now) {
    NowLine.Waiting -> stringResource(R.string.celllog_now_waiting)
    NowLine.NoCell -> stringResource(R.string.celllog_now_none)
    is NowLine.Serving -> {
        val head = listOfNotNull(now.operator, CellLogFormat.radio(stringResource(ratLabel(now.rat)), now.band)).joinToString(" ")
        val id = now.cellId?.let { siteText(now.rat, it) }
        stringResource(R.string.celllog_now_serving, listOfNotNull(head, id).joinToString(SEPARATOR))
    }
}

/** 小区号的简写：LTE「基站 482253」，NR「NCI …」，其余「CID …」。 */
@Composable
private fun siteText(rat: CellRat, cellId: Long): String = when (rat) {
    CellRat.LTE -> stringResource(R.string.celllog_id_site, lteSite(cellId).first)
    CellRat.NR -> stringResource(R.string.celllog_id_nci, cellId)
    else -> stringResource(R.string.celllog_id_cid, cellId)
}

/** 行和详情里的一串标识：基站号、扇区（LTE）或小区号，再加 TAC / LAC 和物理层标识。 */
@Composable
private fun idParts(rat: CellRat, cellId: Long, areaCode: Int?, pci: Int?): List<String> {
    val parts = mutableListOf<String>()
    if (rat == CellRat.LTE) {
        val (enb, sector) = lteSite(cellId)
        parts += stringResource(R.string.celllog_id_site, enb)
        parts += stringResource(R.string.celllog_id_sector, sector)
    } else {
        parts += siteText(rat, cellId)
    }
    areaCode?.let {
        parts += stringResource(if (rat == CellRat.LTE || rat == CellRat.NR) R.string.celllog_id_tac else R.string.celllog_id_lac, it)
    }
    pci?.let {
        val label = when (rat) {
            CellRat.WCDMA -> R.string.celllog_id_psc
            CellRat.GSM -> R.string.celllog_id_bsic
            CellRat.TDSCDMA -> R.string.celllog_id_cpid
            else -> R.string.celllog_id_pci
        }
        parts += stringResource(label, it)
    }
    return parts
}

@StringRes
private fun ratLabel(rat: CellRat): Int = when (rat) {
    CellRat.NR -> R.string.celllog_rat_nr
    CellRat.LTE -> R.string.celllog_rat_lte
    CellRat.WCDMA -> R.string.celllog_rat_wcdma
    CellRat.TDSCDMA -> R.string.celllog_rat_tdscdma
    CellRat.GSM -> R.string.celllog_rat_gsm
    CellRat.CDMA -> R.string.celllog_rat_cdma
}

/**
 * 「中国移动 · LTE B3」：运营商名没有时只写制式和频段。一行放不下时先在圆点后面断，折成「中国移动 · / LTE B3」；
 * 制式和频段之间哪里能断见 [CellLogFormat.radioTitle]。
 */
@Composable
private fun cellTitle(operator: String?, rat: CellRat, band: String?): String {
    val radio = CellLogFormat.radioTitle(stringResource(ratLabel(rat)), band)
    return listOfNotNull(operator, radio).joinToString(SEPARATOR)
}

/**
 * 各段之间的分隔：圆点前是不换行空格，圆点跟着前一段走。折行时下一行从一段的开头起，不以「·」开头。
 */
private const val SEPARATOR = "\u00A0· "

@Composable
private fun seenString(seen: SeenText): String = when (seen) {
    is SeenText.Today -> stringResource(R.string.celllog_seen_today, seen.time)
    is SeenText.DaysAgo -> stringResource(R.string.celllog_seen_days, seen.days)
    is SeenText.OnDate -> seen.date
}

@Composable
private fun dbmText(dbm: Int?): String =
    dbm?.let { stringResource(R.string.celllog_dbm, CellLogFormat.dbm(it)) } ?: stringResource(R.string.value_missing)

@Composable
private fun MapCard(state: CellLogUiState, onScope: (MapScope) -> Unit) {
    val colors = ToolboxTheme.colors
    val grid = TrackFormat.gridStep(state.map.viewport.gridStep)
    ControlCard(title = stringResource(R.string.celllog_map_title)) {
        OptionGroup(
            labels = listOf(stringResource(R.string.celllog_scope_nearby), stringResource(R.string.celllog_scope_all)),
            selectedIndex = state.scope.ordinal,
            onSelect = { onScope(MapScope.entries[it]) },
            modifier = Modifier.fillMaxWidth(),
            disabledIndices = if (state.nearbyAvailable) emptySet() else setOf(MapScope.NEARBY.ordinal),
        )
        FootprintMap(
            map = state.map,
            description = stringResource(R.string.celllog_map_description, state.map.dots.size, grid),
            emptyText = if (state.map.located > 0) {
                null
            } else {
                when (state.emptyReason) {
                    EmptyReason.LOADING -> null
                    EmptyReason.BLOCKED -> stringResource(R.string.celllog_map_blocked)
                    EmptyReason.NOTHING_YET -> stringResource(R.string.celllog_map_empty)
                }
            },
        )
        Text(stringResource(R.string.celllog_map_caption, grid), style = ToolboxTheme.typography.label, color = colors.inkSecondary)
    }
}

@Composable
private fun ListCard(state: CellLogUiState, actions: CellLogActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.celllog_list_title)) {
        OptionGroup(
            labels = listOf(stringResource(R.string.celllog_sort_recent), stringResource(R.string.celllog_sort_strongest)),
            selectedIndex = state.sort.ordinal,
            onSelect = { actions.onSort(CellLogSort.entries[it]) },
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.rows.isEmpty()) {
            val empty = when (state.emptyReason) {
                EmptyReason.LOADING -> R.string.celllog_list_loading
                EmptyReason.BLOCKED -> R.string.celllog_list_blocked
                EmptyReason.NOTHING_YET -> R.string.celllog_list_empty
            }
            Text(stringResource(empty), style = typography.note, color = colors.inkSecondary)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.rows.forEach { row ->
                    key(row.key) { CellRowView(row) { actions.onSelect(row.key) } }
                }
            }
            val footer = if (state.total > state.rows.size) {
                stringResource(R.string.celllog_list_footer_capped, state.rows.size, state.total)
            } else {
                stringResource(R.string.celllog_list_footer, state.total)
            }
            Text(footer, style = typography.label, color = colors.inkSecondary)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CellRowView(row: CellLogRow, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val title = cellTitle(row.operator, row.rat, row.band)
    val ids = idParts(row.rat, row.cellId, row.areaCode, row.pci).joinToString(SEPARATOR)
    val tags = listOfNotNull(
        if (row.servingNow) stringResource(R.string.celllog_tag_now) else seenString(row.seen),
        stringResource(R.string.celllog_tag_today).takeIf { row.newToday },
        stringResource(R.string.celllog_tag_no_fix).takeIf { !row.located },
    )
    val dbm = dbmText(row.bestDbm)
    val description = stringResource(R.string.celllog_row_description, title, dbm, ids, tags.joinToString("，"))
    val divider = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.celllog_row_action), onClick = onClick)
            .semantics { contentDescription = description }
            .padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {},
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            // 大字体下标题、编号放不下时折行，不截掉频段和 PCI；行高跟着长。
            // 标题不用平均分行：它会为了两行差不多长把运营商名拆开（「中国移 / 动 · LTE B8」）
            Text(title, style = typography.bodyStrong, color = colors.ink)
            Text(ids, style = typography.label, color = colors.inkSecondary)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tags.forEach { Tag(it, compact = true) }
            }
        }
        NumericText(
            dbm,
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            autoShrink = false,
            modifier = Modifier
                .widthIn(min = 72.dp)
                .clearAndSetSemantics {},
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BandsCard(state: CellLogUiState) {
    if (state.bands.isEmpty() && state.networks.isEmpty()) return
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.celllog_bands_title)) {
        if (state.bands.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                state.bands.forEach { Tag(it) }
            }
        }
        state.networks.forEach { n ->
            val text = if (n.operator != null) {
                stringResource(R.string.celllog_network_named, n.plmn, n.operator, n.count)
            } else {
                stringResource(R.string.celllog_network, n.plmn, n.count)
            }
            Text(text, style = typography.note, color = colors.ink)
        }
    }
}

@Composable
private fun ActionsCard(state: CellLogUiState, actions: CellLogActions) {
    // 白卡片上用页面底色做胶囊底，不然看不出按钮
    val pill = ToolboxTheme.colors.background
    val problem = when (state.export) {
        ExportStatus.WRITE_FAILED -> R.string.celllog_export_write_failed
        ExportStatus.SHARE_FAILED -> R.string.celllog_export_share_failed
        ExportStatus.IDLE, ExportStatus.WRITING -> null
    }
    val lastProblem = remember { arrayOfNulls<Int>(1) }
    if (problem != null) lastProblem[0] = problem
    Column {
        ControlCard(title = stringResource(R.string.celllog_actions_title)) {
            PillRow {
                SmallPillButton(
                    stringResource(if (state.export == ExportStatus.WRITING) R.string.celllog_exporting else R.string.celllog_export),
                    actions.onExport,
                    enabled = state.canExport,
                    containerColor = pill,
                )
                SmallPillButton(
                    stringResource(if (state.clearArmed) R.string.celllog_clear_confirm else R.string.celllog_clear),
                    actions.onClear,
                    enabled = state.canClear,
                    containerColor = pill,
                )
            }
        }
        ExpandingBelow(visible = problem != null, gap = ToolboxDimens.SectionGapCompact) {
            lastProblem[0]?.let { NoteBar(text = stringResource(it), tone = NoteTone.Caution) }
        }
    }
}

// ── 详情模式 ──

@Composable
private fun DetailContent(detail: CellLogDetail, state: CellLogUiState, onDelete: () -> Unit) {
    val cell = detail.cell
    DetailPanel(detail)
    KeyValueGrid(detailFacts(detail))
    val grid = TrackFormat.gridStep(detail.map.viewport.gridStep)
    ControlCard(title = stringResource(R.string.celllog_detail_where)) {
        if (cell.points.isEmpty()) {
            Text(
                stringResource(R.string.celllog_detail_no_points),
                style = ToolboxTheme.typography.note,
                color = ToolboxTheme.colors.inkSecondary,
            )
        } else {
            FootprintMap(
                map = detail.map,
                description = stringResource(R.string.celllog_detail_map_description, cell.points.size, grid),
                emptyText = null,
            )
            Text(
                stringResource(R.string.celllog_map_caption, grid),
                style = ToolboxTheme.typography.label,
                color = ToolboxTheme.colors.inkSecondary,
            )
        }
    }
    ControlCard {
        PillRow {
            SmallPillButton(
                stringResource(if (state.deleteArmed) R.string.celllog_delete_confirm else R.string.celllog_delete),
                onDelete,
                enabled = state.ready,
                containerColor = ToolboxTheme.colors.background,
            )
        }
    }
    NoteBar(stringResource(R.string.celllog_note_reference), label = stringResource(R.string.ui_note_reference))
}

@Composable
private fun DetailPanel(detail: CellLogDetail) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val cell = detail.cell
    val requester = remember { BringIntoViewRequester() }
    // 列表可能已经滚得很远，详情第一次出现时把它滚进视野
    LaunchedEffect(requester) {
        withFrameNanos { }
        requester.bringIntoView()
    }
    InstrumentPanel(
        containerColor = category.container,
        modifier = Modifier.bringIntoViewRequester(requester),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val chip = if (detail.servingNow) {
            stringResource(R.string.celllog_tag_now)
        } else {
            stringResource(R.string.celllog_seen_ago, seenString(detail.seen))
        }
        StatusChip(chip)
        Text(cellTitle(cell.operator, cell.rat, cell.band), style = typography.displayTitle, color = ToolboxTheme.colors.ink)
        val site = if (cell.rat == CellRat.LTE) {
            val (enb, sector) = lteSite(cell.cellId)
            listOf(stringResource(R.string.celllog_id_site, enb), stringResource(R.string.celllog_id_sector, sector))
        } else {
            listOf(siteText(cell.rat, cell.cellId))
        }
        Text(site.joinToString(SEPARATOR), style = typography.bodyStrong, color = category.onContainerSecondary)
    }
}

@Composable
private fun detailFacts(detail: CellLogDetail): List<KeyValue> {
    val cell = detail.cell
    val missing = stringResource(R.string.value_missing)
    val idLabel = when (cell.rat) {
        CellRat.LTE -> R.string.celllog_fact_eci
        CellRat.NR -> R.string.celllog_fact_nci
        else -> R.string.celllog_fact_cid
    }
    val areaLabel = if (cell.rat == CellRat.LTE || cell.rat == CellRat.NR) R.string.celllog_fact_tac else R.string.celllog_fact_lac
    val pciLabel = when (cell.rat) {
        CellRat.WCDMA -> R.string.celllog_fact_psc
        CellRat.GSM -> R.string.celllog_fact_bsic
        CellRat.TDSCDMA -> R.string.celllog_fact_cpid
        else -> R.string.celllog_fact_pci
    }
    return listOf(
        // 小区号有九、十位，三列格里会从中间断开：单独占一行
        KeyValue(stringResource(idLabel), cell.cellId.toString(), wide = true),
        KeyValue(stringResource(areaLabel), cell.areaCode?.toString() ?: missing),
        KeyValue(stringResource(pciLabel), cell.pci?.toString() ?: missing),
        KeyValue(stringResource(R.string.celllog_fact_channel), cell.channel?.toString() ?: missing),
        KeyValue(
            stringResource(R.string.celllog_fact_frequency),
            detail.frequencyMhz?.let { stringResource(R.string.celllog_mhz, CellFrequencies.mhzText(it)) } ?: missing,
        ),
        KeyValue(stringResource(R.string.celllog_fact_plmn), cell.plmn),
        KeyValue(stringResource(R.string.celllog_fact_visits), stringResource(R.string.celllog_times, cell.visits)),
        KeyValue(stringResource(R.string.celllog_fact_best), dbmText(cell.bestDbm)),
        KeyValue(stringResource(R.string.celllog_fact_points), cell.points.size.toString()),
        KeyValue(stringResource(R.string.celllog_fact_first), detail.firstSeen, wide = true),
        KeyValue(stringResource(R.string.celllog_fact_last), detail.lastSeen, wide = true),
    )
}

// ── 预览 ──

private val previewZone: ZoneId = ZoneId.of("Asia/Shanghai")

/** 2026-12-05 15:00（北京时间）。 */
private const val PREVIEW_NOW = 1_796_454_000_000L

private fun previewCell(
    rat: CellRat,
    cellId: Long,
    band: String?,
    dbm: Int?,
    daysAgo: Int,
    points: Int,
    operator: String? = "中国移动",
    mnc: String = "00",
    channel: Int = 1300,
): LoggedCell {
    val seen = PREVIEW_NOW - daysAgo * 86_400_000L - 3_600_000L
    return LoggedCell(
        rat = rat, mcc = "460", mnc = mnc, cellId = cellId, areaCode = 21514, pci = 214, channel = channel, band = band,
        operator = operator, served = true, firstSeenMillis = seen - 600_000L, lastSeenMillis = seen, visits = 3,
        bestDbm = dbm,
        points = (0 until points).map { i ->
            CellPoint(39.9042 + 0.004 * i + cellId % 7 * 0.003, 116.4074 + 0.006 * i - cellId % 5 * 0.004, 8, dbm, null, seen)
        },
    )
}

private fun previewState(selected: String? = null, collecting: Boolean = true): CellLogUiState {
    val cells = listOf(
        previewCell(CellRat.LTE, 123_456_789L, "B3", -97, 0, 2),
        previewCell(CellRat.LTE, 123_456_790L, "B3", -88, 0, 1),
        previewCell(CellRat.NR, 9_876_543_210L, "n41", -102, 1, 1),
        previewCell(CellRat.LTE, 98_765_432L, "B8", -110, 3, 0),
        previewCell(CellRat.LTE, 77_777_777L, "B1", -91, 12, 3, operator = "中国联通", mnc = "01"),
        previewCell(CellRat.GSM, 4_321L, "GSM 900", null, 30, 1),
        previewCell(CellRat.GSM, 5_432L, "DCS 1800", -110, 2, 1, channel = 850),
    )
    val book = CellLogBook(cells.associateBy { it.key })
    val fix = dev.toolbox.core.source.location.LocationFix(39.9042, 116.4074, null, 8f, "gps", PREVIEW_NOW, 1_000_000_000L)
    val session = CellLogSession(phase = LoadPhase.READY, book = book, fix = fix, unidentified = setOf("LTE:1300:12", "LTE:1300:88"))
    val state = CellLogState.build(
        session = session,
        controls = CellLogControls(collecting = collecting, selected = selected),
        present = true,
        permissionReady = true,
        nowMillis = PREVIEW_NOW,
        nowNanos = 1_000_000_000L,
        zone = previewZone,
    )
    return if (collecting) state.copy(now = NowLine.Serving("中国移动", CellRat.LTE, "B3", 123_456_789L)) else state
}

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

@Preview(name = "基站收集簿 · 收集中", widthDp = 390, heightDp = 2200)
@Composable
private fun CellLogPreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(previewState(), granted, CellLogActions())
}

@Preview(name = "基站收集簿 · 详情", widthDp = 390, heightDp = 1200)
@Composable
private fun CellLogDetailPreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(previewState(selected = "LTE|460|00|123456789"), granted, CellLogActions())
}

@Preview(name = "基站收集簿 · 空、等第一份", widthDp = 390, heightDp = 1500)
@Composable
private fun CellLogEmptyPreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(
        CellLogUiState(phase = LoadPhase.READY, running = true, now = NowLine.Waiting),
        granted,
        CellLogActions(),
    )
}

@Preview(name = "基站收集簿 · 没权限", widthDp = 390, heightDp = 1800)
@Composable
private fun CellLogPermissionPreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(
        previewState(collecting = false),
        PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Denied),
        CellLogActions(),
    )
}

@Preview(name = "基站收集簿 · 本机没有蜂窝", widthDp = 390, heightDp = 844)
@Composable
private fun CellLogUnsupportedPreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(CellLogUiState(present = false), granted, CellLogActions())
}

@Preview(name = "基站收集簿 · 新版本写的", widthDp = 390, heightDp = 1500)
@Composable
private fun CellLogTooNewPreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(CellLogUiState(phase = LoadPhase.TOO_NEW), granted, CellLogActions())
}

@Preview(name = "基站收集簿 · 文件读不出来", widthDp = 390, heightDp = 1500)
@Composable
private fun CellLogUnreadablePreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(CellLogUiState(phase = LoadPhase.UNREADABLE, clearArmed = true), granted, CellLogActions())
}

@Preview(name = "基站收集簿 · 360 dp 大字", widthDp = 360, heightDp = 2600, fontScale = 1.5f)
@Composable
private fun CellLogLargeFontPreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(previewState(), granted, CellLogActions())
}

@Preview(name = "基站收集簿 · 360 dp 两倍大字", widthDp = 360, heightDp = 4200, fontScale = 2f)
@Composable
private fun CellLogHugeFontPreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(previewState(), granted, CellLogActions())
}

@Preview(name = "基站收集簿 · GSM 详情 · 360 dp 两倍大字", widthDp = 360, heightDp = 1900, fontScale = 2f)
@Composable
private fun CellLogGsmDetailHugeFontPreview() = ToolboxTheme(reducedMotion = true) {
    CellLogScreen(previewState(selected = "GSM|460|00|21514|5432"), granted, CellLogActions())
}
