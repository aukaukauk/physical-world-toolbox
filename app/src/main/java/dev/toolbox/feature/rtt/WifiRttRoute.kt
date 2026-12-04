package dev.toolbox.feature.rtt

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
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
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** Wi-Fi RTT 测距入口。签名固定，导航图直接调用。 */
@Composable
fun WifiRttRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { WifiRttViewModel(it.sources.wifi, WifiRttRanger(context, it.foreground)) }
    // 页面展开完才收集：扫描、测距都那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.WIFI_RANGING)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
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
 * Wi-Fi RTT 测距页面（无状态）：主读数（选中路由器的距离中位数）、最近一次 / 信号 / 成功次数、距离曲线、
 * 周围的路由器（支持的可以点选）、说明条。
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
    val category = Category.SIZE_ANGLE.color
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
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.rtt_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.rtt_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.rtt_info_failure)),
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
            else -> RttPanel.HERO
        }
        PanelSwap(target = RttPanelTarget(panel, permission, state), key = { it.kind }) { shown ->
            when (shown.kind) {
                RttPanel.UNSUPPORTED -> BlockedPanel(R.string.rtt_blocked_unsupported, R.string.rtt_blocked_unsupported_hint)
                RttPanel.PROMPT -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) R.string.rtt_rationale else R.string.rtt_rationale_legacy,
                    ),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                RttPanel.WIFI_OFF -> BlockedPanel(R.string.rtt_blocked_wifi_off, R.string.rtt_blocked_wifi_off_hint)
                RttPanel.LOCATION_OFF -> BlockedPanel(R.string.rtt_blocked_location_off, R.string.rtt_blocked_location_off_hint)
                RttPanel.UNAVAILABLE -> BlockedPanel(R.string.rtt_blocked_unavailable, R.string.rtt_blocked_unavailable_hint)
                RttPanel.HERO -> HeroPanel(shown.state)
            }
        }
        if (block != RttBlock.UNSUPPORTED) {
            Tiles(state.focus)
            // 路由器列表授权后才有：和上面的曲线卡分成一组，展开 / 收起时连同间距一起长出来，下面的说明条平滑让位
            Column {
                HistoryCard(state.focus)
                AnimatedVisibility(
                    visible = permission.isReady,
                    enter = ToolboxTheme.motion.expandEnter(),
                    exit = ToolboxTheme.motion.collapseExit(),
                ) {
                    Box(Modifier.padding(top = ToolboxDimens.SectionGapCompact)) { AccessPointCard(state, onSelect) }
                }
            }
        }
        NoteBar(stringResource(R.string.rtt_note_reference), label = stringResource(R.string.ui_note_reference))
        NoteBar(
            text = stringResource(if (state.throttled) R.string.rtt_note_limit else R.string.rtt_note_limit_unthrottled),
            label = stringResource(R.string.ui_note_limit),
        )
        NoteBar(
            text = stringResource(R.string.rtt_note_caution),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
    }
}

/** 主读数区放什么。 */
private enum class RttPanel { UNSUPPORTED, PROMPT, WIFI_OFF, LOCATION_OFF, UNAVAILABLE, HERO }

/** 主读数区换内容时带上画这一份要用的数据，退场的那份照旧画旧的。 */
private data class RttPanelTarget(val kind: RttPanel, val permission: PermissionUiState, val state: WifiRttUiState)

/** 测不了：占主读数区，一句标题加一句原因。 */
@Composable
private fun BlockedPanel(@StringRes title: Int, @StringRes hint: Int) {
    val category = Category.SIZE_ANGLE.color
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(title), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
        Text(stringResource(hint), style = ToolboxTheme.typography.bodyStrong, color = category.onContainerSecondary)
    }
}

