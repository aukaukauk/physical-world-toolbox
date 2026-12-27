package dev.toolbox.feature.btclassic

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.bleperipheral.bluetoothAdapter
import dev.toolbox.core.bleperipheral.openBluetoothSettings
import dev.toolbox.core.bleperipheral.peripheralPermissionReady
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.nearbyDevicesNeedLocation
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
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

/**
 * 经典蓝牙的入口（导航图直接调用，签名固定）。
 *
 * 两道权限：「附近设备」用来做发现，是进这一页的前提；连接权限只用来读已配对的设备和它们的服务，没有也能扫描，
 * 底部另有一个按钮去申请（Android 11 及以下没有这项运行时权限，直接算有）。扫描进行中保持亮屏。
 */
@Composable
fun BtClassicRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { c ->
        val app = context.applicationContext
        val present = c.hardware.has(Hardware.BLUETOOTH_CLASSIC) && bluetoothAdapter(app) != null
        BtClassicViewModel(if (present) SystemBtClassicLink(app) { bluetoothAdapter(app) } else null)
    }
    // 页面展开完才收集，系统广播也就那时才开始接收
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.NEARBY_DEVICES)
    val connectGate = rememberPermissionGate(AppPermission.BLUETOOTH_CONNECT)
    val scanReady = gate.state.isReady
    val connectReady = peripheralPermissionReady(connectGate.state)
    LaunchedEffect(scanReady, connectReady) { vm.setPermissions(scan = scanReady, connect = connectReady) }
    KeepScreenOn(state.running)
    // 详情模式下返回键先回到列表
    BackHandler(enabled = state.detail != null) { vm.select(null) }
    BtClassicScreen(
        state = state,
        permission = gate.state,
        actions = BtClassicActions(
            onBack = { if (state.detail != null) vm.select(null) else nav.back() },
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onToggle = vm::toggle,
            onSelect = vm::select,
            onConnectPermission = connectGate::performNextAction,
            onFetchServices = vm::fetchServices,
        ),
    )
}

/** 页面上的操作。 */
class BtClassicActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onToggle: () -> Unit = {},
    /** 点一行进这台设备的详情（完整地址）。 */
    val onSelect: (String) -> Unit = {},
    /** 申请连接权限，用来读已配对的设备。 */
    val onConnectPermission: () -> Unit = {},
    /** 向开着详情的那台设备查服务。 */
    val onFetchServices: () -> Unit = {},
)

/**
 * 经典蓝牙页面（无状态）。
 *
 * 列表模式：主读数区只有附近的台数；下面一排小读数卡（已配对、最强、轮次）和设备表，点一行进详情。没有设备时设备表不显示。
 * 详情模式：主读数区是这台设备最近一次的信号和它是谁；下面是种类、类型、配对、设备类别四格，服务类一张卡，
 * 查到的服务一张卡（没有的不画）。顶栏返回和系统返回键先回到列表。
 * 没有权限、蓝牙关着、本机不支持、系统没能开始扫描时主读数区就地换成一句原因。设备的完整地址不上屏，只显示末两段。
 * 页面上不放状态角标和说明条：扫描开没开看底部按钮，用法和限制在说明卡里。
 */
@Composable
fun BtClassicScreen(
    state: BtClassicUiState,
    permission: PermissionUiState,
    actions: BtClassicActions,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val kind = bodyKind(state, permission)
    ToolScaffold(
        title = stringResource(R.string.tool_bt_classic),
        onBack = actions.onBack,
        backContentDescription = stringResource(if (kind == BodyKind.DETAIL) R.string.btclassic_back_to_list else R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.btclassic_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (state.present) ({ BottomActions(state, kind, actions) }) else null,
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.btclassic_info_title),
                closeContentDescription = stringResource(R.string.btclassic_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.btclassic_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.btclassic_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.btclassic_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.btclassic_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.btclassic_note_usage)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.btclassic_note_limit)),
                ),
            )
        },
    ) {
        if (!state.present) {
            MessagePanel(stringResource(R.string.btclassic_absent_text))
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        // 详情退出的过渡期间 state.detail 已经是 null，退出的那一份画最后一次的详情
        val shownDetail = rememberLastNonNull(state.detail)
        AnimatedContent(
            targetState = kind,
            transitionSpec = { motion.contentSwap() },
            label = "btclassic-body",
        ) { shown ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (shown) {
                    BodyKind.PERMISSION -> PermissionPrompt(
                        state = permission,
                        rationale = stringResource(
                            if (nearbyDevicesNeedLocation(Build.VERSION.SDK_INT)) {
                                R.string.btclassic_rationale_location
                            } else {
                                R.string.btclassic_rationale
                            },
                        ),
                        onAction = actions.onPermissionAction,
                        containerColor = category.container,
                    )
                    BodyKind.BLUETOOTH_OFF -> MessagePanel(stringResource(R.string.btclassic_off_text))
                    BodyKind.DETAIL -> shownDetail?.let { DetailContent(it) }
                    BodyKind.LIST -> ListContent(state, actions.onSelect)
                }
            }
        }
    }
}

