package dev.toolbox.feature.irremote

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.ir.IrKey
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProtocol
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.irlibrary.IrLibraryActions
import dev.toolbox.feature.irlibrary.IrLibraryContent
import dev.toolbox.feature.irlibrary.IrLibraryUiState
import dev.toolbox.feature.irlibrary.libraryBarSpec
import dev.toolbox.feature.irlibrary.rememberIrLibraryActions
import dev.toolbox.feature.irlibrary.rememberIrLibraryViewModel
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressScale
import dev.toolbox.ui.theme.SmoothCornerShape
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 红外遥控入口。签名固定，导航图直接调用。 */
@Composable
fun IrRemoteRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { IrRemoteViewModel(context) }
    val state by vm.state.collectAsStateWithLifecycle()
    // 「导入」这一来源：已导入的遥控器、宏和定时
    val libraryVm = rememberIrLibraryViewModel()
    val library by libraryVm.state.collectAsStateWithLifecycle()

    // 退到后台、锁屏、离开页面：停掉正在发的，清空排队的；导入来源的宏和定时一起停
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm, libraryVm) {
        val stop = {
            vm.stopAll()
            libraryVm.stopAll()
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            stop()
        }
    }
    // 宏在执行、定时在走时保持亮屏：熄屏就会退到后台、停止
    KeepScreenOn(library.keepAwake)
    // 在导入的遥控器里时，返回键和顶栏返回先回到遥控器列表
    val inImportedRemote = state.mode == IrMode.LIBRARY && library.open != null
    BackHandler(enabled = inImportedRemote) { libraryVm.closeRemote() }

    IrRemoteScreen(
        state = state,
        library = library,
        libraryActions = rememberIrLibraryActions(libraryVm),
        actions = IrRemoteActions(
            onBack = { if (inImportedRemote) libraryVm.closeRemote() else nav.back() },
            onSelectMode = { mode ->
                // 离开「导入」时让它那一边停下；内置这一边由 selectMode 自己停
                if (mode != IrMode.LIBRARY) libraryVm.stopAll()
                vm.selectMode(mode)
            },
            onKeyDown = vm::pressKey,
            onKeyUp = vm::releaseKey,
            onKeyCancel = vm::cancelKey,
            onKeyTap = vm::tapKey,
            onNextProfile = vm::nextProfile,
            onProtocol = vm::selectProtocol,
            onBase = vm::selectBase,
            onAddress = vm::setAddress,
            onCommand = vm::setCommand,
            onProntoText = vm::setProntoText,
            onProntoSample = vm::fillProntoSample,
            onSend = vm::sendOnce,
        ),
    )
}

