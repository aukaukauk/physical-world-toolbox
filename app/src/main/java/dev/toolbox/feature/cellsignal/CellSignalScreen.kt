package dev.toolbox.feature.cellsignal

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.source.cellular.CellConnection
import dev.toolbox.core.source.cellular.CellDisplayReading
import dev.toolbox.core.source.cellular.CellDisplayUnavailable
import dev.toolbox.core.source.cellular.CellFrequencies
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.cellular.SimCells
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 蜂窝信号入口。签名固定，导航图直接调用。 */
@Composable
fun CellSignalRoute(nav: AppNavigator) {
    val vm = appViewModel { CellSignalViewModel(it.sources.cellular, records = { it.records }, appScope = it.appScope) }
    // 页面展开完才收集，数据源也就那时才注册
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（数据源这时也注销了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_cellular)
    // 精确位置只为各卡的小区信息；没有时信号强度照样显示，也照样能录（PCI、信道号两列为空）
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    CellSignalScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.CELLULAR) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/**
 * 蜂窝信号页面（无状态）：数据卡的主读数和信号格、四排读数卡（服务小区、信号质量、状态栏图标背后的网络、
 * 载波和离基站的距离）、最近 60 秒曲线、每张卡的服务小区和邻区。说明、参照和限制都在说明卡里。
 *
 * 信号强度不需要权限；小区列表要精确位置权限，没有时列表的位置换成权限提示。
 * 收到第一条读数后才能开始录制（本机没有蜂窝网络时不能录）；飞行模式、没有卡、无服务时也能录。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun CellSignalScreen(
    state: CellSignalUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val status = state.status
    ToolScaffold(
        title = stringResource(R.string.tool_cellular),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.cellsignal_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                enabled = state.present && state.reading != null,
                secondary = { SecondaryActionButton(stringResource(R.string.cellsignal_raw), onClick = onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.cellsignal_info_title),
                closeContentDescription = stringResource(R.string.cellsignal_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.cellsignal_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.cellsignal_note_reference)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.cellsignal_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.cellsignal_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.cellsignal_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.cellsignal_note_neighbors)),
                    InfoSheetRow(stringResource(R.string.cellsignal_icon_info_title), stringResource(R.string.cellsignal_icon_info)),
                    InfoSheetRow(stringResource(R.string.cellsignal_ta_info_title), stringResource(R.string.cellsignal_ta_info)),
                    InfoSheetRow(stringResource(R.string.cellsignal_info_record_title), stringResource(R.string.cellsignal_info_record)),
                ),
            )
        },
    ) {
        if (status == CellPageStatus.ABSENT) {
            InstrumentPanel(containerColor = category.container) {
                Text(stringResource(R.string.cellsignal_absent), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
            }
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        val gap = ToolboxDimens.SectionGapCompact
        // 飞行模式下射频全关，小区列表必然为空，不用要权限
        val cellsApply = status != CellPageStatus.AIRPLANE
        // 主读数区下面的权限提示、读数卡和曲线、小区列表随权限和状态展开、收起（下面的块被平滑地顶开）。
        // 它们和上一块的间距都放在展开的那一块里（上内边距），展开开始、收起结束时不会跳一下
        Column {
            HeroPanel(state)
            AnimatedVisibility(visible = cellsApply && !permission.isReady, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                Box(Modifier.padding(top = gap)) {
                    PermissionPrompt(
                        state = permission,
                        rationale = stringResource(R.string.cellsignal_rationale),
                        onAction = onPermissionAction,
                        containerColor = category.container,
                    )
                }
            }
            AnimatedVisibility(
                visible = status == CellPageStatus.LIVE || status == CellPageStatus.WAITING,
                enter = motion.expandEnter(),
                exit = motion.collapseExit(),
            ) {
                Column(Modifier.padding(top = gap), verticalArrangement = Arrangement.spacedBy(gap)) {
                    Tiles(state)
                    IconTiles(state)
                    HistoryCard(state)
                }
            }
            // 定位关着是要处理的状态，就地提示；还在等小区信息、没有读到卡时这一块不出现
            val cells = when {
                !cellsApply || !permission.isReady -> null
                !state.locationOn -> CellsBlock.LOCATION_OFF
                state.sims.isNotEmpty() -> CellsBlock.SIMS
                else -> null
            }
            AnimatedVisibility(visible = cells != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                // 收起的过程中画收起前的那一种
                val shown = rememberLastNonNull(cells)
                Box(Modifier.padding(top = gap)) { if (shown != null) SimSections(state, shown) }
            }
        }
    }
}

/** 小区那一块放什么：定位关着的提示，或每张卡的小区列表。 */
private enum class CellsBlock { LOCATION_OFF, SIMS }

