package dev.toolbox.feature.blefinder

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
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
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.nearbyDevicesNeedLocation
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.feature.blescan.BLE_HISTORY_WINDOW_MILLIS
import dev.toolbox.feature.blescan.RssiPoint
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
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
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/**
 * 蓝牙寻物的入口（导航图直接调用，签名固定）。
 *
 * [address] 为 null（从目录进来）时先在本页选设备；带地址（从蓝牙扫描的设备详情、跟踪器雷达进来）时直接开始找。
 * 在本页选的设备，返回键先回到选设备；带地址进来的，返回键回上一页。
 * 提示（嗒声、振动）在退到后台、页面离开时暂停（[AudioPageEffects]），提示进行中保持亮屏。
 */
@Composable
fun BleFinderRoute(nav: AppNavigator, address: String?) {
    val context = LocalContext.current
    val vm = appViewModel(key = "blefinder-${address ?: "pick"}") {
        BleFinderViewModel(context.applicationContext, it.sources.bluetooth, address, hasSpeaker = it.hardware.has(Hardware.SPEAKER))
    }
    // 页面展开完才收集，扫描也就那时才开始
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.NEARBY_DEVICES)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    // 只在正文真的是寻找页时亮屏；权限提示、蓝牙或定位被关的说明页不算进行中
    AudioPageEffects(playing = bodyKind(state, gate.state) == BodyKind.SEEK && state.feedbackOn, onStop = vm::pauseFeedback)
    val backToPick = state.seeking && state.fromPicker
    BackHandler(enabled = backToPick) { vm.backToPick() }
    BleFinderScreen(
        state = state,
        permission = gate.state,
        actions = BleFinderActions(
            onBack = { if (backToPick) vm.backToPick() else nav.back() },
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onPick = vm::pick,
            onSwitch = vm::switchTo,
            onToggleFeedback = vm::toggleFeedback,
            onMode = vm::setMode,
            onRawData = { nav.openDataSource(DataSourceId.BLUETOOTH) },
        ),
    )
}

/** 页面上的操作。 */
class BleFinderActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onPick: (FinderPickRow) -> Unit = {},
    /** 改找「可能是它换了地址」的那一台。 */
    val onSwitch: (FinderPickRow) -> Unit = {},
    val onToggleFeedback: () -> Unit = {},
    val onMode: (FinderMode) -> Unit = {},
    val onRawData: () -> Unit = {},
)

/** 打开系统的蓝牙设置页，让用户自己打开蓝牙。不用「请求打开蓝牙」的系统对话框（Android 12 起要连接权限）。 */
private fun openBluetoothSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

/**
 * 蓝牙寻物页面（无状态）。
 *
 * 选设备：主读数区是附近的台数，下面是设备列表（点一台开始找）。
 * 寻找：主读数区是信号、要找的是谁和热度条；下面一排小读数卡（趋势、这次最强、最近收到）、最近 60 秒的信号曲线、提示方式。
 * 没有权限时主读数区换成权限提示；蓝牙关着时说一句原因、底部给「打开蓝牙设置」。完整地址不上屏，只显示末两段。
 * 页面上不放状态角标和说明条，用法和限制在说明卡里；只有收不到很久、扫描开始不了、声音被停下时才在读数下面展开一条提示。
 */