/** 页面的回调，打包成一个对象，预览里用 [IrRemoteActions.Noop]。 */
data class IrRemoteActions(
    val onBack: () -> Unit,
    val onSelectMode: (IrMode) -> Unit,
    val onKeyDown: (IrKey) -> Unit,
    val onKeyUp: () -> Unit,
    val onKeyCancel: () -> Unit,
    val onKeyTap: (IrKey) -> Unit,
    val onNextProfile: () -> Unit,
    val onProtocol: (IrProtocol) -> Unit,
    val onBase: (NumberBase) -> Unit,
    val onAddress: (String) -> Unit,
    val onCommand: (String) -> Unit,
    val onProntoText: (String) -> Unit,
    val onProntoSample: () -> Unit,
    val onSend: () -> Unit,
) {
    companion object {
        val Noop = IrRemoteActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

/**
 * 红外遥控页面（无状态）。最上面一排选码的来源：内置键表、导入的遥控器文件、自定义码、Pronto 码。
 * 内置键表的版式照设计稿：分类色遥控器面板 + 三格读数 + 限制说明 + 底部「切换设备」。
 * 「导入」的内容在 [IrLibraryContent]：进了某个导入的遥控器（它有自己的按键 / 宏 / 定时页签）后，
 * 来源切换收起，返回才回到列表。
 *
 * @param library 「导入」这一来源的状态；[libraryActions] 是它的回调。
 */
@Composable
fun IrRemoteScreen(
    state: IrRemoteUiState,
    actions: IrRemoteActions,
    library: IrLibraryUiState,
    libraryActions: IrLibraryActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val inImportedRemote = state.mode == IrMode.LIBRARY && library.open != null
    val bar = barSpec(state, actions, library, libraryActions)
    ToolScaffold(
        title = stringResource(R.string.tool_ir_remote),
        onBack = actions.onBack,
        backContentDescription = stringResource(if (inImportedRemote) R.string.irlibrary_back_to_list else R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.irremote_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.hasEmitter || bar == null) null else {
            { BottomBar(bar) }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.irremote_info_title),
                closeContentDescription = stringResource(R.string.irremote_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.irremote_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.irremote_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.irremote_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.irremote_info_failure)),
                ),
            )
        },
    ) {
        if (!state.hasEmitter) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.irremote_no_emitter_chip), tone = ChipTone.Alert)
                Text(stringResource(R.string.irremote_no_emitter), style = ToolboxTheme.typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.irremote_limits), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        val gap = ToolboxDimens.SectionGapCompact
        // 来源切换和下面的内容放在同一个子项里：切换收起时连它下面的间距一起收，页面不留一道空隙
        Column(Modifier.fillMaxWidth()) {
            AnimatedVisibility(visible = !inImportedRemote, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                Column {
                    SegmentedToggle(
                        labels = stringArrayResource(R.array.irremote_modes).toList(),
                        selectedIndex = state.mode.ordinal,
                        onSelect = { actions.onSelectMode(IrMode.entries[it]) },
                    )
                    Spacer(Modifier.height(gap))
                }
            }
            // 换来源（用户点的）时旧的一组淡出、新的一组淡入，高度平滑过渡；只按来源过渡，发送状态变化不触发
            AnimatedContent(
                targetState = state.mode,
                modifier = Modifier.fillMaxWidth(),
                transitionSpec = { motion.contentSwap() },
                label = "irremote-mode",
            ) { mode ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    if (mode == IrMode.LIBRARY) {
                        // 频段、限制和用法的说明在它自己的列表那一层里
                        IrLibraryContent(library, libraryActions)
                    } else {
                        BuiltInContent(mode, state, actions)
                    }
                }
            }
        }
    }
}

/** 内置键表、自定义码、Pronto 码三种来源的内容，和它们共用的三条说明。 */
@Composable
private fun BuiltInContent(mode: IrMode, state: IrRemoteUiState, actions: IrRemoteActions) {
    val gap = ToolboxDimens.SectionGapCompact
    // 发送失败的说明连同上面的间距一起展开、收起
    FollowedBy(
        value = state.failure,
        gap = gap,
        above = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                when (mode) {
                    IrMode.REMOTE -> RemoteSection(state, actions)
                    IrMode.CUSTOM -> CustomSection(state, actions)
                    IrMode.PRONTO -> ProntoSection(state, actions)
                    IrMode.LIBRARY -> Unit
                }
            }
        },
    ) {
        NoteBar(text = stringResource(R.string.irremote_failure, it), tone = NoteTone.Caution)
    }
    NoteBar(
        text = if (state.carrierRanges.isEmpty()) {
            stringResource(R.string.irremote_ranges_none)
        } else {
            stringResource(R.string.irremote_ranges, formatRanges(state.carrierRanges))
        },
        label = stringResource(R.string.irremote_ranges_label),
    )
    NoteBar(text = stringResource(R.string.irremote_limits), label = stringResource(R.string.ui_note_limit))
    NoteBar(text = stringResource(R.string.irremote_usage), label = stringResource(R.string.ui_note_usage))
}

/**
 * 底栏的主按钮，和旁边可选的「取消」。四种来源共用一个 [ToolActionRow] 调用点，换来源时按钮原地换字。
 *
 * @property text 按钮文字的字符串资源。
 */
private data class BarSpec(
    val text: Int,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val active: Boolean = false,
    val onCancel: (() -> Unit)? = null,
)

