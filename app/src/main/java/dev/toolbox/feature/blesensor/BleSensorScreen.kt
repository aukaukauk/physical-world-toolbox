package dev.toolbox.feature.blesensor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.BleAdvertiser
import dev.toolbox.core.bleperipheral.bluetoothAdapter
import dev.toolbox.core.bleperipheral.openBluetoothSettings
import dev.toolbox.core.bleperipheral.peripheralPermissionReady
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.LIST_SENSOR_PERIOD_MICROS
import dev.toolbox.core.source.bluetooth.BleBytes
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled
import kotlinx.coroutines.flow.map
import java.util.Locale

/**
 * BLE 传感器入口。签名固定，导航图直接调用。
 *
 * 只在这一页发：退到后台、锁屏（Activity 停止）、离开页面立即停广播、关服务端。进行中保持亮屏，免得熄屏把它停掉。
 */
@Composable
fun BleSensorRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { c ->
        val app = context.applicationContext
        BleSensorViewModel(
            pressure = c.sources.sensor(DataSourceId.PRESSURE)?.readings(LIST_SENSOR_PERIOD_MICROS)
                ?.map { SensorSample(it.x, it.timestampNanos) },
            light = c.sources.sensor(DataSourceId.LIGHT)?.readings?.map { SensorSample(it.x, it.timestampNanos) },
            battery = c.sources.battery?.readings?.map { it.state.levelPercent },
            advertiser = BleAdvertiser({ bluetoothAdapter(app) }),
            server = SensorGattServer(app),
            hasBle = c.hardware.has(Hardware.BLUETOOTH_LE),
            bluetoothOn = { bluetoothAdapter(app)?.isEnabled == true },
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()
    val gate = rememberPermissionGate(AppPermission.BLUETOOTH_PERIPHERAL)
    val permissionReady = peripheralPermissionReady(gate.state)
    LaunchedEffect(permissionReady) { vm.setPermissionReady(permissionReady) }
    // 读数等转场走完再订阅，离开时先停
    val active = permissionReady && settled && !leaving
    LaunchedEffect(active) { vm.setActive(active) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.stop()
        }
    }
    KeepScreenOn(state.running)

    BleSensorScreen(
        state = state,
        permission = gate.state,
        permissionReady = permissionReady,
        actions = BleSensorActions(
            onBack = nav::back,
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onToggle = vm::toggle,
            onRawData = { nav.openDataSource(if (state.hasPressure) DataSourceId.PRESSURE else DataSourceId.LIGHT) },
        ),
    )
}

/** 页面的回调。 */
class BleSensorActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onToggle: () -> Unit = {},
    val onRawData: () -> Unit = {},
)

/**
 * BLE 传感器页面（无状态）：分类色读数区（状态、主读数、一句说明）+ 三格读数 + 广播内容、可连接的服务两张白卡片 + 限制和用法。
 * 本机不支持、没权限、蓝牙关着、芯片不能发广播时，读数区的位置换成说明，读数和白卡片不出。
 *
 * @param permissionReady 权限闸门放行了（Android 11 及以下没有运行时权限，恒为真）。
 */
