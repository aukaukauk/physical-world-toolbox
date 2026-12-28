package dev.toolbox.feature.blescan

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Resources
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.bleperipheral.BleAdvertiser
import dev.toolbox.core.bleperipheral.BleGattHost
import dev.toolbox.core.bleperipheral.HostStats
import dev.toolbox.core.bleperipheral.bluetoothAdapter
import dev.toolbox.core.bleperipheral.openBluetoothSettings
import dev.toolbox.core.bleperipheral.peripheralPermissionReady
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.nearbyDevicesNeedLocation
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BlePacket
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.macTail
import dev.toolbox.core.source.bluetooth.parseBleAdvertising
import dev.toolbox.feature.blescan.classic.BtClassicActions
import dev.toolbox.feature.blescan.classic.BtClassicUiState
import dev.toolbox.feature.blescan.classic.BtClassicViewModel
import dev.toolbox.feature.blescan.classic.DeviceIcons
import dev.toolbox.feature.blescan.classic.PairableDetail
import dev.toolbox.feature.blescan.classic.PairableList
import dev.toolbox.feature.blescan.classic.SystemBtClassicLink
import dev.toolbox.feature.blescan.sim.CopiedAdvert
import dev.toolbox.feature.blescan.sim.PreferencesSimStore
import dev.toolbox.feature.blescan.sim.SimActions
import dev.toolbox.feature.blescan.sim.SimConfig
import dev.toolbox.feature.blescan.sim.SimContent
import dev.toolbox.feature.blescan.sim.SimEditorSheet
import dev.toolbox.feature.blescan.sim.SimGraphic
import dev.toolbox.feature.blescan.sim.SimKind
import dev.toolbox.feature.blescan.sim.SimPhase
import dev.toolbox.feature.blescan.sim.SimUiState
import dev.toolbox.feature.blescan.sim.SimViewModel
import dev.toolbox.feature.blescan.sim.simInfo
import dev.toolbox.feature.blescan.sim.simPanel
import dev.toolbox.feature.blescan.translate.BleKindGroup
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.GraphicPanel
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.SignalRow
import dev.toolbox.ui.components.SlidingListScope
import dev.toolbox.ui.components.SlidingRow
import dev.toolbox.ui.components.SlidingSignalList
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 蓝牙扫描入口。签名固定，导航图直接调用。
 *
 * 「周围设备」打开就扫；「可配对」是经典蓝牙的设备发现，切过去才开始，切回来就停。
 * 连接权限只用来读已配对的设备和它们的服务，没有也能扫描（Android 11 及以下没有这项运行时权限，直接算有）。
 */
@Composable
fun BleScanRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val clipLabel = stringResource(R.string.blescan_clip_label)
    val vm = appViewModel { BleScanViewModel(it.sources.bluetooth, options = it.options.of(ToolId.BLE_SCAN)) }
    val pairVm = appViewModel { c ->
        val app = context.applicationContext
        val present = c.hardware.has(Hardware.BLUETOOTH_CLASSIC) && bluetoothAdapter(app) != null
        BtClassicViewModel(if (present) SystemBtClassicLink(app) { bluetoothAdapter(app) } else null)
    }
    val simVm = appViewModel { c ->
        val app = context.applicationContext
        SimViewModel(
            host = BleGattHost(app),
            advertiser = BleAdvertiser({ bluetoothAdapter(app) }),
            store = PreferencesSimStore(app),
            present = c.hardware.has(Hardware.BLUETOOTH_LE) && bluetoothAdapter(app) != null,
            bluetoothOn = { bluetoothAdapter(app)?.isEnabled == true },
            options = c.options.of(ToolId.BLE_SCAN),
        )
    }
    var tab by rememberSaveable { mutableStateOf(BleTab.AROUND) }
    // 页面展开完才收集，扫描也就那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val pair by pairVm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.NEARBY_DEVICES)
    val connectGate = rememberPermissionGate(AppPermission.BLUETOOTH_CONNECT)
    val simGate = rememberPermissionGate(AppPermission.BLUETOOTH_PERIPHERAL)
    val sim by simVm.state.collectAsStateWithLifecycle()
    val scanReady = gate.state.isReady
    val connectReady = peripheralPermissionReady(connectGate.state)
    LaunchedEffect(scanReady) { vm.setActive(scanReady) }
    LaunchedEffect(tab) { vm.setShown(tab == BleTab.AROUND) }
    LaunchedEffect(scanReady, connectReady) { pairVm.setPermissions(scan = scanReady, connect = connectReady) }
    val simReady = peripheralPermissionReady(simGate.state)
    // 点「开始模拟」时没有权限先去问，给了接着开始
    var startWhenReady by remember { mutableStateOf(false) }
    LaunchedEffect(simReady) {
        simVm.setPermission(simReady)
        if (simReady && startWhenReady && tab == BleTab.SIMULATE) simVm.toggle()
        startWhenReady = false
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(tab, lifecycle) {
        if (tab != BleTab.SIMULATE) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // 换到别的档、退到后台、离开页面都停
            try {
                while (true) {
                    simVm.tick()
                    delay(SIM_TICK_MILLIS)
                }
            } finally {
                simVm.stop()
            }
        }
    }
    KeepScreenOn(pair.running || sim.running)
    ToggleHaptic(sim.phase == SimPhase.ON, "blesim")
    val scope = rememberCoroutineScope()
    val packetTitle = stringResource(R.string.blescan_packets)
    val packetHeader = stringResource(R.string.blescan_packet_header)
    val chooser = stringResource(R.string.blelink_export)
    var exportFailed by remember { mutableStateOf(false) }
    // 详情模式下返回键先回到列表
    val inDetail = when (tab) {
        BleTab.AROUND -> state.detail != null
        BleTab.PAIRABLE -> pair.detail != null
        BleTab.SIMULATE -> false
    }
    val closeDetail = { if (tab == BleTab.AROUND) vm.select(null) else pairVm.select(null) }
    BackHandler(enabled = inDetail) { closeDetail() }
    BleScanScreen(
        state = state,
        permission = gate.state,
        actions = BleScanActions(
            onPermissionAction = gate::performNextAction,
            onBack = { if (inDetail) closeDetail() else nav.back() },
            onToggleRunning = vm::toggleRunning,
            onRawData = { nav.openDataSource(DataSourceId.BLUETOOTH) },
            onBluetoothSettings = { openBluetoothSettings(context) },
            onQuery = vm::setQuery,
            onSort = vm::setSort,
            onMinRssi = vm::setMinRssi,
            onConnectableOnly = vm::setConnectableOnly,
            onGroup = vm::setGroup,
            onSelect = vm::select,
            onToggleUnknown = vm::toggleUnknown,
            onCopy = { context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(clipLabel, it)) },
            onOpenFinder = nav::openBleFinder,
            onTab = {
                tab = it
                if (it == BleTab.PAIRABLE) pairVm.start() else pairVm.stop()
            },
            onConnect = { nav.openBleLink(it.address, it.name) },
            onSimulate = { device ->
                device.advertising?.let { simVm.copyAdvert(CopiedAdvert(device.name, it)) }
                vm.select(null)
                tab = BleTab.SIMULATE
            },
            onExportPackets = { device ->
                val csv = packetCsv(vm.packets(device.address), packetHeader)
                scope.launch {
                    exportFailed = !shareTextFile(context, listOfNotNull(packetTitle, device.name).joinToString(" "), "csv", "text/csv", chooser, csv)
                }
            },
        ),
        tab = tab,
        pair = pair,
        pairActions = BtClassicActions(
            onToggle = pairVm::toggle,
            onSelect = pairVm::select,
            onConnectPermission = connectGate::performNextAction,
            onFetchServices = pairVm::fetchServices,
        ),
        sim = sim,
        simActions = SimActions(
            onToggle = {
                if (simReady) {
                    simVm.toggle()
                } else {
                    startWhenReady = true
                    simGate.performNextAction()
                }
            },
            onKind = simVm::setKind,
            onHeart = simVm::stepHeart,
            onBattery = simVm::stepBattery,
            onTemperature = simVm::stepTemperature,
            onHumidity = simVm::stepHumidity,
            onWithName = simVm::setWithName,
            onSelect = simVm::select,
            onSave = simVm::save,
            onDelete = simVm::delete,
            onDropCopy = { simVm.copyAdvert(null) },
        ),
        packets = vm::packets,
        exportFailed = exportFailed,
    )
}

