package dev.toolbox.feature.rtt

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.wifi.RttFailure
import dev.toolbox.core.source.wifi.RttResultStatus
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiRttRanger
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.headingLineBreak

/** Wi-Fi RTT 测距入口。签名固定，导航图直接调用。 */
@Composable
fun WifiRttRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { WifiRttViewModel(it.sources.wifi, WifiRttRanger(context, it.foreground)) }
    // 页面展开完才收集：扫描、测距都那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.WIFI_RANGING)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    // 测距时人拿着手机走动，不碰屏幕；一熄屏测距就停了
    KeepScreenOn(state.running && state.ready)
    WifiRttScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggleRunning,
        onRescan = vm::rescan,
        onSelect = vm::select,
    )
}

/**
 * Wi-Fi RTT 测距页面（无状态）：主读数（选中路由器的距离中位数）、最近一次 / 标准差 / 成功率、距离曲线、
 * 周围的路由器（支持的可以点选）。用法、限制都在说明卡里，页面上不放说明条。
 */
@Composable
fun WifiRttScreen(
    state: WifiRttUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onRescan: () -> Unit,
    onSelect: (String) -> Unit,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    ToolScaffold(
        title = stringResource(R.string.tool_wifi_rtt),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.rtt_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.running) R.string.rtt_stop else R.string.rtt_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.running,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.canToggle,
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.rtt_rescan), onClick = onRescan, enabled = state.canRescan) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.rtt_info_title),
                closeContentDescription = stringResource(R.string.rtt_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.rtt_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.rtt_info_usage, state.maxPeers)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.rtt_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.rtt_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.rtt_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.rtt_note_reference)),
                    InfoSheetRow(
                        stringResource(R.string.ui_note_limit),
                        stringResource(if (state.throttled) R.string.rtt_note_limit else R.string.rtt_note_limit_unthrottled),
                    ),
                ),
            )
        },
    ) {
        val block = state.block
        // 测不了的几种原因 / 权限提示 / 主读数之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，测距读数不触发。
        // 带着当时的权限状态和页面状态，退场的那一份照旧画退场前的样子
        val panel = when {
            block == RttBlock.UNSUPPORTED -> RttPanel.UNSUPPORTED
            !permission.isReady || block == RttBlock.NO_PERMISSION -> RttPanel.PROMPT
            block == RttBlock.WIFI_OFF -> RttPanel.WIFI_OFF
            block == RttBlock.LOCATION_OFF -> RttPanel.LOCATION_OFF
            block == RttBlock.UNAVAILABLE -> RttPanel.UNAVAILABLE
            // 扫描结果已经有了、里面没有一台支持测距的：直接写明，不留一个永远是「—」的读数
            block == RttBlock.NONE && state.supportedCount == 0 && state.resultAgeSeconds != null -> RttPanel.NONE_SUPPORTED
            else -> RttPanel.HERO
        }
        // 这一轮没测到、路由器不见了：读数区下面展开一条深色提示写明原因；平时读数区外不放说明文字
        FollowedBy(
            value = warningText(state).takeIf { panel == RttPanel.HERO },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                PanelSwap(target = RttPanelTarget(panel, permission, state), key = { it.kind }) { shown ->
                    when (shown.kind) {
                        RttPanel.UNSUPPORTED -> BlockedPanel(R.string.rtt_blocked_unsupported, R.string.rtt_blocked_unsupported_hint)
                        RttPanel.PROMPT -> PermissionPrompt(
                            state = shown.permission,
                            rationale = stringResource(
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    R.string.rtt_rationale
                                } else {
                                    R.string.rtt_rationale_legacy
                                },
                            ),
                            onAction = onPermissionAction,
                            containerColor = category.container,
                        )
                        RttPanel.WIFI_OFF -> BlockedPanel(R.string.rtt_blocked_wifi_off, R.string.rtt_blocked_wifi_off_hint)
                        RttPanel.LOCATION_OFF -> BlockedPanel(R.string.rtt_blocked_location_off, R.string.rtt_blocked_location_off_hint)
                        RttPanel.UNAVAILABLE -> BlockedPanel(R.string.rtt_blocked_unavailable, R.string.rtt_blocked_unavailable_hint)
                        RttPanel.NONE_SUPPORTED -> BlockedPanel(R.string.rtt_blocked_none, R.string.rtt_blocked_none_hint)
                        RttPanel.HERO -> HeroPanel(shown.state)
                    }
                }
            },
            below = {
                NoteBar(
                    text = it,
                    tone = NoteTone.Caution,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            },
        )
        if (block != RttBlock.UNSUPPORTED) {
            Tiles(state.focus)
            // 路由器列表授权、扫到以后才有：跟在曲线卡下面，出现 / 消失时连同间距一起展开、收起
            FollowedBy(
                value = state.rows.takeIf { permission.isReady && it.isNotEmpty() },
                gap = ToolboxDimens.SectionGapCompact,
                above = { HistoryCard(state.focus) },
                below = { AccessPointCard(it, state.hiddenUnsupported, onSelect) },
            )
        }
    }
}