/** 正文是哪一种：同一种之间（新发现的设备、新读数）不做过渡，换了种类才淡入淡出。 */
private enum class BodyKind { PERMISSION, BLUETOOTH_OFF, DETAIL, LIST }

private fun bodyKind(state: BtClassicUiState, permission: PermissionUiState): BodyKind = when {
    !permission.isReady -> BodyKind.PERMISSION
    !state.bluetoothOn -> BodyKind.BLUETOOTH_OFF
    state.detail != null -> BodyKind.DETAIL
    else -> BodyKind.LIST
}

/** 本机不支持、蓝牙关着、没能开始时代替主读数区：只有一句原因。 */
@Composable
private fun MessagePanel(text: String) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

// ── 底部操作 ──

/**
 * 主按钮「开始扫描 ↔ 停止扫描」，蓝牙关着时换成「打开蓝牙设置」。
 * 次按钮：没有连接权限时是「显示已配对」（去申请）；有权限、开着详情时是「查询服务」；其余时候没有。
 */
@Composable
private fun BottomActions(state: BtClassicUiState, kind: BodyKind, actions: BtClassicActions) {
    val category = Category.WIRELESS.color
    val browsing = kind == BodyKind.LIST || kind == BodyKind.DETAIL
    ToolActionRow(
        primary = {
            if (kind == BodyKind.BLUETOOTH_OFF) {
                PrimaryActionButton(
                    text = stringResource(R.string.btclassic_open_settings),
                    onClick = actions.onBluetoothSettings,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                PrimaryActionButton(
                    text = stringResource(if (state.running) R.string.btclassic_stop else R.string.btclassic_start),
                    onClick = actions.onToggle,
                    modifier = Modifier.fillMaxWidth(),
                    active = !state.running,
                    activeContainerColor = category.container,
                    activeContentColor = ToolboxTheme.colors.ink,
                    enabled = browsing,
                )
            }
        },
        secondary = when {
            browsing && !state.connect ->
                ({ SecondaryActionButton(stringResource(R.string.btclassic_bonded_entry), onClick = actions.onConnectPermission) })
            kind == BodyKind.DETAIL ->
                ({ SecondaryActionButton(stringResource(R.string.btclassic_fetch_services), onClick = actions.onFetchServices) })
            else -> null
        },
    )
}

// ── 列表模式 ──

@Composable
private fun ListContent(state: BtClassicUiState, onSelect: (String) -> Unit) {
    // 系统没能开始扫描时主读数区就地换成原因；只按「失败没失败」切换，台数变化不触发过渡
    PanelSwap(target = state, key = { it.failed }, label = "btclassic-panel") { shown ->
        if (shown.failed) MessagePanel(stringResource(R.string.btclassic_failed_text)) else CountPanel(shown)
    }
    SummaryCards(state)
    // 没有设备时设备表整张不显示，也不放占位的话
    if (state.rows.isNotEmpty()) DeviceCard(state.rows, onSelect)
}

/** 主读数区：只有附近的台数。 */
@Composable
private fun CountPanel(state: BtClassicUiState) {
    val category = Category.WIRELESS.color
    InstrumentPanel(containerColor = category.container) {
        val count = if (state.counted) state.nearby.toString() else stringResource(R.string.value_missing)
        val description = stringResource(R.string.btclassic_count_description, count)
        HeroReading(
            value = count,
            unit = stringResource(R.string.btclassic_unit_devices),
            style = ToolboxTheme.typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
    }
}

/** 台数下面的一排：已配对的台数（要连接权限）、最强信号、现在是第几轮。 */
@Composable
private fun SummaryCards(state: BtClassicUiState) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.btclassic_card_bonded),
            value = state.bonded?.let { stringResource(R.string.btclassic_devices_value, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.btclassic_card_strongest),
            value = state.strongestDbm?.takeIf { state.counted }?.let { stringResource(R.string.btclassic_dbm, btSigned(it)) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.btclassic_card_round),
            value = if (state.round > 0) state.round.toString() else missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 设备表：没有标题（读屏念卡片名），点一行进详情。行的增删、重排滑动。 */
@Composable
private fun DeviceCard(rows: List<BtRow>, onSelect: (String) -> Unit) {
    val rowMotion = rememberRowMotion()
    WhiteCard(description = stringResource(R.string.btclassic_list_description)) {
        LookaheadScope {
            val lookahead = this.takeIf { rowMotion }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.forEachIndexed { index, row ->
                    // 键是完整地址：重新排序时行跟着设备走
                    key(row.key) {
                        MotionRow(lookahead) { DeviceRow(row, divider = index > 0) { onSelect(row.key) } }
                    }
                }
            }
        }
    }
}

/**
 * 一行：名称、副行（地址尾 · 种类 · 已配对）、右边信号；不在附近（只是已配对）的信号是「—」。
 *
 * @param divider 上边画不画分隔线；卡片里的第一行不画。
 */
@Composable
private fun DeviceRow(row: BtRow, divider: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = row.name ?: stringResource(R.string.btclassic_unnamed)
    val tail = stringResource(R.string.btclassic_address_tail, row.tail)
    val kind = row.kind?.let { stringResource(kindRes(it)) }
    val bonded = stringResource(R.string.btclassic_bond_bonded).takeIf { row.bonded }
    // 圆点跟前一段走，折行时下一行不以「·」开头
    val caption = listOfNotNull(tail, kind, bonded).joinToString("\u00A0· ")
    val rssi = row.rssiDbm?.let(::btSigned)
    val description = if (rssi != null) {
        stringResource(R.string.btclassic_row_description, name, caption, rssi)
    } else {
        stringResource(R.string.btclassic_row_description_away, name, caption)
    }
    val dividerColor = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { if (divider) drawRect(dividerColor, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.btclassic_row_action), onClick = onClick)
            .semantics { contentDescription = description }
            .padding(top = if (divider) 8.dp else 0.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {},
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                name,
                style = typography.bodyStrong,
                color = if (row.name == null) colors.inkSecondary else colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(caption, style = typography.label, color = colors.inkSecondary)
        }
        NumericText(
            rssi ?: stringResource(R.string.value_missing),
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            autoShrink = false,
            modifier = Modifier
                .widthIn(min = 44.dp)
                .clearAndSetSemantics {},
        )
    }
}