private const val SIM_TICK_MILLIS = 1_000L

/** 页面上的操作。 */
class BleScanActions(
    val onPermissionAction: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onToggleRunning: () -> Unit = {},
    val onRawData: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onQuery: (String) -> Unit = {},
    val onSort: (BleSort) -> Unit = {},
    val onMinRssi: (Int?) -> Unit = {},
    val onConnectableOnly: (Boolean) -> Unit = {},
    /** 「种类」筛选；null 为全部。 */
    val onGroup: (BleKindGroup?) -> Unit = {},
    val onSelect: (String?) -> Unit = {},
    /** 展开、收起「未识别」。 */
    val onToggleUnknown: () -> Unit = {},
    /** 把这段文字放进剪贴板。 */
    val onCopy: (String) -> Unit = {},
    /** 用蓝牙寻物找这台设备（完整地址）。 */
    val onOpenFinder: (String) -> Unit = {},
    val onTab: (BleTab) -> Unit = {},
    /** 连接这台设备，看它的服务和特征。 */
    val onConnect: (BleDevice) -> Unit = {},
    /** 照着这台设备的广播模拟。 */
    val onSimulate: (BleDevice) -> Unit = {},
    /** 把这台设备收到过的包导出成表格。 */
    val onExportPackets: (BleDevice) -> Unit = {},
)

/**
 * 蓝牙扫描页面（无状态）。
 *
 * 列表模式：主读数区是台数，下面几档切换，再下面是设备表（点一行进详情）。
 * 「周围设备」每台画一根信号柱，搜索、种类、排序、信号门槛收在「筛选」卡片里；
 * 「可配对」每台画一个剪影（只是配对过、不在附近的颜色浅），本机没有经典蓝牙时没有这一档；
 * 「模拟」时主读数区是手机正在当的那台设备的值。
 * 没有名称、也认不出是什么的设备收在设备表最下面一行，点一下展开。
 * 详情模式：主读数区是这台设备的信号和它是谁；下面是认出来的读数、逐段列出的广播内容、四格广播参数、
 * 最近 60 秒的信号；主按钮是「连接」，蓝牙寻物、收包记录、照着模拟在「更多」里。顶栏返回和系统返回键先回到列表。
 * 没有权限时读数区换成权限提示；蓝牙关着时说一句原因、给「打开蓝牙设置」。设备的完整地址不上屏，只显示末两段。
 * 页面上不放状态角标和说明条：扫描开没开看底部按钮，参照和限制在说明卡里。
 */