/** 主读数区放什么。 */
private enum class RttPanel { UNSUPPORTED, PROMPT, WIFI_OFF, LOCATION_OFF, UNAVAILABLE, NONE_SUPPORTED, HERO }

/** 主读数区换内容时带上画这一份要用的数据，退场的那份照旧画旧的。 */
private data class RttPanelTarget(val kind: RttPanel, val permission: PermissionUiState, val state: WifiRttUiState)

/** 测不了：占主读数区，一句标题加一句原因。 */
@Composable
private fun BlockedPanel(@StringRes title: Int, @StringRes hint: Int) {
    val category = Category.WIRELESS.color
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), style = ToolboxTheme.typography.cardTitle.headingLineBreak(), color = ToolboxTheme.colors.ink)
        Text(stringResource(hint), style = ToolboxTheme.typography.bodyStrong, color = category.onContainerSecondary)
    }
}

/** 主读数区：只有选中路由器的距离（最近几次的中位数）；还没测到是「—」。测的是哪一台看下面列表里衬底的那一行。 */
@Composable
private fun HeroPanel(state: WifiRttUiState) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        val value = formatMeters(state.focus?.medianM) ?: stringResource(R.string.value_missing)
        val description = stringResource(R.string.rtt_hero_description, value)
        HeroReading(
            value = value,
            unit = stringResource(R.string.rtt_unit_m),
            style = ToolboxTheme.typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
    }
}

/** 读数区下面那条提示的文字：正在测、却一直没有读数时的原因。有读数、没在测时没有。 */
@Composable
private fun warningText(state: WifiRttUiState): String? {
    val focus = state.focus
    return when {
        focus == null || focus.medianM != null || !state.running -> null
        state.failure != null -> stringResource(failureText(state.failure))
        focus.lastStatus == RttResultStatus.NOT_IN_SCAN -> stringResource(R.string.rtt_hint_gone)
        focus.lastStatus == RttResultStatus.NOT_SUPPORTED_BY_AP -> stringResource(R.string.rtt_hint_not_supported)
        focus.lastStatus == RttResultStatus.FAIL -> stringResource(R.string.rtt_hint_failed)
        else -> null
    }
}

@StringRes
internal fun failureText(f: RttFailure): Int = when (f) {
    RttFailure.UNSPECIFIED -> R.string.rtt_fail_unspecified
    RttFailure.NOT_AVAILABLE -> R.string.rtt_fail_not_available
    RttFailure.NO_PERMISSION -> R.string.rtt_fail_permission
    RttFailure.TIMEOUT -> R.string.rtt_fail_timeout
    RttFailure.NO_TARGETS -> R.string.rtt_fail_no_targets
    RttFailure.REJECTED -> R.string.rtt_fail_rejected
}