/** 底栏放什么；没有底栏时为 null（导入的遥控器的按键页签）。 */
private fun barSpec(
    state: IrRemoteUiState,
    actions: IrRemoteActions,
    library: IrLibraryUiState,
    libraryActions: IrLibraryActions,
): BarSpec? = when (state.mode) {
    IrMode.REMOTE -> BarSpec(R.string.irremote_switch_profile, actions.onNextProfile)
    IrMode.LIBRARY -> libraryBarSpec(library, libraryActions)?.let { BarSpec(it.text, it.onClick, it.enabled, it.active, it.onCancel) }
    IrMode.CUSTOM, IrMode.PRONTO -> BarSpec(
        if (state.sending) R.string.irremote_sending_button else R.string.irremote_send,
        actions.onSend,
        enabled = state.canSendOnce,
        active = state.sending,
    )
}

@Composable
private fun BottomBar(bar: BarSpec) {
    val category = Category.LIGHT_COLOR.color
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(bar.text),
                onClick = bar.onClick,
                modifier = Modifier.fillMaxWidth(),
                active = bar.active,
                activeContainerColor = category.container,
                activeContentColor = ToolboxTheme.colors.ink,
                enabled = bar.enabled,
            )
        },
        secondary = if (bar.onCancel != null) {
            { SecondaryActionButton(stringResource(R.string.irlibrary_cancel), bar.onCancel) }
        } else {
            null
        },
    )
}

// ── 遥控器 ──

@Composable
private fun RemoteSection(state: IrRemoteUiState, actions: IrRemoteActions) {
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val profile = state.profile
    val block = state.remoteBlock
    val keysEnabled = block == null
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // 标签可以用到右边状态以外的全部宽度，放不下才折行；状态贴右
            StatusChip(
                stringResource(R.string.irremote_profile_chip, profile.brand, profile.deviceKind, profileModel(profile.id)),
                modifier = Modifier.weight(1f, fill = false),
            )
            Text(
                text = if (state.sending) stringResource(R.string.irremote_sending) else "",
                style = typography.bodyStrong,
                color = category.onContainerSecondary,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (block != null) {
            Text(blockText(block, state.carrierRanges), style = typography.bodyStrong, color = colors.ink)
        }
        KeyGrid(state.layout.main, state.sendingKey, keysEnabled, actions)
        if (state.layout.digits.isNotEmpty()) {
            Text(stringResource(R.string.irremote_digits), style = typography.label, color = category.onContainerSecondary)
            KeyGrid(state.layout.digits, state.sendingKey, keysEnabled, actions)
        }
    }
    val families = stringArrayResource(R.array.irremote_families)
    val family = profileFamily(profile)
    ReadingCardRow {
        ReadingCard(
            stringResource(R.string.irremote_reading_protocol),
            family?.let { families[it.ordinal] } ?: stringResource(R.string.value_missing),
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.irremote_reading_carrier),
            state.profileCarriers.joinToString(" / ") { formatKhz(it) }.ifEmpty { stringResource(R.string.value_missing) },
            caption = "kHz",
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            stringResource(R.string.irremote_reading_library),
            stringResource(R.string.irremote_library_value),
            size = ReadingCardSize.Small,
        )
    }
}

/** 「sony-kdl-46w905a」→「KDL-46W905A」。 */
internal fun profileModel(id: String): String = id.substringAfter('-').uppercase(java.util.Locale.ROOT)

/** 三列的按键格；[cells] 里的 null 是空位。 */
@Composable
private fun KeyGrid(cells: List<KeyCell?>, sendingKey: IrKey?, enabled: Boolean, actions: IrRemoteActions) {
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
        cells.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                row.forEach { cell ->
                    Box(Modifier.weight(1f)) {
                        if (cell != null) {
                            RemoteKey(
                                cell = cell,
                                enabled = enabled && cell.available,
                                flashing = cell.key == sendingKey,
                                actions = actions,
                            )
                        }
                    }
                }
            }
        }
    }
}

private val KeyShape = SmoothCornerShape(20.dp)

/**
 * 一个遥控器按键，54 dp 高、圆角 20。电源和 OK 是深底白字，其他是浅一层的深色。
 * 点一下在松手时发（按下不到 [PRESS_START_DELAY_MILLIS] 就松手）；按住到这个时刻发首帧，再由 ViewModel 按协议重复，
 * 松手（或手指滑走、被系统取消）就停。手指落在键上划动滚动页面时手势被取消，一帧都不发。
 * 正在发射时颜色反一下，作为轻的视觉反馈。
 */
