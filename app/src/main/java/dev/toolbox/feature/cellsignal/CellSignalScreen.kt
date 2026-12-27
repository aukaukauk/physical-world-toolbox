package dev.toolbox.feature.cellsignal

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SignalList
import dev.toolbox.ui.components.SignalRow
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
        onSelectSlot = vm::selectSlot,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.CELLULAR) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/**
 * 蜂窝信号页面（无状态）：信号强度和五格信号、双卡时切换看哪一张、三排小块、最近 60 秒曲线、
 * 这张卡的服务小区和邻区。说明、参照和限制都在说明卡里。
 *
 * 信号强度不需要权限；小区列表要精确位置权限，没有时列表的位置换成权限提示。
 * 收到第一条读数后才能开始录制（本机没有蜂窝网络时不能录）；飞行模式、没有卡、无服务时也能录。
 *
 * @param onSelectSlot 双卡时点了另一张卡（卡槽序号）。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun CellSignalScreen(
    state: CellSignalUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onSelectSlot: (Int) -> Unit,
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
        val gap = ToolboxDimens.SectionGapCompact
        val view = state.shown
        // 飞行模式下射频全关，小区列表必然为空，不用要权限
        val cellsApply = status != CellPageStatus.AIRPLANE
        // 下面几块随权限和状态展开、收起，和上一块的间距放在展开的那一块里，开始、结束时不会跳一下
        Column {
            HeroPanel(view)
            ExpandingBelow(cellsApply && !permission.isReady, gap) {
                PermissionPrompt(
                    state = permission,
                    rationale = stringResource(R.string.cellsignal_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
            }
            val dual = rememberLastNonNull(state.sims.takeIf { it.size > 1 })
            ExpandingBelow(cellsApply && state.sims.size > 1, gap) {
                if (dual != null) {
                    SegmentedToggle(
                        labels = dual.map { stringResource(R.string.cellsignal_sim, it.slotIndex + 1) },
                        selectedIndex = view.index.coerceAtMost(dual.lastIndex),
                        onSelect = { onSelectSlot(dual[it].slotIndex) },
                    )
                }
            }
            ExpandingBelow(cellsApply && status != CellPageStatus.NO_SIM, gap) {
                Column(verticalArrangement = Arrangement.spacedBy(gap)) { Tiles(view) }
            }
            // 曲线只有数据卡有：另一张卡几秒才来一个数
            ExpandingBelow(view.dataSim && (status == CellPageStatus.LIVE || status == CellPageStatus.WAITING), gap) { HistoryCard(state) }
            // 定位关着是要处理的状态，就地提示；还在等小区信息、没有读到卡时这一块不出现
            val sim = state.sims.getOrNull(view.index)?.takeIf { cellsApply && permission.isReady && state.locationOn && it.rows.isNotEmpty() }
            val shownSim = rememberLastNonNull(sim)
            ExpandingBelow(sim != null, gap) { if (shownSim != null) CellList(shownSim) }
            ExpandingBelow(cellsApply && permission.isReady && !state.locationOn, gap) {
                NoteBar(text = stringResource(R.string.cellsignal_cells_location_off), tone = NoteTone.Caution)
            }
        }
    }
}

/**
 * 主读数区：这张卡的信号强度和五格信号；飞行模式、没有卡、无服务时写原因，信号格全空。
 * 信号格左低右高，数字放在左上角空出来的地方，最高的一格从数字右边伸上去。
 */
@Composable
private fun HeroPanel(view: SimView) {
    val reason = statusTitle(view.status)?.let { stringResource(it) }
    val value = view.signal?.power?.let(::signed)
    val description = reason ?: stringResource(
        R.string.cellsignal_hero_description,
        stringResource(powerLabel(view.signal?.rat)),
        value ?: stringResource(R.string.value_missing),
        view.bars,
    )
    InstrumentPanel(
        containerColor = Category.WIRELESS.color.container,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        contentPadding = PaddingValues(),
    ) {
        Box(Modifier.fillMaxWidth().height(PANEL_HEIGHT)) {
            SignalBars(view.bars, Modifier.matchParentSize())
            FadingReading(
                value = value,
                unit = stringResource(R.string.unit_dbm),
                style = ToolboxTheme.typography.readingPanelCompact,
                unitStyle = ToolboxTheme.typography.unitMedium,
                // 右边给最高的一格让开
                modifier = Modifier.padding(start = 18.dp, top = 16.dp, end = 74.dp),
                sentence = reason,
                sentenceScale = REASON_SCALE,
            )
        }
    }
}

