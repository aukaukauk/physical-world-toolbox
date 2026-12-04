package dev.toolbox.feature.uwb

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.uwb.UwbManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

/** UWB 测距入口。签名固定，导航图直接调用。 */
@Composable
fun UwbRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel {
        val app = context.applicationContext
        UwbViewModel({ UwbManager.createInstance(app) }, it.hardware.has(Hardware.UWB))
    }
    val state by vm.state.collectAsStateWhenSettled()
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()

    // Android 11 及以下、没有 UWB 硬件：不申请权限，直接说明
    var permission: PermissionUiState? = null
    var onPermissionAction: () -> Unit = {}
    if (vm.usable) {
        val gate = rememberPermissionGate(AppPermission.UWB_RANGING)
        permission = gate.state
        onPermissionAction = gate::performNextAction
        val active = gate.state.isReady && settled && !leaving
        LaunchedEffect(active) { vm.setActive(active) }
    }

    // 退到后台、锁屏、离开页面：立即结束测距
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.stop()
        }
    }

    // 输入框的文字放在页面里：换角色时清空；改了就清掉上次的输入错误
    val peerField = rememberSaveable(state.role, saver = TextFieldState.Saver) { TextFieldState() }
    LaunchedEffect(peerField) {
        snapshotFlow { peerField.text.toString() }.distinctUntilChanged().drop(1).collect { vm.onPeerTextEdited() }
    }
    UwbScreen(
        state = state,
        permission = permission,
        peerField = peerField,
        onPermissionAction = onPermissionAction,
        onBack = nav::back,
        onToggle = { vm.toggle(peerField.text.toString()) },
        onSelectRole = vm::selectRole,
        onRegenerate = vm::regenerate,
        onRetry = vm::retry,
    )
}

/**
 * UWB 测距页面（无状态）。
 *
 * @param permission 「附近设备」（UWB 测距）权限；系统版本太低或没有 UWB 硬件时为 null（不申请）。
 */
@Composable
fun UwbScreen(
    state: UwbUiState,
    permission: PermissionUiState?,
    peerField: TextFieldState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onSelectRole: (UwbRole) -> Unit,
    onRegenerate: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val unsupported = state.support == UwbSupport.TOO_OLD || state.support == UwbSupport.NO_HARDWARE
    val permitted = permission?.isReady == true
    ToolScaffold(
        title = stringResource(R.string.tool_uwb_ranging),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.uwb_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.running) R.string.uwb_stop else R.string.uwb_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.running,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.running || (permitted && state.canStart),
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.uwb_info_title),
                closeContentDescription = stringResource(R.string.uwb_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.uwb_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.uwb_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.uwb_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.uwb_info_failure)),
                ),
            )
        },
    ) {
        // 不能测的几种原因 / 权限提示 / 读数区之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，测距读数不触发。
        // 带着当时的权限状态和页面状态，退场的那一份照旧画退场前的样子
        val panel = when {
            state.support == UwbSupport.TOO_OLD -> UwbPanel.TOO_OLD
            state.support == UwbSupport.NO_HARDWARE -> UwbPanel.NO_HARDWARE
            permission != null && !permission.isReady -> UwbPanel.PROMPT
            state.support == UwbSupport.SERVICE_UNAVAILABLE -> UwbPanel.SERVICE_UNAVAILABLE
            state.support == UwbSupport.UWB_OFF -> UwbPanel.UWB_OFF
            state.support == UwbSupport.ERROR -> UwbPanel.ERROR
            else -> UwbPanel.READING
        }
        PanelSwap(target = UwbPanelTarget(panel, permission, state), key = { it.kind }) { shown ->
            val shownState = shown.state
            when (shown.kind) {
                UwbPanel.TOO_OLD -> MessagePanel(stringResource(R.string.uwb_too_old))
                UwbPanel.NO_HARDWARE -> MessagePanel(stringResource(R.string.uwb_no_hardware))
                UwbPanel.PROMPT -> shown.permission?.let {
                    PermissionPrompt(
                        state = it,
                        rationale = stringResource(R.string.uwb_rationale),
                        onAction = onPermissionAction,
                        containerColor = category.container,
                    )
                }
                UwbPanel.SERVICE_UNAVAILABLE -> MessagePanel(stringResource(R.string.uwb_service_unavailable), onRetry)
                UwbPanel.UWB_OFF -> MessagePanel(stringResource(R.string.uwb_off), onRetry)
                UwbPanel.ERROR -> MessagePanel(
                    shownState.problemDetail?.let { stringResource(R.string.uwb_error_detail, it) } ?: stringResource(R.string.uwb_error),
                    onRetry,
                )
                UwbPanel.READING -> ReadingPanel(shownState)
            }
        }
        ReadingCards(state.takeUnless { unsupported })
        if (!unsupported && permitted) {
            PairingCard(state, peerField, onSelectRole, onRegenerate, onToggle)
            NoteBar(
                text = stringResource(R.string.uwb_caution),
                label = stringResource(R.string.ui_note_caution),
                tone = NoteTone.Caution,
            )
        }
        NoteBar(text = stringResource(R.string.uwb_reference), label = stringResource(R.string.ui_note_reference))
    }
}