@Composable
fun BleSensorScreen(
    state: BleSensorUiState,
    permission: PermissionUiState,
    permissionReady: Boolean,
    actions: BleSensorActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val panel = bleSensorPanel(state, permissionReady)
    ToggleHaptic(on = state.running, origin = "blesensor")
    ToolScaffold(
        title = stringResource(R.string.tool_ble_sensor),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.blesensor_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (panel == BleSensorPanel.ABSENT) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        if (panel == BleSensorPanel.BLUETOOTH_OFF) {
                            PrimaryActionButton(stringResource(R.string.blesensor_open_settings), actions.onBluetoothSettings, Modifier.fillMaxWidth())
                        } else {
                            PrimaryActionButton(
                                text = stringResource(if (state.running) R.string.blesensor_stop else R.string.blesensor_start),
                                onClick = actions.onToggle,
                                modifier = Modifier.fillMaxWidth(),
                                active = state.running,
                                activeContainerColor = category.container,
                                activeContentColor = colors.ink,
                                enabled = bleSensorToggleEnabled(state, permissionReady),
                            )
                        }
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
                title = stringResource(R.string.blesensor_info_title),
                closeContentDescription = stringResource(R.string.blesensor_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.blesensor_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.blesensor_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.blesensor_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.blesensor_info_failure)),
                ),
            )
        },
    ) {
        // 只按种类换，读数和计数的变化不触发过渡；带着当时的数据，退场的那一份照旧画退场前的样子
        PanelSwap(target = PanelTarget(panel, permission, state), key = { it.kind }) { shown ->
            when (shown.kind) {
                BleSensorPanel.ABSENT -> MessagePanel(R.string.blesensor_chip_unsupported, R.string.blesensor_absent_text)
                BleSensorPanel.PROMPT -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.blesensor_rationale),
                    onAction = actions.onPermissionAction,
                    containerColor = category.container,
                )
                BleSensorPanel.BLUETOOTH_OFF -> MessagePanel(R.string.blesensor_chip_bluetooth_off, R.string.blesensor_bluetooth_off_text)
                BleSensorPanel.NO_ADVERTISER -> MessagePanel(R.string.blesensor_chip_unsupported, R.string.blesensor_advertiser_unsupported)
                BleSensorPanel.MAIN -> MainPanel(shown.state)
            }
        }
        if (panel == BleSensorPanel.MAIN) {
            ReadingCards(state)
            AdvertisementCard(state)
            ServiceCard(state)
        }
        NoteBar(text = stringResource(R.string.blesensor_limit), label = stringResource(R.string.ui_note_limit))
        if (panel == BleSensorPanel.MAIN || panel == BleSensorPanel.PROMPT) {
            NoteBar(text = stringResource(R.string.blesensor_usage), label = stringResource(R.string.ui_note_usage))
        }
    }
}

/** 主读数区换内容时带上画这一份要用的数据。 */
private data class PanelTarget(val kind: BleSensorPanel, val permission: PermissionUiState, val state: BleSensorUiState)

/** 不能发时代替读数区：状态标签 + 一句原因（照 NFC 页的写法）。 */
@Composable
private fun MessagePanel(chip: Int, text: Int) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(chip))
        Text(stringResource(text), style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink)
    }
}