// ── 详情模式 ──

@Composable
private fun DetailContent(detail: BtDetail) {
    DetailPanel(detail)
    FactCards(detail)
    // 服务类、查到的服务各一张卡；没有的那一张不画，查的时候也不放等待的话
    if (detail.serviceClasses.isNotEmpty()) ServiceClassCard(detail.serviceClasses)
    if (detail.services.isNotEmpty()) ServiceCard(detail.services)
}

/** 主读数区：这台设备最近一次的信号，下面一行是它是谁（名称、地址尾）。从没在发现里见到过的读数是「—」。 */
@Composable
private fun DetailPanel(detail: BtDetail) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val value = detail.rssiDbm?.let(::btSigned) ?: stringResource(R.string.value_missing)
        val description = stringResource(R.string.btclassic_detail_description, value)
        HeroReading(
            value = value,
            unit = stringResource(R.string.unit_dbm),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        val name = detail.name ?: stringResource(R.string.btclassic_unnamed)
        val tail = stringResource(R.string.btclassic_address_tail, detail.tail)
        Text("$name\u00A0· $tail", style = typography.bodyStrong, color = category.onContainerSecondary)
    }
}

/** 四格：种类、类型，配对、设备类别。读不到的写「—」（没有连接权限时类型和配对读不到），「—」走数字字体才和别处一样长。 */
@Composable
private fun FactCards(detail: BtDetail) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.btclassic_fact_kind),
            value = detail.kind?.let { stringResource(kindRes(it)) } ?: missing,
            size = ReadingCardSize.Small,
            numeric = detail.kind == null,
        )
        ReadingCard(
            label = stringResource(R.string.btclassic_fact_type),
            value = detail.type?.let { stringResource(typeRes(it)) } ?: missing,
            size = ReadingCardSize.Small,
            numeric = detail.type == null,
        )
    }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.btclassic_fact_bond),
            value = detail.bond?.let { stringResource(bondRes(it)) } ?: missing,
            size = ReadingCardSize.Small,
            numeric = detail.bond == null,
        )
        ReadingCard(
            label = stringResource(R.string.btclassic_fact_cod),
            value = detail.cod ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 设备类别里置位的服务类，一个一个标签排开。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServiceClassCard(classes: List<BtServiceClass>) {
    WhiteCard(description = stringResource(R.string.btclassic_classes_description)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            classes.forEach { Tag(stringResource(serviceClassRes(it))) }
        }
    }
}