@Composable
fun BleFinderScreen(
    state: BleFinderUiState,
    permission: PermissionUiState,
    actions: BleFinderActions,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val kind = bodyKind(state, permission)
    // 只在寻找时跟着提示开关出触感；进出选设备时这个分支重新进入组合，初始值不出，点一行不会振
    if (state.seeking) ToggleHaptic(on = state.feedbackOn, origin = "blefinder")
    ToolScaffold(
        title = stringResource(R.string.tool_ble_finder),
        onBack = actions.onBack,
        backContentDescription = stringResource(
            if (state.seeking && state.fromPicker) R.string.blefinder_back_to_pick else R.string.action_back,
        ),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.blefinder_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (state.present) ({ BottomActions(state, kind, actions) }) else null,
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.blefinder_info_title),
                closeContentDescription = stringResource(R.string.blefinder_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.blefinder_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.blefinder_note_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.blefinder_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.blefinder_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.blefinder_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.blefinder_note_limit)),
                ),
            )
        },
    ) {
        if (!state.present) {
            StatePanel(stringResource(R.string.blefinder_unsupported_text))
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        // 选设备 ↔ 寻找的过渡期间 state 已经是另一阶段的（寻找时没有列表，选设备时没有目标和读数），
        // 退出的那一份画它自己阶段最后一次的状态
        val pickState = rememberLastNonNull(state.takeIf { !it.seeking }) ?: state
        val seekState = rememberLastNonNull(state.takeIf { it.seeking }) ?: state
        AnimatedContent(
            targetState = kind,
            transitionSpec = { motion.contentSwap() },
            label = "blefinder-body",
        ) { shown ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (shown) {
                    BodyKind.PERMISSION -> PermissionPrompt(
                        state = permission,
                        rationale = stringResource(
                            if (nearbyDevicesNeedLocation(Build.VERSION.SDK_INT)) R.string.blefinder_rationale_location else R.string.blefinder_rationale,
                        ),
                        onAction = actions.onPermissionAction,
                        containerColor = category.container,
                    )
                    BodyKind.BLUETOOTH_OFF -> StatePanel(stringResource(R.string.blefinder_off_text))
                    BodyKind.LOCATION_OFF -> StatePanel(stringResource(R.string.blefinder_location_off))
                    BodyKind.NO_PERMISSION -> StatePanel(stringResource(R.string.blefinder_no_permission))
                    BodyKind.PICK -> PickContent(pickState, actions)
                    BodyKind.SEEK -> SeekContent(seekState, actions)
                }
            }
        }
    }
}

/** 正文是哪一种：同一种之间（每秒的新读数）不做过渡，换了种类才淡入淡出。 */
private enum class BodyKind { PERMISSION, BLUETOOTH_OFF, LOCATION_OFF, NO_PERMISSION, PICK, SEEK }

private fun bodyKind(state: BleFinderUiState, permission: PermissionUiState): BodyKind = when {
    !permission.isReady -> BodyKind.PERMISSION
    state.scan == BleScanState.BLUETOOTH_OFF -> BodyKind.BLUETOOTH_OFF
    state.scan == BleScanState.LOCATION_OFF -> BodyKind.LOCATION_OFF
    state.scan == BleScanState.NO_PERMISSION -> BodyKind.NO_PERMISSION
    state.seeking -> BodyKind.SEEK
    else -> BodyKind.PICK
}

/** 本机没有蓝牙、蓝牙关着、被拦住时主读数区的一句说明。 */
@Composable
private fun StatePanel(text: String) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink, modifier = Modifier.padding(top = 2.dp))
    }
}

/** 扫描开始不了时要说的原因（在等系统的额度、系统没能开始）；扫描正常为 null。 */
@Composable
private fun scanTrouble(state: BleFinderUiState): String? = when (state.scan) {
    BleScanState.WAITING -> stringResource(R.string.blefinder_pick_waiting)
    BleScanState.FAILED ->
        state.failureCode?.let { stringResource(R.string.blefinder_pick_failed_code, it) } ?: stringResource(R.string.blefinder_pick_failed)
    else -> null
}

// ── 底部操作 ──

@Composable
private fun BottomActions(state: BleFinderUiState, kind: BodyKind, actions: BleFinderActions) {
    val category = Category.WIRELESS.color
    val raw = stringResource(R.string.action_raw_data)
    ToolActionRow(
        primary = {
            when {
                kind == BodyKind.BLUETOOTH_OFF -> PrimaryActionButton(
                    text = stringResource(R.string.blefinder_open_settings),
                    onClick = actions.onBluetoothSettings,
                    modifier = Modifier.fillMaxWidth(),
                )
                state.seeking -> PrimaryActionButton(
                    text = stringResource(if (state.feedbackOn) R.string.blefinder_pause else R.string.blefinder_resume),
                    onClick = actions.onToggleFeedback,
                    modifier = Modifier.fillMaxWidth(),
                    active = !state.feedbackOn,
                    activeContainerColor = category.container,
                    activeContentColor = ToolboxTheme.colors.ink,
                    enabled = kind == BodyKind.SEEK,
                )
                // 选设备时没有要开关的东西，只留「原始数据」
                else -> SecondaryActionButton(raw, onClick = actions.onRawData, modifier = Modifier.fillMaxWidth())
            }
        },
        secondary = if (kind == BodyKind.BLUETOOTH_OFF || state.seeking) ({ SecondaryActionButton(raw, onClick = actions.onRawData) }) else null,
    )
}

