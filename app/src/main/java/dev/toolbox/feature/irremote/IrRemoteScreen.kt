package dev.toolbox.feature.irremote

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.ir.IrProtocol
import dev.toolbox.core.ir.toPronto
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.irlibrary.IrLibraryActions
import dev.toolbox.feature.irlibrary.IrLibraryContent
import dev.toolbox.feature.irlibrary.IrLibraryUiState
import dev.toolbox.feature.irlibrary.IrNameField
import dev.toolbox.feature.irlibrary.MAX_SIGNAL_NAME
import dev.toolbox.feature.irlibrary.MAX_TITLE
import dev.toolbox.feature.irlibrary.SaveFailure
import dev.toolbox.feature.irlibrary.SaveNotice
import dev.toolbox.feature.irlibrary.SaveTarget
import dev.toolbox.feature.irlibrary.libraryBarSpec
import dev.toolbox.feature.irlibrary.librarySignal
import dev.toolbox.feature.irlibrary.rememberIrLibraryActions
import dev.toolbox.feature.irlibrary.rememberIrLibraryViewModel
import dev.toolbox.feature.irlibrary.view
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChoiceTiles
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PasteClearButton
import dev.toolbox.ui.components.PasteClearWidth
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.SubOptionCard
import dev.toolbox.ui.components.SubOptions
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay

/** 红外发射入口。签名固定，导航图直接调用。 */
@Composable
fun IrRemoteRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { IrRemoteViewModel(context, options = it.options.of(ToolId.IR_REMOTE)) }
    val state by vm.state.collectAsStateWithLifecycle()
    // 「文件」这一来源：已导入的遥控器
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
    // 返回键和顶栏返回先收起页面里的一层：保存卡片、文件的编辑、打开的文件
    val inImportedRemote = state.mode == IrMode.LIBRARY && library.open != null
    val back: (() -> Unit)? = when {
        state.mode == IrMode.CUSTOM && state.save != null -> vm::closeSave
        inImportedRemote && library.editing -> libraryVm::finishEditing
        inImportedRemote -> libraryVm::closeRemote
        else -> null
    }
    BackHandler(enabled = back != null) { back?.invoke() }

    IrRemoteScreen(
        state = state,
        library = library,
        libraryActions = rememberIrLibraryActions(libraryVm),
        actions = IrRemoteActions(
            onBack = { back?.invoke() ?: nav.back() },
            onSource = { source ->
                // 离开「文件」时让它那一边停下；自己填的这一边由 ViewModel 自己停
                if (source != CodeSource.FILE) libraryVm.stopAll()
                vm.selectSource(source)
            },
            onFormat = vm::selectFormat,
            onBase = vm::selectBase,
            onAddress = vm::setAddress,
            onCommand = vm::setCommand,
            onProntoText = vm::setProntoText,
            onSend = vm::send,
            onCopy = { copyPronto(context, clipLabel, it) },
            onOpenSave = vm::openSave,
            onCloseSave = vm::closeSave,
            onSaveName = vm::setSaveName,
            onSaveTitle = vm::setSaveTitle,
            onSaveTarget = vm::selectSaveTarget,
            onSave = { suggested ->
                val s = vm.state.value
                val signal = s.saveSignal(suggested)
                val draft = s.save
                if (signal != null && draft != null) {
                    // 选的文件已经删掉了时存成新文件
                    val target = draft.target?.takeIf { libraryVm.state.value.index.remote(it) != null }
                        ?.let { SaveTarget.Existing(it) } ?: SaveTarget.New(draft.title)
                    libraryVm.saveSignal(signal, target, vm::onSaved)
                }
            },
        ),
    )
}

