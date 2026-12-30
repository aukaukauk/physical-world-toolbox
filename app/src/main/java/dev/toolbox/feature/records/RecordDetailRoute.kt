package dev.toolbox.feature.records

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecordAttachmentKinds
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.core.record.RecordStatus
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.leavingHidden
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.LocalToolboxHaptics
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.headingLineBreak
import java.time.ZoneId

/**
 * 一条记录的详情页入口（导航图已经接好，签名不要改）。[recordId] 是 `RecordMeta.id`，
 * 从「记录」页签或工具页录完后的提示点进来（`AppNavigator.openRecord`）。
 */
@Composable
fun RecordDetailRoute(recordId: String, nav: AppNavigator) {
    val vm = appViewModel(key = "record-$recordId") { RecordDetailViewModel(recordId, { it.records }, it.hardware, it.live) }
    val meta by vm.meta.collectAsStateWithLifecycle()
    // 读 CSV 做预览是重活：等页面展开完再开始
    val preview by vm.preview.collectAsStateWhenSettled()
    val message by vm.message.collectAsStateWithLifecycle()
    val stoppable by vm.stoppable.collectAsStateWithLifecycle()
    val deleted by vm.isDeleted.collectAsStateWithLifecycle()
    val haptics = LocalToolboxHaptics.current
    LaunchedEffect(deleted) {
        if (deleted) {
            // 删掉了：确认一下再退回去
            haptics.perform(HapticKind.CONFIRM, "records.delete")
            nav.back()
        }
    }
    // 结果提示出现时：存好了是确认，没成（保存、分享、改名、删除）是拒绝
    TransitionHaptic(message, origin = "records.message") { _, shown ->
        when (shown) {
            null, DetailMessage.SAVING -> null
            DetailMessage.SAVED -> HapticKind.CONFIRM
            else -> HapticKind.REJECT
        }
    }

    val context = LocalContext.current
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(CSV_MIME)) { uri ->
        if (uri != null) vm.saveTo(context.contentResolver, uri)
    }
    // 附件的 MIME 类型跟着附件走（RINEX 是 application/octet-stream）；合同在注册时就要定，所以用通用的，
    // 文档选择器按建议文件名的后缀存
    val saveAttachmentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ATTACHMENT_MIME),
    ) { uri ->
        if (uri != null) vm.saveAttachmentTo(context.contentResolver, uri)
    }
    val chooserTitle = stringResource(R.string.records_share)
    val attachmentChooserTitle = stringResource(R.string.records_attachment_share)
    RecordDetailScreen(
        meta = meta,
        preview = preview,
        message = message,
        onBack = nav::back,
        onRename = vm::rename,
        onShare = {
            val intent = vm.shareIntent(context)
            try {
                if (intent == null) vm.onShareFailed() else context.startActivity(Intent.createChooser(intent, chooserTitle))
            } catch (_: ActivityNotFoundException) {
                vm.onShareFailed()
            }
        },
        onSaveTo = {
            vm.suggestedFileName()?.let { name ->
                try {
                    saveLauncher.launch(name)
                } catch (_: ActivityNotFoundException) {
                    vm.onShareFailed()
                }
            }
        },
        onDelete = vm::delete,
        onOpenTool = nav::openTool,
        onOpenSource = nav::openDataSource,
        sourceAvailable = vm::sourceAvailable,
        reportsOnChange = vm::reportsOnChange,
        onShareAttachment = {
            val intent = vm.shareAttachmentIntent(context)
            try {
                if (intent == null) {
                    vm.onShareFailed()
                } else {
                    context.startActivity(Intent.createChooser(intent, attachmentChooserTitle))
                }
            } catch (_: ActivityNotFoundException) {
                vm.onShareFailed()
            }
        },
        onSaveAttachment = {
            vm.suggestedAttachmentName()?.let { name ->
                try {
                    saveAttachmentLauncher.launch(name)
                } catch (_: ActivityNotFoundException) {
                    vm.onShareFailed()
                }
            }
        },
        onStop = vm::stop.takeIf { stoppable },
    )
}

private const val CSV_MIME = "text/csv"
private const val ATTACHMENT_MIME = "application/octet-stream"

