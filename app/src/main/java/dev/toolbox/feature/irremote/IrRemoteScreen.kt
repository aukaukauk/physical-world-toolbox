package dev.toolbox.feature.irremote

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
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
import dev.toolbox.core.ir.IrProtocol
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.irlibrary.IrLibraryActions
import dev.toolbox.feature.irlibrary.IrLibraryContent
import dev.toolbox.feature.irlibrary.IrLibraryUiState
import dev.toolbox.feature.irlibrary.libraryBarSpec
import dev.toolbox.feature.irlibrary.rememberIrLibraryActions
import dev.toolbox.feature.irlibrary.rememberIrLibraryViewModel
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 红外遥控入口。签名固定，导航图直接调用。 */
@Composable
fun IrRemoteRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { IrRemoteViewModel(context) }
    val state by vm.state.collectAsStateWithLifecycle()
    // 「导入」这一来源：已导入的遥控器
    val libraryVm = rememberIrLibraryViewModel()
    val clipLabel = stringResource(R.string.irremote_clip_label)
    val library by libraryVm.state.collectAsStateWithLifecycle()

    // 退到后台、锁屏、离开页面：两边都停掉正在发的，清空排队的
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
                // 离开「导入」时让它那一边停下；「自定义」这一边由 selectMode 自己停
                if (mode != IrMode.LIBRARY) libraryVm.stopAll()
                vm.selectMode(mode)
            },
            onFormat = vm::selectFormat,
            onBase = vm::selectBase,
            onAddress = vm::setAddress,
            onCommand = vm::setCommand,
            onProntoText = vm::setProntoText,
            onSend = vm::send,
            onCopy = { copyPronto(context, clipLabel, it) },
        ),
    )
}