/** 查到的服务：认得出的写名称，下面是编号；认不出的只有编号或整个 UUID。 */
@Composable
private fun ServiceCard(services: List<BtService>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val dividerColor = colors.background
    WhiteCard(description = stringResource(R.string.btclassic_services_description)) {
        services.forEachIndexed { index, service ->
            val divider = index > 0
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind { if (divider) drawRect(dividerColor, Offset.Zero, Size(size.width, 2.dp.toPx())) }
                    .padding(top = if (divider) 10.dp else 0.dp)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                service.profile?.let { Text(stringResource(profileRes(it)), style = typography.bodyStrong, color = colors.ink) }
                // 完整 UUID 很长，用会换行的 Text（同一个等宽数字样式）：NumericText 是单行裁切
                Text(service.code, style = typography.numericCaption, color = colors.inkSecondary)
            }
        }
    }
}

// ── 共用 ──

/** 白卡片：内边距 16、块间距 10。没有标题，[description] 是读屏念的卡片名。 */
@Composable
private fun WhiteCard(description: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = description }
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.card)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) { content() }
}

@StringRes
private fun typeRes(type: BtType): Int = when (type) {
    BtType.CLASSIC -> R.string.btclassic_type_classic
    BtType.DUAL -> R.string.btclassic_type_dual
    BtType.LE -> R.string.btclassic_type_le
}

@StringRes
private fun bondRes(bond: BtBond): Int = when (bond) {
    BtBond.NONE -> R.string.btclassic_bond_none
    BtBond.BONDING -> R.string.btclassic_bond_bonding
    BtBond.BONDED -> R.string.btclassic_bond_bonded
}

@StringRes
private fun serviceClassRes(service: BtServiceClass): Int = when (service) {
    BtServiceClass.LIMITED_DISCOVERABLE -> R.string.btclassic_class_limited
    BtServiceClass.LE_AUDIO -> R.string.btclassic_class_le_audio
    BtServiceClass.POSITIONING -> R.string.btclassic_class_positioning
    BtServiceClass.NETWORKING -> R.string.btclassic_class_networking
    BtServiceClass.RENDERING -> R.string.btclassic_class_rendering
    BtServiceClass.CAPTURING -> R.string.btclassic_class_capturing
    BtServiceClass.OBJECT_TRANSFER -> R.string.btclassic_class_object_transfer
    BtServiceClass.AUDIO -> R.string.btclassic_class_audio
    BtServiceClass.TELEPHONY -> R.string.btclassic_class_telephony
    BtServiceClass.INFORMATION -> R.string.btclassic_class_information
}

