package dev.toolbox.feature.records

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.EmptyState
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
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
    val vm = appViewModel(key = "record-$recordId") { RecordDetailViewModel(recordId, { it.records }, it.hardware) }
    val meta by vm.meta.collectAsStateWithLifecycle()
    // 读 CSV 做预览是重活：等页面展开完再开始
    val preview by vm.preview.collectAsStateWhenSettled()
    val message by vm.message.collectAsStateWithLifecycle()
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
            null -> null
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
    )
}

private const val CSV_MIME = "text/csv"
private const val ATTACHMENT_MIME = "application/octet-stream"

/**
 * 记录详情页（无状态）。从上到下：标题卡（分类色方块、标题、工具和开始时间、状态；改名、打开工具）、
 * 键值格（时长、行数、大小、结束原因）、附件卡（有附件时，例如 RINEX 观测文件：是什么、多大，分享、保存到…）、
 * 整段曲线（多列时可以切换）、各列的名称和单位、CSV 格式说明、删除。
 * 底部是「分享 CSV」「保存到…」。正在录制的记录不能导出、删除，写明原因。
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
    onShareAttachment: () -> Unit = {},
    onSaveAttachment: () -> Unit = {},
) {
    val motion = ToolboxTheme.motion
    val present = meta as? DetailMeta.Present
    val detail = remember(present?.meta, sourceAvailable) {
        present?.let { RecordDetails.of(it.meta, System.currentTimeMillis(), ZoneId.systemDefault(), sourceAvailable) }
    }
    ToolScaffold(
        title = stringResource(R.string.records_detail_title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.records_back),
        sectionGap = ToolboxDimens.SectionGapCompact,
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
                                text = stringResource(R.string.records_share),
                                onClick = onShare,
                                modifier = Modifier.fillMaxWidth(),
                                enabled = d.canExport,
                            )
                        },
                        secondary = {
                            SecondaryActionButton(stringResource(R.string.records_save_to), onSaveTo, enabled = d.canExport)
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
                    is DetailBody.Content -> DetailContent(
                        body.detail, preview, onRename, onDelete, onOpenTool, onOpenSource, initiallyConfirmingDelete,
                        onShareAttachment, onSaveAttachment,
                    )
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

@Composable
private fun DetailContent(
    detail: RecordDetail,
    preview: PreviewState,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onOpenTool: (ToolId) -> Unit,
    onOpenSource: (SourceKey) -> Unit,
    initiallyConfirmingDelete: Boolean,
    onShareAttachment: () -> Unit,
    onSaveAttachment: () -> Unit,
) {
    val motion = ToolboxTheme.motion
    Column {
        HeaderCard(detail, onRename, onOpenTool, onOpenSource)
        // 录制结束（看着详情页时停了录制）：提示条收起，下面的内容平滑地补上来。
        // 和标题卡之间的间距放在收起的这一块里，跟着高度一起收
        AnimatedVisibility(
            visible = detail.status == RecordStatus.RECORDING,
            enter = motion.expandEnter(),
            exit = motion.collapseExit(),
            label = "record-recording-note",
        ) {
            NoteBar(
                stringResource(R.string.records_recording_note),
                modifier = Modifier.padding(top = ToolboxDimens.SectionGapCompact),
                tone = NoteTone.Caution,
            )
        }
    }
    InfoGrid(detail, (preview as? PreviewState.Ready)?.preview)
    detail.attachment?.let { AttachmentCard(it, detail, onShareAttachment, onSaveAttachment) }
    PreviewCard(detail, preview)
    ColumnsCard(detail.columns)
    Column {
        NoteBar(stringResource(R.string.records_csv_note), label = stringResource(R.string.records_csv_label))
        // 录制结束后才能删：「删除」展开出来，不是突然多一块
        AnimatedVisibility(
            visible = detail.canExport,
            enter = motion.expandEnter(),
            exit = motion.collapseExit(),
            label = "record-delete",
        ) {
            DeleteSection(onDelete, initiallyConfirmingDelete, Modifier.padding(top = ToolboxDimens.SectionGapCompact))
        }
    }
}

/**
 * 标题卡：分类色方块 + 标题（可改名）+「工具 · 开始时间」+ 状态，下面一排小按钮。
 * 数据源录的记录写数据源名、带「数据源」小标签，按钮是「打开〈数据源名〉」（这台手机上有这个数据源时）。
 */