/** 页面的回调，打包成一个对象，预览里用 [IrRemoteActions.Noop]。 */
data class IrRemoteActions(
    val onBack: () -> Unit,
    val onSelectMode: (IrMode) -> Unit,
    val onFormat: (CustomFormat) -> Unit,
    val onBase: (NumberBase) -> Unit,
    val onAddress: (String) -> Unit,
    val onCommand: (String) -> Unit,
    val onProntoText: (String) -> Unit,
    val onSend: () -> Unit,
    val onCopy: (String) -> Unit,
) {
    companion object {
        val Noop = IrRemoteActions({}, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

/**
 * 红外遥控页面（无状态）。最上面一排切换码的来源：导入的遥控器文件、自己填的码。
 * 「导入」的内容在 [IrLibraryContent]：打开某个导入的遥控器后来源切换收起，返回才回到列表。
 * 「自定义」：选协议填地址和命令，或者选 Pronto 粘贴一段码，底部「发送」。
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
            InstrumentPanel(containerColor = category.container) {
                Text(stringResource(R.string.irremote_no_emitter), style = ToolboxTheme.typography.bodyStrong, color = colors.ink)
            }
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
                    when (mode) {
                        IrMode.LIBRARY -> IrLibraryContent(library, libraryActions)
                        IrMode.CUSTOM -> CustomContent(state, actions)
                    }
                }
            }
        }
    }
}

/**
 * 底栏的主按钮。两种来源共用一个 [ToolActionRow] 调用点，换来源时按钮原地换字。
 *
 * @property text 按钮文字的字符串资源。
 */
private data class BarSpec(val text: Int, val onClick: () -> Unit, val enabled: Boolean = true, val active: Boolean = false)

/** 底栏放什么；没有底栏时为 null（打开了一个导入的遥控器）。 */
private fun barSpec(
    state: IrRemoteUiState,
    actions: IrRemoteActions,
    library: IrLibraryUiState,
    libraryActions: IrLibraryActions,
): BarSpec? = when (state.mode) {
    IrMode.LIBRARY -> libraryBarSpec(library, libraryActions)?.let { BarSpec(it.text, it.onClick, it.enabled) }
    IrMode.CUSTOM -> BarSpec(
        if (state.sending) R.string.irremote_sending_button else R.string.irremote_send,
        actions.onSend,
        enabled = state.canSend,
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
    )
}

// ── 自定义 ──

/** 格式（八种协议和 Pronto）一张卡；下面按格式换成「地址和命令」或「Pronto 码」；发不了、发射失败时再接一条说明。 */
@Composable
private fun CustomContent(state: IrRemoteUiState, actions: IrRemoteActions) {
    val gap = ToolboxDimens.SectionGapCompact
    val motion = ToolboxTheme.motion
    val protocolNames = stringArrayResource(R.array.irremote_protocols)
    // 发射失败、发不了的原因写在主读数区最下面一行
    val block = state.plan?.second
    val note = when {
        state.failure != null -> stringResource(R.string.irremote_failure, state.failure)
        block != null -> stringResource(R.string.irremote_block_note, blockText(block, state.carrierRanges))
        else -> null
    }
    SignalPanel(
        view = state.signal,
        protocol = if (state.pronto) stringResource(R.string.irremote_format_pronto) else protocolNames[state.custom.protocol.ordinal],
        onCopy = actions.onCopy,
        note = note,
        segmented = !state.pronto,
    )
    FormatCard(state.format, actions.onFormat)
    // 协议和 Pronto 之间切换时两张卡交叉淡入淡出；协议之间切换不过渡，只换位数
    AnimatedContent(
        targetState = state.pronto,
        modifier = Modifier.fillMaxWidth(),
        transitionSpec = { motion.contentSwap() },
        label = "irremote-format",
    ) { pronto ->
        SwapPane(gap) {
            if (pronto) ProntoCard(state, actions) else FieldsCard(state.custom, actions)
        }
    }
}

/** 三排选项：NEC、NEC 扩展、Pronto / 三星 32、RC5、RC6 / 索尼 12、15、20（见 [FORMAT_ROWS]）。 */
@Composable
private fun FormatCard(selected: CustomFormat, onFormat: (CustomFormat) -> Unit) {
    val protocolNames = stringArrayResource(R.array.irremote_protocols)
    val prontoName = stringResource(R.string.irremote_format_pronto)
    ControlCard(title = stringResource(R.string.irremote_format_title)) {
        FORMAT_ROWS.forEach { row ->
            OptionGroup(
                labels = row.map { if (it is CustomFormat.Protocol) protocolNames[it.protocol.ordinal] else prontoName },
                selectedIndex = row.indexOf(selected),
                onSelect = { onFormat(row[it]) },
            )
        }
    }
}

@Composable
private fun FieldsCard(custom: CustomCodeInput, actions: IrRemoteActions) {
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
}

@Composable
private fun ProntoCard(state: IrRemoteUiState, actions: IrRemoteActions) {
    val colors = ToolboxTheme.colors
    ControlCard(title = stringResource(R.string.irremote_pronto_title)) {
        ProntoField(state.prontoText, actions.onProntoText)
        val result = state.prontoResult
        if (result is ProntoResult.Error) {
            Text(
                stringResource(R.string.irremote_pronto_error, result.reason),
                style = ToolboxTheme.typography.label,
                color = colors.alert,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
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
        IrRemoteScreen(state, IrRemoteActions.Noop, IrLibraryUiState(carrierRanges = state.carrierRanges, loaded = true), IrLibraryActions.Noop)
    }
}

@Preview(name = "自定义 · NEC · 还没填", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteCustomEmptyPreview() = IrPreviewFrame(IrRemoteUiState(carrierRanges = PreviewRanges, mode = IrMode.CUSTOM))

@Preview(name = "自定义 · 索尼 12 · 命令越界", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteCustomPreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = PreviewRanges,
        mode = IrMode.CUSTOM,
        custom = CustomCodeInput(protocol = IrProtocol.SONY12, address = "01", command = "95"),
    ),
)

@Preview(name = "自定义 · 十进制 · 有效 · 360 dp 大字", widthDp = 360, heightDp = 1400, fontScale = 1.3f)
@Composable
private fun IrRemoteCustomDecPreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = PreviewRanges,
        mode = IrMode.CUSTOM,
        custom = CustomCodeInput(protocol = IrProtocol.NEC_EXTENDED, base = NumberBase.DEC, address = "51178", command = "23"),
    ),
)

@Preview(name = "自定义 · 只有 40 kHz 频点，发不了", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteBlockedPreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = listOf(40_000..40_000),
        mode = IrMode.CUSTOM,
        custom = CustomCodeInput(protocol = IrProtocol.NEC, address = "04", command = "08"),
    ),
)

@Preview(name = "Pronto · 解析成功", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteProntoPreview() = IrPreviewFrame(
    IrRemoteUiState(carrierRanges = PreviewRanges, mode = IrMode.CUSTOM, pronto = true, prontoText = samplePronto()),
)

@Preview(name = "Pronto · 解析失败", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteProntoErrorPreview() = IrPreviewFrame(
    IrRemoteUiState(carrierRanges = PreviewRanges, mode = IrMode.CUSTOM, pronto = true, prontoText = "0000 006D 0002 0000 0157"),
)

@Preview(name = "没有红外发射头", widthDp = 390, heightDp = 844)
@Composable
private fun IrRemoteNoEmitterPreview() = IrPreviewFrame(IrRemoteUiState(hasEmitter = false))