private val PANEL_HEIGHT = 278.dp

/** 最高的一格有多高。第二高的一格要低于数字的下沿。 */
private val TALLEST_BAR = 188.dp

/** 原因那句话相对数字的字号，和别的射频页面一样大。 */
private const val REASON_SCALE = 0.47f

/** 五格信号，高的在右。格数变了从左往右依次变色，只重画。 */
@Composable
private fun SignalBars(bars: Int, modifier: Modifier) {
    val on = ToolboxTheme.colors.ink
    val off = ToolboxTheme.colors.card.copy(alpha = 0.5f)
    val filled = animateFloatAsState(bars.toFloat(), ToolboxTheme.motion.readingSettle(), label = "cell-bars")
    Canvas(modifier) {
        val margin = ToolboxDimens.PanelPadding.toPx()
        val gap = 12.dp.toPx()
        val w = (size.width - 2 * margin - (BAR_COUNT - 1) * gap) / BAR_COUNT
        val bottom = size.height - margin
        for (i in 0 until BAR_COUNT) {
            val h = TALLEST_BAR.toPx() * (BAR_LOWEST + (1f - BAR_LOWEST) * i / (BAR_COUNT - 1))
            val color = lerp(off, on, (filled.value - i).coerceIn(0f, 1f))
            drawRoundRect(color, Offset(margin + i * (w + gap), bottom - h), Size(w, h), CornerRadius(14.dp.toPx()))
        }
    }
}

private const val BAR_COUNT = 5

/** 最矮的一格占最高的多少。 */
private const val BAR_LOWEST = 0.26f

