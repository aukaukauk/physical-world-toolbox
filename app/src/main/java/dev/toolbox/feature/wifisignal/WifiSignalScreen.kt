package dev.toolbox.feature.wifisignal

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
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
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiBeacon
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
import dev.toolbox.ui.components.GraphicPanel
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SignalList
import dev.toolbox.ui.components.SignalRow
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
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
 * Wi-Fi 信号页面（无状态）：当前连接的 RSSI 和各热点占的信道、看哪个频段、信道 / 速率 / 最空信道 / 周围热点数、热点列表。
 *
 * 周围热点要精确位置权限：没有时频段切换的位置换成权限提示，信道图里只有当前连接。
 * 点一行热点，正文换成这个热点的详情（页内下一层），顶栏返回和系统返回键先回到列表。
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
        depth = if (state.detail != null) 1 else 0,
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
        // 从详情回到列表时滚动位置还在原来的地方；看详情的时候那一行可能换了位置，要让它在视野里
        var returnTo by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(state.detail?.ap?.bssid) { state.detail?.ap?.bssid?.let { returnTo = it } }
        AnimatedContent(
            targetState = state.detail != null,
            transitionSpec = { motion.pageSwap() },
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
 * 列表模式：主读数区、频段切换、四个小块、周围热点。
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
    // 拿到权限：权限提示淡出，频段切换淡入（高度跟着过渡）；周围热点从下面展开出来
    AnimatedContent(
        targetState = permission.isReady,
        transitionSpec = { motion.contentSwap() },
        label = "wifi-channel",
    ) { ready ->
        if (ready) {
            // 第一次收到当前连接时频段才定下来，直接到位，不滑过去
            key(state.reading != null) {
                SegmentedToggle(
                    labels = state.bands.map { stringResource(bandLabel(it.band)) },
                    selectedIndex = state.bands.indexOfFirst { it.band == state.band }.coerceAtLeast(0),
                    onSelect = { onSelectBand(state.bands[it].band) },
                )
            }
        } else {
            PermissionPrompt(
                state = permission,
                rationale = stringResource(R.string.wifisignal_rationale),
                onAction = onPermissionAction,
                containerColor = category.container,
            )
        }
    }
    Tiles(state)
    // 没有热点时列表整块不出现
    val points = rememberLastNonNull(state.accessPoints.takeIf { it.isNotEmpty() })
    AnimatedVisibility(
        visible = permission.isReady && state.accessPoints.isNotEmpty(),
        enter = motion.expandEnter(),
        exit = motion.collapseExit(),
    ) {
        if (points != null) AccessPoints(points, onSelectAp, returnTo)
    }
}