/** 主读数区：数据卡的信号强度和信号格，下面一行是这个数叫什么；飞行模式、没有卡、无服务时读数是「—」，那一行换成原因。 */
@Composable
private fun HeroPanel(state: CellSignalUiState) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val primary = state.primary
    val live = state.status == CellPageStatus.LIVE || state.status == CellPageStatus.WAITING
    val value = primary?.power?.let(::signed) ?: stringResource(R.string.value_missing)
    val label = stringResource(if (live) powerLabel(primary?.rat) else statusTitle(state.status))
    val description = if (live) stringResource(R.string.cellsignal_hero_description, label, value, state.bars) else label
    InstrumentPanel(containerColor = category.container) {
        Column(
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                // 单位和信号条之间留空，不然「dBm」的 m 贴着第一格，像连成一串
                HeroReading(
                    value = value,
                    unit = stringResource(R.string.unit_dbm),
                    style = typography.readingPanelCompact,
                    modifier = Modifier.weight(1f, fill = false).padding(end = 12.dp),
                )
                LevelBars(state.bars)
            }
            Text(label, style = typography.bodyStrong, color = category.onContainerSecondary)
        }
    }
}

/** 五格信号，高的在右（设计稿 12 宽、8 + 8n 高、间距 5、圆角 4）。装饰，读屏念主读数那一句。 */
@Composable
private fun LevelBars(bars: Int) {
    val ink = ToolboxTheme.colors.ink
    Canvas(Modifier.size(width = 80.dp, height = 48.dp)) {
        val w = 12.dp.toPx()
        val gap = 5.dp.toPx()
        val r = CornerRadius(4.dp.toPx())
        for (i in 1..5) {
            val h = (8 + i * 8).dp.toPx()
            val x = (i - 1) * (w + gap)
            drawRoundRect(if (i <= bars) ink else ink.copy(alpha = 0.2f), Offset(x, size.height - h), Size(w, h), r)
        }
    }
}