// ── 选设备 ──

@Composable
private fun PickContent(state: BleFinderUiState, actions: BleFinderActions) {
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    // 主读数区：附近的台数；扫描还没出结果时是「—」
    InstrumentPanel(containerColor = category.container) {
        val count = if (state.scan == BleScanState.SCANNING) state.nearby.toString() else stringResource(R.string.value_missing)
        val description = stringResource(R.string.blefinder_count_description, count)
        HeroReading(
            value = count,
            unit = stringResource(R.string.blefinder_unit_devices),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
    }
    // 设备列表：没有行、扫描也没出问题（刚开始、还没收到）时整块不画
    val trouble = scanTrouble(state)
    if (state.rows.isEmpty() && trouble == null) return
    ControlCard(description = stringResource(R.string.blefinder_pick_list_title)) {
        if (state.rows.isEmpty()) {
            if (trouble != null) Text(trouble, style = typography.note, color = colors.inkSecondary)
        } else {
            val rowMotion = rememberRowMotion()
            // 排序带回差（FinderModel 里的 stableSignalOrder），不会每秒换位置；增删时新行淡入、其余的滑到新位置
            LookaheadScope {
                val lookahead = this.takeIf { rowMotion }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.rows.forEachIndexed { index, row ->
                        key(row.address) { MotionRow(lookahead) { PickRowView(row, divider = index > 0) { actions.onPick(row) } } }
                    }
                }
            }
            if (state.rowsCapped) {
                Text(stringResource(R.string.blefinder_pick_footer_capped, state.rows.size), style = typography.label, color = colors.inkSecondary)
            }
        }
    }
}

/** @param divider 上边画不画分隔线；卡片里的第一行不画。 */
@Composable
private fun PickRowView(row: FinderPickRow, divider: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val name = row.name ?: stringResource(R.string.blefinder_unnamed)
    val rssi = FinderFormat.dbm(row.rssiDbm.toFloat())
    val caption = listOfNotNull(stringResource(R.string.blefinder_address_tail, row.tail), row.recognized).joinToString(" · ")
    val description = stringResource(R.string.blefinder_pick_row_description, listOfNotNull(name, row.recognized).joinToString("，"), rssi)
    val dividerColor = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { if (divider) drawRect(dividerColor, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.blefinder_pick_row_action), onClick = onClick)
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
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        NumericText(
            stringResource(R.string.blefinder_dbm, rssi),
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            autoShrink = false,
            modifier = Modifier
                .widthIn(min = 64.dp)
                .clearAndSetSemantics {},
        )
    }
}

// ── 寻找 ──