/** 主读数区放什么。 */
private enum class UwbPanel { TOO_OLD, NO_HARDWARE, PROMPT, SERVICE_UNAVAILABLE, UWB_OFF, ERROR, READING }

/** 主读数区换内容时带上画这一份要用的数据，退场的那份照旧画旧的。 */
private data class UwbPanelTarget(val kind: UwbPanel, val permission: PermissionUiState?, val state: UwbUiState)

/** 本机不能测时代替读数区的一段说明，需要时带「重试」。 */
@Composable
private fun MessagePanel(text: String, onRetry: (() -> Unit)? = null) {
    val colors = ToolboxTheme.colors
    InstrumentPanel(containerColor = Category.SIZE_ANGLE.color.container, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(text, style = ToolboxTheme.typography.cardTitle, color = colors.ink)
        if (onRetry != null) {
            SmallPillButton(text = stringResource(R.string.uwb_retry), onClick = onRetry, containerColor = colors.card)
        }
    }
}

/** 分类色主读数区：状态、距离、方位、方向表盘，下面一句当前状态的说明。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadingPanel(state: UwbUiState) {
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val reading = state.reading
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            val (chip, tone) = chip(state)
            StatusChip(stringResource(chip), tone = tone)
            Text(stringResource(R.string.uwb_needs_peer), style = typography.sectionLabel, color = category.onContainerSecondary)
        }
        val distance = UwbFormat.distance(reading?.distanceMeters) ?: missing
        val description = stringResource(R.string.uwb_distance_description, distance)
        HeroReading(
            value = distance,
            unit = stringResource(R.string.uwb_unit_meters),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        val azimuth = UwbFormat.azimuth(reading?.azimuthDegrees)
        val azimuthUnsupported = state.local?.azimuthSupported == false
        Text(
            text = if (azimuthUnsupported) {
                stringResource(R.string.uwb_azimuth_unsupported)
            } else {
                stringResource(R.string.uwb_azimuth, azimuth ?: missing)
            },
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
        statusText(state)?.let { Text(it, style = typography.bodyStrong, color = colors.ink) }
        AzimuthDial(
            azimuth = reading?.azimuthDegrees?.takeUnless { azimuthUnsupported },
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
    }
}

private fun chip(state: UwbUiState): Pair<Int, ChipTone> = when (state.phase) {
    UwbPhase.STARTING -> R.string.uwb_chip_waiting to ChipTone.Ink
    UwbPhase.RANGING -> R.string.uwb_chip_ranging to ChipTone.Ink
    UwbPhase.PEER_LOST -> R.string.uwb_chip_peer_lost to ChipTone.Alert
    UwbPhase.FAILED -> R.string.uwb_chip_failed to ChipTone.Alert
    UwbPhase.IDLE -> when {
        state.local == null -> R.string.uwb_chip_preparing
        state.reading != null -> R.string.uwb_chip_stopped
        else -> R.string.uwb_chip_idle
    } to ChipTone.Ink
}

/** 读数区里的一句说明：等对端、对端丢失、失败原因。测距正常时不写。 */
@Composable
private fun statusText(state: UwbUiState): String? = when (state.phase) {
    UwbPhase.STARTING -> stringResource(R.string.uwb_status_waiting)
    UwbPhase.PEER_LOST -> stringResource(R.string.uwb_status_peer_lost)
    UwbPhase.FAILED -> state.startProblem?.let { stringResource(problemText(it)) }
        ?: stringResource(failureText(state.failure ?: UwbFailure.UNKNOWN))
    UwbPhase.IDLE -> if (state.local != null && state.reading == null) stringResource(R.string.uwb_status_idle) else null
    UwbPhase.RANGING -> null
}

