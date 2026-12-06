package dev.toolbox.feature.wifisignal

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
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
import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiApSecurity
import dev.toolbox.core.source.wifi.WifiBeacon
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiChannelWidth
import dev.toolbox.core.source.wifi.WifiGeneration
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState
import dev.toolbox.core.source.wifi.WifiScanStatus
import dev.toolbox.core.source.wifi.WifiSecurity
import dev.toolbox.core.source.wifi.WpsInfo
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** Wi-Fi 信号入口。签名固定，导航图直接调用。 */
@Composable
fun WifiSignalRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel { WifiSignalViewModel(it.sources.wifi, loadOui = { loadOuiTable(appContext) }) }
    // 页面展开完才收集，数据源也就那时才注册
    val state by vm.state.collectAsStateWhenSettled()
    // 精确位置只为周围热点（和当前连接的名称）；没有时当前连接的信号照样显示
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    // 详情里返回键先回到列表
    BackHandler(enabled = state.detail != null) { vm.select(null) }
    WifiSignalScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = { if (state.detail != null) vm.select(null) else nav.back() },
        onToggleScan = vm::toggleScan,
        onSelectBand = vm::selectBand,
        onRawData = { nav.openDataSource(DataSourceId.WIFI) },
        onSelectAp = vm::select,
    )
}

/**
 * Wi-Fi 信号页面（无状态）：当前连接的 RSSI、周围热点占用的信道图、信道 / 带宽 / 速率、周围热点列表。
 *
 * 周围热点要精确位置权限：没有时信道图和列表的位置换成权限提示，当前连接照常显示。
 * 信道图下面是信道建议；点一行热点，正文换成这个热点的详情（页内下一层），顶栏返回和系统返回键先回到列表。
 */
@Composable
fun WifiSignalScreen(
    state: WifiSignalUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggleScan: () -> Unit,
    onSelectBand: (WifiBand) -> Unit,
    onRawData: () -> Unit,
    onSelectAp: (String?) -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    ToolScaffold(
        title = stringResource(R.string.tool_wifi_signal),
        onBack = onBack,
        backContentDescription = stringResource(if (state.detail != null) R.string.wifisignal_ap_back_to_list else R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.wifisignal_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.continuous) R.string.wifisignal_stop_scan else R.string.wifisignal_scan),
                        onClick = onToggleScan,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.continuous,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = permission.isReady && state.canToggleScan,
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.wifisignal_raw), onClick = onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.wifisignal_info_title),
                closeContentDescription = stringResource(R.string.wifisignal_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.wifisignal_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.wifisignal_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.wifisignal_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.wifisignal_info_failure)),
                ),
            )
        },
    ) {
        if (!state.present) {
            AbsentPanel()
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        // 详情退出的过渡期间 state.detail 已经是 null，退出的那一份画最后一次的详情
        val shownDetail = rememberLastNonNull(state.detail)
        // 从详情回到列表时，刚才点的那一行要在视野里
        var returnTo by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(state.detail?.ap?.bssid) { state.detail?.ap?.bssid?.let { returnTo = it } }
        AnimatedContent(
            targetState = state.detail != null,
            transitionSpec = { motion.contentSwap() },
            label = "wifi-body",
        ) { showDetail ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                if (showDetail) {
                    shownDetail?.let { ApDetailContent(it) }
                } else {
                    ListContent(state, permission, onPermissionAction, onSelectBand, onSelectAp, returnTo) { returnTo = null }
                }
            }
        }
    }
}

/**
 * 列表模式：当前连接、信道图和建议、读数卡、周围热点。
 *
 * @param returnTo 刚从详情回来时那个热点的 BSSID：它这一行出现后滚进视野（已经在视野里就不动），然后调 [onReturned]。
 */