@Composable
fun BleScanScreen(
    state: BleScanUiState,
    permission: PermissionUiState,
    actions: BleScanActions,
    tab: BleTab = BleTab.AROUND,
    pair: BtClassicUiState = BtClassicUiState(),
    pairActions: BtClassicActions = BtClassicActions(),
    sim: SimUiState = SimUiState(),
    simActions: SimActions = SimActions(),
    packets: (String) -> List<BlePacket> = { emptyList() },
    exportFailed: Boolean = false,
    initialMore: Boolean = false,
    initialPackets: Boolean = false,
    initialEditor: Int? = null,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showFilter by rememberSaveable { mutableStateOf(false) }
    var showMore by rememberSaveable { mutableStateOf(initialMore) }
    // 正在编辑第几个自定义特征；等于个数时是新加一个
    var editing by rememberSaveable { mutableStateOf(initialEditor) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val body = bodyKind(state, permission, tab, pair, sim)
    ToolScaffold(
        title = stringResource(R.string.tool_ble_scan),
        onBack = actions.onBack,
        backContentDescription = stringResource(if (body.isDetail) R.string.blescan_back_to_list else R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.blescan_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        depth = if (body.isDetail) 1 else 0,
        bottomBar = {
            BottomActions(
                state, permission, actions, tab, pair, pairActions, sim, simActions, body,
                onFilter = { showFilter = true },
                onMore = { showMore = true },
                onEdit = { editing = sim.selected },
            )
        },
        overlay = {
            FilterSheet(visible = showFilter && body == BodyKind.LIST && tab == BleTab.AROUND, state = state, actions = actions, onDismiss = { showFilter = false })
            DeviceSheet(
                visible = showMore && body == BodyKind.DETAIL,
                detail = rememberLastNonNull(state.detail),
                running = state.running,
                exportFailed = exportFailed,
                packets = packets,
                actions = actions,
                onDismiss = { showMore = false },
                initialPackets = initialPackets,
            )
            SimEditorSheet(
                index = editing.takeIf { body == BodyKind.LIST && tab == BleTab.SIMULATE },
                custom = sim.config.custom,
                actions = simActions,
                onDismiss = { editing = null },
            )
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.blescan_info_title),
                closeContentDescription = stringResource(R.string.blescan_close_info),
                rows = when (tab) {
                    BleTab.AROUND -> aroundInfo()
                    BleTab.PAIRABLE -> pairableInfo()
                    BleTab.SIMULATE -> simInfo()
                },
            )
        },
    ) {
        val detail = state.detail
        val motion = ToolboxTheme.motion
        // 详情退出的过渡期间 state.detail 已经是 null，退出的那一份画最后一次的详情
        val shownDetail = rememberLastNonNull(detail)
        val shownPair = rememberLastNonNull(pair.detail)
        // 从详情回到列表时滚动位置还在原来的地方；看详情的时候那一行可能换了位置，要让它在视野里
        var returnTo by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(detail?.device?.address) { detail?.device?.address?.let { returnTo = it } }
        AnimatedContent(
            targetState = body,
            transitionSpec = {
                when {
                    initialState == BodyKind.LIST && targetState.isDetail -> drill(motion, forward = true)
                    initialState.isDetail && targetState == BodyKind.LIST -> drill(motion, forward = false)
                    else -> motion.contentSwap()
                }
            },
            label = "ble-body",
        ) { kind ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (kind) {
                    BodyKind.ABSENT -> MessagePanel(stringResource(R.string.blescan_absent_text))
                    BodyKind.PERMISSION -> PermissionPrompt(
                        state = permission,
                        rationale = stringResource(
                            if (nearbyDevicesNeedLocation(Build.VERSION.SDK_INT)) R.string.blescan_rationale_location else R.string.blescan_rationale,
                        ),
                        onAction = actions.onPermissionAction,
                        containerColor = category.container,
                    )
                    BodyKind.BLUETOOTH_OFF -> MessagePanel(
                        // 「可配对」要用户点了才开始，不说会自动扫描
                        stringResource(
                            when (tab) {
                                BleTab.AROUND -> R.string.blescan_off_text
                                BleTab.PAIRABLE -> R.string.btclassic_off_text
                                BleTab.SIMULATE -> R.string.blelink_off
                            },
                        ),
                    ) {
                        PrimaryActionButton(
                            text = stringResource(R.string.blescan_open_settings),
                            onClick = actions.onBluetoothSettings,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    // 下面两种权限闸门一般先拦住了；数据源每秒自己再查一遍，防中途变化
                    BodyKind.LOCATION_OFF -> MessagePanel(stringResource(R.string.blescan_location_off))
                    BodyKind.NO_PERMISSION -> MessagePanel(stringResource(R.string.blescan_no_permission))
                    BodyKind.DETAIL -> shownDetail?.let { DetailContent(it) }
                    BodyKind.PAIR_DETAIL -> shownPair?.let { PairableDetail(it) }
                    BodyKind.LIST -> ListContent(state, actions, tab, pair, pairActions, sim, simActions, returnTo, onAdd = { editing = sim.config.custom.size }) { returnTo = null }
                }
            }
        }
    }
}

/** 说明卡：「周围设备」这一档。 */
@Composable
private fun aroundInfo(): List<InfoSheetRow> = listOf(
    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.blescan_info_what)),
    InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.blescan_note_reference)),
    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.blescan_info_range)),
    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.blescan_info_error)),
    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.blescan_info_failure)),
    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.blescan_note_limit)),
    InfoSheetRow(stringResource(R.string.blescan_aura_group), stringResource(R.string.blescan_aura_listen_note)),
)

/** 说明卡：「可配对」这一档。 */
@Composable
private fun pairableInfo(): List<InfoSheetRow> = listOf(
    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.btclassic_info_what)),
    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.btclassic_info_range)),
    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.btclassic_info_error)),
    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.btclassic_info_failure)),
    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.btclassic_note_usage)),
    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.btclassic_note_limit)),
)

/**
 * 底部按钮。主按钮是当前这一档的开关；在能连接的设备的详情里是「连接」。
 * 次按钮：「周围设备」的列表是「筛选」，详情是「更多」，其余是「原始数据」；「模拟」选了自定义时是「编辑」；「可配对」没有连接权限时是「显示已配对」（去申请），
 * 有权限、开着详情时是「查询服务」，其余时候没有。
 */
@Composable
private fun BottomActions(
    state: BleScanUiState,
    permission: PermissionUiState,
    actions: BleScanActions,
    tab: BleTab,
    pair: BtClassicUiState,
    pairActions: BtClassicActions,
    sim: SimUiState,
    simActions: SimActions,
    body: BodyKind,
    onFilter: () -> Unit,
    onMore: () -> Unit,
    onEdit: () -> Unit,
) {
    val around = tab == BleTab.AROUND
    val simulate = tab == BleTab.SIMULATE
    val ready = state.present && permission.isReady
    val browsing = body == BodyKind.LIST || body.isDetail
    val connectable = state.detail?.device?.takeIf { body == BodyKind.DETAIL && it.connectable }
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(
                    when {
                        connectable != null -> R.string.blescan_connect
                        around -> if (state.running) R.string.blescan_stop else R.string.blescan_resume
                        simulate -> if (sim.running) R.string.blesim_stop else R.string.blesim_start
                        else -> if (pair.running) R.string.btclassic_stop else R.string.btclassic_start
                    },
                ),
                onClick = {
                    when {
                        connectable != null -> actions.onConnect(connectable)
                        around -> actions.onToggleRunning()
                        simulate -> simActions.onToggle()
                        else -> pairActions.onToggle()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                active = when {
                    connectable != null -> false
                    around -> state.running && ready
                    simulate -> sim.running
                    else -> pair.running
                },
                activeContainerColor = Category.WIRELESS.color.container,
                activeContentColor = ToolboxTheme.colors.ink,
                enabled = when {
                    connectable != null -> true
                    around -> ready && state.canToggle
                    // 一个特征也没有时没有东西可模拟
                    simulate -> browsing && (sim.running || sim.config.kind != SimKind.CUSTOM || sim.config.custom.isNotEmpty())
                    else -> browsing
                },
            )
        },
        secondary = when {
            around && body == BodyKind.LIST -> ({
                SecondaryActionButton(
                    stringResource(if (state.filter.isActive) R.string.blescan_filtered else R.string.blescan_filter),
                    onClick = onFilter,
                )
            })
            around && body == BodyKind.DETAIL -> ({ SecondaryActionButton(stringResource(R.string.blescan_more), onClick = onMore) })
            around -> ({ SecondaryActionButton(stringResource(R.string.blescan_raw), onClick = actions.onRawData) })
            simulate && browsing && sim.config.kind == SimKind.CUSTOM && sim.selectedCharacteristic != null ->
                ({ SecondaryActionButton(stringResource(R.string.blesim_edit), onClick = onEdit) })
            simulate -> null
            browsing && !pair.connect ->
                ({ SecondaryActionButton(stringResource(R.string.btclassic_bonded_entry), onClick = pairActions.onConnectPermission) })
            body == BodyKind.PAIR_DETAIL ->
                ({ SecondaryActionButton(stringResource(R.string.btclassic_fetch_services), onClick = pairActions.onFetchServices) })
            else -> null
        },
    )
}