private fun failureText(failure: UwbFailure): Int = when (failure) {
    UwbFailure.UNKNOWN -> R.string.uwb_failure_unknown
    UwbFailure.BAD_PARAMETERS -> R.string.uwb_failure_bad_parameters
    UwbFailure.FAILED_TO_START -> R.string.uwb_failure_failed_to_start
    UwbFailure.STOPPED_BY_PEER -> R.string.uwb_failure_stopped_by_peer
    UwbFailure.STOPPED_BY_LOCAL -> R.string.uwb_failure_stopped_by_local
    UwbFailure.SYSTEM_POLICY -> R.string.uwb_failure_system_policy
    UwbFailure.MAX_RETRY -> R.string.uwb_failure_max_retry
}

private fun problemText(problem: UwbProblem): Int = when (problem) {
    UwbProblem.NO_HARDWARE -> R.string.uwb_problem_no_hardware
    UwbProblem.SERVICE_UNAVAILABLE -> R.string.uwb_problem_service
    UwbProblem.UWB_OFF -> R.string.uwb_problem_off
    UwbProblem.PERMISSION -> R.string.uwb_problem_permission
    UwbProblem.ALREADY_RUNNING -> R.string.uwb_problem_already_running
    UwbProblem.BAD_PARAMETERS -> R.string.uwb_failure_bad_parameters
    UwbProblem.UNKNOWN -> R.string.uwb_failure_unknown
}

/**
 * 方向表盘（原型的 150 dp 圆环 + 指针）：指针从圆心指向对端，方位角顺时针为正。没有方位读数时只画圆环和圆心。
 * 读数每秒只有几次到十几次，指针用 `readingSettle` 过一下，不跳。
 */