/** 分类色主读数区：状态、主读数（气压，没有气压计时是照度）、一句说明。 */
@Composable
private fun MainPanel(state: BleSensorUiState) {
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val chip = bleSensorChip(state)
        // 状态一变读屏就念标签；下面那句广播中跟着更新次数跳，这时只念设备数那半句（见 bleSensorStatusLive）
        StatusChip(
            stringResource(chipText(chip)),
            tone = if (chip == BleSensorChip.FAILED) ChipTone.Alert else ChipTone.Ink,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        val value: String
        val unit: String
        val description: String
        if (state.heroIsPressure) {
            value = formatPressure(state.pressureHpa) ?: missing
            unit = stringResource(R.string.blesensor_unit_hpa)
            description = stringResource(R.string.blesensor_pressure_description, value)
        } else {
            value = formatLux(state.lux) ?: missing
            unit = stringResource(R.string.blesensor_unit_lux)
            description = stringResource(R.string.blesensor_lux_description, value)
        }
        HeroReading(
            value = value,
            unit = unit,
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        val line = statusLine(state)
        val lineColor = if (chip == BleSensorChip.FAILED) colors.ink else category.onContainerSecondary
        when (bleSensorStatusLive(chip)) {
            BleSensorStatusLive.WHOLE -> Text(
                line,
                style = typography.bodyStrong,
                color = lineColor,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            // 放得下时和一整句一样排成一行，放不下时后半句整段换到下一行
            BleSensorStatusLive.READERS -> FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(line, style = typography.bodyStrong, color = lineColor)
                Text(
                    stringResource(R.string.blesensor_status_readers, state.readers.size),
                    style = typography.bodyStrong,
                    color = lineColor,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

private fun chipText(chip: BleSensorChip): Int = when (chip) {
    BleSensorChip.IDLE -> R.string.blesensor_chip_idle
    BleSensorChip.STARTING -> R.string.blesensor_chip_starting
    BleSensorChip.ADVERTISING -> R.string.blesensor_chip_advertising
    BleSensorChip.PAUSED -> R.string.blesensor_chip_paused
    BleSensorChip.FAILED -> R.string.blesensor_chip_failed
}

/** 读数区那句说明；广播中只是带更新次数的前半句，连着几台设备另排一段。 */
@Composable
private fun statusLine(state: BleSensorUiState): String = when (bleSensorChip(state)) {
    BleSensorChip.IDLE -> stringResource(R.string.blesensor_status_idle)
    BleSensorChip.STARTING -> stringResource(R.string.blesensor_status_starting)
    BleSensorChip.ADVERTISING -> stringResource(R.string.blesensor_status_running, state.updates)
    BleSensorChip.PAUSED -> stringResource(
        if (state.readers.isNotEmpty()) R.string.blesensor_status_paused_connected else R.string.blesensor_status_paused,
    )
    BleSensorChip.FAILED -> {
        val adv = state.advertiser as AdvertiserState.Failed
        val reason = stringResource(
            when (adv.reason) {
                AdvertiseFailure.TOO_LARGE -> R.string.blesensor_failed_too_large
                AdvertiseFailure.TOO_MANY -> R.string.blesensor_failed_too_many
                AdvertiseFailure.INTERNAL -> R.string.blesensor_failed_internal
                AdvertiseFailure.UNSUPPORTED -> R.string.blesensor_advertiser_unsupported
                AdvertiseFailure.BLUETOOTH_OFF -> R.string.blesensor_failed_bluetooth_off
                AdvertiseFailure.NO_PERMISSION -> R.string.blesensor_failed_no_permission
            },
        )
        adv.code?.let { reason + stringResource(R.string.blesensor_failed_code, it) } ?: reason
    }
}

/** 三格读数：照度、电量、包序号。本机没有的那一项写「—」并注明。 */
@Composable
private fun ReadingCards(state: BleSensorUiState) {
    val missing = stringResource(R.string.value_missing)
    val absent = stringResource(R.string.blesensor_not_on_device)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.blesensor_card_lux),
            value = formatLux(state.lux)?.let { stringResource(R.string.blesensor_lux_value, it) } ?: missing,
            size = ReadingCardSize.Small,
            caption = if (state.hasLight) null else absent,
        )
        ReadingCard(
            label = stringResource(R.string.blesensor_card_battery),
            value = state.batteryPercent?.let { stringResource(R.string.blesensor_battery_value, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.blesensor_card_packet),
            value = state.packetId?.toString() ?: missing,
            dark = true,
            size = ReadingCardSize.Small,
            caption = stringResource(R.string.blesensor_packet_caption),
        )
    }
}

/** 广播里的内容：格式、服务数据、字节、更新规则。 */
@Composable
private fun AdvertisementCard(state: BleSensorUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.blesensor_ad_title)) {
        FieldRow(stringResource(R.string.blesensor_ad_format), stringResource(R.string.blesensor_ad_format_value))
        Separator()
        FieldRow(stringResource(R.string.blesensor_ad_service_data), stringResource(R.string.blesensor_ad_service_data_value))
        Separator()
        val hex = state.payload.hex()
        val description = stringResource(R.string.blesensor_ad_bytes_description, hex)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.blesensor_ad_bytes), style = typography.sectionLabel, color = colors.inkSecondary)
            // 十六进制长串用会换行的 Text，不用单行的 NumericText
            Text(
                hex,
                style = typography.numericCaption,
                color = colors.ink,
                modifier = Modifier.semantics { contentDescription = description },
            )
        }
        Separator()
        // 更新规则的后半句连成一段，只在逗号后折行；放在标签右边时，大字体下那一列放不下这一段，会从字中间硬断
        StackedFieldRow(stringResource(R.string.blesensor_ad_update), stringResource(R.string.blesensor_ad_update_value))
        if (state.running && state.sentPayload != null) {
            Text(
                stringResource(if (state.connectable) R.string.blesensor_ad_connectable else R.string.blesensor_ad_not_connectable),
                style = typography.note,
                color = colors.inkSecondary,
            )
        }
    }
}