/**
 * 记录详情页（无状态）。从上到下：标题卡（分类色方块、名字、开始时间和大小、时长；改名、打开工具）、
 * 整段曲线（按住读数，点开横屏放大）、附件卡（有附件时，例如 RINEX 观测文件）。右上角删除，底部「分享 CSV」「保存到…」。
 * 正在录制的记录不能导出、删除；在后台录的底部换成「停止」。
 *
 * @param onStop 这一条正在录时停止它；不是时为 null。
 */
@Composable
fun RecordDetailScreen(
    meta: DetailMeta,
    preview: PreviewState,
    message: DetailMessage?,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onShare: () -> Unit,
    onSaveTo: () -> Unit,
    onDelete: () -> Unit,
    onOpenTool: (ToolId) -> Unit,
    initiallyConfirmingDelete: Boolean = false,
    onOpenSource: (SourceKey) -> Unit = {},
    sourceAvailable: (SourceKey) -> Boolean = { false },
    reportsOnChange: (SourceKey) -> Boolean = { RecordChart.reportsOnChange(it) },
    onShareAttachment: () -> Unit = {},
    onSaveAttachment: () -> Unit = {},
    onStop: (() -> Unit)? = null,
) {
    val motion = ToolboxTheme.motion
    var confirming by rememberSaveable { mutableStateOf(initiallyConfirmingDelete) }
    val present = meta as? DetailMeta.Present
    val detail = remember(present, sourceAvailable, reportsOnChange) {
        present?.let { RecordDetails.of(it.meta, it.seenAtMillis, ZoneId.systemDefault(), reportsOnChange, sourceAvailable) }
    }
    val curve = detail?.let { rememberRecordCurve(it, preview) }
    ToolScaffold(
        title = stringResource(R.string.records_detail_title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.records_back),
        sectionGap = ToolboxDimens.SectionGapCompact,
        action = if (detail?.canExport == true) {
            { CircleIconButton(ToolboxIcons.Trash, { confirming = true }, stringResource(R.string.records_delete)) }
        } else {
            null
        },
        overlay = {
            if (detail != null && curve != null) WideCurve(curve, detail.name)
            DeleteSheet(
                visible = confirming && detail?.canExport == true,
                count = 1,
                onDelete = {
                    confirming = false
                    onDelete()
                },
                onDismiss = { confirming = false },
            )
        },
        bottomBar = detail?.let { d ->
            {
                Column {
                    // 消息条展开、收起，按钮被平滑地顶上去、落回来。收起时还显示刚才那句
                    val shownMessage = rememberLastNonNull(message)
                    AnimatedVisibility(
                        visible = message != null,
                        enter = motion.expandEnter(),
                        exit = motion.collapseExit(),
                        label = "record-message",
                    ) {
                        // 和按钮之间的 10 dp 放在展开的这一块里，跟着高度一起展开，不在开始时跳一下
                        shownMessage?.let { MessageStrip(it, Modifier.padding(bottom = 10.dp)) }
                    }
                    ToolActionRow(
                        primary = {
                            PrimaryActionButton(
                                text = if (onStop != null) stringResource(R.string.records_stop) else stringResource(R.string.records_share),
                                onClick = onStop ?: onShare,
                                modifier = Modifier.fillMaxWidth(),
                                active = onStop != null,
                                enabled = d.canExport || onStop != null,
                            )
                        },
                        secondary = if (onStop == null) {
                            { SecondaryActionButton(stringResource(R.string.records_save_to), onSaveTo, enabled = d.canExport) }
                        } else {
                            null
                        },
                    )
                }
            }
        },
    ) {
        // 读到记录以后内容淡入（旧的「正在读取」先淡出）。只按「读取中 / 找不到 / 有内容」换；
        // 有内容时改名、录制中每秒变的时长和行数原地更新，不触发过渡
        AnimatedContent(
            targetState = DetailBody.of(detail, meta),
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it.kind },
            label = "record-detail",
        ) { body ->
            Column(
                modifier = Modifier.leavingHidden(this),
                verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact),
            ) {
                when (body) {
                    is DetailBody.Content -> {
                        HeaderCard(body.detail, (preview as? PreviewState.Ready)?.preview, onRename, onOpenTool, onOpenSource)
                        curve?.let { CurveCard(it) }
                        body.detail.attachment?.let { AttachmentCard(it, body.detail, onShareAttachment, onSaveAttachment) }
                    }
                    DetailBody.Missing -> EmptyState(
                        title = stringResource(R.string.records_missing_title),
                        message = stringResource(R.string.records_missing_message),
                        action = stringResource(R.string.records_back),
                        onAction = onBack,
                    )
                    DetailBody.Loading -> Text(
                        stringResource(R.string.records_chart_loading),
                        style = ToolboxTheme.typography.sectionLabel,
                        color = ToolboxTheme.colors.inkSecondary,
                    )
                }
            }
        }
    }
}