/** 服务小区的两排读数：制式、频段、频率；质量、信噪比、物理层标识。频段、频率、标识要小区信息（精确位置权限）。 */
@Composable
private fun Tiles(state: CellSignalUiState) {
    val missing = stringResource(R.string.value_missing)
    val primary = state.primary
    val serving = state.serving
    val rat = primary?.rat ?: serving?.rat
    val mode = state.reading?.mode?.takeIf { state.status == CellPageStatus.LIVE }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.cellsignal_tile_mode),
            value = mode?.let { stringResource(modeLabel(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.cellsignal_tile_band),
            value = serving?.band ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.cellsignal_tile_frequency),
            value = serving?.frequencyMhz?.let { stringResource(R.string.cellsignal_mhz, CellFrequencies.mhzText(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(qualityTileLabel(rat)),
            value = primary?.quality?.let { stringResource(R.string.cellsignal_db, signed(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(sinrTileLabel(rat)),
            value = primary?.sinr?.let { stringResource(R.string.cellsignal_db, signed(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(idLabel(rat)),
            value = serving?.pci?.toString() ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 主读数最近 60 秒的曲线，纵轴标 dBm，下面两端标时间。 */
@Composable
private fun HistoryCard(state: CellSignalUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val points = state.history
    val buffer = remember { TimeSeriesBuffer(capacity = HISTORY_CAPACITY) }
    LaunchedEffect(points) {
        buffer.replaceAll(points.size, { points[it].timeMillis }, { _, i -> points[i].value })
    }
    val span = state.span
    val label = stringResource(powerLabel(state.primary?.rat))
    ControlCard {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.cellsignal_chart_description, label),
            windowMillis = HISTORY_WINDOW_MILLIS,
            range = ChartRange.Fixed(span.lo, span.hi),
            yLabels = { signed(it.toInt()) },
            emptyText = null,
            height = 80.dp,
        )
        Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.cellsignal_chart_ago), style = typography.numericAxis, color = colors.inkSecondary)
            Text(stringResource(R.string.cellsignal_chart_now), style = typography.numericAxis, color = colors.inkSecondary)
        }
    }
}

/** 曲线缓冲容量：60 秒每秒一个点，加上断点的余量。 */
private const val HISTORY_CAPACITY = 128

/** 白卡片：圆角 28、内边距 16、块间距 10（和设计稿一致）。 */
@Composable
private fun WhiteCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@Composable
private fun SimSections(state: CellSignalUiState, block: CellsBlock) {
    when (block) {
        CellsBlock.LOCATION_OFF -> NoteBar(text = stringResource(R.string.cellsignal_cells_location_off), tone = NoteTone.Caution)
        CellsBlock.SIMS -> Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
            state.sims.forEach { sim -> key(sim.slotIndex) { SimCard(sim) } }
        }
    }
}

/** 一张卡：卡头是卡槽和运营商，右边是服务小区和邻区的个数；下面每个小区一行。还没回过小区信息时只有卡头。 */
@Composable
private fun SimCard(sim: SimSection) {
    WhiteCard {
        val title = sim.operatorName?.let { stringResource(R.string.cellsignal_sim_operator, sim.slotIndex + 1, it) }
            ?: stringResource(R.string.cellsignal_sim, sim.slotIndex + 1)
        val caption = if (sim.received) stringResource(R.string.cellsignal_sim_caption, sim.servingCount, sim.neighborCount) else null
        CardHeader(title, stringResource(R.string.cellsignal_tag_data).takeIf { sim.dataSim }, caption)
        // 新出现的小区淡入，其余的不做补位：同一类里按信号排，邻区每秒都可能换位置，整块跟着动会晃眼。
        // 认不出是哪个小区的行（按序号的键，见 CellRow.stable）连淡入也不做，免得把两个小区当成一个
        sim.rows.forEach { row -> key(row.key) { MotionRow(lookahead = null, appear = row.stable) { CellRowView(row) } } }
    }
}

/** 卡头：卡槽和运营商、可选的标签（「移动数据」），右边是小区个数；放不下时换行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardHeader(title: String, tag: String?, caption: String?) {
    val colors = ToolboxTheme.colors
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        // 标题和右边的个数之间至少留 12 dp，留不出时个数换到下一行开头，不贴着标题挤在同一行
        Row(
            modifier = Modifier.padding(end = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = ToolboxTheme.typography.cardTitle, color = colors.ink)
            if (tag != null) Tag(tag, compact = true)
        }
        if (caption != null) Text(caption, style = ToolboxTheme.typography.label, color = colors.inkSecondary)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CellRowView(row: CellRow) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val title = listOfNotNull(
        stringResource(ratLabel(row.rat)),
        row.band,
        row.pci?.let { stringResource(R.string.cellsignal_row_id, stringResource(idLabel(row.rat)), it.toString()) },
    ).joinToString(" · ")
    val power = row.power?.let { stringResource(R.string.cellsignal_dbm, signed(it)) } ?: stringResource(R.string.value_missing)
    val details = listOfNotNull(
        row.channel?.let { stringResource(R.string.cellsignal_row_id, stringResource(channelLabel(row.rat)), it.toString()) },
        row.frequencyMhz?.let { stringResource(R.string.cellsignal_mhz, CellFrequencies.mhzText(it)) },
        row.quality?.let { stringResource(R.string.cellsignal_row_metric, stringResource(qualityTileLabel(row.rat)), signed(it)) },
        row.sinr?.let { stringResource(R.string.cellsignal_row_metric, stringResource(sinrTileLabel(row.rat)), signed(it)) },
        row.timingAdvance?.let { stringResource(R.string.cellsignal_ta_row, it) },
    ).joinToString(" · ")
    val idParts = listOfNotNull(
        row.cellId?.let { stringResource(R.string.cellsignal_row_id, stringResource(cellIdLabel(row.rat)), it.toString()) },
        row.areaCode?.let { stringResource(R.string.cellsignal_row_id, stringResource(areaLabel(row.rat)), it.toString()) },
        row.plmn,
    )
    val ids = idParts.joinToString(" · ")
    val role = when (row.role) {
        CellRole.SERVING -> stringResource(R.string.cellsignal_role_serving)
        CellRole.SECONDARY -> stringResource(R.string.cellsignal_role_secondary)
        CellRole.NEIGHBOR -> null
    }
    val description = listOfNotNull(role, title, power, details.ifEmpty { null }, ids.ifEmpty { null }).joinToString("，")
    val divider = colors.background
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .padding(top = 10.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        // 标题末尾的编号和信号强度之间留空，不然「PCI 302」「−106 dBm」读起来像减法
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = typography.segment, color = colors.ink, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            NumericText(power, style = typography.numericLabel, color = colors.ink, autoShrink = false)
        }
        if (details.isNotEmpty()) Text(details, style = typography.label, color = colors.inkSecondary)
        if (role != null || ids.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (role != null) Tag(role, compact = true)
                // 「NCI … · TAC … · 460-00」有四十来个字符，窄屏、大字号下一行放不下：每一段各占一格，
                // 放不下时整段换到下一行，不从中间截断
                idParts.forEachIndexed { i, part ->
                    NumericText(
                        if (i < idParts.lastIndex) "$part ·" else part,
                        style = typography.numericCaption,
                        color = colors.inkSecondary,
                        autoShrink = false,
                    )
                }
            }
        }
    }
}

// ── 文案对照 ──

@StringRes
internal fun modeLabel(mode: CellMode): Int = when (mode) {
    CellMode.NR_SA -> R.string.cellsignal_mode_nr_sa
    CellMode.NR_NSA -> R.string.cellsignal_mode_nr_nsa
    CellMode.LTE -> R.string.cellsignal_rat_lte
    CellMode.WCDMA -> R.string.cellsignal_rat_wcdma
    CellMode.TDSCDMA -> R.string.cellsignal_rat_tdscdma
    CellMode.GSM -> R.string.cellsignal_rat_gsm
    CellMode.CDMA -> R.string.cellsignal_rat_cdma
}

@StringRes
internal fun ratLabel(rat: CellRat): Int = when (rat) {
    CellRat.NR -> R.string.cellsignal_rat_nr
    CellRat.LTE -> R.string.cellsignal_rat_lte
    CellRat.WCDMA -> R.string.cellsignal_rat_wcdma
    CellRat.TDSCDMA -> R.string.cellsignal_rat_tdscdma
    CellRat.GSM -> R.string.cellsignal_rat_gsm
    CellRat.CDMA -> R.string.cellsignal_rat_cdma
}

/** 主读数叫什么：LTE 是 RSRP、NR 是 SS-RSRP、WCDMA / TD-SCDMA 是 RSCP、GSM / CDMA 是 RSSI。 */
@StringRes
internal fun powerLabel(rat: CellRat?): Int = when (rat) {
    null, CellRat.LTE -> R.string.cellsignal_label_rsrp
    CellRat.NR -> R.string.cellsignal_label_ss_rsrp
    CellRat.WCDMA, CellRat.TDSCDMA -> R.string.cellsignal_label_rscp
    CellRat.GSM, CellRat.CDMA -> R.string.cellsignal_label_rssi
}

@StringRes
internal fun qualityTileLabel(rat: CellRat?): Int = when (rat) {
    null, CellRat.LTE -> R.string.cellsignal_label_rsrq
    CellRat.NR -> R.string.cellsignal_label_ss_rsrq
    CellRat.WCDMA -> R.string.cellsignal_label_ecno
    else -> R.string.cellsignal_label_quality
}

@StringRes
internal fun sinrTileLabel(rat: CellRat?): Int = when (rat) {
    CellRat.NR -> R.string.cellsignal_label_ss_sinr
    else -> R.string.cellsignal_label_sinr
}

/** 小区的物理层标识：LTE / NR 的 PCI、WCDMA 的 PSC、TD-SCDMA 的 CPID、GSM 的 BSIC。 */
@StringRes
internal fun idLabel(rat: CellRat?): Int = when (rat) {
    CellRat.WCDMA -> R.string.cellsignal_label_psc
    CellRat.TDSCDMA -> R.string.cellsignal_label_cpid
    CellRat.GSM -> R.string.cellsignal_label_bsic
    else -> R.string.cellsignal_label_pci
}

@StringRes
internal fun channelLabel(rat: CellRat): Int = when (rat) {
    CellRat.LTE -> R.string.cellsignal_label_earfcn
    CellRat.NR -> R.string.cellsignal_label_nrarfcn
    CellRat.WCDMA, CellRat.TDSCDMA -> R.string.cellsignal_label_uarfcn
    CellRat.GSM, CellRat.CDMA -> R.string.cellsignal_label_arfcn
}

@StringRes
internal fun cellIdLabel(rat: CellRat): Int = when (rat) {
    CellRat.LTE -> R.string.cellsignal_label_eci
    CellRat.NR -> R.string.cellsignal_label_nci
    else -> R.string.cellsignal_label_cid
}

@StringRes
internal fun areaLabel(rat: CellRat): Int = when (rat) {
    CellRat.LTE, CellRat.NR -> R.string.cellsignal_label_tac
    else -> R.string.cellsignal_label_lac
}

/** 没有读数的原因，写在主读数下面那一行。 */
@StringRes
private fun statusTitle(status: CellPageStatus): Int = when (status) {
    CellPageStatus.AIRPLANE -> R.string.cellsignal_airplane_title
    CellPageStatus.NO_SIM -> R.string.cellsignal_no_sim_title
    CellPageStatus.NO_SERVICE -> R.string.cellsignal_no_service_title
    CellPageStatus.ABSENT, CellPageStatus.WAITING, CellPageStatus.LIVE -> R.string.value_missing
}

// ── 预览 ──

private const val SEC = 1_000_000_000L

private val previewReading = CellularReading(
    state = CellState.IN_SERVICE,
    mode = CellMode.LTE,
    primary = CellSignal(CellRat.LTE, power = -97, quality = -11, sinr = 14),
    slotIndex = 0,
    timestampNanos = 60 * SEC,
)

private val previewCells = SimCellsSnapshot(
    sims = listOf(
        SimCells(
            slotIndex = 0,
            subscriptionId = 1,
            operatorName = "中国移动",
            isDataSim = true,
            cells = listOf(
                CellIdentityInfo(
                    CellRat.LTE, registered = true, bands = listOf(3), pci = 214, channel = 1300, bandwidthKhz = 20_000,
                    cellId = 123_456_789L, areaCode = 21_514, mcc = "460", mnc = "00",
                    signal = CellSignal(CellRat.LTE, -97, -11, 14, timingAdvance = 12), connection = CellConnection.PRIMARY,
                ),
                CellIdentityInfo(CellRat.LTE, registered = false, pci = 87, channel = 1300, signal = CellSignal(CellRat.LTE, -101, -14)),
                CellIdentityInfo(CellRat.LTE, registered = false, pci = 302, channel = 100, signal = CellSignal(CellRat.LTE, -106, -16)),
                CellIdentityInfo(CellRat.LTE, registered = false, pci = 15, channel = 1300, signal = CellSignal(CellRat.LTE, -112, -19)),
            ),
            updatedNanos = 59 * SEC,
        ),
        SimCells(
            slotIndex = 1,
            subscriptionId = 2,
            operatorName = "中国联通",
            isDataSim = false,
            cells = listOf(
                CellIdentityInfo(
                    CellRat.NR, registered = true, bands = listOf(78), pci = 501, channel = 633_984,
                    mcc = "460", mnc = "01", signal = CellSignal(CellRat.NR, -88, -11, 9),
                ),
            ),
            updatedNanos = 59 * SEC,
        ),
    ),
    locationOn = true,
    timestampNanos = 60 * SEC,
)

private val previewDisplay = CellDisplayReading(networkType = 13, overrideType = 0, timestampNanos = 60 * SEC)

/** 5G NSA：图标是 5G，信号里有 LTE 和 NR 两路，服务状态报了三个载波。 */
private val previewNsaReading = CellularReading(
    state = CellState.IN_SERVICE,
    mode = CellMode.NR_NSA,
    primary = CellSignal(CellRat.LTE, power = -97, quality = -11, sinr = 14, cqi = 11),
    slotIndex = 0,
    timestampNanos = 60 * SEC,
    signals = listOf(CellSignal(CellRat.LTE, -97, -11, 14, cqi = 11), CellSignal(CellRat.NR, -88, -10, 20, timingAdvance = 37)),
    cellBandwidthsKhz = listOf(20_000, 20_000, 20_000),
)

private val previewHistory = (0..60).map { i ->
    SeriesPoint(i * 1000L, (-97f + 2f * kotlin.math.sin(i * 0.35f) + kotlin.math.sin(i * 1.9f)).toInt().toFloat())
}

private val ready = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

@Composable
private fun CellPreview(
    state: CellSignalUiState,
    permission: PermissionUiState = ready,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        CellSignalScreen(state, permission, {}, {}, {}, {}, recording = recording)
    }
}

@Preview(name = "蜂窝信号 · 双卡", widthDp = 390, heightDp = 1500)
@Composable
private fun CellDualSimPreview() = CellPreview(buildCellState(true, previewReading, previewCells, previewHistory, previewDisplay))

@Preview(name = "蜂窝信号 · 5G NSA", widthDp = 390, heightDp = 1500)
@Composable
private fun CellNsaPreview() = CellPreview(
    buildCellState(true, previewNsaReading, previewCells, previewHistory, CellDisplayReading(13, 3, timestampNanos = 60 * SEC)),
)

@Preview(name = "蜂窝信号 · 图标 5G 但没有 5G 载波", widthDp = 390, heightDp = 1500)
@Composable
private fun CellNsaIdlePreview() = CellPreview(
    buildCellState(true, previewReading, previewCells, previewHistory, CellDisplayReading(13, 3, timestampNanos = 60 * SEC)),
)

@Preview(name = "蜂窝信号 · 系统太旧拿不到图标类型", widthDp = 390, heightDp = 1500)
@Composable
private fun CellOldOsPreview() = CellPreview(
    buildCellState(
        true, previewNsaReading, null, previewHistory,
        CellDisplayReading(unavailable = CellDisplayUnavailable.OS_TOO_OLD, timestampNanos = 60 * SEC),
    ),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

/** 5G SA：只有 5G 一路的 TA 原始值，没有能换算距离的。 */
private val previewSaReading = CellularReading(
    state = CellState.IN_SERVICE,
    mode = CellMode.NR_SA,
    primary = CellSignal(CellRat.NR, power = -88, quality = -10, sinr = 20),
    slotIndex = 0,
    timestampNanos = 60 * SEC,
    signals = listOf(CellSignal(CellRat.NR, -88, -10, 20, timingAdvance = 37)),
)

@Preview(name = "蜂窝信号 · 5G SA 只有 TA 原始值", widthDp = 390, heightDp = 1500)
@Composable
private fun CellSaTaPreview() = CellPreview(
    buildCellState(true, previewSaReading, null, previewHistory, CellDisplayReading(20, 0, timestampNanos = 60 * SEC)),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "蜂窝信号 · 录制中", widthDp = 390, heightDp = 844)
@Composable
private fun CellRecordingPreview() = CellPreview(
    buildCellState(true, previewReading, previewCells, previewHistory),
    recording = RecorderState.Recording("p", 83_000_000_000, 41, 3_210),
)

@Preview(name = "蜂窝信号 · 未授权", widthDp = 390, heightDp = 1000)
@Composable
private fun CellPromptPreview() = CellPreview(
    buildCellState(true, previewReading, null, previewHistory),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "蜂窝信号 · 等读数", widthDp = 390, heightDp = 1200)
@Composable
private fun CellWaitingPreview() = CellPreview(CellSignalUiState())

@Preview(name = "蜂窝信号 · 定位关着", widthDp = 390, heightDp = 1200)
@Composable
private fun CellLocationOffPreview() = CellPreview(
    buildCellState(true, previewReading, previewCells.copy(sims = emptyList(), locationOn = false), previewHistory, previewDisplay),
)

@Preview(name = "蜂窝信号 · 无服务", widthDp = 390, heightDp = 844)
@Composable
private fun CellNoServicePreview() = CellPreview(
    buildCellState(true, CellularReading(CellState.NO_SERVICE, null, null, null, 0L), null, emptyList()),
)

@Preview(name = "蜂窝信号 · 飞行模式", widthDp = 390, heightDp = 844)
@Composable
private fun CellAirplanePreview() = CellPreview(
    buildCellState(true, CellularReading(CellState.AIRPLANE, null, null, null, 0L), null, emptyList()),
)

@Preview(name = "蜂窝信号 · 本机没有蜂窝网络", widthDp = 390, heightDp = 844)
@Composable
private fun CellAbsentPreview() = CellPreview(CellSignalUiState(present = false))

@Preview(name = "蜂窝信号 · 窄屏大字", widthDp = 360, heightDp = 1900, fontScale = 1.5f)
@Composable
private fun CellLargeFontPreview() = CellPreview(buildCellState(true, previewReading, previewCells, previewHistory))