/** 正文是哪一种：同一种之间（每秒的新读数）不做过渡，换了种类才淡入淡出或滑动。 */
private enum class BodyKind {
    ABSENT, PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, NO_PERMISSION, DETAIL, PAIR_DETAIL, LIST;

    val isDetail: Boolean get() = this == DETAIL || this == PAIR_DETAIL
}

private fun bodyKind(state: BleScanUiState, permission: PermissionUiState, tab: BleTab, pair: BtClassicUiState, sim: SimUiState): BodyKind = when {
    !state.present -> BodyKind.ABSENT
    !permission.isReady -> BodyKind.PERMISSION
    tab == BleTab.SIMULATE -> if (sim.bluetoothOn) BodyKind.LIST else BodyKind.BLUETOOTH_OFF
    tab == BleTab.PAIRABLE -> when {
        !pair.bluetoothOn -> BodyKind.BLUETOOTH_OFF
        pair.detail != null -> BodyKind.PAIR_DETAIL
        else -> BodyKind.LIST
    }
    state.scan == BleScanState.BLUETOOTH_OFF -> BodyKind.BLUETOOTH_OFF
    state.scan == BleScanState.LOCATION_OFF -> BodyKind.LOCATION_OFF
    state.scan == BleScanState.NO_PERMISSION -> BodyKind.NO_PERMISSION
    state.detail != null -> BodyKind.DETAIL
    else -> BodyKind.LIST
}

/**
 * 列表 ↔ 详情：在 [ToolboxMotion.pageSwap] 的先淡出、再淡入上加一段横向位移，进详情时新内容从右边过来，
 * 回列表时反过来。
 */
private fun drill(motion: ToolboxMotion, forward: Boolean): ContentTransform {
    val swap = motion.pageSwap()
    if (motion.reduced) return swap
    val spec = motion.layoutChange(IntOffset.VisibilityThreshold)
    val sign = if (forward) 1 else -1
    return ContentTransform(
        targetContentEnter = slideInHorizontally(spec) { sign * it / DRILL_SHIFT_DIVISOR } + swap.targetContentEnter,
        initialContentExit = slideOutHorizontally(spec) { -sign * it / DRILL_SHIFT_DIVISOR } + swap.initialContentExit,
        sizeTransform = SizeTransform(clip = false) { _, _ -> snap() },
    )
}

/** 列表 ↔ 详情横向位移的距离：内容宽度的十分之一，只是给一个方向感。 */
private const val DRILL_SHIFT_DIVISOR = 10

/** 主读数区位置上的一句说明（本机没有蓝牙、蓝牙关着、被拦住），可以带一个按钮。 */
@Composable
internal fun MessagePanel(text: String, action: (@Composable () -> Unit)? = null) {
    val category = Category.WIRELESS.color
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink, modifier = Modifier.padding(top = 2.dp))
        action?.invoke()
    }
}

// ── 列表模式 ──

/**
 * 台数、两档切换和设备表。换档时面板和切换都不动，只换面板里的图和下面的表。
 *
 * @param returnTo 刚从详情回来时那台设备的地址：它这一行出现后滚进视野（已经在视野里就不动），然后调 [onReturned]。
 */
@Composable
private fun ListContent(
    state: BleScanUiState,
    actions: BleScanActions,
    tab: BleTab,
    pair: BtClassicUiState,
    pairActions: BtClassicActions,
    sim: SimUiState,
    simActions: SimActions,
    returnTo: String?,
    onAdd: () -> Unit,
    onReturned: () -> Unit,
) {
    val motion = ToolboxTheme.motion
    CountPanel(state, tab, pair, sim)
    val tabs = BleTab.entries.filter { it != BleTab.PAIRABLE || pair.present }
    SegmentedToggle(
        labels = tabs.map {
            stringResource(
                when (it) {
                    BleTab.AROUND -> R.string.blescan_tab_around
                    BleTab.PAIRABLE -> R.string.blescan_tab_pairable
                    BleTab.SIMULATE -> R.string.blesim_tab
                },
            )
        },
        selectedIndex = tabs.indexOf(tab).coerceAtLeast(0),
        onSelect = { actions.onTab(tabs[it]) },
        modifier = Modifier.fillMaxWidth(),
    )
    AnimatedContent(targetState = tab, transitionSpec = { motion.contentSwap() }, label = "ble-list") { shown ->
        SwapPane(ToolboxDimens.SectionGapCompact) {
            when (shown) {
                BleTab.AROUND -> DeviceCard(state, actions, returnTo)
                BleTab.PAIRABLE -> PairableList(pair.rows, pairActions.onSelect)
                BleTab.SIMULATE -> SimContent(sim, simActions, onAdd)
            }
        }
    }
    // 行在第一次组合时记下要不要滚进视野；之后清掉，那台设备以后消失又出现时不会再滚
    val latest by rememberUpdatedState(onReturned)
    LaunchedEffect(Unit) {
        withFrameNanos { }
        latest()
    }
}

/** 扫描出过结果（正在扫，或者停下来了）：才有台数；刚开始、稍等、没能开始时没有。 */
private fun hasCount(state: BleScanUiState): Boolean = state.scan == BleScanState.SCANNING || !state.running

/** 主读数区：附近的台数（筛选过时是符合的台数），下面是一台一根的信号柱，或者一台一个的剪影。 */
@Composable
private fun CountPanel(state: BleScanUiState, tab: BleTab, pair: BtClassicUiState, sim: SimUiState) {
    val motion = ToolboxTheme.motion
    val simPanel = if (tab == BleTab.SIMULATE) simPanel(sim) else null
    val value = when (tab) {
        BleTab.AROUND -> state.matched.toString().takeIf { hasCount(state) }
        BleTab.PAIRABLE -> pair.nearby.toString().takeIf { pair.counted }
        BleTab.SIMULATE -> simPanel?.number
    }
    val sentence = if (tab == BleTab.PAIRABLE && pair.failed) stringResource(R.string.btclassic_failed_text) else simPanel?.sentence
    GraphicPanel(
        containerColor = Category.WIRELESS.color.container,
        value = value,
        unit = simPanel?.unit.orEmpty(),
        description = when {
            simPanel != null -> stringResource(R.string.blesim_panel_description, sentence ?: (value.orEmpty() + simPanel.unit))
            sentence != null -> sentence
            else -> stringResource(
                if (tab == BleTab.AROUND) R.string.blescan_count_description else R.string.btclassic_count_description,
                value ?: stringResource(R.string.value_missing),
            )
        },
        sentence = sentence,
        // 三张图离左右和底边都留了边，画不到圆角上
        clipContent = false,
    ) {
        AnimatedContent(targetState = tab, transitionSpec = { motion.contentSwap() }, label = "ble-graphic") { shown ->
            when (shown) {
                BleTab.AROUND -> SignalColumns(state.levels)
                BleTab.PAIRABLE -> DeviceIcons(pair.icons)
                BleTab.SIMULATE -> SimGraphic(sim)
            }
        }
    }
}