/** 本机没有 Wi-Fi：只说明这一点。 */
@Composable
private fun AbsentPanel() {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        Text(stringResource(R.string.wifisignal_absent), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

/** 主读数区：当前连接的信号强度和各信道的占用。Wi-Fi 关着、没连上时写原因。 */
@Composable
private fun HeroPanel(state: WifiSignalUiState) {
    val reason = when (state.reading?.link) {
        WifiLink.OFF -> stringResource(R.string.wifisignal_off)
        WifiLink.DISCONNECTED -> stringResource(R.string.wifisignal_disconnected)
        else -> null
    }
    val value = state.rssiDbm?.let(::signed)
    val name = state.reading?.ssid?.takeIf { state.connected }
    val reads = reason ?: stringResource(R.string.wifisignal_hero_description, value ?: stringResource(R.string.value_missing))
    val chart = stringResource(
        R.string.wifisignal_chart_description,
        stringResource(bandLabel(state.band)),
        state.accessPoints.count { it.band == state.band },
    )
    GraphicPanel(
        containerColor = Category.WIRELESS.color.container,
        value = value,
        unit = stringResource(R.string.unit_dbm),
        description = listOfNotNull(name, reads, chart).joinToString("，"),
        sentence = reason,
    ) { ChannelChart(state) }
}

/** 当前连接的信道和速率；选的频段里最空的信道、周围一共几个热点。 */
@Composable
private fun Tiles(state: WifiSignalUiState) {
    val reading = state.reading?.takeIf { state.connected }
    ReadingCardRow {
        ReadingTile(
            stringResource(R.string.wifisignal_channel),
            reading?.channel?.toString(),
            state.connectedBand?.let { stringResource(bandLabel(it)) },
        )
        ReadingTile(stringResource(R.string.wifisignal_speed), reading?.linkSpeedMbps?.toString(), stringResource(R.string.wifisignal_unit_mbps))
    }
    ReadingCardRow {
        ReadingTile(stringResource(R.string.wifisignal_best_channel), state.advice?.best?.label, null)
        ReadingTile(
            stringResource(R.string.wifisignal_scan_count),
            if (state.scanState == WifiScanState.READY) state.accessPoints.size.toString() else null,
            stringResource(R.string.wifisignal_unit_count),
        )
    }
}

/** 过了多久：「12 s」；两分钟以上写分钟。 */
@Composable
internal fun elapsedText(seconds: Long): String =
    if (seconds < 120L) stringResource(R.string.wifisignal_seconds, seconds) else stringResource(R.string.wifisignal_minutes, seconds / 60L)

/** 周围热点：当前连接在前，其余按信号从强到弱；点一行看详情。 */
@Composable
private fun AccessPoints(rows: List<ApRow>, onSelect: (String?) -> Unit, returnTo: String?) {
    // 连续扫描约 30 秒才出一份新结果：新结果来了，接入点滑到新的位置，新出现的淡入
    val rowMotion = rememberRowMotion()
    LookaheadScope {
        val lookahead = this.takeIf { rowMotion }
        SignalList {
            // 键是 BSSID：重新排序时行跟着接入点走
            rows.forEach { row ->
                key(row.bssid) {
                    MotionRow(lookahead) { AccessPointRow(row, bringIntoView = row.bssid == returnTo) { onSelect(row.bssid) } }
                }
            }
        }
    }
}

/**
 * 周围热点的一行，点开看详情。
 *
 * @param bringIntoView 第一次出现时把这一行滚进视野（刚从它的详情回来）。只看第一次组合时的值。
 */
@Composable
private fun AccessPointRow(row: ApRow, bringIntoView: Boolean, onClick: () -> Unit) {
    val name = row.ssid ?: stringResource(R.string.wifisignal_hidden)
    val rssi = signed(row.rssiDbm)
    val details = listOfNotNull(
        stringResource(R.string.wifisignal_tag_current).takeIf { row.current },
        row.band?.let { stringResource(bandLabel(it)) },
        row.channel?.let { stringResource(R.string.wifisignal_row_channel, it) },
        stringResource(apSecurityLabel(row.security)),
    ).joinToString("，")
    val requester = remember { BringIntoViewRequester() }
    val scrollHere = remember { bringIntoView }
    if (scrollHere) {
        LaunchedEffect(requester) {
            // 等这一行排好版（有了位置）再请求；已经在视野里时不会滚
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
    SignalRow(
        level = blockHeight(row.rssiDbm),
        title = name,
        caption = null,
        value = rssi,
        description = stringResource(R.string.wifisignal_row_description, name, rssi, details),
        modifier = Modifier.bringIntoViewRequester(requester),
        side = row.channel?.toString(),
        onClickLabel = stringResource(R.string.wifisignal_ap_row_action),
        onClick = onClick,
    )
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
    WifiAccessPoint("62:11:f5:00:00:05", "Studio", -80, 5220, 5210, null, WifiChannelWidth.MHZ_80, WifiGeneration.WIFI_5, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("62:11:f5:00:00:06", "Reading-Room", -74, 5765, 5775, null, WifiChannelWidth.MHZ_80, WifiGeneration.WIFI_5, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("62:11:f5:00:00:07", "Cafe-Guest", -62, 2412, 2412, null, WifiChannelWidth.MHZ_20, WifiGeneration.WIFI_5, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("62:11:f5:00:00:08", "Printer", -79, 2422, 2422, null, WifiChannelWidth.MHZ_20, WifiGeneration.WIFI_5, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("62:11:f5:00:00:09", "Neighbor", -68, 2462, 2462, null, WifiChannelWidth.MHZ_20, WifiGeneration.WIFI_5, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("62:11:f5:00:00:0a", "Balcony", -76, 2437, 2437, null, WifiChannelWidth.MHZ_20, WifiGeneration.WIFI_5, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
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

/** 热点扎堆：1、6、11 上各有好几个强弱相近的，轮廓的底边重在一起。 */
private val crowdedAps = previewAps + (0 until 21).map { i ->
    val mhz = 2412 + 25 * (i % 3)
    WifiAccessPoint("62:11:f5:00:01:%02x".format(i), null, -54 - 2 * i, mhz, mhz, null, WifiChannelWidth.MHZ_20, WifiGeneration.WIFI_5, WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC)
}

@Preview(name = "Wi-Fi 信号 · 热点扎堆", widthDp = 390, heightDp = 844)
@Composable
private fun WifiCrowdedPreview() = WifiPreview(
    buildWifiState(true, previewReading, previewScan.copy(accessPoints = crowdedAps), continuous = false, bandChoice = WifiBand.GHZ_2_4),
)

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