/**
 * 详情页正文显示哪一种：读取中、找不到、有内容。[kind] 是过渡的键：只有种类变了才换内容，
 * 同一条记录的元数据变了（改名、录制中的进度）原地更新。
 */
internal sealed interface DetailBody {
    val kind: Kind

    enum class Kind { LOADING, MISSING, CONTENT }

    data object Loading : DetailBody {
        override val kind get() = Kind.LOADING
    }

    data object Missing : DetailBody {
        override val kind get() = Kind.MISSING
    }

    data class Content(val detail: RecordDetail) : DetailBody {
        override val kind get() = Kind.CONTENT
    }

    companion object {
        fun of(detail: RecordDetail?, meta: DetailMeta): DetailBody = when {
            detail != null -> Content(detail)
            meta == DetailMeta.Missing -> Missing
            else -> Loading
        }
    }
}

/** 标题卡：分类色方块、名字（可改）、「开始时间 · 大小」、时长，没正常录完的、数据源中断过的写一句；下面一排小按钮。 */
@Composable
private fun HeaderCard(
    detail: RecordDetail,
    preview: RecordPreview?,
    onRename: (String) -> Unit,
    onOpenTool: (ToolId) -> Unit,
    onOpenSource: (SourceKey) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    var editing by rememberSaveable { mutableStateOf(false) }
    var renameSession by rememberSaveable { mutableIntStateOf(0) }
    val toolName = originName(detail.origin)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.card, ToolboxTheme.shapes.panel)
            // 小按钮和输入框互换时卡片还没变到位，伸到外面的那截裁掉
            .clipToBounds()
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            ToolSwatch(detail.category, 52.dp, originIcon(detail.origin, detail.category))
            Column(Modifier.weight(1f)) {
                // 改名时标题收起、下面换成输入框；改完标题再展开。和下一行之间的 4 dp 放在收起的这一块里
                AnimatedVisibility(
                    visible = !editing,
                    enter = motion.expandEnter(),
                    exit = motion.collapseExit(),
                    label = "record-title",
                ) {
                    Text(
                        remember(detail.name) { RecordDetails.keepWordsTogether(detail.name) },
                        style = typography.sheetTitle.headingLineBreak(),
                        color = colors.ink,
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .semantics { heading() },
                    )
                }
                if (detail.status == RecordStatus.RECORDING) {
                    RecordingMark()
                } else {
                    Text(
                        stringResource(R.string.records_row_subtitle, recordTimeShown(detail.startTime), RecordDetails.noBreak(detail.sizeText)),
                        style = typography.label,
                        color = colors.inkSecondary,
                    )
                }
            }
            // 没正常结束的不知道什么时候停的：写到最后一行为止
            val duration = detail.durationText ?: preview?.lastTimeSeconds?.let { RecordFormat.duration((it * 1000).toLong()) }
            NumericText(duration ?: stringResource(R.string.value_missing), style = typography.readingStat, color = colors.ink, autoShrink = false)
        }
        detail.endReason?.takeIf { it != EndReason.RECORDING }?.let {
            Text(endReasonText(it), style = typography.note, color = colors.inkSecondary)
        }
        if (detail.broken.isNotEmpty()) {
            val names = detail.broken.map { choiceText(it) }.joinToString("、")
            Text(stringResource(R.string.records_broken_note, names), style = typography.note, color = colors.inkSecondary)
        }
        if (detail.lost.isNotEmpty()) {
            val names = detail.lost.map { choiceText(it) }.joinToString("、")
            Text(stringResource(R.string.records_lost_note, names), style = typography.note, color = colors.inkSecondary)
        }
        // 小按钮一排和输入框互换：旧的先淡出，新的再淡入，卡片高度跟着平滑变化。
        // 输入框进来时就请求焦点（和原来一样），键盘不等淡入
        AnimatedContent(
            targetState = editing,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            label = "record-rename",
        ) { renaming ->
            if (renaming) {
                RenameField(
                    initial = detail.title,
                    session = renameSession,
                    onSave = {
                        onRename(it)
                        editing = false
                    },
                    onCancel = { editing = false },
                    modifier = Modifier.leavingHidden(this),
                )
            } else {
                HeaderActions(
                    detail,
                    toolName,
                    onEdit = {
                        renameSession++
                        editing = true
                    },
                    onOpenTool,
                    onOpenSource,
                    Modifier.leavingHidden(this),
                )
            }
        }
    }
}