@Composable
private fun ListContent(
    state: WifiSignalUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onSelectBand: (WifiBand) -> Unit,
    onSelectAp: (String?) -> Unit,
    returnTo: String?,
    onReturned: () -> Unit,
) {
    val category = Category.WIRELESS.color
    val motion = ToolboxTheme.motion
    // 只用一次：那一行第一次组合时已经读到了；之后它离开再回来（一次没扫到、权限收回再给）不该再把页面滚过去
    val latest by rememberUpdatedState(onReturned)
    LaunchedEffect(Unit) {
        withFrameNanos { }
        latest()
    }
    HeroPanel(state)
    // 拿到权限：权限提示淡出，信道图淡入（高度跟着过渡）；周围热点卡片从下面展开出来
    AnimatedContent(
        targetState = permission.isReady,
        transitionSpec = { motion.contentSwap() },
        label = "wifi-channel",
    ) { ready ->
        SwapPane(ToolboxDimens.SectionGapCompact) {
            if (ready) {
                ChannelCard(state, onSelectBand)
                ChannelAdviceCard(state)
            } else {
                PermissionPrompt(
                    state = permission,
                    rationale = stringResource(R.string.wifisignal_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
            }
        }
    }
    Tiles(state)
    // 和下一块的间距放在展开的那一块里，展开开始、收起结束时不跳
    Column {
        AnimatedVisibility(visible = permission.isReady, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            Box(Modifier.padding(bottom = ToolboxDimens.SectionGapCompact)) { AccessPointCard(state, onSelectAp, returnTo) }
        }
        NoteBar(
            text = stringResource(if (state.throttled) R.string.wifisignal_note_throttle else R.string.wifisignal_note_unthrottled),
            label = stringResource(R.string.ui_note_limit),
        )
    }
    NoteBar(stringResource(R.string.wifisignal_note_reference), label = stringResource(R.string.ui_note_reference))
}

/** 本机没有 Wi-Fi：只说明这一点。 */
@Composable
private fun AbsentPanel() {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        Text(stringResource(R.string.wifisignal_absent), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

@Composable
private fun HeroPanel(state: WifiSignalUiState) {
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val reading = state.reading
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val chip = when (reading?.link) {
            null -> stringResource(R.string.wifisignal_chip_waiting)
            WifiLink.OFF -> stringResource(R.string.wifisignal_chip_off)
            WifiLink.DISCONNECTED -> stringResource(R.string.wifisignal_chip_disconnected)
            WifiLink.CONNECTED -> listOfNotNull(
                reading.generation?.let { stringResource(generationLabel(it)) },
                state.connectedBand?.let { stringResource(bandLabel(it)) },
            ).joinToString(" · ").ifEmpty { stringResource(R.string.wifisignal_chip_connected) }
        }
        StatusChip(chip)
        // 读数和「Wi-Fi 已关闭 / 未连接」之间换的时候淡入淡出；读数每秒变不算换（按种类取键）
        val kind = when {
            reading == null || state.connected -> WifiLink.CONNECTED
            else -> reading.link
        }
        val swap = ToolboxTheme.motion
        AnimatedContent(
            targetState = kind,
            transitionSpec = { swap.contentSwap() },
            label = "wifi-hero",
        ) { shown ->
            // 正在退出的那一份不给读屏念
            val exiting = transition.targetState == EnterExitState.PostExit
            if (shown == WifiLink.CONNECTED) {
                val value = state.rssiDbm?.let(::signed) ?: stringResource(R.string.value_missing)
                val description = stringResource(R.string.wifisignal_hero_description, value)
                HeroReading(
                    value = value,
                    unit = stringResource(R.string.unit_dbm),
                    style = typography.readingPanel,
                    modifier = Modifier.clearAndSetSemantics { if (!exiting) contentDescription = description },
                )
            } else {
                Text(
                    stringResource(if (shown == WifiLink.OFF) R.string.wifisignal_off else R.string.wifisignal_disconnected),
                    style = typography.displayTitle,
                    color = colors.ink,
                    modifier = if (exiting) Modifier.clearAndSetSemantics {} else Modifier,
                )
            }
        }
        val quality = state.quality?.let { stringResource(R.string.wifisignal_quality, stringResource(qualityLabel(it))) }
        val subtitle = when {
            state.connected -> listOfNotNull(reading?.ssid, quality).joinToString(" · ")
            reading?.link == WifiLink.OFF -> stringResource(R.string.wifisignal_off_hint)
            reading?.link == WifiLink.DISCONNECTED -> stringResource(R.string.wifisignal_disconnected_hint)
            else -> ""
        }
        if (subtitle.isNotEmpty()) Text(subtitle, style = typography.bodyStrong, color = category.onContainerSecondary)
    }
}

@Composable
private fun Tiles(state: WifiSignalUiState) {
    val missing = stringResource(R.string.value_missing)
    val reading = state.reading?.takeIf { state.connected }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.wifisignal_channel),
            value = reading?.channel?.toString() ?: missing,
            dark = true,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.wifisignal_width),
            value = state.width?.let { stringResource(R.string.wifisignal_mhz, it.label) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.wifisignal_speed),
            value = reading?.linkSpeedMbps?.let { stringResource(R.string.wifisignal_mbps, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 白卡片：圆角 28、内边距 16、块间距 10（和设计稿一致）。 */
@Composable
internal fun WhiteCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

/** 卡片标题行：左边标题，右边一句说明，放不下时说明换到下一行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CardHeader(title: String, caption: String?) {
    val colors = ToolboxTheme.colors
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = ToolboxTheme.typography.cardTitle, color = colors.ink)
        if (caption != null) Text(caption, style = ToolboxTheme.typography.label, color = colors.inkSecondary)
    }
}

@Composable
private fun ChannelCard(state: WifiSignalUiState, onSelectBand: (WifiBand) -> Unit) {
    WhiteCard {
        CardHeader(stringResource(R.string.wifisignal_chart_title), stringResource(R.string.wifisignal_chart_caption))
        val labels = state.bands.map { stringResource(bandLabel(it.band)) }
        OptionGroup(
            labels = labels,
            selectedIndex = state.bands.indexOfFirst { it.band == state.band }.coerceAtLeast(0),
            onSelect = { onSelectBand(state.bands[it].band) },
        )
        val count = state.accessPoints.count { it.band == state.band }
        val description = stringResource(R.string.wifisignal_chart_description, stringResource(bandLabel(state.band)), count)
        val empty = stringResource(
            if (state.scanState == WifiScanState.READY) R.string.wifisignal_chart_empty else scanBlockedText(state.scanState),
        )
        ChannelChart(state.chart, description, empty)
        ChannelTicks(state.ticks)
    }
}

@Composable
private fun AccessPointCard(state: WifiSignalUiState, onSelect: (String?) -> Unit, returnTo: String?) {
    val colors = ToolboxTheme.colors
    WhiteCard {
        val caption = if (state.accessPoints.isEmpty()) null else stringResource(R.string.wifisignal_list_caption, state.accessPoints.size)
        CardHeader(stringResource(R.string.wifisignal_list_title), caption)
        Text(scanStatusText(state), style = ToolboxTheme.typography.label, color = colors.inkSecondary)
        if (state.accessPoints.isEmpty()) {
            Text(stringResource(scanBlockedText(state.scanState)), style = ToolboxTheme.typography.note, color = colors.inkSecondary)
        } else {
            // 连续扫描约 30 秒才出一份新结果：新结果来了，接入点滑到新的位置，新出现的淡入
            val rowMotion = rememberRowMotion()
            LookaheadScope {
                val lookahead = this.takeIf { rowMotion }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.accessPoints.forEach { row ->
                        // 键是 BSSID：重新排序时行跟着接入点走
                        key(row.bssid) {
                            MotionRow(lookahead) {
                                AccessPointRow(row, bringIntoView = row.bssid == returnTo) { onSelect(row.bssid) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 扫描情况的一行字：结果多旧、下一次什么时候、被系统拒绝了没有。 */
@Composable
private fun scanStatusText(state: WifiSignalUiState): String {
    val status = state.status
    val parts = ArrayList<String>()
    when {
        state.scanState != WifiScanState.READY -> Unit
        status?.scanning == true -> parts += stringResource(R.string.wifisignal_status_scanning)
        state.resultAgeSeconds != null -> parts += ageText(state.resultAgeSeconds, R.string.wifisignal_status_age, R.string.wifisignal_status_age_minutes)
        else -> parts += stringResource(R.string.wifisignal_status_no_results)
    }
    if (state.scanState == WifiScanState.READY && status != null) {
        if (status.refused) parts += stringResource(R.string.wifisignal_status_refused)
        val next = state.nextScanSeconds
        when {
            status.scanning -> Unit
            next == null -> if (!state.continuous) parts += stringResource(R.string.wifisignal_status_idle)
            next > 0L -> parts += stringResource(R.string.wifisignal_status_next, next)
        }
    }
    return parts.joinToString(" · ")
}

/** 「12 秒前」；两分钟以上写分钟。 */
@Composable
internal fun ageText(seconds: Long, @StringRes secondsRes: Int, @StringRes minutesRes: Int): String =
    if (seconds < 120L) stringResource(secondsRes, seconds) else stringResource(minutesRes, seconds / 60L)

/**
 * 周围热点的一行，点开看详情。
 *
 * @param bringIntoView 第一次出现时把这一行滚进视野（刚从它的详情回来）。只看第一次组合时的值。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccessPointRow(row: ApRow, bringIntoView: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = row.ssid ?: stringResource(R.string.wifisignal_hidden)
    val details = listOfNotNull(
        row.band?.let { stringResource(bandLabel(it)) },
        row.channel?.let { stringResource(R.string.wifisignal_row_channel, it) },
        row.width?.let { stringResource(R.string.wifisignal_mhz, it.label) },
        row.generation?.let { stringResource(generationLabel(it)) },
        stringResource(apSecurityLabel(row.security)),
    ).joinToString(" · ")
    val rssi = signed(row.rssiDbm)
    val tags = listOfNotNull(
        stringResource(R.string.wifisignal_tag_current).takeIf { row.current },
        stringResource(R.string.wifisignal_tag_rtt).takeIf { row.rtt },
        row.ageSeconds?.let { ageText(it, R.string.wifisignal_row_age, R.string.wifisignal_row_age_minutes) },
    )
    val bssid = row.bssid.uppercase()
    val description = stringResource(R.string.wifisignal_row_description, name, rssi, details, (tags + bssid).joinToString("，"))
    val divider = colors.background
    val requester = remember { BringIntoViewRequester() }
    val scrollHere = remember { bringIntoView }
    if (scrollHere) {
        LaunchedEffect(requester) {
            // 等这一行排好版（有了位置）再请求；已经在视野里时不会滚
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(requester)
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.wifisignal_ap_row_action), onClick = onClick)
            .semantics { contentDescription = description }
            .padding(top = 10.dp),
    ) {
        // 整行一句读屏描述，里面的字不再单独念
        Column(Modifier.clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = name,
                    style = typography.segment,
                    color = if (row.ssid == null) colors.inkSecondary else colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                NumericText(
                    text = stringResource(R.string.wifisignal_row_rssi, rssi),
                    style = typography.numericLabel,
                    color = colors.ink,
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
}

// ── 文案对照 ──

@StringRes
internal fun bandLabel(band: WifiBand): Int = when (band) {
    WifiBand.GHZ_2_4 -> R.string.wifisignal_band_2_4
    WifiBand.GHZ_5 -> R.string.wifisignal_band_5
    WifiBand.GHZ_6 -> R.string.wifisignal_band_6
    WifiBand.GHZ_60 -> R.string.wifisignal_band_60
}

@StringRes
internal fun generationLabel(g: WifiGeneration): Int = when (g) {
    WifiGeneration.LEGACY -> R.string.wifisignal_gen_legacy
    WifiGeneration.WIFI_4 -> R.string.wifisignal_gen_4
    WifiGeneration.WIFI_5 -> R.string.wifisignal_gen_5
    WifiGeneration.WIFI_6 -> R.string.wifisignal_gen_6
    WifiGeneration.WIFI_6E -> R.string.wifisignal_gen_6e
    WifiGeneration.WIFI_7 -> R.string.wifisignal_gen_7
    WifiGeneration.WIGIG -> R.string.wifisignal_gen_wigig
}

@StringRes
internal fun apSecurityLabel(s: WifiApSecurity): Int = when (s) {
    WifiApSecurity.OPEN -> R.string.wifisignal_sec_open
    WifiApSecurity.OWE -> R.string.wifisignal_sec_owe
    WifiApSecurity.WEP -> R.string.wifisignal_sec_wep
    WifiApSecurity.WPA_PSK -> R.string.wifisignal_sec_wpa_psk
    WifiApSecurity.WPA2_WPA3 -> R.string.wifisignal_sec_wpa2_wpa3
    WifiApSecurity.WPA3_SAE -> R.string.wifisignal_sec_wpa3
    WifiApSecurity.EAP -> R.string.wifisignal_sec_eap
    WifiApSecurity.WPA3_EAP_192 -> R.string.wifisignal_sec_eap_192
    WifiApSecurity.WAPI_PSK -> R.string.wifisignal_sec_wapi_psk
    WifiApSecurity.WAPI_CERT -> R.string.wifisignal_sec_wapi_cert
    WifiApSecurity.OTHER -> R.string.wifisignal_sec_other
}

@StringRes
internal fun qualityLabel(q: WifiQuality): Int = when (q) {
    WifiQuality.STRONG -> R.string.wifisignal_quality_strong
    WifiQuality.MEDIUM -> R.string.wifisignal_quality_medium
    WifiQuality.WEAK -> R.string.wifisignal_quality_weak
}

/** 列表为空时的说明：扫不了的原因；能扫但没有结果时是「没有扫描到热点」；还没收到为「正在读取」。 */
@StringRes
internal fun scanBlockedText(state: WifiScanState?): Int = when (state) {
    null -> R.string.wifisignal_waiting
    WifiScanState.READY -> R.string.wifisignal_list_empty
    WifiScanState.WIFI_OFF -> R.string.wifisignal_blocked_wifi_off
    WifiScanState.LOCATION_OFF -> R.string.wifisignal_blocked_location_off
    WifiScanState.NO_PERMISSION -> R.string.wifisignal_rationale
}

// ── 预览 ──

private const val SEC = 1_000_000_000L

private val previewReading = WifiReading(
    link = WifiLink.CONNECTED,
    rssiDbm = -58,
    frequencyMhz = 5180,
    linkSpeedMbps = 866,
    generation = WifiGeneration.WIFI_6,
    security = WifiSecurity.WPA3_SAE,
    channelWidth = WifiChannelWidth.MHZ_80,
    timestampNanos = 100 * SEC,
    ssid = "Home-5G",
    bssid = "a4:2b:b0:12:34:56",
)

private val previewBeacon = WifiBeacon(
    countryCode = "US",
    stationCount = 7,
    channelUtilization = 0.31f,
    streams = 2,
    wps = WpsInfo(manufacturer = "TP-LINK", modelName = "Archer AX55", modelNumber = "1.0", deviceName = "Archer AX55"),
    vendorOuis = listOf(0x001018),
    has11k = true,
    has11v = true,
    he = true,
)

private val previewAps = listOf(
    WifiAccessPoint("a4:2b:b0:12:34:56", "Home-5G", -58, 5180, 5210, null, WifiChannelWidth.MHZ_80, WifiGeneration.WIFI_6, WifiApSecurity.WPA2_WPA3, rtt = true, lastSeenNanos = 95 * SEC, beacon = previewBeacon),
    WifiAccessPoint("a4:2b:b0:12:34:57", "Home", -49, 2437, 2437, null, WifiChannelWidth.MHZ_20, WifiGeneration.WIFI_6, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("3c:84:6a:00:00:01", "ChinaNet-7F2A", -71, 5220, 5230, null, WifiChannelWidth.MHZ_40, WifiGeneration.WIFI_5, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("3c:84:6a:00:00:02", null, -83, 5280, 5280, null, WifiChannelWidth.MHZ_20, WifiGeneration.WIFI_5, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("50:d2:f5:00:00:03", "TP-LINK_5G_3B", -66, 5745, 5775, null, WifiChannelWidth.MHZ_80, WifiGeneration.WIFI_6, WifiApSecurity.WPA3_SAE, lastSeenNanos = 40 * SEC),
    WifiAccessPoint("50:d2:f5:00:00:04", "Guest", -78, 5805, 5805, null, WifiChannelWidth.MHZ_40, WifiGeneration.WIFI_5, WifiApSecurity.OPEN, lastSeenNanos = 95 * SEC),
)

private val previewScan = WifiScanSnapshot(
    state = WifiScanState.READY,
    accessPoints = previewAps,
    newestResultNanos = 95 * SEC,
    status = WifiScanStatus(lastRequestMillis = 90_000L, nextRequestMillis = 118_000L, throttleEnabled = true),
    timestampNanos = 100 * SEC,
)

private val ready = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

@Composable
private fun WifiPreview(state: WifiSignalUiState, permission: PermissionUiState = ready) {
    ToolboxTheme(reducedMotion = true) {
        WifiSignalScreen(state, permission, {}, {}, {}, {}, {})
    }
}

@Preview(name = "Wi-Fi 信号 · 已连接", widthDp = 390, heightDp = 1500)
@Composable
private fun WifiConnectedPreview() = WifiPreview(buildWifiState(true, previewReading, previewScan, continuous = true, bandChoice = null))

@Preview(name = "Wi-Fi 信号 · 2.4 GHz", widthDp = 390, heightDp = 844)
@Composable
private fun WifiBand24Preview() = WifiPreview(buildWifiState(true, previewReading, previewScan, continuous = false, bandChoice = WifiBand.GHZ_2_4))

@Preview(name = "Wi-Fi 信号 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun WifiPromptPreview() = WifiPreview(
    buildWifiState(true, previewReading.copy(ssid = null, bssid = null), null, continuous = false, bandChoice = null),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "Wi-Fi 信号 · Wi-Fi 关着", widthDp = 390, heightDp = 844)
@Composable
private fun WifiOffPreview() = WifiPreview(
    buildWifiState(
        true,
        WifiReading(WifiLink.OFF, timestampNanos = 0L),
        previewScan.copy(state = WifiScanState.WIFI_OFF, accessPoints = emptyList(), newestResultNanos = null),
        continuous = false,
        bandChoice = null,
    ),
)

@Preview(name = "Wi-Fi 信号 · 本机没有 Wi-Fi", widthDp = 390, heightDp = 844)
@Composable
private fun WifiAbsentPreview() = WifiPreview(WifiSignalUiState(present = false))

@Preview(name = "Wi-Fi 信号 · 详情", widthDp = 390, heightDp = 1200)
@Composable
private fun WifiDetailPreview() = WifiPreview(
    buildWifiState(true, previewReading, previewScan, continuous = true, bandChoice = null, selectedBssid = "a4:2b:b0:12:34:56"),
)

@Preview(name = "Wi-Fi 信号 · 建议 · 该换", widthDp = 390, heightDp = 1500)
@Composable
private fun WifiAdviceSwitchPreview() = WifiPreview(buildWifiState(true, previewReading, previewScan, continuous = false, bandChoice = WifiBand.GHZ_5))

/** 国家码是 CN：没有 100–144，现在用的 36–48 比最空的 52–64 挤一点，差不到一个满信号的邻居，不换也行。 */
@Preview(name = "Wi-Fi 信号 · 建议 · 不用换", widthDp = 390, heightDp = 1500)
@Composable
private fun WifiAdviceStayPreview() = WifiPreview(
    buildWifiState(
        true,
        previewReading,
        previewScan.copy(accessPoints = previewAps.map { if (it.beacon != null) it.copy(beacon = previewBeacon.copy(countryCode = "CN")) else it }),
        continuous = false,
        bandChoice = WifiBand.GHZ_5,
    ),
)

@Preview(name = "Wi-Fi 信号 · 窄屏大字", widthDp = 360, heightDp = 1800, fontScale = 1.5f)
@Composable
private fun WifiLargeFontPreview() = WifiPreview(buildWifiState(true, previewReading, previewScan, continuous = true, bandChoice = WifiBand.GHZ_5))