@Composable
private fun HeaderCard(
    detail: RecordDetail,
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
            .clip(ToolboxTheme.shapes.dataPanel)
            .background(colors.card)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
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
                        remember(detail.title) { RecordDetails.keepWordsTogether(detail.title) },
                        style = typography.pageTitle.headingLineBreak(),
                        color = colors.ink,
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .semantics { heading() },
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        stringResource(
                            R.string.records_row_subtitle,
                            toolName,
                            RecordDetails.noBreak(recordTimeText(detail.startTime)),
                            RecordDetails.noBreak(detail.sizeText),
                        ),
                        style = typography.label,
                        color = colors.inkSecondary,
                    )
                    OriginAndStatus(detail.origin, detail.status, attachmentKind = detail.attachment?.kind)
                }
            }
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
    // 每次点「改名」都重来一遍（[session] 变了）：取消后在输入框淡出途中又点了「改名」，
    // 这一块不会重建，也要照样填回原标题、拿到焦点
    LaunchedEffect(session) {
        field.setTextAndPlaceCursorAtEnd(initial)
        focus.requestFocus()
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(ToolboxTheme.shapes.card)
                .background(colors.track)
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

/** 时长（没正常结束时是曲线读出来的数据跨度）、行数、大小，非正常结束时再加一格结束原因。 */
@Composable
private fun InfoGrid(detail: RecordDetail, preview: RecordPreview?) {
    val missing = stringResource(R.string.value_missing)
    val duration = detail.durationText
    val items = buildList {
        if (duration != null) {
            add(KeyValue(stringResource(R.string.records_info_duration), duration))
        } else {
            val span = preview?.lastTimeSeconds?.let { RecordFormat.duration((it * 1000).toLong()) } ?: missing
            add(KeyValue(stringResource(R.string.records_info_data_span), span))
        }
        add(KeyValue(stringResource(R.string.records_info_rows), detail.rowsText))
        add(KeyValue(stringResource(R.string.records_info_size), detail.sizeText))
        detail.endReason?.let { add(KeyValue(stringResource(R.string.records_info_end), endReasonText(it), wide = true)) }
    }
    KeyValueGrid(items)
}

@Composable
private fun endReasonText(reason: EndReason): String = stringResource(
    when (reason) {
        EndReason.RECORDING -> R.string.records_end_recording
        EndReason.ROW_LIMIT -> R.string.records_end_row_limit
        EndReason.SIZE_LIMIT -> R.string.records_end_size_limit
        EndReason.BUFFER_LIMIT -> R.string.records_end_buffer_limit
        EndReason.ATTACHMENT_LIMIT -> R.string.records_end_attachment_limit
        EndReason.INTERRUPTED -> R.string.records_end_interrupted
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

/** 列名加单位：「A 计权声级 LAF (dB(A))」那样写在 CSV 表头里，这里写成「名称 · 单位」。 */
@Composable
private fun columnTitle(column: RecordColumn): String =
    column.unit?.takeIf { it.isNotBlank() }?.let { "${column.label} · $it" } ?: column.label

/**
 * 整段曲线：读 CSV 降采样（[CsvPreviewReader]），每一小段画最低和最高。多列时上面一排选项切换看哪一列。
 */
@Composable
private fun PreviewCard(detail: RecordDetail, preview: PreviewState) {
    val motion = ToolboxTheme.motion
    val columns = detail.columns
    var selected by rememberSaveable(detail.id) { mutableIntStateOf(0) }
    val column = selected.coerceIn(0, (columns.size - 1).coerceAtLeast(0))
    val ready = (preview as? PreviewState.Ready)?.preview
    val range = ready?.takeIf { columns.isNotEmpty() }?.range(column)
    // 这一列一个读数都没有（全是空格子）时不给缓冲，图表显示「没有读数」而不是一片空白
    val empty = remember { TimeSeriesBuffer(2) }
    val buffer = remember(ready, column, range) { ready?.takeIf { range != null }?.let { previewBuffer(it, column) } }
    val unit = columns.getOrNull(column)?.unit?.takeIf { it.isNotBlank() }
    // 整段是一条平线时纵轴是围着它的固定范围（flatRange），图例不写「纵轴 1.00 到 1.00」，写「一直是 1.00」
    val flat = range?.let { RecordDetails.flatRange(it) }
    val flatValue = range?.let { RecordDetails.flatValue(it) }?.let { RecordDetails.axisNumber(it) }
    ChartCard(
        title = stringResource(R.string.records_chart_title),
        legend = if (range != null && ready.lastTimeSeconds != null) {
            {
                val lo = RecordDetails.axisNumber(range.first)
                val hi = RecordDetails.axisNumber(range.second)
                val span = RecordFormat.duration((ready.lastTimeSeconds * 1000).toLong())
                ChartLegend(
                    if (flatValue != null) {
                        stringResource(R.string.records_chart_legend_flat, unit?.let { "$flatValue $it" } ?: flatValue, span)
                    } else {
                        stringResource(R.string.records_chart_legend, lo, unit?.let { "$hi $it" } ?: hi, span)
                    },
                )
            }
        } else {
            null
        },
    ) {
        if (columns.size > 1) {
            val options = remember(columns) { RecordDetails.optionLabels(columns) }
            // 选项上的字是缩短过的：下面写这一列完整的名称和单位。换到没缩短的一列时这一行收起，
            // 收起途中还写着刚才那一列；和选项之间的 10 dp（ChartCard 的块间距）放在收起的这一块里
            val fullName = if (options[column] != columns[column].label || columns.size > RecordDetails.MAX_EQUAL_OPTIONS) {
                columnTitle(columns[column])
            } else {
                null
            }
            val shownName = rememberLastNonNull(fullName)
            Column {
                if (columns.size <= RecordDetails.MAX_EQUAL_OPTIONS) {
                    OptionGroup(labels = options, selectedIndex = column, onSelect = { selected = it })
                } else {
                    ScrollingOptionGroup(
                        labels = options,
                        selectedIndex = column,
                        onSelect = { selected = it },
                        descriptions = columns.map { it.label },
                    )
                }
                AnimatedVisibility(
                    visible = fullName != null,
                    enter = motion.expandEnter(),
                    exit = motion.collapseExit(),
                    label = "record-column-name",
                ) {
                    Text(
                        shownName.orEmpty(),
                        style = ToolboxTheme.typography.label,
                        color = ToolboxTheme.colors.inkSecondary,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }
        }
        val status = when (preview) {
            PreviewState.Waiting -> stringResource(R.string.records_recording_note)
            PreviewState.Failed -> stringResource(R.string.records_chart_failed)
            PreviewState.Idle, PreviewState.Loading -> stringResource(R.string.records_chart_loading)
            is PreviewState.Ready -> stringResource(R.string.records_chart_empty)
        }
        val name = columns.getOrNull(column)?.let { columnTitle(it) }.orEmpty()
        val description = when {
            flatValue != null -> stringResource(R.string.records_chart_description_flat, name, flatValue)
            range != null -> stringResource(
                R.string.records_chart_description, name, RecordDetails.axisNumber(range.first), RecordDetails.axisNumber(range.second),
            )
            else -> status
        }
        TimeSeriesChart(
            data = buffer ?: empty,
            lines = listOf(ChartLines.primary),
            contentDescription = description,
            windowMillis = buffer?.latestTime?.coerceAtLeast(1) ?: 1,
            range = flat?.let { ChartRange.Fixed(it.first, it.second) } ?: ChartRange.Auto(),
            yLabels = { RecordDetails.axisNumber(it.toDouble()) },
            emptyText = status,
            height = 140.dp,
        )
        if (range != null) {
            Text(stringResource(R.string.records_chart_note), style = ToolboxTheme.typography.tag, color = ToolboxTheme.colors.inkSecondary)
        }
    }
}

/** 各列：第一列是时间（秒），后面每列一个读数，写名称和单位。 */
@Composable
private fun ColumnsCard(columns: List<RecordColumn>) {
    ControlCard(title = stringResource(R.string.records_columns_title)) {
        ColumnLine(stringResource(R.string.records_column_time), stringResource(R.string.records_column_time_detail))
        columns.forEach { c ->
            ColumnLine(c.label, c.unit?.takeIf { it.isNotBlank() } ?: stringResource(R.string.records_column_no_unit))
        }
    }
}

@Composable
private fun ColumnLine(name: String, detail: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 名称和单位字号不同：按第一行的基线对齐（顶对齐时小字的单位比名称高出一截）
        // 列名是名称：折行时各行长度平均，不让最后一两个字（「力）」）单独落到下一行
        Text(
            name,
            style = ToolboxTheme.typography.bodyStrong.headingLineBreak(),
            color = ToolboxTheme.colors.ink,
            modifier = Modifier
                .weight(1f)
                .alignByBaseline(),
        )
        Text(
            detail,
            style = ToolboxTheme.typography.label,
            color = ToolboxTheme.colors.inkSecondary,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

/** 删除：先是一个小按钮，点了以后原地换成深色确认卡（「删除」「取消」），不用对话框。 */
@Composable
private fun DeleteSection(onDelete: () -> Unit, initiallyConfirming: Boolean, modifier: Modifier = Modifier) {
    var confirming by rememberSaveable { mutableStateOf(initiallyConfirming) }
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val swap = updateTransition(confirming, label = "record-delete")
    // 确认卡在页面最底下，展开后会被底部按钮挡住：滚到能看见整张卡，再往下多留出底部按钮的高度。
    // 等胶囊换成确认卡的过渡（连同高度）走完再滚：高度还在长的时候滚动区还没变长，只能滚到一半
    val bringIntoView = remember { BringIntoViewRequester() }
    val barAllowance = with(LocalDensity.current) { 120.dp.toPx() }
    // 尺寸不放进 State：高度动画每帧都在变，不让这一块每帧重组
    val size = remember { IntArray(2) }
    val settled = swap.currentState == swap.targetState
    LaunchedEffect(confirming, settled) {
        if (!confirming || !settled || initiallyConfirming) return@LaunchedEffect
        withFrameNanos { } // 等这一帧排完版，量到的是确认卡最后的大小
        if (size[1] > 0) bringIntoView.bringIntoView(Rect(0f, 0f, size[0].toFloat(), size[1] + barAllowance))
    }
    // 胶囊按钮原地换成深色确认卡：旧的先淡出、新的再淡入，高度平滑地长出来（取消时反过来）
    swap.AnimatedContent(
        modifier = modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoView)
            .onSizeChanged {
                size[0] = it.width
                size[1] = it.height
            },
        transitionSpec = { motion.contentSwap() },
    ) { shownConfirming ->
        if (shownConfirming) {
            DeleteConfirmCard(onDelete, onCancel = { confirming = false }, Modifier.leavingHidden(this))
        } else {
            SmallPillButton(
                stringResource(R.string.records_delete),
                { confirming = true },
                modifier = Modifier.leavingHidden(this),
                containerColor = colors.card,
            )
        }
    }
}

/** 删除的确认卡：深底，「删除这条记录？」和说明，下面「删除」「取消」。 */
@Composable
private fun DeleteConfirmCard(onDelete: () -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.inkFill)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.records_delete_confirm_question), style = ToolboxTheme.typography.cardTitle, color = colors.onInk)
            Text(stringResource(R.string.records_delete_confirm_body), style = ToolboxTheme.typography.note, color = colors.onInkSecondary)
        }
        ToolActionRow(
            primary = {
                PrimaryActionButton(
                    text = stringResource(R.string.records_delete_confirm),
                    onClick = onDelete,
                    modifier = Modifier.fillMaxWidth(),
                    active = true,
                )
            },
            secondary = { SecondaryActionButton(stringResource(R.string.records_delete_cancel), onCancel) },
        )
    }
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
    val failed = message != DetailMessage.SAVED
    Text(
        text = stringResource(
            when (message) {
                DetailMessage.SAVED -> R.string.records_saved_to_file
                DetailMessage.SAVE_FAILED -> R.string.records_save_failed
                DetailMessage.SHARE_FAILED -> R.string.records_share_failed
                DetailMessage.RENAME_FAILED -> R.string.records_rename_failed
                DetailMessage.DELETE_FAILED -> R.string.records_delete_failed
            },
        ),
        style = ToolboxTheme.typography.sectionLabel,
        color = if (failed) colors.onAlert else colors.onInk,
        modifier = modifier
            .clip(ToolboxTheme.shapes.pill)
            .background(if (failed) colors.alert else colors.inkFill)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

// ── 预览 ──

private fun previewMeta(
    status: RecordStatus,
    tool: ToolId? = ToolId.SOUND_LEVEL,
    sourceKey: String? = null,
    title: String = "声级计 12月3日 14:20",
    attachment: dev.toolbox.core.record.RecordAttachment? = null,
) = DetailMeta.Present(
    dev.toolbox.core.record.RecordMeta(
        id = "p",
        tool = tool,
        sourceKey = sourceKey,
        title = title,
        startedAtEpochMillis = System.currentTimeMillis() - 3_600_000,
        endedAtEpochMillis = if (status == RecordStatus.COMPLETE) System.currentTimeMillis() - 3_467_000 else null,
        columns = listOf(RecordColumn("laf", "A 计权声级 LAF", "dB(A)"), RecordColumn("offset", "校准偏移", "dB")),
        rowCount = 6_650,
        fileBytes = 125_000,
        complete = status == RecordStatus.COMPLETE,
        stopReason = when (status) {
            RecordStatus.COMPLETE -> dev.toolbox.core.record.RecordStopReason.USER
            RecordStatus.INTERRUPTED -> dev.toolbox.core.record.RecordStopReason.INTERRUPTED
            else -> null
        },
        attachment = attachment,
    ),
)

private fun previewChart(): PreviewState {
    val sampler = PreviewDownsampler(CsvPreviewReader.BUCKETS, 2)
    for (i in 0 until 6_650) {
        val t = i * 0.02
        val v = 52 + 8 * kotlin.math.sin(t / 9) + 4 * kotlin.math.sin(t * 1.7) + if (i % 900 < 30) 15 else 0
        sampler.add(t, doubleArrayOf(v, -2.5))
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

@Preview(name = "记录详情 · 数据源（本机有，可以打开）", widthDp = 390, heightDp = 700)
@Composable
private fun RecordDetailSourcePreview() = DetailPreview(
    previewMeta(RecordStatus.COMPLETE, tool = null, sourceKey = SourceKey.Builtin(DataSourceId.PRESSURE).encode(), title = "气压计 12月3日 14:20"),
    previewChart(),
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

@Preview(name = "记录详情", widthDp = 390, heightDp = 1300)
@Composable
private fun RecordDetailPreview() = DetailPreview(previewMeta(RecordStatus.COMPLETE), previewChart())

@Preview(name = "记录详情 · 未正常结束 · 删除确认", widthDp = 360, heightDp = 1500, fontScale = 1.5f)
@Composable
private fun RecordDetailInterruptedPreview() = DetailPreview(previewMeta(RecordStatus.INTERRUPTED), previewChart(), confirming = true)

@Preview(name = "记录详情 · 正在录制", widthDp = 390, heightDp = 1000)
@Composable
private fun RecordDetailRecordingPreview() = DetailPreview(previewMeta(RecordStatus.RECORDING), PreviewState.Waiting)

@Preview(name = "记录详情 · 找不到", widthDp = 390, heightDp = 600)
@Composable
private fun RecordDetailMissingPreview() = DetailPreview(DetailMeta.Missing, PreviewState.Idle)