/** 页面的回调，打包成一个对象，预览里用 [IrRemoteActions.Noop]。 */
data class IrRemoteActions(
    val onBack: () -> Unit,
    val onSource: (CodeSource) -> Unit,
    val onFormat: (CustomFormat) -> Unit,
    val onBase: (NumberBase) -> Unit,
    val onAddress: (String) -> Unit,
    val onCommand: (String) -> Unit,
    val onProntoText: (String) -> Unit,
    val onSend: () -> Unit,
    val onCopy: (String) -> Unit,
    val onOpenSave: () -> Unit,
    val onCloseSave: () -> Unit,
    val onSaveName: (String) -> Unit,
    val onSaveTitle: (String) -> Unit,
    val onSaveTarget: (String?) -> Unit,
    /** 参数是建议的键名：键名空着时用它。 */
    val onSave: (String) -> Unit,
) {
    companion object {
        val Noop = IrRemoteActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

/**
 * 红外发射页面（无状态）。最上面是信号图，下面六块选码从哪来（[CodeSource]）：几种编码、Pronto、导入的文件。
 * 选了编码，填地址和命令；选了 Pronto，粘贴一段码；底部「发送」。
 * 「文件」的内容在 [IrLibraryContent]：打开某个导入的遥控器后这六块收起，返回才回到列表。
 *
 * @param library 「文件」这一来源的状态；[libraryActions] 是它的回调。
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
    val suggested = suggestedName(state)
    val bar = barSpec(state, actions, library, libraryActions, suggested)
    // 底栏右边的「复制」复制的就是主读数区画的那个信号
    val shownLibrary = library.shown
    val libraryView = remember(shownLibrary) { shownLibrary?.view() }
    val panelView = if (state.mode == IrMode.CUSTOM) state.signal else libraryView
    ToolScaffold(
        title = stringResource(R.string.tool_ir_remote),
        onBack = actions.onBack,
        backContentDescription = stringResource(
            when {
                state.mode == IrMode.CUSTOM && state.save != null -> R.string.irremote_save_close
                inImportedRemote && library.editing -> R.string.irlibrary_back_finish_edit
                inImportedRemote -> R.string.irlibrary_back_to_list
                else -> R.string.action_back
            },
        ),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.irremote_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.hasEmitter) null else {
            { BottomBar(bar, panelView, actions.onCopy) }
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
        // 最上面是主读数区（这一来源的信号图），六块在它下面。
        // 六块和下面的内容放在同一个子项里：收起时连它下面的间距一起收，页面不留一道空隙
        Column(Modifier.fillMaxWidth()) {
            SignalPanel(
                when (state.mode) {
                    IrMode.CUSTOM -> customSignal(state)
                    IrMode.LIBRARY -> librarySignal(library)
                },
            )
            Spacer(Modifier.height(gap))
            AnimatedVisibility(visible = !inImportedRemote, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                Column {
                    ChoiceTiles(
                        labels = stringArrayResource(R.array.irremote_sources).toList(),
                        selectedIndex = state.source.ordinal,
                        onSelect = { actions.onSource(CodeSource.entries[it]) },
                        columns = 3,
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
                        IrMode.CUSTOM -> CustomContent(state, actions, library, suggested)
                        IrMode.LIBRARY -> IrLibraryContent(library, libraryActions)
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
/** 底栏左边的主按钮；[extra] 是「复制」右边再加的一个（自己填码时的「保存」）。 */
private data class BarSpec(
    val text: Int,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val active: Boolean = false,
    val extra: BarSpec? = null,
)

/** 底栏放什么：左边主按钮，右边「复制」，自己填码时再加「保存」（展开以后是「存进去」）。 */
private fun barSpec(
    state: IrRemoteUiState,
    actions: IrRemoteActions,
    library: IrLibraryUiState,
    libraryActions: IrLibraryActions,
    suggested: String,
): BarSpec = when (state.mode) {
    IrMode.CUSTOM -> BarSpec(
        if (state.sending) R.string.irremote_sending_button else R.string.irremote_send,
        actions.onSend,
        enabled = state.canSend,
        active = state.sending,
        extra = if (state.save == null) {
            BarSpec(R.string.irremote_save, actions.onOpenSave)
        } else {
            BarSpec(
                R.string.irremote_save_confirm,
                { actions.onSave(suggested) },
                enabled = state.saveBody != null && library.loaded && !library.saving,
            )
        },
    )
    IrMode.LIBRARY -> libraryBarSpec(library, libraryActions).let { BarSpec(it.text, it.onClick, it.enabled) }
}

@Composable
private fun BottomBar(bar: BarSpec, view: SignalView?, onCopy: (String) -> Unit) {
    val category = Category.LIGHT_COLOR.color
    val extra = bar.extra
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
                textKey = bar.text,
            )
        },
        secondary = {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                CopyButton(view, onCopy, Modifier.weight(1f))
                if (extra != null) {
                    SecondaryActionButton(
                        text = stringResource(extra.text),
                        onClick = extra.onClick,
                        enabled = extra.enabled,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
        // 两个次按钮时右边多占一点，大字窄屏下「复制」「保存」也不折行
        secondaryMaxFraction = if (extra != null) 0.56f else 0.45f,
    )
}

/** 「已复制」留多久。 */
private const val COPIED_MILLIS = 2_000L

/** 「复制」：把主读数区画的信号写成 Pronto 码放进剪贴板，两秒内写「已复制」。没有信号时不能点。 */
@Composable
private fun CopyButton(view: SignalView?, onCopy: (String) -> Unit, modifier: Modifier = Modifier) {
    var copied by remember(view) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MILLIS)
            copied = false
        }
    }
    SecondaryActionButton(
        text = stringResource(if (copied) R.string.irremote_copied else R.string.irremote_copy_pronto),
        onClick = {
            val text = view?.pattern?.let { runCatching { it.toPronto() }.getOrNull() }
            if (text != null) {
                onCopy(text)
                copied = true
            }
        },
        enabled = view != null,
        modifier = modifier,
    )
}

