package dev.toolbox.feature.wifisignal

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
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
 * 用法、参照、扫描次数限制和信道建议怎么算都在说明卡里。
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
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.wifisignal_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.wifisignal_note_reference)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.wifisignal_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.wifisignal_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.wifisignal_info_failure)),
                    InfoSheetRow(
                        stringResource(R.string.ui_note_limit),
                        stringResource(if (state.throttled) R.string.wifisignal_note_throttle else R.string.wifisignal_note_unthrottled),
                    ),
                    InfoSheetRow(stringResource(R.string.wifisignal_advice_info_title), stringResource(R.string.wifisignal_advice_info)),
                    InfoSheetRow(stringResource(R.string.wifisignal_ap_info_title), stringResource(R.string.wifisignal_ap_info)),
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
 * 列表模式：当前连接的读数和两排读数卡、信道图和信道建议、扫描情况、周围热点。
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
    Tiles(state)
    // 拿到权限：权限提示淡出，信道图淡入（高度跟着过渡）；扫描情况和周围热点从下面展开出来
    AnimatedContent(
        targetState = permission.isReady,
        transitionSpec = { motion.contentSwap() },
        label = "wifi-channel",
    ) { ready ->
        if (ready) {
            ChannelCard(state, onSelectBand)
        } else {
            PermissionPrompt(
                state = permission,
                rationale = stringResource(R.string.wifisignal_rationale),
                onAction = onPermissionAction,
                containerColor = category.container,
            )
        }
    }
    AnimatedVisibility(visible = permission.isReady, enter = motion.expandEnter(), exit = motion.collapseExit()) {
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
            ScanTiles(state)
            // 没有热点时列表整块不出现
            if (state.accessPoints.isNotEmpty()) AccessPointCard(state, onSelectAp, returnTo)
        }
    }
}