@Composable
private fun HeroPanel(state: WifiRttUiState) {
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val focus = state.focus
    val name = focus?.let { it.ssid ?: stringResource(R.string.rtt_hidden_ap) }
    val focusRow = state.rows.firstOrNull { it.focused }
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(stringResource(if (focusRow?.az == true) R.string.rtt_chip_az else R.string.rtt_chip_mc))
            Spacer(Modifier.weight(1f))
            val status = when {
                state.running -> R.string.rtt_chip_running
                focus != null && focus.rounds > 0 -> R.string.rtt_chip_stopped
                else -> R.string.rtt_chip_idle
            }
            StatusChip(stringResource(status), tone = ChipTone.Track)
        }
        val value = formatMeters(focus?.medianM) ?: missing
        val description = stringResource(R.string.rtt_hero_description, value)
        HeroReading(
            value = value,
            unit = stringResource(R.string.rtt_unit_m),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        val subtitle = when {
            focus == null -> null
            focus.medianM != null && focus.stdDevM != null ->
                stringResource(R.string.rtt_sd_to, formatMeters(focus.stdDevM) ?: missing, name!!)
            else -> stringResource(R.string.rtt_to, name!!)
        }
        if (subtitle != null) {
            Text(subtitle, style = typography.bodyStrong, color = category.onContainerSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val hint = heroHint(state)
        if (hint != null) Text(hint, style = typography.label, color = colors.ink)
    }
}

/** 主读数下面的一行小字：用了几次的中位数，或者为什么还没有读数。 */
@Composable
private fun heroHint(state: WifiRttUiState): String? {
    val focus = state.focus
    return when {
        state.block == null -> stringResource(R.string.rtt_hint_loading)
        focus == null -> stringResource(R.string.rtt_hint_none)
        focus.medianM != null -> stringResource(R.string.rtt_median_of, focus.medianCount)
        !state.running -> stringResource(R.string.rtt_hint_start)
        state.failure != null -> stringResource(failureText(state.failure))
        focus.lastStatus == RttResultStatus.NOT_IN_SCAN -> stringResource(R.string.rtt_hint_gone)
        focus.lastStatus == RttResultStatus.NOT_SUPPORTED_BY_AP -> stringResource(R.string.rtt_hint_not_supported)
        focus.lastStatus == RttResultStatus.FAIL -> stringResource(R.string.rtt_hint_failed)
        else -> stringResource(R.string.rtt_hint_waiting)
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
            dark = true,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.rtt_tile_rssi),
            value = focus?.rssiDbm?.let { stringResource(R.string.rtt_dbm, signed(it)) } ?: missing,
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

/** 选中路由器最近 60 秒的距离（每次的原始值，不平滑）。 */
@Composable
private fun HistoryCard(focus: RttFocus?) {
    val points = focus?.history.orEmpty()
    val buffer = remember(focus?.bssid) { TimeSeriesBuffer(capacity = HISTORY_CAPACITY) }
    LaunchedEffect(buffer, points) {
        buffer.replaceAll(points.size, { points[it].timeMillis }, { _, i -> points[i].distanceM })
    }
    val name = focus?.let { it.ssid ?: stringResource(R.string.rtt_hidden_ap) } ?: stringResource(R.string.value_missing)
    ChartCard(
        title = stringResource(R.string.rtt_chart_title),
        legend = { ChartLegend(stringResource(R.string.rtt_chart_legend), line = ChartLines.primary) },
    ) {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.rtt_chart_description, name),
            windowMillis = HISTORY_WINDOW_MILLIS,
            range = ChartRange.Auto(minSpan = 2f, includeZero = true),
            referenceLines = listOf(0f),
            yLabels = { formatMeters(it.toDouble()) ?: "" },
            emptyText = stringResource(R.string.ui_chart_no_data),
            height = 90.dp,
        )
    }
}

/** 曲线缓冲容量：60 秒、每秒一个点，留些余量。 */
private const val HISTORY_CAPACITY = 128

/** 白卡片：圆角 28、内边距 16、块间距 10（和别的工具页一致）。 */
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccessPointCard(state: WifiRttUiState, onSelect: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    WhiteCard {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.rtt_list_title), style = typography.cardTitle, color = colors.ink)
            Text(stringResource(R.string.rtt_list_caption), style = typography.label, color = colors.inkSecondary)
        }
        val status = scanStatusText(state)
        if (status.isNotEmpty()) Text(status, style = typography.label, color = colors.inkSecondary)
        when {
            state.block == null -> Text(stringResource(R.string.rtt_hint_loading), style = typography.note, color = colors.inkSecondary)
            state.rows.isEmpty() -> Text(stringResource(R.string.rtt_list_no_aps), style = typography.note, color = colors.inkSecondary)
            else -> {
                if (state.supportedCount == 0) {
                    Text(stringResource(R.string.rtt_list_empty), style = typography.note, color = colors.ink)
                } else if (state.supportedCount > 1) {
                    Text(stringResource(R.string.rtt_list_hint_select, state.maxPeers), style = typography.label, color = colors.inkSecondary)
                }
                state.rows.forEach { row -> key(row.bssid) { AccessPointRow(row, onSelect) } }
                if (state.hiddenUnsupported > 0) {
                    Text(stringResource(R.string.rtt_list_more, state.hiddenUnsupported), style = typography.label, color = colors.inkSecondary)
                }
            }
        }
    }
}