/** 三排小块：网络和频段、离基站的距离；信噪比、状态栏图标；质量、聚合载波。 */
@Composable
private fun Tiles(view: SimView) {
    val db = stringResource(R.string.cellsignal_unit_db)
    ReadingCardRow {
        ReadingTile(
            stringResource(R.string.cellsignal_tile_network),
            view.network?.let { networkText(it) },
            view.serving?.band,
        )
        val distance = view.ta?.hero
        ReadingTile(
            stringResource(R.string.cellsignal_ta_tile),
            distance?.let { if (it.below) stringResource(R.string.cellsignal_ta_below, it.text.number) else it.text.number },
            distance?.let { stringResource(unitText(it.text.unit)) },
        )
    }
    ReadingCardRow {
        ReadingTile(stringResource(R.string.cellsignal_tile_sinr), view.signal?.sinr?.let(::signed), db)
        val icon = view.icon?.let(::iconKindLabel)?.let { stringResource(it) }
        // 「Wi-Fi 通话」带汉字，按文字排
        val word = view.icon == IconKind.WIFI_CALLING
        ReadingTile(stringResource(R.string.cellsignal_icon_row_icon), icon.takeUnless { word }, null, sentence = icon.takeIf { word })
    }
    ReadingCardRow {
        ReadingTile(stringResource(R.string.cellsignal_tile_quality), view.signal?.quality?.let(::signed), db)
        ReadingTile(
            stringResource(R.string.cellsignal_icon_row_carriers),
            view.carriers?.toString(),
            stringResource(R.string.cellsignal_unit_count),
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

/** 这张卡的小区：服务小区在前，其余按信号从强到弱。 */
@Composable
private fun CellList(sim: SimSection) {
    SignalList {
        // 新出现的小区淡入，其余的不做补位：邻区每秒都可能换位置，整块跟着动会晃眼。
        // 认不出是哪个小区的行（按序号的键，见 CellRow.stable）连淡入也不做，免得把两个小区当成一个
        sim.rows.forEach { row -> key(row.key) { MotionRow(lookahead = null, appear = row.stable) { CellRowView(row, sim.operatorName) } } }
    }
}

/** 一个小区：制式和频段；标识、信道号、频率；服务小区多一行运营商和小区编号。 */
@Composable
private fun CellRowView(row: CellRow, operatorName: String?) {
    val title = listOfNotNull(stringResource(ratLabel(row.rat)), row.band).joinToString(" ")
    val details = listOfNotNull(
        row.pci?.let { stringResource(R.string.cellsignal_row_id, stringResource(idLabel(row.rat)), it.toString()) },
        row.channel?.let { stringResource(R.string.cellsignal_row_id, stringResource(channelLabel(row.rat)), it.toString()) },
        row.frequencyMhz?.let { stringResource(R.string.cellsignal_mhz, CellFrequencies.mhzText(it)) },
    )
    val ids = listOfNotNull(
        operatorName?.takeIf { row.role == CellRole.SERVING },
        row.plmn,
        row.areaCode?.let { stringResource(R.string.cellsignal_row_id, stringResource(areaLabel(row.rat)), it.toString()) },
        row.cellId?.let { stringResource(R.string.cellsignal_row_id, stringResource(cellIdLabel(row.rat)), it.toString()) },
    )
    val power = row.power?.let(::signed) ?: stringResource(R.string.value_missing)
    val role = when (row.role) {
        CellRole.SERVING -> stringResource(R.string.cellsignal_role_serving)
        CellRole.SECONDARY -> stringResource(R.string.cellsignal_role_secondary)
        CellRole.NEIGHBOR -> null
    }
    // 圆点跟前一段走，折行时下一行不以「·」开头；各段内部不断开
    val caption = listOf(details, ids).filter { it.isNotEmpty() }.joinToString("\n") { it.joinToString("\u00A0· ") }
    SignalRow(
        level = cellLevel(row.power),
        title = title,
        caption = caption.ifEmpty { null },
        value = power,
        description = (listOfNotNull(role, title, stringResource(R.string.cellsignal_dbm, power)) + details + ids).joinToString("，"),
        captionLines = 4,
    )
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

@StringRes
private fun unitText(unit: TaDistanceUnit): Int = when (unit) {
    TaDistanceUnit.METER -> R.string.cellsignal_ta_unit_m
    TaDistanceUnit.KILOMETER -> R.string.cellsignal_ta_unit_km
}

/** 没有读数的原因，写在主读数的位置上；不是这种情况为 null。 */
@StringRes
private fun statusTitle(status: CellPageStatus): Int? = when (status) {
    CellPageStatus.AIRPLANE -> R.string.cellsignal_airplane_title
    CellPageStatus.NO_SIM -> R.string.cellsignal_no_sim_title
    CellPageStatus.NO_SERVICE -> R.string.cellsignal_no_service_title
    CellPageStatus.ABSENT, CellPageStatus.WAITING, CellPageStatus.LIVE -> null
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
        CellSignalScreen(state, permission, {}, {}, {}, {}, {}, recording = recording)
    }
}

@Preview(name = "蜂窝信号 · 双卡", widthDp = 390, heightDp = 1500)
@Composable
private fun CellDualSimPreview() = CellPreview(buildCellState(true, previewReading, previewCells, previewHistory, previewDisplay))

@Preview(name = "蜂窝信号 · 看另一张卡", widthDp = 390, heightDp = 1500)
@Composable
private fun CellOtherSimPreview() = CellPreview(buildCellState(true, previewReading, previewCells, previewHistory, previewDisplay, slot = 1))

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

/** 5G SA：只有 5G 一路的 TA 原始值，换算不出距离。 */
private val previewSaReading = CellularReading(
    state = CellState.IN_SERVICE,
    mode = CellMode.NR_SA,
    primary = CellSignal(CellRat.NR, power = -88, quality = -10, sinr = 20),
    slotIndex = 0,
    timestampNanos = 60 * SEC,
    signals = listOf(CellSignal(CellRat.NR, -88, -10, 20, timingAdvance = 37)),
)

@Preview(name = "蜂窝信号 · 5G SA", widthDp = 390, heightDp = 1500)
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