/** 本机没有 Wi-Fi：只说明这一点。 */
@Composable
private fun AbsentPanel() {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        Text(stringResource(R.string.wifisignal_absent), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

/**
 * 主读数区：当前连接的信号强度，下面一行是网络名（没有位置权限时系统不给名称，这一行空着）。
 * Wi-Fi 关着、没连上时读数是「—」，那一行换成原因。那一行一直占着位置，面板高度不变。
 */
@Composable
private fun HeroPanel(state: WifiSignalUiState) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val reading = state.reading
    val value = state.rssiDbm?.let(::signed) ?: stringResource(R.string.value_missing)
    val reason = when (reading?.link) {
        WifiLink.OFF -> stringResource(R.string.wifisignal_off)
        WifiLink.DISCONNECTED -> stringResource(R.string.wifisignal_disconnected)
        else -> null
    }
    val name = reading?.ssid?.takeIf { state.connected }
    val reads = stringResource(R.string.wifisignal_hero_description, value)
    val description = reason ?: listOfNotNull(name, reads).joinToString("，")
    InstrumentPanel(containerColor = category.container) {
        Column(
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HeroReading(value = value, unit = stringResource(R.string.unit_dbm), style = typography.readingPanel)
            Text(reason ?: name ?: "\u00A0", style = typography.bodyStrong, color = category.onContainerSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 当前连接的两排读数：频段、信道、带宽；代际、速率。没连上时都是「—」。 */
@Composable
private fun Tiles(state: WifiSignalUiState) {
    val missing = stringResource(R.string.value_missing)
    val reading = state.reading?.takeIf { state.connected }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.wifisignal_band),
            value = state.connectedBand?.let { stringResource(bandLabel(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.wifisignal_channel),
            value = reading?.channel?.toString() ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.wifisignal_width),
            value = state.width?.let { stringResource(R.string.wifisignal_mhz, it.label) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.wifisignal_generation),
            value = reading?.generation?.let { stringResource(generationLabel(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.wifisignal_speed),
            value = reading?.linkSpeedMbps?.let { stringResource(R.string.wifisignal_mbps, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/**
 * 扫描情况的一排读数：扫到几个热点、结果是多久以前的、还要多久再扫。
 * 扫不了（Wi-Fi、定位关着）时都是「—」；刚才的请求被系统按次数限制拒绝了，写在「下次扫描」下面。
 */
@Composable
private fun ScanTiles(state: WifiSignalUiState) {
    val missing = stringResource(R.string.value_missing)
    val status = state.status
    val ready = state.scanState == WifiScanState.READY
    val scanning = ready && status?.scanning == true
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.wifisignal_scan_count),
            value = if (ready) state.accessPoints.size.toString() else missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.wifisignal_scan_age),
            value = when {
                scanning -> stringResource(R.string.wifisignal_status_scanning)
                ready && state.resultAgeSeconds != null -> elapsedText(state.resultAgeSeconds)
                else -> missing
            },
            size = ReadingCardSize.Small,
            numeric = !scanning,
        )
        val next = state.nextScanSeconds?.takeIf { ready && !scanning && it > 0L }
        ReadingCard(
            label = stringResource(R.string.wifisignal_scan_next),
            value = next?.let { stringResource(R.string.wifisignal_seconds, it) } ?: missing,
            size = ReadingCardSize.Small,
            caption = if (ready && status?.refused == true) stringResource(R.string.wifisignal_status_refused) else "\u00A0",
        )
    }
}

/** 过了多久：「12 s」；两分钟以上写分钟。 */
@Composable
internal fun elapsedText(seconds: Long): String =
    if (seconds < 120L) stringResource(R.string.wifisignal_seconds, seconds) else stringResource(R.string.wifisignal_minutes, seconds / 60L)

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

/** 信道图：选频段、这个频段里各热点占的信道（实心的是当前连接）、信道号，下面是这个频段的信道建议。 */
@Composable
private fun ChannelCard(state: WifiSignalUiState, onSelectBand: (WifiBand) -> Unit) {
    WhiteCard {
        val labels = state.bands.map { stringResource(bandLabel(it.band)) }
        OptionGroup(
            labels = labels,
            selectedIndex = state.bands.indexOfFirst { it.band == state.band }.coerceAtLeast(0),
            onSelect = { onSelectBand(state.bands[it].band) },
        )
        val count = state.accessPoints.count { it.band == state.band }
        val description = stringResource(R.string.wifisignal_chart_description, stringResource(bandLabel(state.band)), count)
        // 图空着时只在扫不了的时候写原因；还没扫到、这个频段没有热点时不写字
        ChannelChart(state.chart, description, scanBlockedText(state.scanState)?.let { stringResource(it) })
        ChannelTicks(state.ticks)
        ChannelAdviceRows(state)
    }
}

/** 周围热点：当前连接在前，其余按信号从强到弱；点一行看详情。 */
@Composable
private fun AccessPointCard(state: WifiSignalUiState, onSelect: (String?) -> Unit, returnTo: String?) {
    WhiteCard {
        // 连续扫描约 30 秒才出一份新结果：新结果来了，接入点滑到新的位置，新出现的淡入
        val rowMotion = rememberRowMotion()
        LookaheadScope {
            val lookahead = this.takeIf { rowMotion }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.accessPoints.forEachIndexed { i, row ->
                    // 键是 BSSID：重新排序时行跟着接入点走
                    key(row.bssid) {
                        MotionRow(lookahead) {
                            AccessPointRow(row, divider = i > 0, bringIntoView = row.bssid == returnTo) { onSelect(row.bssid) }
                        }
                    }
                }
            }
        }
    }
}

/** 「12 秒前」；两分钟以上写分钟。 */
@Composable
private fun ageText(seconds: Long, @StringRes secondsRes: Int, @StringRes minutesRes: Int): String =
    if (seconds < 120L) stringResource(secondsRes, seconds) else stringResource(minutesRes, seconds / 60L)

/**
 * 周围热点的一行，点开看详情。
 *
 * @param divider 上面画一条分隔线（第一行不画）。
 * @param bringIntoView 第一次出现时把这一行滚进视野（刚从它的详情回来）。只看第一次组合时的值。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccessPointRow(row: ApRow, divider: Boolean, bringIntoView: Boolean, onClick: () -> Unit) {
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
    val line = colors.background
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
            .drawBehind { if (divider) drawRect(line, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.wifisignal_ap_row_action), onClick = onClick)
            .semantics { contentDescription = description }
            .padding(top = if (divider) 10.dp else 0.dp),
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

/** 扫不了的原因（Wi-Fi 关着、系统定位关着），写在空着的信道图上；能扫、还没收到时为 null。 */
@StringRes
private fun scanBlockedText(state: WifiScanState?): Int? = when (state) {
    WifiScanState.WIFI_OFF -> R.string.wifisignal_blocked_wifi_off
    WifiScanState.LOCATION_OFF -> R.string.wifisignal_blocked_location_off
    null, WifiScanState.READY, WifiScanState.NO_PERMISSION -> null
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

@Preview(name = "Wi-Fi 信号 · 等读数", widthDp = 390, heightDp = 1200)
@Composable
private fun WifiWaitingPreview() = WifiPreview(WifiSignalUiState())

@Preview(name = "Wi-Fi 信号 · 没连上", widthDp = 390, heightDp = 1500)
@Composable
private fun WifiDisconnectedPreview() = WifiPreview(
    buildWifiState(true, WifiReading(WifiLink.DISCONNECTED, timestampNanos = 0L), previewScan, continuous = false, bandChoice = null),
)

@Preview(name = "Wi-Fi 信号 · 定位关着", widthDp = 390, heightDp = 1200)
@Composable
private fun WifiLocationOffPreview() = WifiPreview(
    buildWifiState(
        true,
        previewReading,
        previewScan.copy(state = WifiScanState.LOCATION_OFF, accessPoints = emptyList(), newestResultNanos = null),
        continuous = false,
        bandChoice = null,
    ),
)

/** 国家码是 CN：没有 100–144，现在用的 36–48 比最空的 52–64 挤一点，差不到一个满信号的邻居，不换也行。 */
@Preview(name = "Wi-Fi 信号 · 国家码 CN 的信道建议", widthDp = 390, heightDp = 1500)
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
