package dev.toolbox.feature.irlibrary

import android.content.ActivityNotFoundException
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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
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
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.ir.IrTransmitter
import dev.toolbox.feature.irremote.IrMode
import dev.toolbox.feature.irremote.IrRemoteActions
import dev.toolbox.feature.irremote.IrRemoteScreen
import dev.toolbox.feature.irremote.IrRemoteUiState
import dev.toolbox.feature.irremote.copyPronto
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FadingText
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.rememberRowFades
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 「文件」这一来源的 ViewModel。由红外发射页创建，和自己填码那一边的 ViewModel 各用各的发射头句柄、
 * 各排各的队；换来源时红外发射页会先让离开的那一边停下。
 */
@Composable
internal fun rememberIrLibraryViewModel(): IrLibraryViewModel {
    val context = LocalContext.current
    return appViewModel { _ ->
        val app = context.applicationContext
        IrLibraryViewModel(
            emitter = SystemLibraryEmitter(IrTransmitter(app)),
            store = FileIrLibraryStore(app),
            wallMillis = System::currentTimeMillis,
            untitled = { n -> app.getString(R.string.irlibrary_untitled, n) },
        )
    }
}

/** 把 ViewModel 和系统文件选择器接成页面回调。顶栏返回、系统返回键由红外发射页处理。 */
@Composable
internal fun rememberIrLibraryActions(vm: IrLibraryViewModel): IrLibraryActions {
    val context = LocalContext.current
    // 系统文件选择器：.ir 没有登记的 MIME 类型，按 text/* 过滤会选不了，所以不过滤。读完即用，不拿持久授权
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.import(ContentImportDocument(context.contentResolver, uri))
    }
    return remember(vm, picker) {
        IrLibraryActions(
            onImport = {
                try {
                    picker.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    vm.onPickerMissing()
                }
            },
            onReload = vm::retryLoad,
            onOpenRemote = vm::openRemote,
            onSignal = vm::tapSignal,
            onDeleteRemote = vm::deleteRemote,
            onEdit = vm::startEditing,
            onFinishEdit = vm::finishEditing,
            onRenameRemote = vm::renameRemote,
            onRenameSignal = vm::renameSignal,
            onDeleteKey = vm::deleteSelectedKey,
        )
    }
}

/** 「文件」这一来源的回调，打包成一个对象，预览里用 [IrLibraryActions.Noop]。 */
data class IrLibraryActions(
    val onImport: () -> Unit,
    val onOpenRemote: (String) -> Unit,
    val onSignal: (Int) -> Unit,
    val onDeleteRemote: () -> Unit,
    val onEdit: () -> Unit,
    val onFinishEdit: () -> Unit,
    val onRenameRemote: (String) -> Unit,
    val onRenameSignal: (Int, String) -> Unit,
    val onDeleteKey: () -> Unit,
    val onReload: () -> Unit = {},
) {
    companion object {
        val Noop = IrLibraryActions({}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {})
    }
}

/**
 * 红外发射页里「文件」这一来源的内容（无状态）。两层：文件列表 → 打开的文件（按键格，可以编辑）。
 * 顶栏、说明卡、没有红外头时的提示和底栏都由红外发射页画；底栏放什么见 [libraryBarSpec]。
 */