/** 扫描情况的一行字：结果多旧、是否在扫描、下一次什么时候、被系统拒绝了没有。 */
@Composable
private fun scanStatusText(state: WifiRttUiState): String {
    if (state.block == null || state.block == RttBlock.WIFI_OFF || state.block == RttBlock.LOCATION_OFF) return ""
    val parts = ArrayList<String>()
    val age = state.resultAgeSeconds
    when {
        state.scanning -> parts += stringResource(R.string.rtt_status_scanning)
        age != null -> parts += if (age < 120L) stringResource(R.string.rtt_status_age, age) else stringResource(R.string.rtt_status_age_minutes, age / 60L)
        else -> parts += stringResource(R.string.rtt_status_no_results)
    }
    if (state.scanRefused) parts += stringResource(R.string.rtt_status_refused)
    val next = state.nextScanSeconds
    if (!state.scanning && next != null && next > 0L) parts += stringResource(R.string.rtt_status_next, next)
    return parts.joinToString(" · ")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccessPointRow(row: RttApRow, onSelect: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val name = row.ssid ?: stringResource(R.string.rtt_hidden_ap)
    val details = listOfNotNull(
        row.band?.let { stringResource(bandLabel(it)) },
        row.channel?.let { stringResource(R.string.rtt_row_channel, it) },
        stringResource(R.string.rtt_row_rssi, signed(row.rssiDbm)),
    ).joinToString(" · ")
    val right = when (row.ranging) {
        RowRanging.OK -> formatMeters(row.distanceM)?.let { stringResource(R.string.rtt_meters, it) } ?: missing
        RowRanging.WAITING -> stringResource(R.string.rtt_row_waiting)
        RowRanging.FAILED -> stringResource(R.string.rtt_row_failed)
        RowRanging.GONE -> stringResource(R.string.rtt_row_gone)
        RowRanging.IDLE -> missing
    }
    val tags = listOfNotNull(
        stringResource(if (row.supported) R.string.rtt_tag_supported else R.string.rtt_tag_unsupported),
        stringResource(R.string.rtt_tag_az).takeIf { row.az },
        stringResource(R.string.rtt_tag_focused).takeIf { row.focused },
    )
    val bssid = row.bssid.uppercase()
    val description = stringResource(R.string.rtt_row_description, name, right, (listOf(details) + tags + bssid).joinToString("，"))
    val selectLabel = stringResource(R.string.rtt_row_select)
    val divider = colors.background
    // 选中的一行用分类色衬底；所有行留一样的内边距，选中时版式不跳
    val highlight = if (row.focused) Category.SIZE_ANGLE.color.container else Color.Transparent
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .padding(top = 4.dp)
            .heightIn(min = 48.dp)
            .then(if (row.supported) Modifier.pressable(onClickLabel = selectLabel) { onSelect(row.bssid) } else Modifier)
            .clip(ToolboxTheme.shapes.row)
            .background(highlight)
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            NumericText(bssid, style = typography.numericCaption, color = colors.inkSecondary, autoShrink = false)
            tags.forEach { Tag(it, compact = true) }
        }
    }
}

@StringRes
internal fun bandLabel(band: WifiBand): Int = when (band) {
    WifiBand.GHZ_2_4 -> R.string.rtt_band_2_4
    WifiBand.GHZ_5 -> R.string.rtt_band_5
    WifiBand.GHZ_6 -> R.string.rtt_band_6
    WifiBand.GHZ_60 -> R.string.rtt_band_60
}

/**
 * 主读数区换一种内容（权限提示、说明、读数区）：新的盖在旧的上面淡入，高度平滑过渡（[swapOver]）。
 * 只在 [key] 变了时过渡，读数变化不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 */
@Composable
private fun <S> PanelSwap(target: S, key: (S) -> Any?, content: @Composable (S) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = "rtt-panel",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics { } else Modifier) { content(shown) }
    }
}

/**
 * 同一个位置换两块底色相同的内容（权限提示和读数区都是分类色底）：新的盖在旧的上面淡入，旧的等新的完全不透明再拿掉，
 * 尺寸用 layoutChange 过渡、过渡中按当前尺寸裁切。[ToolboxMotion.contentSwap] 是先淡出再淡入，同色的大色块中间会闪一下页面底色。
 * 「减少动态效果」时和 contentSwap 一样瞬间换。私有规格，建议收进 Motion.kt。
 */
private fun ToolboxMotion.swapOver(): ContentTransform =
    if (reduced) {
        contentSwap()
    } else {
        ContentTransform(
            targetContentEnter = fadeIn(tween(ToolboxDurations.ContentFadeIn, easing = ToolboxEasing.EaseOut)),
            initialContentExit = fadeOut(snap(ToolboxDurations.ContentFadeIn)),
            sizeTransform = SizeTransform(clip = true) { _, _ -> layoutChange(IntSize.VisibilityThreshold) },
        )
    }