@StringRes
private fun kindRes(kind: BtKind): Int = when (kind) {
    BtKind.COMPUTER -> R.string.btclassic_kind_computer
    BtKind.LAPTOP -> R.string.btclassic_kind_laptop
    BtKind.TABLET -> R.string.btclassic_kind_tablet
    BtKind.HANDHELD -> R.string.btclassic_kind_handheld
    BtKind.WEARABLE_COMPUTER -> R.string.btclassic_kind_wearable_computer
    BtKind.PHONE -> R.string.btclassic_kind_phone
    BtKind.CORDLESS_PHONE -> R.string.btclassic_kind_cordless_phone
    BtKind.MODEM -> R.string.btclassic_kind_modem
    BtKind.NETWORK -> R.string.btclassic_kind_network
    BtKind.HEADSET -> R.string.btclassic_kind_headset
    BtKind.HANDSFREE -> R.string.btclassic_kind_handsfree
    BtKind.MICROPHONE -> R.string.btclassic_kind_microphone
    BtKind.SPEAKER -> R.string.btclassic_kind_speaker
    BtKind.PORTABLE_AUDIO -> R.string.btclassic_kind_portable_audio
    BtKind.CAR_AUDIO -> R.string.btclassic_kind_car_audio
    BtKind.SET_TOP_BOX -> R.string.btclassic_kind_set_top_box
    BtKind.HIFI -> R.string.btclassic_kind_hifi
    BtKind.VIDEO_RECORDER -> R.string.btclassic_kind_video_recorder
    BtKind.VIDEO_CAMERA -> R.string.btclassic_kind_video_camera
    BtKind.MONITOR -> R.string.btclassic_kind_monitor
    BtKind.TV -> R.string.btclassic_kind_tv
    BtKind.VIDEO_CONFERENCE -> R.string.btclassic_kind_video_conference
    BtKind.GAME_AUDIO -> R.string.btclassic_kind_game_audio
    BtKind.AUDIO_VIDEO -> R.string.btclassic_kind_audio_video
    BtKind.KEYBOARD -> R.string.btclassic_kind_keyboard
    BtKind.MOUSE -> R.string.btclassic_kind_mouse
    BtKind.KEYBOARD_MOUSE -> R.string.btclassic_kind_keyboard_mouse
    BtKind.JOYSTICK -> R.string.btclassic_kind_joystick
    BtKind.GAMEPAD -> R.string.btclassic_kind_gamepad
    BtKind.REMOTE -> R.string.btclassic_kind_remote
    BtKind.SENSOR -> R.string.btclassic_kind_sensor
    BtKind.DRAWING_TABLET -> R.string.btclassic_kind_drawing_tablet
    BtKind.CARD_READER -> R.string.btclassic_kind_card_reader
    BtKind.PEN -> R.string.btclassic_kind_pen
    BtKind.HANDHELD_SCANNER -> R.string.btclassic_kind_handheld_scanner
    BtKind.GESTURE -> R.string.btclassic_kind_gesture
    BtKind.PERIPHERAL -> R.string.btclassic_kind_peripheral
    BtKind.PRINTER -> R.string.btclassic_kind_printer
    BtKind.SCANNER -> R.string.btclassic_kind_scanner
    BtKind.CAMERA -> R.string.btclassic_kind_camera
    BtKind.DISPLAY -> R.string.btclassic_kind_display
    BtKind.IMAGING -> R.string.btclassic_kind_imaging
    BtKind.WATCH -> R.string.btclassic_kind_watch
    BtKind.PAGER -> R.string.btclassic_kind_pager
    BtKind.JACKET -> R.string.btclassic_kind_jacket
    BtKind.HELMET -> R.string.btclassic_kind_helmet
    BtKind.GLASSES -> R.string.btclassic_kind_glasses
    BtKind.WEARABLE -> R.string.btclassic_kind_wearable
    BtKind.ROBOT -> R.string.btclassic_kind_robot
    BtKind.TOY_VEHICLE -> R.string.btclassic_kind_toy_vehicle
    BtKind.DOLL -> R.string.btclassic_kind_doll
    BtKind.GAME -> R.string.btclassic_kind_game
    BtKind.TOY -> R.string.btclassic_kind_toy
    BtKind.BLOOD_PRESSURE -> R.string.btclassic_kind_blood_pressure
    BtKind.THERMOMETER -> R.string.btclassic_kind_thermometer
    BtKind.SCALE -> R.string.btclassic_kind_scale
    BtKind.GLUCOSE -> R.string.btclassic_kind_glucose
    BtKind.OXIMETER -> R.string.btclassic_kind_oximeter
    BtKind.HEART_RATE -> R.string.btclassic_kind_heart_rate
    BtKind.STEP_COUNTER -> R.string.btclassic_kind_step_counter
    BtKind.HEALTH -> R.string.btclassic_kind_health
}