@Composable
internal fun IrLibraryContent(state: IrLibraryUiState, actions: IrLibraryActions, modifier: Modifier = Modifier) {
    // 导入的结果：成功确认、失败拒绝
    // 按序号认「来了一条新结果」：连着两次一样的失败也各振一次
    TransitionHaptic(state.noticeSeq, origin = "irlibrary") { from, to -> noticeHaptic(from, to, state.notice) }

    val motion = ToolboxTheme.motion
    // 遥控器退出的过渡期间 state.open 已经是 null；退出的那一份按最后一次打开时的状态画，免得淡出时格子消失
    val shownState = rememberLastNonNull(state.takeIf { it.open != null })
    AnimatedContent(
        targetState = state.open != null,
        modifier = modifier,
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

/**
 * 底栏的主按钮。
 *
 * @property text 按钮文字的字符串资源。
 */
internal data class LibraryBarSpec(val text: Int, val onClick: () -> Unit, val enabled: Boolean = true)

/** 「文件」这一来源底栏的主按钮：列表这一层是「导入文件」，打开的文件里是「编辑」，编辑时是「完成」。 */
internal fun libraryBarSpec(state: IrLibraryUiState, actions: IrLibraryActions): LibraryBarSpec {
    val open = state.open
    return when {
        state.loadFailed -> LibraryBarSpec(R.string.irlibrary_retry_load, actions.onReload)
        open == null -> LibraryBarSpec(
            if (state.importing) R.string.irlibrary_importing else R.string.irlibrary_import,
            actions.onImport,
            enabled = state.canImport,
        )
        state.editing -> LibraryBarSpec(R.string.irlibrary_done, actions.onFinishEdit)
        else -> LibraryBarSpec(R.string.irlibrary_edit, actions.onEdit, enabled = !open.lost)
    }
}

// ── 列表这一层 ──

@Composable
private fun LibraryPane(state: IrLibraryUiState, actions: IrLibraryActions) {
    // 上一次导入、删除的结果连同上面的间距一起展开、收起
    FollowedBy(
        value = state.notice,
        gap = ToolboxDimens.SectionGapCompact,
        above = { RemoteListCard(state, actions.onOpenRemote) },
    ) { notice ->
        NoteBar(
            text = noticeText(notice),
            tone = if (notice is LibraryNotice.ImportFailed || notice == LibraryNotice.DeleteFailed) NoteTone.Caution else NoteTone.Plain,
        )
    }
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
    LibraryNotice.DeleteFailed -> stringResource(R.string.irlibrary_delete_failed)
    is LibraryNotice.Deleted -> stringResource(R.string.irlibrary_deleted, notice.title)
}

/** 存着的文件，每个一行，点一行打开。最多 [MAX_REMOTES] 个，不用另外封顶。 */
@Composable
private fun RemoteListCard(state: IrLibraryUiState, onOpen: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    // 一般一下就读完，久了才写「正在读」
    val longWait = rememberLongWait(!state.loaded && !state.loadFailed)
    ControlCard {
        AnimatedContent(
            targetState = state,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = {
                when {
                    it.loadFailed -> R.string.irlibrary_load_failed
                    !it.loaded -> R.string.irlibrary_list_loading
                    it.remotes.isEmpty() -> R.string.irlibrary_list_empty
                    else -> R.string.irlibrary_row_action
                }
            },
            label = "irlibrary-list",
        ) { shown ->
            SwapPane(10.dp) {
                when {
                    shown.loadFailed -> Text(stringResource(R.string.irlibrary_load_failed), style = typography.note, color = colors.alert)
                    !shown.loaded -> FadingText(
                        stringResource(R.string.irlibrary_list_loading).takeIf { longWait },
                        style = typography.note,
                        color = colors.inkSecondary,
                    )
                    shown.remotes.isEmpty() -> Text(stringResource(R.string.irlibrary_list_empty), style = typography.note, color = colors.inkSecondary)
                    else -> FollowedBy(
                        value = R.string.irlibrary_fail_full.takeIf { shown.full },
                        gap = 10.dp,
                        above = {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                val fades = rememberRowFades()
                                shown.remotes.forEach { entry ->
                                    // 导入的新文件淡入
                                    key(entry.id) { fades.MotionRow(lookahead = null) { RemoteRow(entry) { onOpen(entry.id) } } }
                                }
                            }
                        },
                    ) { Text(stringResource(it), style = typography.note, color = colors.inkSecondary) }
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

// ── 预览 ──

internal val PreviewRanges = listOf(30_000..57_000)

private val PreviewEntries = listOf(
    RemoteEntry("a1", "Samsung TV", "Samsung TV.ir", 32, "NECext"),
    RemoteEntry("a2", "客厅空调", "AC.ir", 12, null),
    RemoteEntry("a3", "Sony Bravia", "sony.csv", 48, "Sony12"),
)

/** 预览用的遥控器：几个能发的 NEC 键、一个不认识的协议、一个原始码、一个 Pioneer 键。 */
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

/** 预览整页：红外发射页停在「文件」这一来源上。 */
@Composable
internal fun IrLibraryPreviewFrame(state: IrLibraryUiState) {
    ToolboxTheme(reducedMotion = true) {
        IrRemoteScreen(
            state = IrRemoteUiState(hasEmitter = state.hasEmitter, carrierRanges = state.carrierRanges, mode = IrMode.LIBRARY),
            actions = IrRemoteActions.Noop,
            library = state,
            libraryActions = IrLibraryActions.Noop,
        )
    }
}

@Preview(name = "列表 · 读取失败", widthDp = 390, heightDp = 1000)
@Composable
private fun IrLibraryLoadFailedPreview() = IrLibraryPreviewFrame(IrLibraryUiState(carrierRanges = PreviewRanges, loadFailed = true))

@Preview(name = "列表 · 空", widthDp = 390, heightDp = 1000)
@Composable
private fun IrLibraryEmptyPreview() = IrLibraryPreviewFrame(IrLibraryUiState(carrierRanges = PreviewRanges, loaded = true))

@Preview(name = "列表 · 三个文件 · 刚导入", widthDp = 390, heightDp = 1000)
@Composable
private fun IrLibraryListPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = LibraryIndex(PreviewEntries),
        notice = LibraryNotice.Imported("Sony Bravia", 48, 3, listOf(17, 42), truncated = false),
    ),
)

@Preview(name = "列表 · 导入失败", widthDp = 390, heightDp = 1000)
@Composable
private fun IrLibraryImportFailedPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = LibraryIndex(PreviewEntries),
        notice = LibraryNotice.ImportFailed(ImportFailure.NOT_RECOGNISED),
    ),
)

@Preview(name = "文件 · 刚打开", widthDp = 390, heightDp = 1200)
@Composable
private fun IrLibraryOpenedPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = listOf(36_000..40_000),
        loaded = true,
        index = LibraryIndex(PreviewEntries),
        open = previewOpenRemote(listOf(36_000..40_000)),
    ),
)