/** 可连接的服务：服务和特征、读过或订阅过的设备。服务端这一轮没开起来时整卡换成一句说明。 */
@Composable
private fun ServiceCard(state: BleSensorUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.blesensor_gatt_title)) {
        if (state.running && state.serverFailed) {
            Text(stringResource(R.string.blesensor_gatt_failed), style = typography.note, color = colors.inkSecondary)
            return@ControlCard
        }
        FieldRow(stringResource(R.string.blesensor_gatt_service), stringResource(R.string.blesensor_gatt_service_value))
        if (state.hasPressure) {
            Separator()
            StackedFieldRow(stringResource(R.string.blesensor_gatt_pressure), stringResource(R.string.blesensor_gatt_pressure_value))
        }
        if (state.hasLight) {
            Separator()
            StackedFieldRow(stringResource(R.string.blesensor_gatt_lux), stringResource(R.string.blesensor_gatt_lux_value))
        }
        Separator()
        val readers = state.readers
        val tail = stringResource(R.string.blesensor_address_tail)
        val separator = stringResource(R.string.blesensor_reader_separator)
        val value = if (readers.isEmpty()) {
            stringResource(R.string.blesensor_gatt_readers_none)
        } else {
            stringResource(
                R.string.blesensor_gatt_readers_value,
                readers.size,
                formatReaders(readers, separator) { String.format(Locale.ROOT, tail, it) },
            )
        }
        FieldRow(stringResource(R.string.blesensor_gatt_readers), value)
        if (!state.running) {
            Text(stringResource(R.string.blesensor_gatt_idle_note), style = typography.note, color = colors.inkSecondary)
        }
    }
}

/** 字段表的一行：左边键、右边值（照 NFC 页的字段表）。 */
@Composable
private fun FieldRow(label: String, value: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = typography.sectionLabel, color = colors.inkSecondary)
        Text(
            value,
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 标签在上、值在下的一行：值有两行或是一整句，放在标签右边会挤成窄窄一列。和「字节」那一行同一种排法。 */
@Composable
private fun StackedFieldRow(label: String, value: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, style = typography.sectionLabel, color = colors.inkSecondary)
        Text(value, style = typography.numericLabel, color = colors.ink)
    }
}

/** 行间的 2 dp 底色条。 */
@Composable
private fun Separator() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(ToolboxTheme.colors.background),
    )
}

// ── 预览 ──

private fun previewState(
    running: Boolean = false,
    advertiser: AdvertiserState = AdvertiserState.Idle,
    server: ServerState = ServerState.Closed,
    hasPressure: Boolean = true,
    bluetoothOn: Boolean = true,
    bluetoothLe: Boolean = true,
    connectable: Boolean = true,
): BleSensorUiState {
    val readings = BtHomeReadings(9, 86, if (hasPressure) 1013.25 else null, 320.0)
    return BleSensorUiState(
        bluetoothLe = bluetoothLe,
        hasPressure = hasPressure,
        hasLight = true,
        bluetoothOn = bluetoothOn,
        running = running,
        advertiser = advertiser,
        server = server,
        pressureHpa = readings.pressureHpa,
        lux = readings.lux,
        batteryPercent = readings.batteryPercent,
        packetId = if (running) 9 else null,
        updates = if (running) 42 else 0,
        sentPayload = if (running) BleBytes(encodeBtHome(readings)) else null,
        connectable = running && connectable,
    )
}