/** 标题卡下面一排小按钮：改名、打开工具或数据源。 */
@Composable
private fun HeaderActions(
    detail: RecordDetail,
    toolName: String,
    onEdit: () -> Unit,
    onOpenTool: (ToolId) -> Unit,
    onOpenSource: (SourceKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    PillRow(modifier) {
        SmallPillButton(stringResource(R.string.records_rename), onEdit, containerColor = colors.track)
        val tool = detail.tool
        val source = (detail.origin as? RecordOrigin.Source)?.key
        val openLabel = stringResource(
            if (RecordDetails.openLabelNeedsSpace(toolName)) R.string.records_open_tool_spaced else R.string.records_open_tool,
            toolName,
        )
        if (tool != null && detail.toolOpenable) {
            SmallPillButton(
                openLabel,
                { onOpenTool(tool) },
                containerColor = colors.track,
            )
        } else if (source != null && detail.sourceOpenable) {
            SmallPillButton(
                openLabel,
                { onOpenSource(source) },
                containerColor = colors.track,
            )
        }
    }
}

@Composable
private fun RenameField(
    initial: String,
    session: Int,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(initial)
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val description = stringResource(R.string.records_rename_field)
    val save = {
        focusManager.clearFocus()
        onSave(field.text.toString())
    }
    // 每次点「重命名」都重来一遍（[session] 变了）：取消后在输入框淡出途中又点了「重命名」，
    // 这一块不会重建，也要照样填回原标题、拿到焦点
    LaunchedEffect(session) {
        field.setTextAndPlaceCursorAtEnd(initial)
        focus.requestFocus()
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(colors.track, ToolboxTheme.shapes.card)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            BasicTextField(
                state = field,
                textStyle = typography.bodyStrong.copy(color = colors.ink),
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(colors.ink),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { save() },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .semantics { contentDescription = description },
            )
        }
        PillRow {
            SmallPillButton(
                stringResource(R.string.records_rename_save),
                save,
                enabled = RecordDetails.cleanTitle(field.text.toString()) != null,
                containerColor = colors.track,
            )
            SmallPillButton(
                stringResource(R.string.records_rename_cancel),
                {
                    focusManager.clearFocus()
                    onCancel()
                },
                containerColor = colors.track,
            )
        }
    }
}

@Composable
private fun endReasonText(reason: EndReason): String = stringResource(
    when (reason) {
        EndReason.RECORDING -> R.string.records_status_recording
        EndReason.ROW_LIMIT -> R.string.records_end_row_limit
        EndReason.SIZE_LIMIT -> R.string.records_end_size_limit
        EndReason.BUFFER_LIMIT -> R.string.records_end_buffer_limit
        EndReason.ATTACHMENT_LIMIT -> R.string.records_end_attachment_limit
        EndReason.SOURCE_LOST -> R.string.records_end_source_lost
        EndReason.NO_READINGS -> R.string.records_end_no_readings
        EndReason.INTERRUPTED -> R.string.records_end_interrupted
        EndReason.FILE_CHANGED -> R.string.records_end_file_changed
        EndReason.WRITE_ERROR -> R.string.records_end_write_error
    },
)

