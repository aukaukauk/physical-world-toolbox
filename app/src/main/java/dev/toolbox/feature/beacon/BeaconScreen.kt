package dev.toolbox.feature.beacon

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseInterval
import dev.toolbox.core.bleperipheral.AdvertiseTxPower
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.BleAdvertiser
import dev.toolbox.core.bleperipheral.LEGACY_ADVERTISING_MAX_BYTES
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
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.flow.drop

/**
 * 信标发射入口。签名固定，导航图直接调用。
 *
 * 只在这一页发：退到后台、锁屏（Activity 停止）、离开页面立即停。广播中保持亮屏，免得熄屏把广播停掉。
 */
@Composable
fun BeaconRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { c ->
        val app = context.applicationContext
        BeaconViewModel(
            advertiser = BleAdvertiser({ bluetoothAdapter(app) }),
            store = PreferencesBeaconStore(app),
            hasBle = c.hardware.has(Hardware.BLUETOOTH_LE),
            bluetoothOn = { bluetoothAdapter(app)?.isEnabled == true },
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.BLUETOOTH_ADVERTISE)
    val permissionReady = peripheralPermissionReady(gate.state)
    LaunchedEffect(permissionReady) { vm.setPermissionReady(permissionReady) }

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

    BeaconScreen(
        state = state,
        permission = gate.state,
        permissionReady = permissionReady,
        actions = BeaconActions(
            onBack = nav::back,
            onPermissionAction = gate::performNextAction,
            onBluetoothSettings = { openBluetoothSettings(context) },
            onToggle = vm::toggle,
            onSelectFormat = vm::selectFormat,
            onUuid = vm::setUuid,
            onMajor = vm::setMajor,
            onMinor = vm::setMinor,
            onNamespace = vm::setNamespace,
            onInstance = vm::setInstance,
            onCompanyId = vm::setCompanyId,
            onPayload = vm::setPayload,
            onStepMeasuredPower = vm::stepMeasuredPower,
            onRegenerateUuid = vm::regenerateUuid,
            onRegenerateEddystone = vm::regenerateEddystone,
            onInterval = vm::selectInterval,
            onTxPower = vm::selectTxPower,
        ),
    )
}

/** 页面的回调，打包成一个免得参数表太长。 */
class BeaconActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onBluetoothSettings: () -> Unit = {},
    val onToggle: () -> Unit = {},
    val onSelectFormat: (BeaconFormat) -> Unit = {},
    val onUuid: (String) -> Unit = {},
    val onMajor: (String) -> Unit = {},
    val onMinor: (String) -> Unit = {},
    val onNamespace: (String) -> Unit = {},
    val onInstance: (String) -> Unit = {},
    val onCompanyId: (String) -> Unit = {},
    val onPayload: (String) -> Unit = {},
    val onStepMeasuredPower: (Int) -> Unit = {},
    val onRegenerateUuid: () -> Unit = {},
    val onRegenerateEddystone: () -> Unit = {},
    val onInterval: (AdvertiseInterval) -> Unit = {},
    val onTxPower: (AdvertiseTxPower) -> Unit = {},
)

/**
 * 信标发射页面（无状态）：分类色读数区只有已广播的时长；下面两格读数（字节数、实际功率）、格式页签，
 * 再下面内容、发射档位、字节预览三张不带标题的白卡片。没发出去的原因在读数卡下面展开一条深色提示；用法和限制在说明卡里。
 * 没有低功耗蓝牙、没权限、蓝牙关着、芯片不能发广播时，读数区的位置换成一句原因，下面的都不出。
 *
 * @param permissionReady 权限闸门放行了（Android 11 及以下没有运行时权限，恒为真）。
 */