@Composable
private fun AzimuthDial(azimuth: Float?, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val angle by animateFloatAsState(azimuth ?: 0f, ToolboxTheme.motion.readingSettle(), label = "uwb-azimuth")
    val text = UwbFormat.azimuth(azimuth)
    val description = if (text != null) {
        stringResource(R.string.uwb_dial_description, text)
    } else {
        stringResource(R.string.uwb_dial_description_none)
    }
    val hasAzimuth = azimuth != null
    // 指针在读数过渡中每帧重画：圆环的线样和几个尺寸只跟大小有关，放进绘制缓存，不每帧新建 Stroke
    Spacer(
        modifier
            .size(DialSize)
            .clearAndSetSemantics { contentDescription = description }
            .drawWithCache {
                val ring = RingWidth.toPx()
                val ringStroke = Stroke(ring)
                val radius = size.minDimension / 2f
                val needle = NeedleWidth.toPx()
                val needleLength = NeedleLength.toPx()
                onDrawBehind {
                    drawCircle(colors.guide, radius = radius - ring / 2f, style = ringStroke)
                    if (hasAzimuth) {
                        rotate(angle) {
                            drawLine(
                                color = colors.ink,
                                start = center,
                                end = Offset(center.x, center.y - needleLength + needle / 2f),
                                strokeWidth = needle,
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                    drawCircle(colors.ink, radius = needle / 2f, center = center)
                }
            },
    )
}

/** 三张读数卡：仰角、上次读数多久以前、实测刷新率。 */
@Composable
private fun ReadingCards(state: UwbUiState?) {
    val missing = stringResource(R.string.value_missing)
    val reading = state?.reading
    ReadingCardRow {
        val elevationUnsupported = state?.local?.elevationSupported == false
        ReadingCard(
            label = stringResource(R.string.uwb_elevation),
            value = UwbFormat.elevation(reading?.elevationDegrees) ?: missing,
            dark = true,
            size = ReadingCardSize.Small,
            caption = if (elevationUnsupported) stringResource(R.string.uwb_elevation_unsupported) else null,
        )
        val age = UwbFormat.age(state?.ageNanos)
        ReadingCard(
            label = stringResource(R.string.uwb_age),
            value = age?.let { stringResource(R.string.uwb_age_value, it) } ?: missing,
            size = ReadingCardSize.Small,
            caption = if (age != null) stringResource(R.string.uwb_age_caption) else null,
        )
        ReadingCard(
            label = stringResource(R.string.uwb_rate),
            value = UwbFormat.rate(state?.rateHz)?.let { stringResource(R.string.uwb_rate_value, it) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 配对卡：选角色、显示本机要给对方输入的内容、输入对方显示的内容。 */
@Composable
private fun PairingCard(
    state: UwbUiState,
    peerField: TextFieldState,
    onSelectRole: (UwbRole) -> Unit,
    onRegenerate: () -> Unit,
    onSubmit: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val focus = LocalFocusManager.current
    val local = state.local
    val ready = state.support == UwbSupport.READY
    ControlCard(
        title = stringResource(R.string.uwb_pairing_title),
        trailing = {
            SmallPillButton(
                text = stringResource(R.string.uwb_regenerate),
                onClick = onRegenerate,
                enabled = local != null && !state.running,
                containerColor = colors.track,
            )
        },
    ) {
        OptionGroup(
            labels = listOf(stringResource(R.string.uwb_role_controller), stringResource(R.string.uwb_role_controlee)),
            selectedIndex = state.role.ordinal,
            onSelect = { onSelectRole(UwbRole.entries[it]) },
            disabledIndices = if (state.running) setOf(1 - state.role.ordinal) else emptySet(),
        )
        Text(stringResource(R.string.uwb_pairing_steps), style = typography.note, color = colors.inkSecondary)
        when {
            local != null -> LocalInfo(local)
            state.support == UwbSupport.CHECKING ->
                Text(stringResource(R.string.uwb_local_preparing), style = typography.bodyStrong, color = colors.inkSecondary)
            else -> Text(stringResource(R.string.uwb_local_unavailable), style = typography.bodyStrong, color = colors.inkSecondary)
        }
        val controller = state.role == UwbRole.CONTROLLER
        val label = stringResource(if (controller) R.string.uwb_controller_input else R.string.uwb_controlee_input)
        Text(label, style = typography.label, color = colors.inkSecondary)
        Box(
            Modifier
                .fillMaxWidth()
                .clip(ToolboxTheme.shapes.card)
                .background(colors.track)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (peerField.text.isEmpty()) {
                Text(
                    stringResource(if (controller) R.string.uwb_controller_input_hint else R.string.uwb_controlee_input_hint),
                    style = typography.bodyStrong,
                    color = colors.inkSecondary,
                )
            }
            BasicTextField(
                state = peerField,
                enabled = ready && !state.running,
                inputTransformation = PeerInputTransformation,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = typography.readingInline.copy(color = colors.ink),
                cursorBrush = SolidColor(colors.ink),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                    imeAction = ImeAction.Go,
                ),
                onKeyboardAction = {
                    focus.clearFocus()
                    onSubmit()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = label },
            )
        }
        state.inputError?.let {
            Text(stringResource(inputErrorText(it, controller)), style = typography.bodyStrong, color = colors.alert)
        }
    }
}

/** 本机要给对方输入的内容：发起方是配对码（和各项参数），响应方是本机地址。 */
@Composable
private fun LocalInfo(local: UwbLocal) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val code = local.pairingCode
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(if (code != null) R.string.uwb_controller_show else R.string.uwb_controlee_show),
            style = typography.label,
            color = colors.inkSecondary,
        )
        NumericText(code ?: local.addressText, style = typography.readingCardLarge, color = colors.ink, modifier = Modifier.fillMaxWidth())
        if (code != null && local.channel != null && local.preamble != null && local.sessionCode != null) {
            Text(
                stringResource(
                    R.string.uwb_controller_details,
                    local.addressText,
                    local.channel,
                    local.preamble,
                    UwbPairing.formatSessionCode(local.sessionCode),
                ),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
    }
}

private fun inputErrorText(error: UwbPairing.InputError, controller: Boolean): Int = when (error) {
    UwbPairing.InputError.EMPTY -> R.string.uwb_input_empty
    UwbPairing.InputError.BAD_CHARACTERS -> R.string.uwb_input_bad_characters
    UwbPairing.InputError.BAD_LENGTH -> if (controller) R.string.uwb_input_bad_length_address else R.string.uwb_input_bad_length_code
    UwbPairing.InputError.BAD_CHANNEL -> R.string.uwb_input_bad_channel
    UwbPairing.InputError.BAD_PREAMBLE -> R.string.uwb_input_bad_preamble
    UwbPairing.InputError.SAME_AS_LOCAL -> R.string.uwb_input_same_as_local
}

/** 只留十六进制和分隔符、转大写、限长（[UwbPairing.filterInput]）。 */
private object PeerInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = UwbPairing.filterInput(original)
        if (clean != original) replace(0, length, clean)
    }
}

private val DialSize = 150.dp
private val RingWidth = 4.dp
private val NeedleWidth = 10.dp
private val NeedleLength = 55.dp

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
        label = "uwb-panel",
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

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.UWB_RANGING, PermissionStatus.Granted)
private val controllerLocal = UwbLocal(UwbRole.CONTROLLER, "A1B2", channel = 9, preamble = 10, sessionCode = 4821)
private val controleeLocal = UwbLocal(UwbRole.CONTROLEE, "C3D4")
private val sampleReading = UwbReading(1.86f, 12f, 4f, receivedNanos = 0L)

@Composable
private fun UwbPreview(state: UwbUiState, permission: PermissionUiState? = granted, peerText: String = "") {
    ToolboxTheme(reducedMotion = true) {
        UwbScreen(state, permission, remember { TextFieldState(peerText) }, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "测距中 · 发起方", widthDp = 390, heightDp = 1500)
@Composable
private fun UwbRangingPreview() = UwbPreview(
    UwbUiState(
        support = UwbSupport.READY, local = controllerLocal, phase = UwbPhase.RANGING,
        reading = sampleReading, ageNanos = 100_000_000L, rateHz = 9.6,
    ),
    peerText = "C3D4",
)

@Preview(name = "响应方 · 输入错误 · 360 dp 大字", widthDp = 360, heightDp = 1700, fontScale = 1.3f)
@Composable
private fun UwbControleePreview() = UwbPreview(
    UwbUiState(
        support = UwbSupport.READY, role = UwbRole.CONTROLEE, local = controleeLocal,
        inputError = UwbPairing.InputError.BAD_LENGTH,
    ),
    peerText = "A1B2 0910 48",
)

@Preview(name = "对端丢失 · 只报距离", widthDp = 390, heightDp = 1500)
@Composable
private fun UwbPeerLostPreview() = UwbPreview(
    UwbUiState(
        support = UwbSupport.READY,
        local = controllerLocal.copy(azimuthSupported = false, elevationSupported = false),
        phase = UwbPhase.PEER_LOST,
        reading = UwbReading(3.42f, null, null, 0L),
        ageNanos = 4_300_000_000L,
    ),
    peerText = "C3D4",
)

@Preview(name = "失败 · 收不到回应", widthDp = 390, heightDp = 1500)
@Composable
private fun UwbFailedPreview() = UwbPreview(
    UwbUiState(support = UwbSupport.READY, local = controllerLocal, phase = UwbPhase.FAILED, failure = UwbFailure.MAX_RETRY),
)

@Preview(name = "UWB 已关闭", widthDp = 390, heightDp = 1200)
@Composable
private fun UwbOffPreview() = UwbPreview(UwbUiState(support = UwbSupport.UWB_OFF))

@Preview(name = "Play 服务不可用", widthDp = 390, heightDp = 1200)
@Composable
private fun UwbServicePreview() = UwbPreview(UwbUiState(support = UwbSupport.SERVICE_UNAVAILABLE))

@Preview(name = "没有权限", widthDp = 390, heightDp = 1000)
@Composable
private fun UwbPermissionPreview() = UwbPreview(
    UwbUiState(),
    permission = PermissionUiState(AppPermission.UWB_RANGING, PermissionStatus.NotRequested),
)

@Preview(name = "本机不支持", widthDp = 390, heightDp = 900)
@Composable
private fun UwbNoHardwarePreview() = UwbPreview(UwbUiState(support = UwbSupport.NO_HARDWARE), permission = null)

@Preview(name = "系统版本太低", widthDp = 390, heightDp = 900)
@Composable
private fun UwbTooOldPreview() = UwbPreview(UwbUiState(support = UwbSupport.TOO_OLD), permission = null)