/**
 * 附件卡：附件是什么（「RINEX 3.05 观测文件」）、后缀和大小、和 CSV 的关系，下面「分享」「保存到…」两个小按钮。
 * 录制中不能导出（同底部按钮）。
 */
@Composable
private fun AttachmentCard(
    attachment: AttachmentInfo,
    detail: RecordDetail,
    onShare: () -> Unit,
    onSave: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    ControlCard(title = stringResource(R.string.records_attachment_heading)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                attachment.name,
                style = ToolboxTheme.typography.bodyStrong,
                color = colors.ink,
                modifier = Modifier
                    .weight(1f)
                    .alignByBaseline(),
            )
            Text(
                stringResource(R.string.records_attachment_meta, attachment.extension, attachment.sizeText),
                style = ToolboxTheme.typography.label,
                color = colors.inkSecondary,
                modifier = Modifier.alignByBaseline(),
            )
        }
        Text(
            attachmentDescription(attachment, detail),
            style = ToolboxTheme.typography.note,
            color = colors.inkSecondary,
        )
        PillRow {
            SmallPillButton(
                stringResource(R.string.records_attachment_share),
                onShare,
                enabled = detail.canExport,
                containerColor = colors.track,
            )
            SmallPillButton(
                stringResource(R.string.records_save_to),
                onSave,
                enabled = detail.canExport,
                containerColor = colors.track,
            )
        }
    }
}

/** 附件的说明：RINEX 观测文件有专门的一句；别的附件只写和 CSV 一起录下。后面接 CSV 自己的大小。 */
@Composable
private fun attachmentDescription(attachment: AttachmentInfo, detail: RecordDetail): String {
    val body = if (attachment.kind == RecordAttachmentKinds.RINEX_OBS) {
        stringResource(R.string.records_attachment_rinex_note)
    } else {
        stringResource(R.string.records_attachment_generic_note)
    }
    val csv = detail.csvSizeText ?: return body
    return stringResource(R.string.records_attachment_with_csv, body, csv)
}

/** 一块内容收起途中还显示收起前的样子：返回最近一次不为 null 的 [value]。 */
@Composable
private fun <T : Any> rememberLastNonNull(value: T?): T? {
    val last = remember { LastValue<T>() }
    if (value != null) last.value = value
    return last.value
}

/** [rememberLastNonNull] 的存放处。不是 State：它只跟着 [value] 变，变的时候调用的地方本来就在重组。 */
private class LastValue<T : Any> {
    var value: T? = null
}