@Composable
fun BeaconScreen(
    state: BeaconUiState,
    permission: PermissionUiState,
    permissionReady: Boolean,
    actions: BeaconActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.WIRELESS.color
    val colors = ToolboxTheme.colors
    val panel = beaconPanel(state, permissionReady)
    ToggleHaptic(on = state.advertising, origin = "beacon")
    ToolScaffold(
        title = stringResource(R.string.tool_ble_beacon),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.beacon_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = when (panel) {
            BeaconPanel.ABSENT -> null
            BeaconPanel.BLUETOOTH_OFF -> {
                {
                    ToolActionRow(
                        primary = {
                            PrimaryActionButton(stringResource(R.string.beacon_open_settings), actions.onBluetoothSettings, Modifier.fillMaxWidth())
                        },
                    )
                }
            }
            else -> {
                {
                    ToolActionRow(
                        primary = {
                            PrimaryActionButton(
                                text = stringResource(if (state.running) R.string.beacon_stop else R.string.beacon_start),
                                onClick = actions.onToggle,
                                modifier = Modifier.fillMaxWidth(),
                                active = state.running,
                                activeContainerColor = category.container,
                                activeContentColor = colors.ink,
                                enabled = beaconToggleEnabled(state, permissionReady),
                            )
                        },
                    )
                }
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.beacon_info_title),
                closeContentDescription = stringResource(R.string.beacon_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.beacon_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.beacon_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.beacon_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.beacon_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.beacon_usage)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.beacon_limit)),
                ),
            )
        },
    ) {
        // 几种不能发的原因 / 权限提示 / 读数区之间换：只按种类换，计时和字节数的变化不触发过渡。
        // 带着当时的权限状态和页面状态，退场的那一份照旧画退场前的样子
        PanelSwap(target = BeaconPanelTarget(panel, permission, state), key = { it.kind }) { shown ->
            when (shown.kind) {
                BeaconPanel.ABSENT -> MessagePanel(R.string.beacon_absent_text)
                BeaconPanel.PROMPT -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.beacon_rationale),
                    onAction = actions.onPermissionAction,
                    containerColor = category.container,
                )
                BeaconPanel.BLUETOOTH_OFF -> MessagePanel(R.string.beacon_bluetooth_off_text)
                BeaconPanel.NO_ADVERTISER -> MessagePanel(R.string.beacon_advertiser_unsupported)
                BeaconPanel.MAIN -> MainPanel(shown.state)
            }
        }
        if (panel == BeaconPanel.MAIN) StatusCards(state)
        if (beaconShowsCards(panel, state.loaded)) {
            val selected = state.draft.format.ordinal
            SegmentedToggle(
                labels = stringArrayResource(R.array.beacon_formats).toList(),
                selectedIndex = selected,
                onSelect = { actions.onSelectFormat(BeaconFormat.entries[it]) },
                disabledIndices = if (state.running) BeaconFormat.entries.indices.toSet() - selected else emptySet(),
            )
            ContentCard(state, actions)
            TransmitCard(state, actions)
            // 内容有错时没有可发的字节，整张卡不显示
            (state.plan as? BeaconPlan.Ready)?.let { BytesCard(it) }
        }
    }
}

/** 主读数区换内容时带上画这一份要用的数据。 */
private data class BeaconPanelTarget(val kind: BeaconPanel, val permission: PermissionUiState, val state: BeaconUiState)

/** 不能发时代替读数区：只有一句原因。 */
@Composable
private fun MessagePanel(text: Int) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        Text(stringResource(text), style = ToolboxTheme.typography.cardTitle, color = ToolboxTheme.colors.ink)
    }
}

/**
 * 分类色主读数区：只有已广播的时长，没在发时是「—」。在不在发看底部按钮，没发出去的原因在读数卡下面的提示里。
 * 读屏念状态，广播中再带上时长；计时每秒跳，不设成活动区域。
 */