private val granted = PermissionUiState(AppPermission.BLUETOOTH_PERIPHERAL, PermissionStatus.Granted)

@Preview(name = "BLE 传感器 · 未开始", widthDp = 390, heightDp = 1500)
@Composable
private fun BleSensorIdlePreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(previewState(), granted, true, BleSensorActions())
}

@Preview(name = "BLE 传感器 · 运行中两台连着", widthDp = 390, heightDp = 1500)
@Composable
private fun BleSensorRunningPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(
        previewState(
            running = true,
            advertiser = AdvertiserState.Advertising(0, -7),
            server = ServerState.Open(listOf("4C:11:AE:02:3A:9F", "D8:3B:BF:6E:11:C0")),
        ),
        granted,
        true,
        BleSensorActions(),
    )
}

@Preview(name = "BLE 传感器 · 正在开始", widthDp = 390, heightDp = 1500)
@Composable
private fun BleSensorStartingPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(previewState(running = true, server = ServerState.Opening).copy(sentPayload = null, packetId = null), granted, true, BleSensorActions())
}

@Preview(name = "BLE 传感器 · 广播暂停", widthDp = 390, heightDp = 1500)
@Composable
private fun BleSensorPausedPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(
        previewState(running = true, advertiser = AdvertiserState.Paused, server = ServerState.Open(listOf("4C:11:AE:02:3A:9F"))),
        granted,
        true,
        BleSensorActions(),
    )
}

@Preview(name = "BLE 传感器 · 没有气压计", widthDp = 390, heightDp = 1500)
@Composable
private fun BleSensorNoBarometerPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(previewState(hasPressure = false), granted, true, BleSensorActions())
}

@Preview(name = "BLE 传感器 · 服务端没开成", widthDp = 390, heightDp = 1500)
@Composable
private fun BleSensorServerFailedPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(
        previewState(running = true, advertiser = AdvertiserState.Advertising(0, -7), server = ServerState.Failed, connectable = false),
        granted,
        true,
        BleSensorActions(),
    )
}

@Preview(name = "BLE 传感器 · 没发出去", widthDp = 390, heightDp = 1500)
@Composable
private fun BleSensorFailedPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(previewState(advertiser = AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2)), granted, true, BleSensorActions())
}

@Preview(name = "BLE 传感器 · 没权限", widthDp = 390, heightDp = 844)
@Composable
private fun BleSensorPromptPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(
        previewState(),
        PermissionUiState(AppPermission.BLUETOOTH_PERIPHERAL, PermissionStatus.NotRequested),
        false,
        BleSensorActions(),
    )
}

@Preview(name = "BLE 传感器 · 蓝牙关闭", widthDp = 390, heightDp = 844)
@Composable
private fun BleSensorBluetoothOffPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(previewState(bluetoothOn = false), granted, true, BleSensorActions())
}

@Preview(name = "BLE 传感器 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun BleSensorAbsentPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(previewState(bluetoothLe = false, bluetoothOn = false), granted, true, BleSensorActions())
}

@Preview(name = "BLE 传感器 · 360 dp 大字", widthDp = 360, heightDp = 1900, fontScale = 1.3f)
@Composable
private fun BleSensorLargeTextPreview() = ToolboxTheme(reducedMotion = true) {
    BleSensorScreen(
        previewState(
            running = true,
            advertiser = AdvertiserState.Advertising(0, -7),
            server = ServerState.Open(listOf("4C:11:AE:02:3A:9F", "D8:3B:BF:6E:11:C0")),
        ),
        granted,
        true,
        BleSensorActions(),
    )
}