@Preview(name = "文件 · 一个键正在发", widthDp = 390, heightDp = 1200)
@Composable
private fun IrLibraryKeysPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = listOf(36_000..40_000),
        loaded = true,
        index = LibraryIndex(PreviewEntries),
        open = previewOpenRemote(listOf(36_000..40_000)),
        sendingSignal = 1,
        lastSent = previewOpenRemote(listOf(36_000..40_000)).let { LastSent(it.id, it.title, it.signals[1]) },
    ),
)

@Preview(name = "文件 · 发射失败 · 360 dp 大字", widthDp = 360, heightDp = 1600, fontScale = 1.3f)
@Composable
private fun IrLibraryLargeFontPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = LibraryIndex(PreviewEntries),
        open = previewOpenRemote(),
        lastSent = previewOpenRemote().let { LastSent(it.id, it.title, it.signals[0]) },
        failure = "IllegalArgumentException",
    ),
)

@Preview(name = "编辑 · 选中 Power", widthDp = 390, heightDp = 1200)
@Composable
private fun IrLibraryEditPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = listOf(36_000..40_000),
        loaded = true,
        index = LibraryIndex(PreviewEntries),
        open = previewOpenRemote(listOf(36_000..40_000)),
        editing = true,
        selectedKey = 0,
    ),
)

@Preview(name = "编辑 · 删键待确认 · 360 dp 大字", widthDp = 360, heightDp = 1600, fontScale = 1.3f)
@Composable
private fun IrLibraryEditLargeFontPreview() = IrLibraryPreviewFrame(
    IrLibraryUiState(
        carrierRanges = PreviewRanges,
        loaded = true,
        index = LibraryIndex(PreviewEntries),
        open = previewOpenRemote(),
        editing = true,
        selectedKey = 3,
        keyDeleteArmed = true,
    ),
)
