package dev.toolbox.feature.irlibrary

import android.content.ActivityNotFoundException
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.ir.IrTransmitter
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.irremote.formatRanges
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 红外码库入口。签名固定，导航图直接调用。 */
@Composable
fun IrLibraryRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { _ ->
        val app = context.applicationContext
        IrLibraryViewModel(
            emitter = SystemLibraryEmitter(IrTransmitter(app)),
            store = FileIrLibraryStore(app),
            nowMillis = SystemClock::elapsedRealtime,
            wallMillis = System::currentTimeMillis,
            untitled = { n -> app.getString(R.string.irlibrary_untitled, n) },
        )
    }
    val state by vm.state.collectAsStateWithLifecycle()

    // 退到后台、锁屏、离开页面：停掉正在发的、宏和定时
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.stopAll() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.stopAll()
        }
    }
    // 宏在执行、定时在走时保持亮屏：熄屏就会退到后台、停止
    KeepScreenOn(state.keepAwake)
    // 在遥控器里时返回键先回到列表
    BackHandler(enabled = state.open != null) { vm.closeRemote() }

    // 系统文件选择器：.ir 没有登记的 MIME 类型，按 text/* 过滤会选不了，所以不过滤。读完即用，不拿持久授权
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.import(ContentImportDocument(context.contentResolver, uri))
    }

    IrLibraryScreen(
        state = state,
        actions = IrLibraryActions(
            onBack = { if (state.open != null) vm.closeRemote() else nav.back() },
            onImport = {
                try {
                    picker.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    vm.onPickerMissing()
                }
            },
            onOpenRemote = vm::openRemote,
            onSelectTab = vm::selectTab,
            onCell = vm::tapCell,
            onDeleteRemote = vm::deleteRemote,
            onNewMacro = vm::newMacro,
            onSaveMacro = vm::saveDraft,
            onCancelDraft = vm::cancelDraft,
            onStopMacro = vm::stopMacro,
            onDraftName = vm::setDraftName,
            onDraftUndo = vm::undoDraftStep,
            onDraftTimes = vm::stepDraftTimes,
            onDraftGap = vm::stepDraftGap,
            onDeleteMacro = vm::deleteMacro,
            onTimerMinutes = vm::stepTimerMinutes,
            onToggleTimer = vm::toggleTimer,
        ),
    )
}

/** 页面的回调，打包成一个对象，预览里用 [IrLibraryActions.Noop]。 */
data class IrLibraryActions(
    val onBack: () -> Unit,
    val onImport: () -> Unit,
    val onOpenRemote: (String) -> Unit,
    val onSelectTab: (RemoteTab) -> Unit,
    val onCell: (CellKey) -> Unit,
    val onDeleteRemote: () -> Unit,
    val onNewMacro: () -> Unit,
    val onSaveMacro: () -> Unit,
    val onCancelDraft: () -> Unit,
    val onStopMacro: () -> Unit,
    val onDraftName: (String) -> Unit,
    val onDraftUndo: () -> Unit,
    val onDraftTimes: (up: Boolean) -> Unit,
    val onDraftGap: (up: Boolean) -> Unit,
    val onDeleteMacro: (Int) -> Unit,
    val onTimerMinutes: (up: Boolean) -> Unit,
    val onToggleTimer: () -> Unit,
) {
    companion object {
        val Noop = IrLibraryActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

/**
 * 红外码库页面（无状态）。两层：库（已导入的遥控器列表 + 导入）→ 遥控器（按键 / 宏 / 定时三个页签）。
 * 顶栏返回和系统返回键在遥控器里时先回到列表。
 */
@Composable
fun IrLibraryScreen(state: IrLibraryUiState, actions: IrLibraryActions, modifier: Modifier = Modifier) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    // 宏开始执行、定时开始各一下，停下也一下（按状态出）
    ToggleHaptic(on = state.keepAwake, origin = "irlibrary")
    // 导入的结果：成功确认、失败拒绝
    // 按序号认「来了一条新结果」：连着两次一样的失败也各振一次
    TransitionHaptic(state.noticeSeq, origin = "irlibrary") { from, to -> noticeHaptic(from, to, state.notice) }

    val open = state.open
    val hasBottomBar = state.hasEmitter && !(open != null && state.tab == RemoteTab.KEYS)
    ToolScaffold(
        title = stringResource(R.string.tool_ir_library),
        onBack = actions.onBack,
        backContentDescription = stringResource(if (open != null) R.string.irlibrary_back_to_list else R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.irlibrary_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!hasBottomBar) null else {
            { BottomBar(state, actions) }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.irlibrary_info_title),
                closeContentDescription = stringResource(R.string.irlibrary_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.irlibrary_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.irlibrary_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.irlibrary_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.irlibrary_info_failure)),
                ),
            )
        },
    ) {
        if (!state.hasEmitter) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.irlibrary_chip_unsupported))
                Text(stringResource(R.string.irlibrary_no_emitter), style = ToolboxTheme.typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.irlibrary_limits), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        val motion = ToolboxTheme.motion
        // 遥控器退出的过渡期间 state.open 已经是 null、页签也回到了按键，格子随之清空；
        // 退出的那一份整个按最后一次在遥控器里的状态画，免得淡出时格子消失、页签闪回
        val shownState = rememberLastNonNull(state.takeIf { it.open != null })
        AnimatedContent(
            targetState = open != null,
            transitionSpec = { motion.contentSwap() },
            label = "irlibrary-layer",
        ) { inRemote ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                val shownOpen = shownState?.open
                if (inRemote && shownState != null && shownOpen != null) {
                    RemotePane(shownState, shownOpen, actions)
                } else {
                    LibraryPane(state, actions)
                }
            }
        }
    }
}