@Composable
private fun MainPanel(state: BeaconUiState) {
    InstrumentPanel(containerColor = Category.WIRELESS.color.container) {
        val status = stringResource(chipText(state.advertiser))
        val elapsed = if (state.advertising) formatElapsed(state.elapsedSeconds) else stringResource(R.string.value_missing)
        val description = if (state.advertising) stringResource(R.string.beacon_elapsed_description, status, elapsed) else status
        HeroReading(
            value = elapsed,
            unit = null,
            style = ToolboxTheme.typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
    }
}

/**
 * 两格读数：内容占传统广播 31 字节里的几个（校验不过时「—」）、芯片实际选的发射功率（广播中才有）。
 * 系统停了这组广播、没发出去时下面展开一条深色提示写原因，读屏念出来；平时不放说明文字。
 */
@Composable
private fun StatusCards(state: BeaconUiState) {
    val missing = stringResource(R.string.value_missing)
    val notice = failureText(state.advertiser)
    // 收起的过渡期间接着画原来那句
    val shownNotice = rememberLastNonNull(notice)
    Column {
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.beacon_card_size),
                value = (state.plan as? BeaconPlan.Ready)?.let { stringResource(R.string.beacon_size_value, it.size, LEGACY_ADVERTISING_MAX_BYTES) }
                    ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.beacon_card_power),
                value = (state.advertiser as? AdvertiserState.Advertising)
                    ?.let { stringResource(R.string.beacon_dbm_value, formatSignedDbm(it.txPowerDbm)) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ExpandingBelow(visible = notice != null, gap = ToolboxDimens.SectionGapCompact) {
            NoteBar(
                text = shownNotice.orEmpty(),
                tone = NoteTone.Caution,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private fun chipText(advertiser: AdvertiserState): Int = when (advertiser) {
    AdvertiserState.Idle -> R.string.beacon_chip_idle
    AdvertiserState.Starting -> R.string.beacon_chip_starting
    is AdvertiserState.Advertising -> R.string.beacon_chip_advertising
    AdvertiserState.Paused, is AdvertiserState.Failed -> R.string.beacon_chip_failed
}

/** 系统停了这组广播、没发出去时的原因；其余状态为 null。 */
@Composable
private fun failureText(advertiser: AdvertiserState): String? = when (advertiser) {
    AdvertiserState.Idle, AdvertiserState.Starting, is AdvertiserState.Advertising -> null
    AdvertiserState.Paused -> stringResource(R.string.beacon_status_paused)
    is AdvertiserState.Failed -> {
        val reason = stringResource(
            when (advertiser.reason) {
                AdvertiseFailure.TOO_LARGE -> R.string.beacon_failed_too_large
                AdvertiseFailure.TOO_MANY -> R.string.beacon_failed_too_many
                AdvertiseFailure.INTERNAL -> R.string.beacon_failed_internal
                AdvertiseFailure.UNSUPPORTED -> R.string.beacon_advertiser_unsupported
                AdvertiseFailure.BLUETOOTH_OFF -> R.string.beacon_failed_bluetooth_off
                AdvertiseFailure.NO_PERMISSION -> R.string.beacon_failed_no_permission
            },
        )
        advertiser.code?.let { reason + stringResource(R.string.beacon_failed_code, it) } ?: reason
    }
}

// ── 内容 ──

@Composable
private fun ContentCard(state: BeaconUiState, actions: BeaconActions) {
    val swap = ToolboxTheme.motion
    // 切页签：旧的白卡片淡出、新的淡入，高度跟着过渡
    AnimatedContent(targetState = state.draft.format, transitionSpec = { swap.contentSwap() }, label = "beacon-format") { format ->
        SwapPane(ToolboxDimens.SectionGapCompact) {
            val editable = !state.running
            // 不写标题：每个输入框上面有自己的名称。「换一个」「换一组」跟在头一个输入框右边
            ControlCard(description = stringResource(R.string.beacon_content_description)) {
                // 内容被整体换掉（读回存档、换一个 UUID）时按版本重建输入框
                key(state.revision) {
                    val draft = state.draft
                    when (format) {
                        BeaconFormat.IBEACON -> {
                            BeaconField(
                                stringResource(R.string.beacon_uuid_label), draft.uuid, actions.onUuid, UuidInput, editable, multiLine = true,
                                trailing = {
                                    SmallPillButton(stringResource(R.string.beacon_new_uuid), actions.onRegenerateUuid, enabled = editable, containerColor = ToolboxTheme.colors.track)
                                },
                            )
                            BeaconField(stringResource(R.string.beacon_major_label), draft.major, actions.onMajor, UInt16Input, editable, numeric = true)
                            BeaconField(stringResource(R.string.beacon_minor_label), draft.minor, actions.onMinor, UInt16Input, editable, numeric = true)
                            MeasuredPowerStepper(draft.measuredPowerDbm, editable, actions.onStepMeasuredPower)
                        }
                        BeaconFormat.EDDYSTONE -> {
                            BeaconField(
                                stringResource(R.string.beacon_namespace_label), draft.namespace, actions.onNamespace, NamespaceInput, editable, multiLine = true,
                                trailing = {
                                    SmallPillButton(stringResource(R.string.beacon_new_eddystone), actions.onRegenerateEddystone, enabled = editable, containerColor = ToolboxTheme.colors.track)
                                },
                            )
                            BeaconField(stringResource(R.string.beacon_instance_label), draft.instance, actions.onInstance, InstanceInput, editable)
                            MeasuredPowerStepper(draft.measuredPowerDbm, editable, actions.onStepMeasuredPower)
                        }
                        BeaconFormat.CUSTOM -> {
                            BeaconField(stringResource(R.string.beacon_company_label), draft.companyId, actions.onCompanyId, CompanyInput, editable)
                            BeaconField(stringResource(R.string.beacon_payload_label), draft.payload, actions.onPayload, PayloadInput, editable, multiLine = true)
                        }
                    }
                }
                PlanNote(state.plan)
            }
        }
    }
}

@Composable
private fun MeasuredPowerStepper(dbm: Int, editable: Boolean, onStep: (Int) -> Unit) {
    StepperRow(
        value = formatSignedDbm(dbm),
        caption = stringResource(R.string.beacon_power_1m_caption),
        onDecrement = { onStep(-1) },
        onIncrement = { onStep(1) },
        canDecrement = editable && dbm > MEASURED_POWER_MIN,
        canIncrement = editable && dbm < MEASURED_POWER_MAX,
    )
}

/** 卡片最后一行：内容哪里不对（警示色，读屏念出来）。内容没问题时不出这一行。 */
@Composable
private fun PlanNote(plan: BeaconPlan) {
    val text = when (plan) {
        is BeaconPlan.Ready -> return
        is BeaconPlan.Invalid -> when (plan.problem) {
            BeaconProblem.UUID_FORMAT -> stringResource(R.string.beacon_problem_uuid)
            BeaconProblem.MAJOR_RANGE -> stringResource(R.string.beacon_problem_major)
            BeaconProblem.MINOR_RANGE -> stringResource(R.string.beacon_problem_minor)
            BeaconProblem.NAMESPACE_FORMAT -> stringResource(R.string.beacon_problem_namespace)
            BeaconProblem.INSTANCE_FORMAT -> stringResource(R.string.beacon_problem_instance)
            BeaconProblem.COMPANY_FORMAT -> stringResource(R.string.beacon_problem_company)
            BeaconProblem.BLOCKED_COMPANY -> stringResource(R.string.beacon_problem_blocked)
            BeaconProblem.PAYLOAD_HEX -> stringResource(R.string.beacon_problem_payload_hex)
            BeaconProblem.PAYLOAD_TOO_LONG -> stringResource(R.string.beacon_problem_payload_long, plan.overBy)
        }
    }
    Text(
        text,
        style = ToolboxTheme.typography.note,
        color = ToolboxTheme.colors.alert,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * 一个输入框：上面一行小字名称，下面浅灰底的单行（或几行）输入。字符由 [transformation] 过滤；
 * 只把用户真的改过的文字交给 [onText]，刚建出来时的初值不回传。
 *
 * @param trailing 放在输入框右边的按钮（「换一个」）。
 */
@Composable
private fun BeaconField(
    label: String,
    initial: String,
    onText: (String) -> Unit,
    transformation: InputTransformation,
    enabled: Boolean,
    numeric: Boolean = false,
    multiLine: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(initial)
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.drop(1).collect { update(it) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = typography.label, color = colors.inkSecondary)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = ToolboxDimens.MinTouchTarget)
                    .clip(ToolboxTheme.shapes.card)
                    .background(colors.track)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (field.text.isEmpty()) {
                    Text(stringResource(R.string.beacon_field_empty), style = typography.bodyStrong, color = colors.inkSecondary)
                }
                BasicTextField(
                    state = field,
                    enabled = enabled,
                    inputTransformation = transformation,
                    textStyle = typography.bodyStrong.copy(color = if (enabled) colors.ink else colors.inkSecondary),
                    lineLimits = if (multiLine) TextFieldLineLimits.MultiLine(maxHeightInLines = 3) else TextFieldLineLimits.SingleLine,
                    cursorBrush = SolidColor(colors.ink),
                    keyboardOptions = KeyboardOptions(
                        capitalization = if (numeric) KeyboardCapitalization.None else KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                        keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Ascii,
                        imeAction = ImeAction.Done,
                    ),
                    onKeyboardAction = KeyboardActionHandler { focus.clearFocus() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = label },
                )
            }
            trailing?.invoke()
        }
    }
}

/** 按纯函数过滤输入框里的字符（过滤规则见 BeaconModel，单元测试覆盖）。 */
private class FilteredInput(private val filter: (String) -> String) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = filter(original)
        if (clean != original) replace(0, length, clean)
    }
}