/** 一排信号柱：[levels] 从强到弱。底槽固定 [BLE_COLUMNS] 根，设备来来去去时只有柱子升降，只重画。 */
@Composable
private fun SignalColumns(levels: List<Int>) {
    val ink = ToolboxTheme.colors.ink
    val track = ToolboxTheme.colors.card.copy(alpha = 0.4f)
    val settle = ToolboxTheme.motion.readingSettle<Float>()
    val heights = List(BLE_COLUMNS) { i ->
        animateFloatAsState(levels.getOrNull(i)?.let(::signalFraction) ?: 0f, settle, label = "ble-column")
    }
    LiveCanvas(Modifier.fillMaxWidth().height(CountGraphicHeight)) {
        val margin = ToolboxDimens.PanelPadding.toPx()
        val gap = 7.dp.toPx()
        val w = (size.width - 2 * margin - (BLE_COLUMNS - 1) * gap) / BLE_COLUMNS
        val full = size.height - margin
        val radius = CornerRadius(w / 2)
        heights.forEachIndexed { i, height ->
            val x = margin + i * (w + gap)
            drawRoundRect(track, Offset(x, 0f), Size(w, full), radius)
            // 很弱的也画成一个圆点；设备走了就缩回去
            val fraction = height.value
            if (fraction > 0f) {
                val h = minOf(w + (full - w) * fraction, full)
                drawRoundRect(ink, Offset(x, full - h), Size(w, h), radius, alpha = (fraction / COLUMN_FADE).coerceAtMost(1f))
            }
        }
    }
}

/** 台数下面那张图的高度，连同底边的留白：两档一样高，换档时下面不会跳。 */
internal val CountGraphicHeight = 172.dp

/** 柱子矮到这个比例以下时渐渐透明：最弱的设备是 0.04，仍然是实的。 */
private const val COLUMN_FADE = 0.04f

/** 秒数写成「分:秒」（「1:05」）。 */
private fun elapsedText(seconds: Int): String = String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)