@Composable
private fun BottomBar(state: IrLibraryUiState, actions: IrLibraryActions) {
    val category = Category.LIGHT_COLOR.color
    val ink = ToolboxTheme.colors.ink
    val open = state.open
    val draft = state.draft
    val primary: PrimarySpec = when {
        open == null -> PrimarySpec(
            if (state.importing) R.string.irlibrary_importing else R.string.irlibrary_import,
            actions.onImport,
            enabled = state.canImport,
        )
        state.macroRun != null -> PrimarySpec(R.string.irlibrary_stop, actions.onStopMacro, active = true)
        state.tab == RemoteTab.MACROS && draft != null -> PrimarySpec(R.string.irlibrary_save_macro, actions.onSaveMacro, enabled = draft.canSave)
        state.tab == RemoteTab.MACROS -> PrimarySpec(R.string.irlibrary_new_macro, actions.onNewMacro, enabled = state.canNewMacro)
        state.timer.running -> PrimarySpec(R.string.irlibrary_timer_cancel, actions.onToggleTimer, active = true)
        else -> PrimarySpec(R.string.irlibrary_timer_start, actions.onToggleTimer, enabled = state.canStartTimer)
    }
    val showCancel = open != null && state.tab == RemoteTab.MACROS && draft != null && state.macroRun == null
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(primary.text),
                onClick = primary.onClick,
                modifier = Modifier.fillMaxWidth(),
                active = primary.active,
                activeContainerColor = category.container,
                activeContentColor = ink,
                enabled = primary.enabled,
            )
        },
        secondary = if (showCancel) {
            { SecondaryActionButton(stringResource(R.string.irlibrary_cancel), actions.onCancelDraft) }
        } else {
            null
        },
    )
}

private data class PrimarySpec(val text: Int, val onClick: () -> Unit, val enabled: Boolean = true, val active: Boolean = false)

// ── 库这一层 ──

@Composable
private fun LibraryPane(state: IrLibraryUiState, actions: IrLibraryActions) {
    val category = Category.LIGHT_COLOR.color
    val typography = ToolboxTheme.typography
    val gap = ToolboxDimens.SectionGapCompact
    // 上一次导入、删除的结果连同上面的间距一起展开、收起
    FollowedBy(
        value = state.notice,
        gap = gap,
        above = {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(
                    when {
                        !state.loaded -> stringResource(R.string.irlibrary_chip_loading)
                        state.remotes.isEmpty() -> stringResource(R.string.irlibrary_chip_empty)
                        else -> stringResource(R.string.irlibrary_chip_count, state.remotes.size)
                    },
                )
                Text(stringResource(R.string.irlibrary_intro), style = typography.bodyStrong, color = ToolboxTheme.colors.ink)
            }
        },
    ) { notice ->
        NoteBar(
            text = noticeText(notice),
            tone = if (notice is LibraryNotice.ImportFailed) NoteTone.Caution else NoteTone.Plain,
        )
    }
    RemoteListCard(state, actions.onOpenRemote)
    RangesNote(state.carrierRanges)
    NoteBar(text = stringResource(R.string.irlibrary_limits), label = stringResource(R.string.ui_note_limit))
    NoteBar(text = stringResource(R.string.irlibrary_usage), label = stringResource(R.string.ui_note_usage))
}