private val UuidInput = FilteredInput(::filterUuidInput)
private val UInt16Input = FilteredInput(::filterUInt16Input)
private val NamespaceInput = FilteredInput { filterHexInput(it, 20) }
private val InstanceInput = FilteredInput { filterHexInput(it, 12) }
private val CompanyInput = FilteredInput { filterHexInput(it, 4) }
private val PayloadInput = FilteredInput(::filterPayloadInput)

// ── 发射档位 ──

@Composable
private fun TransmitCard(state: BeaconUiState, actions: BeaconActions) {
    val interval = state.draft.interval.ordinal
    val power = state.draft.txPower.ordinal
    // 不写卡片标题；两排选项各带一个小字名称（「极低 / 低 / 中 / 高」单看不知道是什么的档位）
    ControlCard {
        LabeledOptions(
            label = stringResource(R.string.beacon_interval_label),
            labels = stringArrayResource(R.array.beacon_intervals).toList(),
            selectedIndex = interval,
            onSelect = { actions.onInterval(AdvertiseInterval.entries[it]) },
            disabledIndices = if (state.running) AdvertiseInterval.entries.indices.toSet() - interval else emptySet(),
        )
        LabeledOptions(
            label = stringResource(R.string.beacon_power_label),
            labels = stringArrayResource(R.array.beacon_powers).toList(),
            selectedIndex = power,
            onSelect = { actions.onTxPower(AdvertiseTxPower.entries[it]) },
            disabledIndices = if (state.running) AdvertiseTxPower.entries.indices.toSet() - power else emptySet(),
        )
    }
}