/** 「筛选」卡片：搜索、种类、排序、信号门槛、只看可连接，和原始数据的入口。选项自己说得清，组名只念给读屏。 */
@Composable
private fun FilterSheet(visible: Boolean, state: BleScanUiState, actions: BleScanActions, onDismiss: () -> Unit) {
    val filter = state.filter
    val accent = Category.WIRELESS.color.container
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = accent,
        title = stringResource(R.string.blescan_filter),
        closeContentDescription = stringResource(R.string.blescan_close_filter),
    ) {
        ControlCard {
            SearchField(filter.query, actions.onQuery)
            Described(stringResource(R.string.blescan_tr_group_label)) {
                ScrollingOptionGroup(
                    labels = BLE_KIND_GROUPS.map { stringResource(groupRes(it) ?: R.string.blescan_tr_group_all) },
                    selectedIndex = BLE_KIND_GROUPS.indexOf(filter.group).coerceAtLeast(0),
                    onSelect = { actions.onGroup(BLE_KIND_GROUPS[it]) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Described(stringResource(R.string.blescan_sort_label)) {
                OptionGroup(
                    labels = listOf(
                        stringResource(R.string.blescan_sort_signal),
                        stringResource(R.string.blescan_sort_name),
                        stringResource(R.string.blescan_sort_recent),
                    ),
                    selectedIndex = state.sort.ordinal,
                    onSelect = { actions.onSort(BleSort.entries[it]) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Described(stringResource(R.string.blescan_signal_label)) {
                OptionGroup(
                    labels = BLE_SIGNAL_THRESHOLDS.map { t -> if (t == null) stringResource(R.string.blescan_signal_any) else signed(t) },
                    selectedIndex = BLE_SIGNAL_THRESHOLDS.indexOf(filter.minRssiDbm).coerceAtLeast(0),
                    onSelect = { actions.onMinRssi(BLE_SIGNAL_THRESHOLDS[it]) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Described(stringResource(R.string.blescan_type_label)) {
                OptionGroup(
                    labels = listOf(stringResource(R.string.blescan_all), stringResource(R.string.blescan_connectable_only)),
                    selectedIndex = if (filter.connectableOnly) 1 else 0,
                    onSelect = { actions.onConnectableOnly(it == 1) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        SheetButton(stringResource(R.string.blescan_raw), actions.onRawData, accent, primary = false, modifier = Modifier.fillMaxWidth())
    }
}

/** 一组选项外面套一层只给读屏的名称（屏幕上不显示）：念选项之前先念这一组是什么。 */
@Composable
private fun Described(description: String, content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .semantics { contentDescription = description },
    ) { content() }
}

/** 搜索框：边输入边筛选。 */
@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(query)
    val latest by rememberUpdatedState(onQuery)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { latest(it) }
    }
    val description = stringResource(R.string.blescan_search_description)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .background(colors.track, ToolboxTheme.shapes.card)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (field.text.isEmpty()) {
            Text(stringResource(R.string.blescan_search_hint), style = typography.bodyStrong, color = colors.inkSecondary)
        }
        BasicTextField(
            state = field,
            textStyle = typography.bodyStrong.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

/**
 * 设备表。没有行、也没有要说的原因（刚开始、还没收到、按了停止）时整块不画；
 * 被系统拦着、筛选后一台不剩这类要说明的情况，换成一句话。
 */
@Composable
private fun DeviceCard(state: BleScanUiState, actions: BleScanActions, returnTo: String?) {
    val rowMotion = rememberRowMotion()
    if (state.listEmpty) {
        val empty = when (state.emptyReason) {
            null, BleEmpty.STOPPED, BleEmpty.STARTING, BleEmpty.NOTHING_YET -> null
            BleEmpty.WAITING -> stringResource(R.string.blescan_waiting)
            BleEmpty.FAILED ->
                state.failureCode?.let { stringResource(R.string.blescan_failed_code, it) } ?: stringResource(R.string.blescan_failed)
            BleEmpty.BROADCAST_UNSUPPORTED -> stringResource(R.string.blescan_aura_unsupported)
            BleEmpty.NO_BROADCAST -> stringResource(R.string.blescan_aura_empty)
            BleEmpty.NO_MATCH -> stringResource(R.string.blescan_no_match)
        }
        if (empty != null) NoteBar(empty)
        return
    }
    // actions 每次重组都是新的一份；行拿到的一直是同一个回调，没变的行就不用跟着重组
    val latest = rememberUpdatedState(actions)
    val select: (String) -> Unit = remember(latest) { { latest.value.onSelect(it) } }
    val toggleUnknown: () -> Unit = remember(latest) { { latest.value.onToggleUnknown() } }
    // 排序带回差（BLE_SORT_HYSTERESIS_DB），行不会每秒换位置。偶尔真的换了、或者上面的行增删时，排第几个变了的行
    // 直接放到新位置、重新淡入；「未识别」那一行滑到新位置。新出现的设备淡入；消失的直接拿走
    SlidingSignalList(slides = rowMotion) {
        // 键是完整地址：重新排序时行跟着设备走
        state.rows.forEachIndexed { i, row -> key(row.key) { DeviceItem(row, i, row.key == returnTo, select) } }
        if (state.unknownCount > 0) {
            key(UNKNOWN_KEY) { SlidingRow { UnknownRow(state.unknownCount, state.showUnknown, toggleUnknown) } }
        }
        state.unknownRows.forEachIndexed { i, row -> key(row.key) { DeviceItem(row, i, row.key == returnTo, select) } }
        if (state.capped) {
            Text(
                stringResource(R.string.blescan_footer_capped, state.shownRows, state.matched, state.total),
                style = ToolboxTheme.typography.label,
                color = ToolboxTheme.colors.inkSecondary,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }
    }
}

/** 设备表的一行和它的滑动、淡入。单独成一个函数：[row] 还是上一秒那个对象时，这一行整个跳过。 */
@Composable
private fun SlidingListScope.DeviceItem(row: BleRow, index: Int, bringIntoView: Boolean, onSelect: (String) -> Unit) {
    val address = row.key
    SlidingRow(slot = index) { DeviceRow(row, bringIntoView) { onSelect(address) } }
}

/** 「未识别」那一行的键：不会和设备地址重复。 */
private const val UNKNOWN_KEY = "unknown"

/** 没有名称、也认不出是什么的设备收成一行，点一下在下面展开。字和上面的名称对齐。 */
@Composable
private fun UnknownRow(count: Int, expanded: Boolean, onToggle: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val action = stringResource(if (expanded) R.string.blescan_unknown_hide else R.string.blescan_unknown_show)
    Row(
        modifier = Modifier
            .pressable(onClickLabel = action, onClick = onToggle)
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(start = 44.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(stringResource(R.string.blescan_unknown_count, count), style = typography.cardTitle, color = colors.ink)
        Text(action, style = typography.label, color = colors.inkSecondary)
    }
}

/**
 * 设备表的一行：名称（没有时写认出来的是什么），下面是认出来的读数；什么都没认出来时写地址尾，同名的几台靠它分开。
 *
 * @param bringIntoView 第一次出现时把这一行滚进视野（刚从它的详情回来）。只看第一次组合时的值。
 */
@Composable
private fun DeviceRow(row: BleRow, bringIntoView: Boolean, onClick: () -> Unit) {
    val resources = LocalResources.current
    // 每秒在变的多半只有信号，名称和说明不跟着它再拼一遍
    val words = remember(row.name, row.brand, row.maker, row.facts, row.tail, resources) { rowWords(row, resources) }
    val current = rememberUpdatedState(row)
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
        level = row.fraction,
        title = words.title,
        caption = words.caption,
        value = signed(row.rssiDbm),
        description = {
            val now = current.value
            val connectable = resources.getString(if (now.connectable) R.string.blescan_connectable else R.string.blescan_not_connectable)
            val details = (words.known + words.tail + connectable).joinToString("，")
            resources.getString(R.string.blescan_row_description, words.title, signed(now.rssiDbm), details)
        },
        onClickLabel = stringResource(R.string.blescan_row_action),
        modifier = Modifier.bringIntoViewRequester(requester),
        onClick = onClick,
    )
}

/** 设备表一行里不跟着信号变的字：[known] 是认出来的（一项一段），[tail] 是地址尾。 */
private class RowWords(val title: String, val known: List<String>, val tail: String) {
    val caption: String = known.ifEmpty { listOf(tail) }.joinToString("\u00A0· ")
}

private fun rowWords(row: BleRow, resources: Resources): RowWords {
    val title = row.name ?: row.brand ?: resources.getString(R.string.blescan_unnamed)
    return RowWords(
        title = title,
        known = listOfNotNull(row.brand?.takeIf { it != title }, row.maker) + row.facts.map { rowFactText(it, resources) },
        tail = resources.getString(R.string.blescan_address_tail, row.tail),
    )
}

// ── 详情模式 ──

@Composable
private fun DetailContent(detail: BleDetail) {
    val device = detail.device
    // 只看广播内容，内容没变就不用每秒重新认一遍
    val known = remember(device.advertising, device.name, device.periodicIntervalMillis) { identify(device) }
    val segments = remember(device.advertising) { detail.segments }
    DetailPanel(detail, known.name)
    TranslationCard(known.translations)
    SegmentCard(segments)
    FactTiles(detail)
    HistoryCard(detail)
}

/** 主读数区：这台设备的信号，下面一行是它是谁（名称、地址尾、认出来的 [recognized]）。收不到了读数是「—」。 */
@Composable
private fun DetailPanel(detail: BleDetail, recognized: String?) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val device = detail.device
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val value = if (detail.inRange) signed(device.rssiDbm.roundToInt()) else stringResource(R.string.value_missing)
        val description = stringResource(R.string.blescan_detail_description, value)
        HeroReading(
            value = value,
            unit = stringResource(R.string.unit_dbm),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        val name = device.name ?: stringResource(R.string.blescan_unnamed)
        val tail = stringResource(R.string.blescan_address_tail, macTail(device.address))
        Text(
            listOfNotNull(name, tail, recognized?.takeIf { it != name }).joinToString(" · "),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
    }
}

/** 最近 60 秒的信号曲线；纵轴两端的刻度写在图上，横轴两端写在图下面。 */
@Composable
private fun HistoryCard(detail: BleDetail) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val points = detail.history
    val buffer = remember { TimeSeriesBuffer(capacity = HISTORY_CAPACITY) }
    LaunchedEffect(points) {
        buffer.replaceAll(points.size, { points[it].timeMillis }, { _, i -> points[i].value })
    }
    val span = detail.span
    ControlCard {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.blescan_chart_description),
            windowMillis = BLE_HISTORY_WINDOW_MILLIS,
            range = ChartRange.Fixed(span.lo, span.hi),
            yLabels = { signed(it.roundToInt()) },
            emptyText = null,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.blescan_chart_ago), style = typography.numericAxis, color = colors.inkSecondary)
            Text(stringResource(R.string.blescan_chart_now), style = typography.numericAxis, color = colors.inkSecondary)
        }
    }
}

/** 曲线缓冲容量：60 秒每秒最多一个点，加上断点的余量。 */
private const val HISTORY_CAPACITY = 128

/** 四格广播参数：发射功率、广播间隔；最近一次收到、出现了多久。 */
@Composable
private fun FactTiles(detail: BleDetail) {
    val device = detail.device
    ReadingCardRow {
        ReadingTile(stringResource(R.string.blescan_fact_tx_power), device.txPowerDbm?.let(::signed), stringResource(R.string.unit_dbm))
        ReadingTile(
            stringResource(R.string.blescan_fact_interval),
            device.intervalMillis?.let { stringResource(R.string.blescan_interval, it) },
            stringResource(R.string.blescan_unit_ms),
        )
    }
    ReadingCardRow {
        ReadingTile(
            stringResource(R.string.blescan_fact_last),
            value = null,
            unit = null,
            sentence = if (detail.silentSeconds == 0) {
                stringResource(R.string.blescan_just_now)
            } else {
                stringResource(R.string.blescan_seconds_ago, detail.silentSeconds)
            },
        )
        ReadingTile(stringResource(R.string.blescan_fact_seen), elapsedText(detail.seenSeconds), null)
    }
}

/** 认出来的一项：标题（可带标签），下面几行等宽小字。[divider] 为真时上边一条分隔线（卡片里的第一项不画）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ItemBlock(title: String, tag: String?, lines: List<String>, divider: Boolean = true) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val dividerColor = colors.background
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind { if (divider) drawRect(dividerColor, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .padding(top = if (divider) 10.dp else 0.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = typography.segment, color = colors.ink)
            if (tag != null) Tag(tag, compact = true)
        }
        // 十六进制、UUID 这类长串用会换行的 Text（同一个等宽数字样式）：NumericText 是单行裁切，窄屏或大字号下后半段会看不到
        lines.forEach { Text(it, style = typography.numericCaption, color = colors.inkSecondary) }
    }
}

// ── 共用 ──

/** 白卡片：圆角 28、内边距 16、块间距 10（和设计稿一致）。 */
@Composable
internal fun WhiteCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.tile)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

// ── 预览 ──

private const val SEC = 1_000_000_000L

private fun previewDevice(
    i: Int,
    name: String?,
    rssi: Int,
    connectable: Boolean = true,
    ad: BleAdData? = null,
): BleDevice = BleDevice(
    address = "00:11:22:33:%02X:%02X".format(0x3A + i * 17, 0x9F - i * 13),
    name = name,
    rssiDbm = rssi.toFloat(),
    connectable = connectable,
    lastSeenNanos = 120 * SEC,
    firstSeenNanos = (60 + i * 7) * SEC,
    lastRssiDbm = rssi - 2,
    advertCount = 300 - i * 20,
    intervalMillis = 100 + i * 50,
    txPowerDbm = ad?.txPowerDbm,
    advertising = ad,
)

/** 按广播里的字节拆出来，和真的收到一样。 */
private fun packet(hex: String): BleAdData =
    parseBleAdvertising(hex.split(' ').map { it.toInt(16).toByte() }.toByteArray()) ?: BleAdData()

private val appleAd = packet("08 FF 4C 00 10 05 01 18 2C")

private val beaconAd = packet("02 01 06 1A FF 4C 00 02 15 E2 C5 6D B5 DF FB 48 D2 B0 60 D0 F5 A7 10 96 E0 00 01 00 2A C5")

private val sensorAd = packet("02 01 06 05 03 1A 18 0F 18 08 16 95 FE 50 20 5B 05 01 03 19 00 03 0D 09 E6 B8 A9 E6 B9 BF E5 BA A6 E8 AE A1")

/** 只认得出是哪家的：有厂商数据，格式对不上。 */
private val unknownAd = packet("02 01 06 03 03 5A FD 0E FF 75 00 42 09 81 02 14 15 03 21 01 09 EF 02 0A 04 05 12 06 00 14 00")

/** 只发了三个字节：没有名称，也认不出是什么。 */
private val bareAd = packet("02 01 1A")

/** 一路广播音频：广播名、广播编号、公开广播公告（标准音质、不加密、节目和语言）。 */
private val auracastAd = packet(
    "02 01 06 06 16 52 18 56 34 12 14 16 56 18 02 0F 09 03 42 6F 61 72 64 69 6E 67 04 04 65 6E 67 08 30 47 61 74 65 20 31 32",
)

/** AirPods Pro：左右耳各 90%，右耳在充电，盒子电量不知道。 */
private val airPodsAd = packet("1E FF 4C 00 07 19 01 0E 20 2B 99 2F" + " 00".repeat(19))

private val previewDevices = listOf(
    previewDevice(0, "耳机（左）", -48, ad = appleAd),
    previewDevice(1, "手环", -55),
    previewDevice(2, "温湿度计", -61, ad = sensorAd),
    previewDevice(3, null, -66, connectable = false, ad = beaconAd),
    previewDevice(4, "电视", -70),
    previewDevice(5, null, -74, connectable = false, ad = appleAd),
    previewDevice(6, "一个名字很长很长的蓝牙键盘", -77),
    previewDevice(7, null, -83, connectable = false, ad = bareAd),
    previewDevice(8, "AirPods Pro", -58, ad = airPodsAd),
    previewDevice(9, null, -69, ad = unknownAd),
    previewDevice(10, null, -72, connectable = false, ad = auracastAd).copy(extended = true, periodicIntervalMillis = 100),
)

private fun previewTracker(devices: List<BleDevice> = previewDevices): BleScanTracker = BleScanTracker().apply {
    for (t in 60..120) {
        val wave = devices.map { d ->
            d.copy(
                rssiDbm = d.rssiDbm + 3f * kotlin.math.sin(t * 0.3f),
                lastSeenNanos = t * SEC,
                firstSeenNanos = minOf(d.firstSeenNanos, t * SEC),
            )
        }
        onSnapshot(BleScanSnapshot(BleScanState.SCANNING, wave, t * SEC, extendedScan = true))
    }
}

private val granted = PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.Granted)

@Composable
private fun BlePreview(state: BleScanUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        BleScanScreen(state, permission, BleScanActions(), pair = BtClassicUiState(present = true))
    }
}

@Preview(name = "蓝牙扫描 · 列表", widthDp = 390, heightDp = 1500)
@Composable
private fun BleListPreview() = BlePreview(previewTracker().state(true, BleControls(), naturalOrder()))

@Preview(name = "蓝牙扫描 · 详情（iBeacon）", widthDp = 390, heightDp = 1300)
@Composable
private fun BleDetailPreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[3].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 详情（服务）", widthDp = 390, heightDp = 1300)
@Composable
private fun BleServicePreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[2].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 详情（AirPods）", widthDp = 390, heightDp = 1500)
@Composable
private fun BleAirPodsPreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[8].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 详情（没认出来）", widthDp = 390, heightDp = 1300)
@Composable
private fun BleUnknownPreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[9].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 详情（只发了三个字节）", widthDp = 390, heightDp = 1300)
@Composable
private fun BleBarePreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[7].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 未识别展开", widthDp = 390, heightDp = 1500)
@Composable
private fun BleUnknownShownPreview() = BlePreview(
    previewTracker(previewDevices.take(4) + List(4) { previewDevice(5 + it, null, -80 - it * 3, ad = bareAd) })
        .state(true, BleControls(showUnknown = true), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 详情（广播音频）", widthDp = 390, heightDp = 1500)
@Composable
private fun BleAuracastPreview() = BlePreview(
    previewTracker().state(true, BleControls(selected = previewDevices[10].address), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 广播音频（附近没有）", widthDp = 390, heightDp = 1200)
@Composable
private fun BleNoBroadcastPreview() = BlePreview(
    previewTracker(previewDevices.filter { it.advertising !== auracastAd })
        .state(true, BleControls(filter = BleFilter(group = BleKindGroup.BROADCAST_AUDIO)), naturalOrder()),
)

@Preview(name = "蓝牙扫描 · 已停止、筛选", widthDp = 390, heightDp = 1200)
@Composable
private fun BleStoppedPreview() = BlePreview(
    previewTracker().state(true, BleControls(running = false, filter = BleFilter(minRssiDbm = -70)), naturalOrder()),
)

@Composable
private fun SimPreview(sim: SimUiState, editor: Int? = null) = ToolboxTheme(reducedMotion = true) {
    BleScanScreen(
        previewTracker().state(true, BleControls(), naturalOrder()),
        granted,
        BleScanActions(),
        tab = BleTab.SIMULATE,
        pair = BtClassicUiState(present = true),
        sim = sim,
        initialEditor = editor,
    )
}

private val previewBeats = listOf(68, 69, 71, 70, 72, 75, 79, 82, 80, 77, 76, 78, 81, 84, 83, 79, 75, 73, 72, 72).map { it.toFloat() }

private val customSim = SimUiState(config = SimConfig(kind = SimKind.CUSTOM))

@Preview(name = "蓝牙扫描 · 模拟心率", widthDp = 390, heightDp = 844)
@Composable
private fun BleSimHeartPreview() = SimPreview(SimUiState(phase = SimPhase.ON, stats = HostStats(devices = 1, reads = 12), trace = previewBeats))

@Preview(name = "蓝牙扫描 · 模拟温湿度，没开始", widthDp = 390, heightDp = 844)
@Composable
private fun BleSimClimatePreview() = SimPreview(SimUiState(config = SimConfig(kind = SimKind.CLIMATE)))

@Preview(name = "蓝牙扫描 · 模拟自定义", widthDp = 390, heightDp = 1000)
@Composable
private fun BleSimCustomPreview() = SimPreview(customSim.copy(config = customSim.config.copy(copied = CopiedAdvert("温湿度计", sensorAd))))

@Preview(name = "蓝牙扫描 · 编辑特征", widthDp = 390, heightDp = 844)
@Composable
private fun BleSimEditorPreview() = SimPreview(customSim, editor = 0)

@Composable
private fun MorePreview(packets: Boolean) = ToolboxTheme(reducedMotion = true) {
    val raw = List(4) { i -> BleBytes(byteArrayOf(2, 1, 6, 3, 3, 0x1A, (0x18 + i / 2).toByte())) }
    BleScanScreen(
        previewTracker().state(true, BleControls(selected = previewDevices[2].address), naturalOrder()),
        granted,
        BleScanActions(),
        packets = { List(12) { i -> BlePacket(i * 103_000_000L, -58 - i % 3, raw[i / 4]) } },
        initialMore = true,
        initialPackets = packets,
    )
}

@Preview(name = "蓝牙扫描 · 更多", widthDp = 390, heightDp = 844)
@Composable
private fun BleMorePreview() = MorePreview(packets = false)

@Preview(name = "蓝牙扫描 · 收包记录", widthDp = 390, heightDp = 844)
@Composable
private fun BlePacketsPreview() = MorePreview(packets = true)

@Preview(name = "蓝牙扫描 · 筛选卡片", widthDp = 390, heightDp = 844)
@Composable
private fun BleFilterSheetPreview() = ToolboxTheme(reducedMotion = true) {
    FilterSheet(visible = true, state = BleScanUiState(filter = BleFilter(minRssiDbm = -80)), actions = BleScanActions(), onDismiss = {})
}

@Preview(name = "蓝牙扫描 · 刚开始，还没有结果", widthDp = 390, heightDp = 1000)
@Composable
private fun BleStartingPreview() = BlePreview(BleScanUiState())

@Preview(name = "蓝牙扫描 · 系统没能开始扫描", widthDp = 390, heightDp = 1000)
@Composable
private fun BleFailedPreview() = BlePreview(BleScanUiState(scan = BleScanState.FAILED, failureCode = 2))

@Preview(name = "蓝牙扫描 · 蓝牙关着", widthDp = 390, heightDp = 844)
@Composable
private fun BleOffPreview() = BlePreview(BleScanUiState(scan = BleScanState.BLUETOOTH_OFF))

@Preview(name = "蓝牙扫描 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun BlePromptPreview() = BlePreview(BleScanUiState(), PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.NotRequested))

@Preview(name = "蓝牙扫描 · 本机没有蓝牙", widthDp = 390, heightDp = 844)
@Composable
private fun BleAbsentPreview() = BlePreview(BleScanUiState(present = false))

@Preview(name = "蓝牙扫描 · 窄屏大字", widthDp = 360, heightDp = 2000, fontScale = 1.5f)
@Composable
private fun BleLargeFontPreview() = BlePreview(previewTracker().state(true, BleControls(), naturalOrder()))