@StringRes
private fun profileRes(profile: BtProfile): Int = when (profile) {
    BtProfile.SERIAL_PORT -> R.string.btclassic_profile_serial_port
    BtProfile.DIALUP -> R.string.btclassic_profile_dialup
    BtProfile.OBJECT_PUSH -> R.string.btclassic_profile_object_push
    BtProfile.FILE_TRANSFER -> R.string.btclassic_profile_file_transfer
    BtProfile.HEADSET, BtProfile.HEADSET_HS -> R.string.btclassic_profile_headset
    BtProfile.HEADSET_GATEWAY -> R.string.btclassic_profile_headset_gateway
    BtProfile.AUDIO_SOURCE -> R.string.btclassic_profile_audio_source
    BtProfile.AUDIO_SINK -> R.string.btclassic_profile_audio_sink
    BtProfile.ADVANCED_AUDIO -> R.string.btclassic_profile_advanced_audio
    BtProfile.REMOTE_TARGET -> R.string.btclassic_profile_remote_target
    BtProfile.REMOTE_CONTROL -> R.string.btclassic_profile_remote_control
    BtProfile.REMOTE_CONTROLLER -> R.string.btclassic_profile_remote_controller
    BtProfile.PAN_USER -> R.string.btclassic_profile_pan_user
    BtProfile.PAN_ACCESS_POINT -> R.string.btclassic_profile_pan_access_point
    BtProfile.PAN_GROUP -> R.string.btclassic_profile_pan_group
    BtProfile.IMAGING -> R.string.btclassic_profile_imaging
    BtProfile.HANDSFREE -> R.string.btclassic_profile_handsfree
    BtProfile.HANDSFREE_GATEWAY -> R.string.btclassic_profile_handsfree_gateway
    BtProfile.PRINTING -> R.string.btclassic_profile_printing
    BtProfile.HID -> R.string.btclassic_profile_hid
    BtProfile.SIM_ACCESS -> R.string.btclassic_profile_sim_access
    BtProfile.PHONEBOOK_CLIENT -> R.string.btclassic_profile_phonebook_client
    BtProfile.PHONEBOOK_SERVER -> R.string.btclassic_profile_phonebook_server
    BtProfile.PHONEBOOK -> R.string.btclassic_profile_phonebook
    BtProfile.MESSAGE_SERVER -> R.string.btclassic_profile_message_server
    BtProfile.MESSAGE_NOTIFICATION -> R.string.btclassic_profile_message_notification
    BtProfile.MESSAGE -> R.string.btclassic_profile_message
    BtProfile.GNSS, BtProfile.GNSS_SERVER -> R.string.btclassic_profile_gnss
    BtProfile.DEVICE_ID -> R.string.btclassic_profile_device_id
    BtProfile.GENERIC_NETWORKING -> R.string.btclassic_profile_generic_networking
    BtProfile.GENERIC_FILE_TRANSFER -> R.string.btclassic_profile_generic_file_transfer
    BtProfile.GENERIC_AUDIO -> R.string.btclassic_profile_generic_audio
    BtProfile.GENERIC_TELEPHONY -> R.string.btclassic_profile_generic_telephony
    BtProfile.VIDEO_SOURCE, BtProfile.VIDEO_SINK, BtProfile.VIDEO_DISTRIBUTION -> R.string.btclassic_profile_video
    BtProfile.HEALTH, BtProfile.HEALTH_SOURCE, BtProfile.HEALTH_SINK -> R.string.btclassic_profile_health
    BtProfile.GENERIC_ACCESS -> R.string.btclassic_profile_generic_access
    BtProfile.GENERIC_ATTRIBUTE -> R.string.btclassic_profile_generic_attribute
}

// ── 预览 ──

private val grantedPreview = PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.Granted)