@Composable
private fun SeekContent(state: BleFinderUiState, actions: BleFinderActions) {
    val missing = stringResource(R.string.value_missing)
    val reading = state.reading
    // 扫描开始不了、收不到很久、或者有「可能是它」的候选时，读数区下面多一块；收起时画的是最后一份内容
    val trouble = scanTrouble(state)
    val notice = if (trouble != null || state.lostNote != null) SeekNotice(trouble, state.lostNote) else null
    FollowedBy(value = notice, gap = ToolboxDimens.SectionGapCompact, above = { SeekPanel(state) }) {
        val lost = it.lost
        when {
            it.trouble != null -> NoteBar(it.trouble)
            lost != null -> LostNote(lost, actions.onSwitch)
        }
    }
    // 声音停下的原因（耳机拔出等），振动照常
    FollowedBy(
        value = state.audioStop?.message,
        gap = ToolboxDimens.SectionGapCompact,
        above = {
            ReadingCardRow {
                val trend = trendLabel(state)
                ReadingCard(
                    stringResource(R.string.blefinder_trend),
                    trend?.let { stringResource(it) } ?: missing,
                    size = ReadingCardSize.Small,
                    numeric = trend == null,
                )
                ReadingCard(
                    stringResource(R.string.blefinder_best),
                    reading.bestDbm?.let { stringResource(R.string.blefinder_dbm, FinderFormat.dbm(it)) } ?: missing,
                    size = ReadingCardSize.Small,
                )
                // 收得到写「刚刚」；扫描在进行却收不到时写多少秒前；扫描没在进行、刚重新开始时说不准，是「—」
                val silent = reading.silentSeconds.takeIf { !reading.heard && it > 0 }
                ReadingCard(
                    stringResource(R.string.blefinder_last_heard),
                    when {
                        reading.heard -> stringResource(R.string.blefinder_just_now)
                        silent != null -> stringResource(R.string.blefinder_seconds_ago, silent)
                        else -> missing
                    },
                    size = ReadingCardSize.Small,
                    numeric = !reading.heard,
                )
            }
        },
    ) {
        NoteBar(stringResource(it), label = stringResource(R.string.ui_note_caution))
    }
    HistoryCard(reading.history)
    ControlCard(description = stringResource(R.string.blefinder_mode_title)) {
        val labels = stringArrayResource(R.array.blefinder_modes).toList()
        OptionGroup(
            labels = labels,
            selectedIndex = state.mode.ordinal,
            onSelect = { actions.onMode(FinderMode.entries[it]) },
            disabledIndices = FinderMode.entries.filter { it !in state.modes }.map { it.ordinal }.toSet(),
        )
    }
}

/** 读数区下面那一块要说的：扫描开始不了的原因（[trouble]），或者收不到很久、有候选（[lost]）。 */
private data class SeekNotice(val trouble: String?, val lost: FinderLostNote?)

/** 主读数区：信号、要找的是谁、热度条。收不到时读数是「—」，热度条是空的。 */
@Composable
private fun SeekPanel(state: BleFinderUiState) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val reading = state.reading
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val value = reading.rssiDbm?.let(FinderFormat::dbm) ?: stringResource(R.string.value_missing)
        val description = if (reading.rssiDbm != null) {
            stringResource(R.string.blefinder_reading_description, value)
        } else {
            stringResource(R.string.blefinder_reading_missing_description)
        }
        HeroReading(
            value = value,
            unit = stringResource(R.string.unit_dbm),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        val target = state.target
        val name = target?.name ?: stringResource(R.string.blefinder_unnamed)
        val tail = target?.let { stringResource(R.string.blefinder_address_tail, it.tail) }
        Text(
            listOfNotNull(name, tail).joinToString(" · "),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        HeatBar(reading.heat ?: 0f, Modifier.clearAndSetSemantics {})
    }
}

/**
 * 「趋势」一格写什么：就在附近、在变近、在变远、差不多、先别动（刚开始，还在定基准）。
 * 收不到、扫描没在进行时为 null（读数卡显示「—」）。暂停提示不影响趋势，照常写。
 */
@StringRes
private fun trendLabel(state: BleFinderUiState): Int? = when (finderChip(state)) {
    FinderChip.STARTING, FinderChip.WAITING, FinderChip.FAILED, FinderChip.BLOCKED, FinderChip.SILENT -> null
    FinderChip.NEAR -> R.string.blefinder_trend_near
    FinderChip.SETTLING -> R.string.blefinder_trend_settling
    FinderChip.WARMER -> R.string.blefinder_trend_warmer
    FinderChip.COLDER -> R.string.blefinder_trend_colder
    FinderChip.STEADY -> R.string.blefinder_trend_steady
    FinderChip.PAUSED -> when {
        state.reading.near -> R.string.blefinder_trend_near
        else -> when (state.reading.trend) {
            FinderTrend.SETTLING -> R.string.blefinder_trend_settling
            FinderTrend.WARMER -> R.string.blefinder_trend_warmer
            FinderTrend.COLDER -> R.string.blefinder_trend_colder
            FinderTrend.STEADY -> R.string.blefinder_trend_steady
        }
    }
}