// ── 自定义 ──

/** 自己填的码：细分选项、地址和命令（或者 Pronto 码）；点了「保存」再接一张保存卡片。 */
@Composable
private fun CustomContent(state: IrRemoteUiState, actions: IrRemoteActions, library: IrLibraryUiState, suggested: String) {
    // 存好、存不进去：确认、拒绝
    TransitionHaptic(library.saveSeq, origin = "irremote-save") { from, to -> if (to != from) library.saveNotice?.haptic else null }
    FollowedBy(
        value = state.save,
        gap = ToolboxDimens.SectionGapCompact,
        above = { EncodeInputs(state, actions) },
    ) { draft ->
        SaveCard(draft, library, suggested, actions)
    }
}

/** 细分选项（三星、Pronto 没有），下面是地址和命令两格，或者 Pronto 码的输入框。 */
@Composable
private fun EncodeInputs(state: IrRemoteUiState, actions: IrRemoteActions) {
    val motion = ToolboxTheme.motion
    // 按格式取，不用 state.source：换到「文件」、这一块正在淡出时还照原样画
    val source = CodeSource.of(state.format)
    val formats = source.formats
    Column(Modifier.fillMaxWidth()) {
        SubOptionCard(
            options = subOptions(source)?.let { (label, labels) ->
                SubOptions(source, stringResource(label), stringArrayResource(labels).toList(), formats.indexOf(state.format))
            },
            gap = ToolboxDimens.SectionGapCompact,
            onSelect = { index -> formats.getOrNull(index)?.let(actions.onFormat) },
        )
        // 协议和 Pronto 之间切换时交叉淡入淡出；协议之间切换不过渡，只换位数
        AnimatedContent(
            targetState = state.pronto,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            label = "irremote-format",
        ) { pronto ->
            if (pronto) ProntoInputs(state, actions) else FieldInputs(state.custom, actions)
        }
    }
}

/** 这一块的细分选项叫什么、有哪几个；只有一种格式时为 null。顺序和 [CodeSource.formats] 一致。 */
private fun subOptions(source: CodeSource): Pair<Int, Int>? = when (source) {
    CodeSource.NEC -> R.string.irremote_sub_format to R.array.irremote_sub_nec
    CodeSource.SONY -> R.string.irremote_sub_bits to R.array.irremote_sub_sony
    CodeSource.RC -> R.string.irremote_sub_version to R.array.irremote_sub_rc
    CodeSource.SAMSUNG, CodeSource.PRONTO, CodeSource.FILE -> null
}

/**
 * 「保存」卡片：存到哪个文件（新文件或已有的）、新文件的名字、键名。底栏的「存进去」才真的存。
 * 存好以后键名清空、默认存进刚才那个文件，接着改命令再存就是往同一个文件里加键。
 */