@Composable
private fun RemoteKey(cell: KeyCell, enabled: Boolean, flashing: Boolean, actions: IrRemoteActions) {
    val colors = ToolboxTheme.colors
    val strong = cell.key == IrKey.POWER || cell.key == IrKey.OK
    val (label, spoken) = keyText(cell.key)
    val description = if (cell.available) spoken else stringResource(R.string.irremote_key_unavailable, spoken)
    val isEnabled by rememberUpdatedState(enabled)
    val down by rememberUpdatedState(actions.onKeyDown)
    val up by rememberUpdatedState(actions.onKeyUp)
    val cancelPress by rememberUpdatedState(actions.onKeyCancel)
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> colors.ink.copy(alpha = 0.05f)
            flashing -> if (strong) colors.card else colors.inkFill
            strong -> colors.inkFill
            else -> colors.ink.copy(alpha = 0.1f)
        },
        animationSpec = ToolboxTheme.motion.controlColor(),
        label = "ir-key",
    )
    val fg = when {
        !enabled -> colors.ink.copy(alpha = 0.3f)
        flashing -> if (strong) colors.ink else colors.onInk
        strong -> colors.onInk
        else -> colors.ink
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .semantics {
                role = Role.Button
                contentDescription = description
                if (!enabled) disabled()
                onClick {
                    if (isEnabled) actions.onKeyTap(cell.key)
                    isEnabled
                }
            }
            .pointerInput(cell.key) {
                awaitEachGesture {
                    val first = awaitFirstDown()
                    if (!isEnabled) return@awaitEachGesture
                    first.consume()
                    val press = PressInteraction.Press(first.position)
                    interaction.tryEmit(press)
                    // 首帧由 ViewModel 等一下再发（PRESS_START_DELAY_MILLIS）：这段时间里页面滚动抢走手势
                    // （waitForUpOrCancellation 返回 null）就一帧不发
                    down(cell.key)
                    var release: PointerInputChange? = null
                    try {
                        release = waitForUpOrCancellation()
                    } finally {
                        if (release != null) up() else cancelPress()
                    }
                    interaction.tryEmit(if (release != null) PressInteraction.Release(press) else PressInteraction.Cancel(press))
                }
            }
            .pressScale(interaction)
            .clip(KeyShape)
            .background(bg)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = ToolboxTheme.typography.secondaryButton, color = fg, textAlign = TextAlign.Center, maxLines = 1)
    }
}

/** 按键面板上的字和读屏念的字。 */
@Composable
private fun keyText(key: IrKey): Pair<String, String> {
    fun digit(n: Int) = n.toString() to n.toString()
    return when (key) {
        IrKey.POWER -> stringResource(R.string.irremote_key_power).let { it to it }
        IrKey.MUTE -> stringResource(R.string.irremote_key_mute).let { it to it }
        IrKey.INPUT -> stringResource(R.string.irremote_key_input).let { it to it }
        IrKey.VOLUME_UP -> stringResource(R.string.irremote_key_volume_up) to stringResource(R.string.irremote_key_volume_up_description)
        IrKey.VOLUME_DOWN -> stringResource(R.string.irremote_key_volume_down) to stringResource(R.string.irremote_key_volume_down_description)
        IrKey.CHANNEL_UP -> stringResource(R.string.irremote_key_channel_up) to stringResource(R.string.irremote_key_channel_up_description)
        IrKey.CHANNEL_DOWN -> stringResource(R.string.irremote_key_channel_down) to stringResource(R.string.irremote_key_channel_down_description)
        IrKey.UP -> stringResource(R.string.irremote_key_up) to stringResource(R.string.irremote_key_up_description)
        IrKey.DOWN -> stringResource(R.string.irremote_key_down) to stringResource(R.string.irremote_key_down_description)
        IrKey.LEFT -> stringResource(R.string.irremote_key_left) to stringResource(R.string.irremote_key_left_description)
        IrKey.RIGHT -> stringResource(R.string.irremote_key_right) to stringResource(R.string.irremote_key_right_description)
        IrKey.OK -> stringResource(R.string.irremote_key_ok) to stringResource(R.string.irremote_key_ok_description)
        IrKey.BACK -> stringResource(R.string.irremote_key_back).let { it to it }
        IrKey.HOME -> stringResource(R.string.irremote_key_home).let { it to it }
        IrKey.MENU -> stringResource(R.string.irremote_key_menu).let { it to it }
        IrKey.DIGIT_0 -> digit(0)
        IrKey.DIGIT_1 -> digit(1)
        IrKey.DIGIT_2 -> digit(2)
        IrKey.DIGIT_3 -> digit(3)
        IrKey.DIGIT_4 -> digit(4)
        IrKey.DIGIT_5 -> digit(5)
        IrKey.DIGIT_6 -> digit(6)
        IrKey.DIGIT_7 -> digit(7)
        IrKey.DIGIT_8 -> digit(8)
        IrKey.DIGIT_9 -> digit(9)
    }
}