/**
 * 热度条：撑满宽度、高 10、圆角半高，深色部分的长度是热度 0..1。每秒的新长度用 [dev.toolbox.ui.theme.ToolboxMotion.readingSettle]
 * 过渡过去，在绘制阶段读，只重画不重组（照蓝牙扫描页的信号条）。
 */
@Composable
private fun HeatBar(heat: Float, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val off = colors.meterOff
    val ink = colors.ink
    val length = animateFloatAsState(heat, ToolboxTheme.motion.readingSettle(), label = "blefinder-heat")
    Box(
        modifier
            .fillMaxWidth()
            .height(10.dp)
            .drawBehind {
                val radius = CornerRadius(size.height / 2)
                drawRoundRect(off, cornerRadius = radius)
                val w = size.width * length.value.coerceIn(0f, 1f)
                if (w > 0f) drawRoundRect(ink, size = Size(w.coerceAtLeast(size.height), size.height), cornerRadius = radius)
            },
    )
}

/** 收不到很久时的说明，和「可能是它换了地址」的候选（点了才换，不自动换）。 */
@Composable
private fun LostNote(note: FinderLostNote, onSwitch: (FinderPickRow) -> Unit) {
    val candidate = note.candidate
    val texts = listOfNotNull(
        stringResource(R.string.blefinder_lost).takeIf { note.lostLong },
        candidate?.let {
            stringResource(
                R.string.blefinder_candidate,
                it.name ?: it.recognized ?: stringResource(R.string.blefinder_unnamed),
                it.tail,
                FinderFormat.dbm(it.rssiDbm.toFloat()),
            )
        },
    )
    val pill: (@Composable ColumnScope.() -> Unit)? = candidate?.let { row ->
        {
            SmallPillButton(
                text = stringResource(R.string.blefinder_candidate_button),
                onClick = { onSwitch(row) },
                containerColor = ToolboxTheme.colors.track,
            )
        }
    }
    NoteBar(text = texts.joinToString(""), content = pill)
}

/** 最近 60 秒的信号曲线；纵轴两端的刻度写在图上，横轴两端写在图下面。 */
@Composable
private fun HistoryCard(points: List<RssiPoint>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val buffer = remember { TimeSeriesBuffer(capacity = HISTORY_CAPACITY) }
    LaunchedEffect(points) {
        buffer.replaceAll(points.size, { points[it].timeMillis }, { _, i -> points[i].value })
    }
    ControlCard {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.blefinder_chart_description),
            windowMillis = BLE_HISTORY_WINDOW_MILLIS,
            range = ChartRange.Fixed(CHART_MIN_DBM, CHART_MAX_DBM),
            yLabels = { FinderFormat.dbm(it) },
            emptyText = null,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.blefinder_chart_ago), style = typography.numericAxis, color = colors.inkSecondary)
            Text(stringResource(R.string.blefinder_chart_now), style = typography.numericAxis, color = colors.inkSecondary)
        }
    }
}

/** 曲线缓冲容量：60 秒每秒最多一个点，加上断点的余量。 */
private const val HISTORY_CAPACITY = 128

/** 曲线纵轴固定 −100 到 −40 dBm，和蓝牙扫描详情平时的范围一样。 */
private const val CHART_MIN_DBM = -100f
private const val CHART_MAX_DBM = -40f

// ── 预览 ──

private const val PREVIEW_SEC = 1_000_000_000L

private val grantedPreview = PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.Granted)

private fun previewHistory(end: Float, rising: Boolean): List<RssiPoint> = (0 until 40).map { i ->
    val v = if (rising) end - (39 - i) * 0.6f + if (i % 3 == 0) 2f else 0f else end
    RssiPoint(i * 1000L, v)
}

private val previewDevice = BleDevice("C8:47:8C:11:3A:9F", "Mi Band", -61f, true, 40 * PREVIEW_SEC)