@Composable
private fun LabeledOptions(label: String, labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit, disabledIndices: Set<Int>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
        OptionGroup(
            labels = labels,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            modifier = Modifier.fillMaxWidth(),
            disabledIndices = disabledIndices,
        )
    }
}

// ── 字节预览 ──

@Composable
private fun BytesCard(plan: BeaconPlan.Ready) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val hex = plan.bytes.hex()
    val description = stringResource(R.string.beacon_bytes_description, hex)
    // 不写标题和说明：就是将要发出的那串字节，读屏念「将要发出的字节：…」
    ControlCard {
        // 十六进制长串用会换行的 Text，不用单行的 NumericText
        Text(
            hex,
            style = typography.numericCaption,
            color = colors.ink,
            modifier = Modifier.semantics { contentDescription = description },
        )
    }
}

// ── 预览 ──

private val previewDraft = BeaconDraft(
    uuid = "6F1C2A4E-90B3-4D57-A2E8-5B27B7D9F065",
    major = "100",
    minor = "7",
    namespace = "5A3E91C7D20B48F6E1AA",
    instance = "0C7D19E2B4F3",
    payload = "3A 9F 11 C0",
)

private fun previewState(
    draft: BeaconDraft = previewDraft,
    advertiser: AdvertiserState = AdvertiserState.Idle,
    present: Boolean = true,
    bluetoothOn: Boolean = true,
    elapsedSeconds: Long = 0,
) = BeaconUiState(present, bluetoothOn, draft, planBeacon(draft), advertiser, elapsedSeconds, loaded = true, revision = 1)