// ── 自定义码 ──

@Composable
private fun CustomSection(state: IrRemoteUiState, actions: IrRemoteActions) {
    val custom = state.custom
    val protocolNames = stringArrayResource(R.array.irremote_protocols)
    ControlCard(title = stringResource(R.string.irremote_protocol_title)) {
        PROTOCOL_ROWS.forEach { row ->
            OptionGroup(
                labels = row.map { protocolNames[it.ordinal] },
                selectedIndex = row.indexOf(custom.protocol),
                onSelect = { actions.onProtocol(row[it]) },
            )
        }
    }
    ControlCard(title = stringResource(R.string.irremote_fields_title)) {
        OptionGroup(
            labels = stringArrayResource(R.array.irremote_bases).toList(),
            selectedIndex = custom.base.ordinal,
            onSelect = { actions.onBase(NumberBase.entries[it]) },
        )
        // 换进制时 ViewModel 把值改写成新进制，输入框跟着重建
        key(custom.base) {
            NumberField(
                label = stringResource(R.string.irremote_address),
                text = custom.address,
                base = custom.base,
                bits = custom.addressBits,
                result = custom.addressResult,
                onText = actions.onAddress,
            )
            NumberField(
                label = stringResource(R.string.irremote_command),
                text = custom.command,
                base = custom.base,
                bits = custom.commandBits,
                result = custom.commandResult,
                onText = actions.onCommand,
            )
        }
    }
    val pattern = state.customPattern
    ReadingCardRow {
        ReadingCard(stringResource(R.string.irremote_reading_protocol), protocolNames[custom.protocol.ordinal], size = ReadingCardSize.Small, numeric = false)
        PatternReadings(pattern, pulses = false)
    }
    PlanNotes(state.customPlan, state.carrierRanges)
    NoteBar(text = stringResource(R.string.irremote_custom_hint), label = stringResource(R.string.ui_note_usage))
}