@Composable
private fun noticeText(notice: LibraryNotice): String = when (notice) {
    is LibraryNotice.Imported -> buildString {
        append(stringResource(R.string.irlibrary_imported, notice.title, notice.count))
        if (notice.unsendable > 0) append(stringResource(R.string.irlibrary_imported_unsendable, notice.unsendable))
        if (notice.skippedAt.isNotEmpty()) {
            append(stringResource(R.string.irlibrary_imported_skipped, notice.skippedAt.size, notice.skippedAt.take(3).joinToString(stringResource(R.string.irlibrary_line_separator))))
        }
        if (notice.truncated) append(stringResource(R.string.irlibrary_imported_truncated, MAX_SIGNALS))
    }
    is LibraryNotice.ImportFailed -> stringResource(
        when (notice.reason) {
            ImportFailure.EMPTY -> R.string.irlibrary_fail_empty
            ImportFailure.TOO_LARGE -> R.string.irlibrary_fail_too_large
            ImportFailure.NOT_RECOGNISED -> R.string.irlibrary_fail_not_recognised
            ImportFailure.NO_SIGNALS -> R.string.irlibrary_fail_no_signals
            ImportFailure.UNREADABLE -> R.string.irlibrary_fail_unreadable
            ImportFailure.NO_PICKER -> R.string.irlibrary_fail_no_picker
            ImportFailure.FULL -> R.string.irlibrary_fail_full
            ImportFailure.SAVE_FAILED -> R.string.irlibrary_fail_save
        },
    )
    is LibraryNotice.Deleted -> stringResource(R.string.irlibrary_deleted, notice.title)
}

/** 已导入的遥控器，每个一行，点一行打开。最多 [MAX_REMOTES] 个，不用另外封顶。 */
@Composable
private fun RemoteListCard(state: IrLibraryUiState, onOpen: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.irlibrary_list_title)) {
        when {
            !state.loaded -> Text(stringResource(R.string.irlibrary_list_loading), style = typography.note, color = colors.inkSecondary)
            state.remotes.isEmpty() -> Text(stringResource(R.string.irlibrary_list_empty), style = typography.note, color = colors.inkSecondary)
            else -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.remotes.forEach { entry ->
                    key(entry.id) { RemoteRow(entry) { onOpen(entry.id) } }
                }
                if (state.full) {
                    Text(stringResource(R.string.irlibrary_fail_full), style = typography.note, color = colors.inkSecondary)
                }
            }
        }
    }
}