@Composable
private fun MessageStrip(message: DetailMessage, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val failed = message != DetailMessage.SAVED && message != DetailMessage.SAVING
    Text(
        text = stringResource(
            when (message) {
                DetailMessage.SAVING -> R.string.recording_saving
                DetailMessage.SAVED -> R.string.records_saved_to_file
                DetailMessage.SAVE_FAILED -> R.string.records_save_failed
                DetailMessage.ATTACHMENT_SAVE_FAILED -> R.string.records_attachment_save_failed
                DetailMessage.SHARE_FAILED -> R.string.records_share_failed
                DetailMessage.RENAME_FAILED -> R.string.records_rename_failed
                DetailMessage.DELETE_FAILED -> R.string.records_delete_failed
            },
        ),
        style = ToolboxTheme.typography.sectionLabel,
        color = if (failed) colors.onAlert else colors.onInk,
        modifier = modifier
            .background(if (failed) colors.alert else colors.inkFill, ToolboxTheme.shapes.pill)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

// ── 预览 ──

private fun RecordStatus.closedInPreview() = this == RecordStatus.COMPLETE || this == RecordStatus.SOURCE_LOST || this == RecordStatus.FILE_CHANGED

private fun previewMeta(
    status: RecordStatus,
    tool: ToolId? = ToolId.SOUND_LEVEL,
    sourceKey: String? = null,
    title: String = "声级计 12月3日 14:20",
    attachment: dev.toolbox.core.record.RecordAttachment? = null,
    columns: List<RecordColumn> = listOf(RecordColumn("laf", "A 计权声级 LAF", "dB(A)"), RecordColumn("offset", "校准偏移", "dB")),
    gaps: List<dev.toolbox.core.record.RecordGap> = emptyList(),
    rows: Long = 6_650,
) = DetailMeta.Present(
    dev.toolbox.core.record.RecordMeta(
        id = "p",
        tool = tool,
        sourceKey = sourceKey,
        title = title,
        startedAtEpochMillis = System.currentTimeMillis() - 3_600_000,
        endedAtEpochMillis = if (status.closedInPreview()) System.currentTimeMillis() - 3_467_000 else null,
        columns = columns,
        rowCount = rows,
        fileBytes = if (rows == 0L) 52 else 125_000,
        complete = status.closedInPreview(),
        stopReason = when (status) {
            RecordStatus.COMPLETE -> dev.toolbox.core.record.RecordStopReason.USER
            RecordStatus.INTERRUPTED -> dev.toolbox.core.record.RecordStopReason.INTERRUPTED
            RecordStatus.SOURCE_LOST -> dev.toolbox.core.record.RecordStopReason.SOURCE_LOST
            else -> null
        },
        attachment = attachment,
        gaps = gaps,
        csvChange = if (status == RecordStatus.FILE_CHANGED) dev.toolbox.core.record.CsvChange(140_000, 7_900, 124_990) else null,
    ),
)

/** @param lost 这几秒里第一列没有读数。 */
private fun previewChart(lost: ClosedRange<Double>? = null): PreviewState {
    val sampler = PreviewDownsampler(CsvPreviewReader.BUCKETS, 2)
    for (i in 0 until 6_650) {
        val t = i * 0.02
        val v = 52 + 8 * kotlin.math.sin(t / 9) + 4 * kotlin.math.sin(t * 1.7) + if (i % 900 < 30) 15 else 0
        sampler.add(t, doubleArrayOf(if (lost != null && t in lost) Double.NaN else v, -2.5))
    }
    return PreviewState.Ready(sampler.result())
}

private fun previewAxes(): PreviewState {
    val sampler = PreviewDownsampler(CsvPreviewReader.BUCKETS, 3)
    for (i in 0 until 2_100) {
        val t = i * 0.02
        val a = if (t in 10.0..30.0) 1.0 else 0.08
        sampler.add(t, doubleArrayOf(0.2 + 3 * a * kotlin.math.sin(t * 2), 9.6 + 4 * a * kotlin.math.sin(t * 1.7 + 1), -0.8 + 2 * a * kotlin.math.sin(t * 2.3 + 2)))
    }
    return PreviewState.Ready(sampler.result())
}

@Composable
private fun DetailPreview(
    meta: DetailMeta,
    preview: PreviewState,
    confirming: Boolean = false,
    sourceAvailable: (SourceKey) -> Boolean = { false },
) {
    ToolboxTheme(reducedMotion = true) {
        RecordDetailScreen(
            meta, preview, null, {}, {}, {}, {}, {}, {},
            initiallyConfirmingDelete = confirming,
            sourceAvailable = sourceAvailable,
        )
    }
}

@Preview(name = "记录详情 · 数据源（本机有，可以打开）", widthDp = 390, heightDp = 844)
@Composable
private fun RecordDetailSourcePreview() = DetailPreview(
    previewMeta(
        RecordStatus.COMPLETE,
        tool = null,
        sourceKey = SourceKey.Builtin(DataSourceId.ACCELEROMETER).encode(),
        title = "加速度计 12月3日 14:20",
        columns = listOf(RecordColumn("x", "X 轴", "m/s²"), RecordColumn("y", "Y 轴", "m/s²"), RecordColumn("z", "Z 轴", "m/s²")),
    ),
    previewAxes(),
    sourceAvailable = { true },
)

@Preview(name = "记录详情 · 厂商私有传感器（本机没有）", widthDp = 360, heightDp = 700, fontScale = 1.5f)
@Composable
private fun RecordDetailVendorSourcePreview() = DetailPreview(
    previewMeta(
        RecordStatus.COMPLETE,
        tool = null,
        sourceKey = SourceKey.Sensor(65_601, "qti.sensor.amd_lite", "Qualcomm", wakeUp = false).encode(),
        title = "qti.sensor.amd_lite 12月3日 14:20",
    ),
    previewChart(),
)

@Preview(name = "记录详情 · 带 RINEX 附件", widthDp = 390, heightDp = 1500)
@Composable
private fun RecordDetailAttachmentPreview() = DetailPreview(
    previewMeta(
        RecordStatus.COMPLETE,
        tool = null,
        sourceKey = SourceKey.Builtin(DataSourceId.GNSS_MEASUREMENTS).encode(),
        title = "GNSS 原始观测量 12月3日 14:20",
        attachment = dev.toolbox.core.record.RecordAttachment(
            RecordAttachmentKinds.RINEX_OBS, "obs", "RINEX 3.05 观测文件", "application/octet-stream", 364_544,
        ),
    ),
    previewChart(),
)

@Preview(name = "记录详情", widthDp = 390, heightDp = 844)
@Composable
private fun RecordDetailPreview() = DetailPreview(previewMeta(RecordStatus.COMPLETE), previewChart())

@Preview(name = "记录详情 · 文件长度变化", widthDp = 390, heightDp = 1100)
@Composable
private fun RecordDetailFileChangedPreview() = DetailPreview(previewMeta(RecordStatus.FILE_CHANGED), previewChart())

@Preview(name = "记录详情 · 未正常结束 · 删除确认", widthDp = 360, heightDp = 1500, fontScale = 1.5f)
@Composable
private fun RecordDetailInterruptedPreview() = DetailPreview(previewMeta(RecordStatus.INTERRUPTED), previewChart(), confirming = true)

/** 麦克风和光线一起录的。 */
private fun previewPair(status: RecordStatus, vararg gaps: dev.toolbox.core.record.RecordGap, rows: Long = 6_650) = previewMeta(
    status,
    tool = null,
    sourceKey = dev.toolbox.core.record.SourceKeys.encode(listOf(DataSourceId.MICROPHONE.key, DataSourceId.LIGHT.key)),
    title = "麦克风、光线 12月3日 14:20",
    columns = listOf(
        RecordChart.prefixed(0, RecordColumn("rms", "麦克风 电平", "dBFS")), RecordChart.prefixed(1, RecordColumn("illuminance", "光线 照度", "lx")),
    ),
    gaps = gaps.toList(),
    rows = rows,
)

@Preview(name = "记录详情 · 数据源中断过", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun RecordDetailLostPreview() = DetailPreview(
    previewPair(
        RecordStatus.SOURCE_LOST,
        dev.toolbox.core.record.RecordGap(0, 40_000, 70_000), dev.toolbox.core.record.RecordGap(1, 90_000), dev.toolbox.core.record.RecordGap(0, 130_000),
    ),
    previewChart(lost = 40.0..70.0),
)

@Preview(name = "记录详情 · 数据源一个也没打开", widthDp = 390, heightDp = 844)
@Composable
private fun RecordDetailNoReadingsPreview() = DetailPreview(
    previewPair(RecordStatus.SOURCE_LOST, dev.toolbox.core.record.RecordGap(0, 0), dev.toolbox.core.record.RecordGap(1, 0), rows = 0),
    PreviewState.Ready(PreviewDownsampler(CsvPreviewReader.BUCKETS, 2).result()),
)

@Preview(name = "记录详情 · 正在录制，麦克风断着", widthDp = 360, heightDp = 1000, fontScale = 1.3f)
@Composable
private fun RecordDetailReopeningPreview() = DetailPreview(
    previewPair(RecordStatus.RECORDING, dev.toolbox.core.record.RecordGap(1, 40_000, 70_000), dev.toolbox.core.record.RecordGap(0, 90_000)),
    PreviewState.Waiting,
)

@Preview(name = "记录详情 · 正在录制", widthDp = 390, heightDp = 844)
@Composable
private fun RecordDetailRecordingPreview() = DetailPreview(previewMeta(RecordStatus.RECORDING), PreviewState.Waiting)

@Preview(name = "记录详情 · 找不到", widthDp = 390, heightDp = 600)
@Composable
private fun RecordDetailMissingPreview() = DetailPreview(DetailMeta.Missing, PreviewState.Idle)