/** 载波、时长两格（[pulses] 为 true 时再加脉冲数）；没有波形时显示「—」。 */
@Composable
private fun PatternReadings(pattern: IrPattern?, pulses: Boolean) {
    val missing = stringResource(R.string.value_missing)
    ReadingCard(
        stringResource(R.string.irremote_reading_carrier),
        pattern?.let { formatKhz(it.carrierHz) } ?: missing,
        caption = "kHz",
        size = ReadingCardSize.Small,
    )
    ReadingCard(
        stringResource(R.string.irremote_reading_duration),
        pattern?.let { formatMillis(it.totalMicros) } ?: missing,
        size = ReadingCardSize.Small,
    )
    if (pulses) {
        ReadingCard(
            stringResource(R.string.irremote_reading_pulses),
            pattern?.let { markCount(it).toString() } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 发不了的原因，或者载波被挪到最近频点的说明。 */
@Composable
private fun PlanNotes(plan: Pair<SendPlan?, SendBlock?>?, ranges: List<IntRange>) {
    if (plan == null) return
    val (ok, block) = plan
    if (block != null) {
        NoteBar(text = blockText(block, ranges), label = stringResource(R.string.irremote_block_label), tone = NoteTone.Caution)
    }
    val from = ok?.snappedFromHz
    if (ok != null && from != null) {
        NoteBar(
            text = stringResource(
                R.string.irremote_snapped,
                formatCarrier(from),
                formatCarrier(ok.pattern.carrierHz),
                formatShiftPercent(from, ok.pattern.carrierHz),
            ),
            label = stringResource(R.string.irremote_ranges_label),
        )
    }
}

@Composable
private fun blockText(block: SendBlock, ranges: List<IntRange>): String = when (block) {
    SendBlock.NoEmitter -> stringResource(R.string.irremote_block_no_emitter)
    SendBlock.NoRanges -> stringResource(R.string.irremote_block_no_ranges)
    is SendBlock.CarrierOutOfRange -> stringResource(
        R.string.irremote_block_carrier,
        formatCarrier(block.carrierHz),
        formatRanges(ranges),
    )
    is SendBlock.Invalid -> stringResource(R.string.irremote_block_invalid, block.problems.joinToString("；"))
}

/** 地址或命令的一行输入：标题、范围、输入框、错误提示。 */
@Composable
private fun NumberField(
    label: String,
    text: String,
    base: NumberBase,
    bits: Int,
    result: FieldResult,
    onText: (String) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(text)
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    val error: String? = when (result) {
        is FieldResult.Ok, FieldResult.Empty -> null
        FieldResult.Invalid -> stringResource(
            if (base == NumberBase.HEX) R.string.irremote_field_invalid_hex else R.string.irremote_field_invalid_dec,
        )
        is FieldResult.OutOfRange -> stringResource(
            R.string.irremote_field_out_of_range,
            formatField(result.max, NumberBase.HEX, bits),
            result.max,
        )
    }
    val description = "$label，${stringResource(R.string.irremote_field_bits, bits, formatRange(bits))}"
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 项目名先排、保持完整，位数和范围用剩下的宽度，放不下时在右边折行
            Text(label, style = typography.bodyStrong, color = colors.ink, modifier = Modifier.padding(end = 8.dp))
            Text(
                stringResource(R.string.irremote_field_bits, bits, formatRange(bits)),
                style = typography.label,
                color = colors.inkSecondary,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .clip(ToolboxTheme.shapes.card)
                .background(if (error != null) colors.alert.copy(alpha = 0.12f) else colors.track)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (base == NumberBase.HEX) {
                Text("0x", style = typography.readingRow, color = colors.inkSecondary)
                Spacer(Modifier.width(4.dp))
            }
            Box(Modifier.weight(1f)) {
                if (field.text.isEmpty()) {
                    Text(
                        stringResource(if (base == NumberBase.HEX) R.string.irremote_field_hint_hex else R.string.irremote_field_hint_dec),
                        style = typography.readingRow,
                        color = colors.inkSecondary,
                    )
                }
                BasicTextField(
                    state = field,
                    inputTransformation = if (base == NumberBase.HEX) HexInput else DecInput,
                    textStyle = typography.readingRow.copy(color = colors.ink),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    cursorBrush = SolidColor(colors.ink),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                        keyboardType = if (base == NumberBase.HEX) KeyboardType.Ascii else KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    onKeyboardAction = { focus.clearFocus() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = description },
                )
            }
        }
        if (error != null) {
            Text(error, style = typography.label, color = colors.alert, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

/** 十六进制输入：只留 0–9、A–F（转大写），最多 8 位。前缀「0x」画在框外，粘贴进来的前缀去掉。 */
private object HexInput : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val body = original.trim().removePrefix("0x").removePrefix("0X")
        val clean = body.filter { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }.uppercase(java.util.Locale.ROOT).take(8)
        if (clean != original) replace(0, length, clean)
    }
}

/** 十进制输入：只留数字，最多 10 位。 */
private object DecInput : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = original.filter { it in '0'..'9' }.take(10)
        if (clean != original) replace(0, length, clean)
    }
}

// ── Pronto ──

@Composable
private fun ProntoSection(state: IrRemoteUiState, actions: IrRemoteActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(
        title = stringResource(R.string.irremote_pronto_title),
        trailing = { SmallPillButton(stringResource(R.string.irremote_pronto_sample), onClick = actions.onProntoSample, containerColor = colors.track) },
    ) {
        key(state.prontoRevision) {
            ProntoField(state.prontoText, actions.onProntoText)
        }
        when (val p = state.pronto) {
            ProntoResult.Empty -> Unit
            is ProntoResult.Error -> Text(
                stringResource(R.string.irremote_pronto_error, p.reason),
                style = typography.label,
                color = colors.alert,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            is ProntoResult.Ok -> if (state.prontoPlan?.first != null) {
                Text(
                    stringResource(R.string.irremote_pronto_ok_plain),
                    style = typography.label,
                    color = colors.inkSecondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
    ReadingCardRow {
        PatternReadings((state.pronto as? ProntoResult.Ok)?.pattern, pulses = true)
    }
    PlanNotes(state.prontoPlan, state.carrierRanges)
    NoteBar(text = stringResource(R.string.irremote_pronto_note), label = stringResource(R.string.ui_note_usage))
}

@Composable
private fun ProntoField(text: String, onText: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val field = rememberTextFieldState(text)
    val update by rememberUpdatedState(onText)
    val description = stringResource(R.string.irremote_pronto_field)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (field.text.isEmpty()) {
            Text(stringResource(R.string.irremote_pronto_hint), style = ToolboxTheme.typography.body, color = colors.inkSecondary)
        }
        BasicTextField(
            state = field,
            inputTransformation = ProntoInput,
            textStyle = ToolboxTheme.typography.numericLabel.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 8),
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

/** Pronto 输入：只留十六进制数字和空白，转大写。其余字符（逗号、引号）换成空格，粘贴来的码也能读。 */
private object ProntoInput : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = buildString(original.length) {
            original.forEach { c ->
                when {
                    c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' -> append(c.uppercaseChar())
                    c == '\n' -> append(c)
                    else -> append(' ')
                }
            }
        }
        if (clean != original) replace(0, length, clean)
    }
}

// ── 预览 ──

private val PreviewRanges = listOf(30_000..57_000)

@Composable
private fun IrPreviewFrame(state: IrRemoteUiState) {
    ToolboxTheme(reducedMotion = true) {
        IrRemoteScreen(state, IrRemoteActions.Noop, IrLibraryUiState(carrierRanges = state.carrierRanges), IrLibraryActions.Noop)
    }
}

@Preview(name = "遥控器 · 索尼 · 正在发电源键", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteSonyPreview() = IrPreviewFrame(
    IrRemoteUiState(carrierRanges = PreviewRanges, sending = true, sendingKey = IrKey.POWER),
)

@Preview(name = "遥控器 · 三星 · 有数字键", widthDp = 390, heightDp = 1300)
@Composable
private fun IrRemoteSamsungPreview() = IrPreviewFrame(IrRemoteUiState(carrierRanges = PreviewRanges, profileIndex = 1))

@Preview(name = "遥控器 · 只有 38 kHz 频点，索尼发不了", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteBlockedPreview() = IrPreviewFrame(IrRemoteUiState(carrierRanges = listOf(38_000..38_000)))

@Preview(name = "自定义码 · 命令越界", widthDp = 390, heightDp = 1400)
@Composable
private fun IrRemoteCustomPreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = PreviewRanges,
        mode = IrMode.CUSTOM,
        custom = CustomCodeInput(protocol = IrProtocol.SONY12, address = "01", command = "95"),
    ),
)

@Preview(name = "自定义码 · 十进制 · 有效 · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun IrRemoteCustomDecPreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = PreviewRanges,
        mode = IrMode.CUSTOM,
        custom = CustomCodeInput(protocol = IrProtocol.NEC_EXTENDED, base = NumberBase.DEC, address = "51178", command = "23"),
    ),
)

@Preview(name = "Pronto · 解析成功 · 载波挪到 38 kHz", widthDp = 390, heightDp = 1300)
@Composable
private fun IrRemoteProntoPreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = listOf(36_000..36_000, 38_000..38_000, 40_000..40_000),
        mode = IrMode.PRONTO,
        prontoText = samplePronto(),
    ),
)

@Preview(name = "Pronto · 解析失败", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteProntoErrorPreview() = IrPreviewFrame(
    IrRemoteUiState(carrierRanges = PreviewRanges, mode = IrMode.PRONTO, prontoText = "0000 006D 0002 0000 0157"),
)

@Preview(name = "没有红外发射头", widthDp = 390, heightDp = 844)
@Composable
private fun IrRemoteNoEmitterPreview() = IrPreviewFrame(IrRemoteUiState(hasEmitter = false))