@Composable
private fun Tiles(focus: RttFocus?) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.rtt_tile_latest),
            value = formatMeters(focus?.latestM, decimals = 2)?.let { stringResource(R.string.rtt_meters, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.rtt_tile_std_dev),
            value = formatMeters(focus?.stdDevM)?.let { stringResource(R.string.rtt_meters, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
        val ok = focus?.successful
        val tried = focus?.attempted
        ReadingCard(
            label = stringResource(R.string.rtt_tile_success),
            value = if (ok != null && tried != null) stringResource(R.string.rtt_ratio, ok, tried) else missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 选中路由器最近 60 秒的距离（每次的原始值，不平滑），不带标题：单位和时间范围写在曲线下面那一行。 */
@Composable
private fun HistoryCard(focus: RttFocus?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val points = focus?.history.orEmpty()
    val buffer = remember(focus?.bssid) { TimeSeriesBuffer(capacity = HISTORY_CAPACITY) }
    LaunchedEffect(buffer, points) {
        buffer.replaceAll(points.size, { points[it].timeMillis }, { _, i -> points[i].distanceM })
    }
    val name = focus?.let { it.ssid ?: stringResource(R.string.rtt_hidden_ap) } ?: stringResource(R.string.value_missing)
    ControlCard {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.rtt_chart_description, name),
            windowMillis = HISTORY_WINDOW_MILLIS,
            range = ChartRange.Auto(minSpan = 2f, includeZero = true),
            referenceLines = listOf(0f),
            yLabels = { formatMeters(it.toDouble()) ?: "" },
            // 还没有点时留着同样大的空白，不写占位的话
            emptyText = null,
            height = 90.dp,
        )
        Row(
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics { },
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            listOf(R.string.rtt_axis_start, R.string.rtt_axis_unit, R.string.rtt_axis_now).forEach {
                NumericText(stringResource(it), style = typography.numericAxis, color = colors.inkSecondary)
            }
        }
    }
}

/** 曲线缓冲容量：60 秒、每秒一个点，留些余量。 */
private const val HISTORY_CAPACITY = 128

/** 周围的路由器（不写标题）：支持测距的在前，可以点选；末尾一行写还有几个不支持的没列出。 */
@Composable
private fun AccessPointCard(rows: List<RttApRow>, hiddenUnsupported: Int, onSelect: (String) -> Unit) {
    ControlCard(description = stringResource(R.string.rtt_list_title)) {
        rows.forEachIndexed { index, row -> key(row.bssid) { AccessPointRow(row, separated = index > 0, onSelect = onSelect) } }
        if (hiddenUnsupported > 0) {
            Text(
                stringResource(R.string.rtt_list_more, hiddenUnsupported),
                style = ToolboxTheme.typography.label,
                color = ToolboxTheme.colors.inkSecondary,
            )
        }
    }
}

@Composable
private fun AccessPointRow(row: RttApRow, separated: Boolean, onSelect: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val name = row.ssid ?: stringResource(R.string.rtt_hidden_ap)
    val details = listOfNotNull(
        row.band?.let { stringResource(bandLabel(it)) },
        row.channel?.let { stringResource(R.string.rtt_row_channel, it) },
        stringResource(R.string.rtt_row_rssi, signed(row.rssiDbm)),
        stringResource(R.string.rtt_row_az).takeIf { row.az },
    ).joinToString(" · ")
    val right = when {
        !row.supported -> stringResource(R.string.rtt_row_unsupported)
        row.ranging == RowRanging.OK -> formatMeters(row.distanceM)?.let { stringResource(R.string.rtt_meters, it) } ?: missing
        row.ranging == RowRanging.FAILED -> stringResource(R.string.rtt_row_failed)
        row.ranging == RowRanging.GONE -> stringResource(R.string.rtt_row_gone)
        else -> missing
    }
    val bssid = row.bssid.uppercase()
    val description = stringResource(
        R.string.rtt_row_description,
        name,
        right,
        listOfNotNull(details, stringResource(R.string.rtt_row_focused).takeIf { row.focused }, bssid).joinToString("，"),
    )
    val selectLabel = stringResource(R.string.rtt_row_select)
    val divider = colors.background
    // 选中的一行用分类色衬底；所有行留一样的内边距，选中时版式不跳
    val highlight = if (row.focused) Category.WIRELESS.color.container else Color.Transparent
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind { if (separated) drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .padding(top = 4.dp)
            .heightIn(min = 48.dp)
            .then(if (row.supported) Modifier.pressable(onClickLabel = selectLabel) { onSelect(row.bssid) } else Modifier)
            .background(highlight, ToolboxTheme.shapes.row)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .clearAndSetSemantics {
                contentDescription = description
                selected = row.focused
                if (row.supported) {
                    role = Role.Button
                    onClick(selectLabel) { onSelect(row.bssid); true }
                }
            },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = name,
                style = typography.segment,
                color = if (row.supported) colors.ink else colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            NumericText(
                text = right,
                style = typography.numericLabel,
                color = if (row.ranging == RowRanging.OK) colors.ink else colors.inkSecondary,
                autoShrink = false,
            )
        }
        Text(details, style = typography.label, color = colors.inkSecondary)
        NumericText(bssid, style = typography.numericCaption, color = colors.inkSecondary, autoShrink = false)
    }
}

@StringRes
internal fun bandLabel(band: WifiBand): Int = when (band) {
    WifiBand.GHZ_2_4 -> R.string.rtt_band_2_4
    WifiBand.GHZ_5 -> R.string.rtt_band_5
    WifiBand.GHZ_6 -> R.string.rtt_band_6
    WifiBand.GHZ_60 -> R.string.rtt_band_60
}