@Composable
private fun RemoteRow(entry: RemoteEntry, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val caption = stringResource(
        R.string.irlibrary_row_caption,
        entry.count,
        entry.protocol ?: stringResource(R.string.irlibrary_raw_protocol),
    )
    val description = stringResource(R.string.irlibrary_row_description, entry.title, caption)
    val divider = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(onClickLabel = stringResource(R.string.irlibrary_row_action), onClick = onClick)
            .semantics { contentDescription = description }
            .padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {},
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(entry.title, style = typography.bodyStrong, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 本机红外头公布的频段。 */
@Composable
internal fun RangesNote(ranges: List<IntRange>) {
    NoteBar(
        text = if (ranges.isEmpty()) {
            stringResource(R.string.irlibrary_ranges_none)
        } else {
            stringResource(R.string.irlibrary_ranges, formatRanges(ranges))
        },
        label = stringResource(R.string.irlibrary_ranges_label),
    )
}

// ── 预览 ──

internal val PreviewRanges = listOf(30_000..57_000)

private val PreviewEntries = listOf(
    RemoteEntry("a1", "Samsung TV", "Samsung TV.ir", 32, "NECext"),
    RemoteEntry("a2", "客厅空调", "AC.ir", 12, null),
    RemoteEntry("a3", "Sony Bravia", "sony.csv", 48, "Sony12"),
)

/** 预览用的遥控器：一个能发的 NEC 键、一个不认识的协议、一个超出频段的原始码、一个 Pioneer 键。 */
internal fun previewOpenRemote(ranges: List<IntRange> = PreviewRanges): OpenRemote {
    val signals = listOf(
        LibrarySignal("Power", SignalBody.Parsed("NEC", 0x04, 0x08)),
        LibrarySignal("Vol_up", SignalBody.Parsed("NEC", 0x04, 0x02)),
        LibrarySignal("Vol_dn", SignalBody.Parsed("NEC", 0x04, 0x03)),
        LibrarySignal("Input", SignalBody.Parsed("JVC", 0x03, 0x17)),
        LibrarySignal("Mute", SignalBody.Raw(38_000, listOf(9_000, 4_500, 560, 560, 560, 1_690, 560))),
        LibrarySignal("Ch_next", SignalBody.Parsed("Pioneer", 0xAF, 0x36)),
    )
    return buildOpenRemote(PreviewEntries[0], signals, hasEmitter = true, ranges = ranges)
}

private fun previewIndex(): LibraryIndex = LibraryIndex(
    remotes = PreviewEntries,
    macros = listOf(
        Macro("开机静音", "a1", listOf(MacroStep(0, 1, 2_000), MacroStep(4, 1, 500))),
        Macro("音量 +5", "a1", listOf(MacroStep(1, 5, 500))),
    ),
)

@Composable
internal fun IrLibraryPreviewFrame(state: IrLibraryUiState) {
    ToolboxTheme(reducedMotion = true) {
        IrLibraryScreen(state, IrLibraryActions.Noop)
    }
}

@Preview(name = "库 · 空", widthDp = 390, heightDp = 1200)
@Composable
private fun IrLibraryEmptyPreview() = IrLibraryPreviewFrame(IrLibraryUiState(carrierRanges = PreviewRanges, loaded = true))

@Preview(name = "库 · 三个遥控器 · 刚导入", widthDp = 390, heightDp = 1400)
@Composable
private fun IrLibraryListPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = previewIndex(),
        notice = LibraryNotice.Imported("Sony Bravia", 48, 3, listOf(17, 42), truncated = false),
    ),
)

@Preview(name = "库 · 导入失败", widthDp = 390, heightDp = 1400)
@Composable
private fun IrLibraryImportFailedPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = previewIndex(),
        notice = LibraryNotice.ImportFailed(ImportFailure.NOT_RECOGNISED),
    ),
)

@Preview(name = "遥控器 · 按键（一个正在发）", widthDp = 390, heightDp = 1500)
@Composable
private fun IrLibraryKeysPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = listOf(36_000..40_000),
        loaded = true,
        index = previewIndex(),
        open = previewOpenRemote(listOf(36_000..40_000)),
        sending = true,
        sendingSignal = 1,
    ),
)

@Preview(name = "遥控器 · 宏编辑中", widthDp = 390, heightDp = 1600)
@Composable
private fun IrLibraryDraftPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = previewIndex(),
        open = previewOpenRemote(),
        tab = RemoteTab.MACROS,
        draft = MacroDraft("回看", listOf(MacroStep(0, 1, 2_000), MacroStep(1, 3, 500))),
    ),
)

@Preview(name = "遥控器 · 宏列表 · 执行中", widthDp = 390, heightDp = 1400)
@Composable
private fun IrLibraryMacroRunPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = previewIndex(),
        open = previewOpenRemote(),
        tab = RemoteTab.MACROS,
        macroRun = MacroRun(1, 2, 5),
        sending = true,
    ),
)

@Preview(name = "遥控器 · 定时在走", widthDp = 390, heightDp = 1400)
@Composable
private fun IrLibraryTimerPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = previewIndex(),
        open = previewOpenRemote(),
        tab = RemoteTab.TIMER,
        timer = TimerState(target = CellKey.Signal(0), remainingMillis = 2_398_000),
    ),
)

@Preview(name = "没有红外发射头", widthDp = 390, heightDp = 844)
@Composable
private fun IrLibraryNoEmitterPreview() = IrLibraryPreviewFrame(IrLibraryUiState(hasEmitter = false))

@Preview(name = "遥控器 · 按键 · 360 dp 大字", widthDp = 360, heightDp = 1900, fontScale = 1.3f)
@Composable
private fun IrLibraryLargeFontPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = previewIndex(),
        open = previewOpenRemote(),
        failure = "IllegalArgumentException",
    ),
)