private val previewDevices: BtDevices = emptyMap<String, BtDevice>()
    .seen(BtSighting("00:11:22:33:3A:9F", "客厅音箱", cod = 0x240414, rssiDbm = -52, type = BtType.CLASSIC, bond = BtBond.BONDED), round = 3)
    .seen(BtSighting("00:11:22:33:C0:41", "车载蓝牙", cod = 0x200408, rssiDbm = -67, type = BtType.CLASSIC, bond = BtBond.NONE), round = 3)
    .seen(BtSighting("00:11:22:33:5E:07", "书房的电脑", cod = 0x2A010C, rssiDbm = -74, type = BtType.DUAL, bond = BtBond.NONE), round = 2)
    .seen(BtSighting("00:11:22:33:20:B2", null, cod = 0x002540, rssiDbm = -88, type = BtType.CLASSIC, bond = BtBond.NONE), round = 3)
    .withBonded(
        listOf(
            BtSighting(
                "00:11:22:33:3A:9F", "客厅音箱", cod = 0x240414, type = BtType.CLASSIC,
                uuids = listOf(
                    "0000110b-0000-1000-8000-00805f9b34fb",
                    "0000110e-0000-1000-8000-00805f9b34fb",
                    "0000111e-0000-1000-8000-00805f9b34fb",
                    "8ce255c0-200a-11e0-ac64-0800200c9a66",
                ),
            ),
            BtSighting("00:11:22:33:77:E3", "降噪耳机", cod = 0x240404, type = BtType.DUAL),
            BtSighting("00:11:22:33:12:6C", "旧手机", cod = 0x5A020C, type = BtType.DUAL),
        ),
    )

private val previewSession = BtSession(running = true, round = 3, roundsDone = 2, devices = previewDevices, connect = true)

@Composable
private fun BtClassicPreview(state: BtClassicUiState, permission: PermissionUiState = grantedPreview) {
    ToolboxTheme(reducedMotion = true) {
        BtClassicScreen(state, permission, BtClassicActions())
    }
}

@Preview(name = "经典蓝牙 · 列表", widthDp = 390, heightDp = 1100)
@Composable
private fun BtClassicListPreview() = BtClassicPreview(previewSession.toUi())

@Preview(name = "经典蓝牙 · 刚开始", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicStartingPreview() = BtClassicPreview(BtSession(running = true, round = 1).toUi())

@Preview(name = "经典蓝牙 · 没开始、有已配对", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicIdlePreview() = BtClassicPreview(
    BtSession(connect = true, devices = emptyMap<String, BtDevice>().withBonded(listOf(BtSighting("00:11:22:33:77:E3", "降噪耳机", cod = 0x240404)))).toUi(),
)

@Preview(name = "经典蓝牙 · 详情", widthDp = 390, heightDp = 1100)
@Composable
private fun BtClassicDetailPreview() = BtClassicPreview(previewSession.copy(selected = "00:11:22:33:3A:9F").toUi())

@Preview(name = "经典蓝牙 · 详情、没有连接权限", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicDetailLimitedPreview() = BtClassicPreview(
    BtSession(
        running = true,
        round = 1,
        devices = emptyMap<String, BtDevice>().seen(BtSighting("00:11:22:33:C0:41", "车载蓝牙", cod = 0x200408, rssiDbm = -67), round = 1),
        selected = "00:11:22:33:C0:41",
    ).toUi(),
)

@Preview(name = "经典蓝牙 · 没权限", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicPromptPreview() = BtClassicPreview(
    BtClassicUiState(),
    PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.NotRequested),
)

@Preview(name = "经典蓝牙 · 蓝牙关着", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicOffPreview() = BtClassicPreview(BtClassicUiState(bluetoothOn = false))

@Preview(name = "经典蓝牙 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicAbsentPreview() = BtClassicPreview(BtClassicUiState(present = false))

@Preview(name = "经典蓝牙 · 没能开始", widthDp = 390, heightDp = 844)
@Composable
private fun BtClassicFailedPreview() = BtClassicPreview(BtSession(failed = true).toUi())

@Preview(name = "经典蓝牙 · 窄屏大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun BtClassicLargeFontPreview() = BtClassicPreview(previewSession.toUi())

@Preview(name = "经典蓝牙 · 详情窄屏大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun BtClassicDetailLargeFontPreview() = BtClassicPreview(previewSession.copy(selected = "00:11:22:33:3A:9F").toUi())