@Composable
private fun SaveCard(draft: SaveDraft, library: IrLibraryUiState, suggested: String, actions: IrRemoteActions) {
    val colors = ToolboxTheme.colors
    val remotes = library.remotes
    val targetIndex = draft.target?.let { id -> remotes.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.plus(1) } ?: 0
    val newFile = targetIndex == 0
    // 只说这张卡片展开以后的结果；以前存的那一次不再提
    val openedAt = remember { library.saveSeq }
    val notice = library.saveNotice.takeIf { library.saveSeq != openedAt }
    val motion = ToolboxTheme.motion
    // 卡片在最底下，展开后输入框会被底部按钮挡住：等它展开完滚上来，再往下多留出底部按钮的高度
    val reveal = remember { BringIntoViewRequester() }
    val size = remember { IntArray(2) }
    val barAllowance = with(LocalDensity.current) { 120.dp.toPx() }
    LaunchedEffect(Unit) {
        delay(REVEAL_DELAY_MILLIS)
        reveal.bringIntoView(Rect(0f, 0f, size[0].toFloat(), size[1] + barAllowance))
    }
    ControlCard(
        modifier = Modifier
            .bringIntoViewRequester(reveal)
            .onSizeChanged {
                size[0] = it.width
                size[1] = it.height
            },
        title = stringResource(R.string.irremote_save_title),
        trailing = {
            SmallPillButton(
                text = stringResource(R.string.irremote_save_close),
                onClick = actions.onCloseSave,
                containerColor = colors.track,
            )
        },
    ) {
        ScrollingOptionGroup(
            labels = listOf(stringResource(R.string.irremote_save_new)) + remotes.map { it.title },
            selectedIndex = targetIndex,
            onSelect = { i -> actions.onSaveTarget(if (i == 0) null else remotes[i - 1].id) },
        )
        FollowedBy(
            value = notice,
            gap = 10.dp,
            above = {
                // 存成新文件是两格，存进已有的文件只有键名一格
                AnimatedContent(
                    targetState = newFile,
                    modifier = Modifier.fillMaxWidth(),
                    transitionSpec = { motion.contentSwap() },
                    label = "irremote-save-fields",
                ) { withTitle ->
                    SwapPane(0.dp) {
                        Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                            if (withTitle) {
                                key(draft.epoch) {
                                    IrNameField(
                                        label = stringResource(R.string.irremote_save_file_name),
                                        text = draft.title,
                                        placeholder = stringResource(R.string.irlibrary_untitled, remotes.size + 1),
                                        onText = actions.onSaveTitle,
                                        maxLength = MAX_TITLE,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            key(draft.epoch) {
                                IrNameField(
                                    label = stringResource(R.string.irremote_save_key_name),
                                    text = draft.name,
                                    placeholder = suggested,
                                    onText = actions.onSaveName,
                                    maxLength = MAX_SIGNAL_NAME,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            },
        ) { shown ->
            Text(
                saveNoticeText(shown),
                style = ToolboxTheme.typography.label,
                color = if (shown is SaveNotice.Failed) colors.alert else colors.inkSecondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** 保存卡片展开的过渡走完要多久，走完再滚。 */
private const val REVEAL_DELAY_MILLIS = 350L

@Composable
private fun saveNoticeText(notice: SaveNotice): String = when (notice) {
    is SaveNotice.Saved -> stringResource(R.string.irremote_saved, notice.title, notice.name)
    is SaveNotice.Failed -> stringResource(
        when (notice.reason) {
            SaveFailure.FULL -> R.string.irremote_save_fail_full
            SaveFailure.TOO_MANY_KEYS -> R.string.irremote_save_fail_keys
            SaveFailure.LOST -> R.string.irremote_save_fail_lost
            SaveFailure.SAVE_FAILED -> R.string.irremote_save_fail_io
        },
    )
}

/** 键名空着时用的名字：「NEC 04/08」「Pronto」。码还没填好时只写格式名。 */
@Composable
private fun suggestedName(state: IrRemoteUiState): String {
    if (state.pronto) return stringResource(R.string.irremote_format_pronto)
    val custom = state.custom
    val protocol = stringArrayResource(R.array.irremote_protocols)[custom.protocol.ordinal]
    val code = custom.code ?: return protocol
    return stringResource(
        R.string.irremote_save_suggested,
        protocol,
        formatField(code.address, NumberBase.HEX, custom.addressBits),
        formatField(code.command, NumberBase.HEX, custom.commandBits),
    )
}

/** 自己填码时的主读数区：正在填的码画成信号图；发射失败、发不了的原因写在最下面一行。 */
@Composable
private fun customSignal(state: IrRemoteUiState): PanelSignal {
    val protocolNames = stringArrayResource(R.array.irremote_protocols)
    val block = state.plan?.second
    return PanelSignal(
        view = state.signal,
        protocol = if (state.pronto) stringResource(R.string.irremote_format_pronto) else protocolNames[state.custom.protocol.ordinal],
        note = when {
            state.failure != null -> stringResource(R.string.irremote_failure, state.failure)
            block != null -> stringResource(R.string.irremote_block_note, blockText(block, state.carrierRanges))
            else -> null
        },
    )
}

/** 地址和命令并排两格；哪一格填得不对，下面一行说明。十六进制，前缀「0x」画在框里。 */
@Composable
private fun FieldInputs(custom: CustomCodeInput, actions: IrRemoteActions) {
    val addressLabel = stringResource(R.string.irremote_address)
    val commandLabel = stringResource(R.string.irremote_command)
    val error = fieldError(addressLabel, custom.addressResult, custom.base, custom.addressBits)
        ?: fieldError(commandLabel, custom.commandResult, custom.base, custom.commandBits)
    FollowedBy(
        value = error,
        gap = 8.dp,
        above = {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                // 换进制时 ViewModel 把值改写成新进制，输入框跟着重建
                key(custom.base) {
                    NumberField(
                        label = addressLabel,
                        text = custom.address,
                        base = custom.base,
                        bits = custom.addressBits,
                        failed = custom.addressResult.isError,
                        onText = actions.onAddress,
                        modifier = Modifier.weight(1f),
                    )
                    NumberField(
                        label = commandLabel,
                        text = custom.command,
                        base = custom.base,
                        bits = custom.commandBits,
                        failed = custom.commandResult.isError,
                        onText = actions.onCommand,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        },
    ) {
        Text(
            it,
            style = ToolboxTheme.typography.label,
            color = ToolboxTheme.colors.alert,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

private val FieldResult.isError: Boolean get() = this is FieldResult.Invalid || this is FieldResult.OutOfRange

/** 一格填得不对时的说明：「命令超出范围，最大 0x7F（127）」。填得对或没填为 null。 */
@Composable
private fun fieldError(label: String, result: FieldResult, base: NumberBase, bits: Int): String? {
    val reason = when (result) {
        is FieldResult.Ok, FieldResult.Empty -> return null
        FieldResult.Invalid -> stringResource(
            if (base == NumberBase.HEX) R.string.irremote_field_invalid_hex else R.string.irremote_field_invalid_dec,
        )
        is FieldResult.OutOfRange -> stringResource(
            R.string.irremote_field_out_of_range,
            formatField(result.max, NumberBase.HEX, bits),
            result.max,
        )
    }
    return stringResource(R.string.irremote_field_error, label, reason)
}

@Composable
private fun ProntoInputs(state: IrRemoteUiState, actions: IrRemoteActions) {
    FollowedBy(
        value = state.prontoResult as? ProntoResult.Error,
        gap = 8.dp,
        above = { ProntoField(state.prontoText, actions.onProntoText) },
    ) {
        Text(
            stringResource(R.string.irremote_pronto_error, it.reason),
            style = ToolboxTheme.typography.label,
            color = ToolboxTheme.colors.alert,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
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

/**
 * 地址或命令的一格：白底，名字在左，数在右，整块都能点进去填。空着时右边写淡的「00」，有几个 0 就要填几位；填错了底色变浅红。
 */
@Composable
private fun NumberField(
    label: String,
    text: String,
    base: NumberBase,
    bits: Int,
    failed: Boolean,
    onText: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(text)
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    // 浅红盖在白底上，在绘制阶段读
    val tint = animateColorAsState(
        colors.alert.copy(alpha = if (failed) 0.12f else 0f),
        ToolboxTheme.motion.controlColor(),
        label = "irremote-field",
    )
    val description = stringResource(R.string.irremote_field_description, label, formatRange(bits))
    val style = typography.readingRow
    BasicTextField(
        state = field,
        inputTransformation = if (base == NumberBase.HEX) HexInput else DecInput,
        textStyle = style.copy(color = colors.ink, textAlign = TextAlign.End),
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(colors.ink),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = if (base == NumberBase.HEX) KeyboardType.Ascii else KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        onKeyboardAction = { focus.clearFocus() },
        modifier = modifier
            .clip(ToolboxTheme.shapes.card)
            .background(colors.card)
            .drawBehind { drawRect(tint.value) }
            .height(56.dp)
            .semantics { contentDescription = description },
        decorator = { inner ->
            Row(
                Modifier.fillMaxSize().padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = typography.cardTitle, color = colors.ink, modifier = Modifier.clearAndSetSemantics {})
                Box(Modifier.weight(1f).clipToBounds(), contentAlignment = Alignment.CenterEnd) {
                    // 前缀要紧贴在靠右的数前面：垫一份同样宽的数把它推过去。空着时这一份就是占位的 0
                    Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
                        if (base == NumberBase.HEX) {
                            Text("0x", style = style, color = colors.inkSecondary)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            field.text.ifEmpty { formatField(0, base, bits) }.toString(),
                            style = style,
                            color = if (field.text.isEmpty()) colors.inkSecondary.copy(alpha = 0.6f) else Color.Transparent,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    inner()
                }
            }
        },
    )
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
            .background(colors.card),
    ) {
        val inset = Modifier.padding(start = 16.dp, end = PasteClearWidth, top = 14.dp, bottom = 14.dp)
        if (field.text.isEmpty()) {
            Text(stringResource(R.string.irremote_pronto_hint), style = ToolboxTheme.typography.body, color = colors.inkSecondary, modifier = inset)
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
                .then(inset)
                .semantics { contentDescription = description },
        )
        PasteClearButton(field, Modifier.align(Alignment.TopEnd), height = 48.dp, transformation = ProntoInput)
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

@Preview(name = "NEC · 还没填", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteCustomEmptyPreview() = IrPreviewFrame(IrRemoteUiState(carrierRanges = PreviewRanges, mode = IrMode.CUSTOM))

@Preview(name = "索尼 12 · 命令越界", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteCustomPreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = PreviewRanges,
        mode = IrMode.CUSTOM,
        custom = CustomCodeInput(protocol = IrProtocol.SONY12, address = "01", command = "95"),
    ),
)

@Preview(name = "NEC 扩展 · 360 dp 大字", widthDp = 360, heightDp = 1400, fontScale = 1.3f)
@Composable
private fun IrRemoteCustomDecPreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = PreviewRanges,
        mode = IrMode.CUSTOM,
        custom = CustomCodeInput(protocol = IrProtocol.NEC_EXTENDED, address = "C7EA", command = "17"),
    ),
)

@Preview(name = "只有 40 kHz 频点，发不了", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteBlockedPreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = listOf(40_000..40_000),
        mode = IrMode.CUSTOM,
        custom = CustomCodeInput(protocol = IrProtocol.NEC, address = "04", command = "08"),
    ),
)

@Preview(name = "保存到新文件", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteSavePreview() = IrPreviewFrame(
    IrRemoteUiState(
        carrierRanges = PreviewRanges,
        mode = IrMode.CUSTOM,
        custom = CustomCodeInput(protocol = IrProtocol.NEC, address = "04", command = "08"),
        save = SaveDraft(),
    ),
)

@Preview(name = "Pronto · 解析成功", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteProntoPreview() = IrPreviewFrame(
    IrRemoteUiState(carrierRanges = PreviewRanges, mode = IrMode.CUSTOM, pronto = true, prontoText = samplePronto()),
)

@Preview(name = "Pronto · 还没填", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteProntoEmptyPreview() = IrPreviewFrame(
    IrRemoteUiState(carrierRanges = PreviewRanges, mode = IrMode.CUSTOM, pronto = true),
)

@Preview(name = "Pronto · 解析失败", widthDp = 390, heightDp = 1100)
@Composable
private fun IrRemoteProntoErrorPreview() = IrPreviewFrame(
    IrRemoteUiState(carrierRanges = PreviewRanges, mode = IrMode.CUSTOM, pronto = true, prontoText = "0000 006D 0002 0000 0157"),
)

@Preview(name = "没有红外发射头", widthDp = 390, heightDp = 844)
@Composable
private fun IrRemoteNoEmitterPreview() = IrPreviewFrame(IrRemoteUiState(hasEmitter = false))