private fun previewSeek(reading: FinderReading, candidate: FinderPickRow? = null, feedbackOn: Boolean = true) = BleFinderUiState(
    stage = FinderStage.SEEK,
    fromPicker = true,
    scan = BleScanState.SCANNING,
    nearby = 12,
    target = FinderTarget("C8:47:8C:11:3A:9F", "3A:9F", "Mi Band"),
    reading = reading,
    candidate = candidate,
    feedbackOn = feedbackOn,
)

@Composable
private fun FinderPreview(state: BleFinderUiState, permission: PermissionUiState = grantedPreview) {
    ToolboxTheme(reducedMotion = true) {
        BleFinderScreen(state, permission, BleFinderActions())
    }
}

@Preview(name = "蓝牙寻物 · 选设备", widthDp = 390, heightDp = 1100)
@Composable
private fun FinderPickPreview() = FinderPreview(
    BleFinderUiState(
        scan = BleScanState.SCANNING,
        nearby = 14,
        rows = listOf(
            FinderPickRow("A4:C1:38:5D:8E:22", "AirPods Pro", "8E:22", "AirPods Pro", -52),
            FinderPickRow("C8:47:8C:11:3A:9F", "Mi Band", "3A:9F", "Xiaomi", -61),
            FinderPickRow("D2:01:55:7B:00:41", null, "00:41", "查找网络设备", -74),
            FinderPickRow("E1:22:90:4C:7A:10", null, "7A:10", null, -88),
        ),
    ),
)

@Preview(name = "蓝牙寻物 · 寻找（在变近）", widthDp = 390, heightDp = 1400)
@Composable
private fun FinderWarmerPreview() = FinderPreview(
    previewSeek(
        FinderReading(
            heard = true, rssiDbm = -64f, heat = heat(-64f), intervalMillis = beepIntervalMillis(heat(-64f)),
            trend = FinderTrend.WARMER, bestDbm = -62f, device = previewDevice, history = previewHistory(-64f, rising = true),
        ),
    ),
)

@Preview(name = "蓝牙寻物 · 已 12 秒没收到（有候选）", widthDp = 390, heightDp = 1500)
@Composable
private fun FinderSilentPreview() = FinderPreview(
    previewSeek(
        FinderReading(
            heard = false, trend = FinderTrend.STEADY, silentSeconds = 12, bestDbm = -58f, device = previewDevice,
            history = previewHistory(-70f, rising = false),
        ),
        candidate = FinderPickRow("F0:11:2B:9C:44:07", "Mi Band", "44:07", "Xiaomi", -66),
    ),
)

@Preview(name = "蓝牙寻物 · 选设备，还没有结果", widthDp = 390, heightDp = 844)
@Composable
private fun FinderStartingPreview() = FinderPreview(BleFinderUiState())

@Preview(name = "蓝牙寻物 · 寻找，系统没能开始扫描", widthDp = 390, heightDp = 1200)
@Composable
private fun FinderFailedPreview() = FinderPreview(
    previewSeek(FinderReading()).copy(scan = BleScanState.FAILED, failureCode = 2),
)

@Preview(name = "蓝牙寻物 · 蓝牙关着", widthDp = 390, heightDp = 844)
@Composable
private fun FinderOffPreview() = FinderPreview(BleFinderUiState(scan = BleScanState.BLUETOOTH_OFF))

@Preview(name = "蓝牙寻物 · 没权限", widthDp = 390, heightDp = 844)
@Composable
private fun FinderPromptPreview() = FinderPreview(
    BleFinderUiState(),
    PermissionUiState(AppPermission.NEARBY_DEVICES, PermissionStatus.NotRequested),
)

@Preview(name = "蓝牙寻物 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun FinderAbsentPreview() = FinderPreview(BleFinderUiState(present = false))

@Preview(name = "蓝牙寻物 · 窄屏大字", widthDp = 360, heightDp = 2000, fontScale = 1.5f)
@Composable
private fun FinderLargeFontPreview() = FinderPreview(
    previewSeek(
        FinderReading(
            heard = true, rssiDbm = -44f, heat = 1f, intervalMillis = BEEP_FASTEST_MILLIS, trend = FinderTrend.STEADY, near = true,
            bestDbm = -44f, device = previewDevice, history = previewHistory(-44f, rising = true),
        ),
    ),
)