private val granted = PermissionUiState(AppPermission.BLUETOOTH_ADVERTISE, PermissionStatus.Granted)

@Preview(name = "信标 · iBeacon 未开始", widthDp = 390, heightDp = 1300)
@Composable
private fun BeaconIBeaconPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(), granted, true, BeaconActions())
}

@Preview(name = "信标 · Eddystone 未开始", widthDp = 390, heightDp = 1200)
@Composable
private fun BeaconEddystonePreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(previewDraft.copy(format = BeaconFormat.EDDYSTONE)), granted, true, BeaconActions())
}

@Preview(name = "信标 · 自定义未开始", widthDp = 390, heightDp = 1100)
@Composable
private fun BeaconCustomPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(previewDraft.copy(format = BeaconFormat.CUSTOM)), granted, true, BeaconActions())
}

@Preview(name = "信标 · 广播中", widthDp = 390, heightDp = 1300)
@Composable
private fun BeaconAdvertisingPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(advertiser = AdvertiserState.Advertising(0, -7), elapsedSeconds = 83), granted, true, BeaconActions())
}

@Preview(name = "信标 · 校验不过", widthDp = 390, heightDp = 1100)
@Composable
private fun BeaconInvalidPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(previewDraft.copy(format = BeaconFormat.CUSTOM, companyId = "004C")), granted, true, BeaconActions())
}

@Preview(name = "信标 · 没发出去", widthDp = 390, heightDp = 1400)
@Composable
private fun BeaconFailedPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(advertiser = AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2)), granted, true, BeaconActions())
}

@Preview(name = "信标 · 正在开始", widthDp = 390, heightDp = 1300)
@Composable
private fun BeaconStartingPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(advertiser = AdvertiserState.Starting), granted, true, BeaconActions())
}

@Preview(name = "信标 · 系统停了", widthDp = 390, heightDp = 1400)
@Composable
private fun BeaconPausedPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(advertiser = AdvertiserState.Paused), granted, true, BeaconActions())
}

@Preview(name = "信标 · 不能发广播", widthDp = 390, heightDp = 844)
@Composable
private fun BeaconNoAdvertiserPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(advertiser = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED, 5)), granted, true, BeaconActions())
}

@Preview(name = "信标 · 没权限", widthDp = 390, heightDp = 844)
@Composable
private fun BeaconPromptPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(
        previewState(),
        PermissionUiState(AppPermission.BLUETOOTH_ADVERTISE, PermissionStatus.NotRequested),
        false,
        BeaconActions(),
    )
}

@Preview(name = "信标 · 蓝牙关闭", widthDp = 390, heightDp = 844)
@Composable
private fun BeaconBluetoothOffPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(bluetoothOn = false), granted, true, BeaconActions())
}

@Preview(name = "信标 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun BeaconAbsentPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(present = false, bluetoothOn = false), granted, true, BeaconActions())
}

@Preview(name = "信标 · 360 dp 大字", widthDp = 360, heightDp = 1900, fontScale = 1.3f)
@Composable
private fun BeaconLargeTextPreview() = ToolboxTheme(reducedMotion = true) {
    BeaconScreen(previewState(advertiser = AdvertiserState.Advertising(0, 1), elapsedSeconds = 3725), granted, true, BeaconActions())
}
