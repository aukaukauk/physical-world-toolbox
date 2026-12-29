package dev.toolbox.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.core.record.RecordStopReason
import dev.toolbox.core.record.RecorderError
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopCause
import dev.toolbox.ui.haptics.RecordingHapticsEffect
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlinx.coroutines.delay

/**
 * 工具页底部带录制的操作行：上面一条录制状态（录制中 / 已保存 / 出错，空闲时没有），下面是 [ToolActionRow]，
 * 主按钮是 [RecordButton]。放在 [ToolScaffold] 的 `bottomBar` 里，代替原来的 `ToolActionRow`：
 *
 * ```
 * bottomBar = {
 *     RecordingActionRow(
 *         state = recording,                       // vm.recorder.state
 *         onToggle = onRecord,                     // 没在录 → 开始；在录 → 停止
 *         onOpenRecord = onOpenRecord,             // nav::openRecord
 *         onDismiss = onDismissRecording,          // vm.recorder::dismiss
 *         secondary = { SecondaryActionButton(…) },
 *     )
 * }
 * ```
 *
 * 状态条浮在内容上方，和按钮一样四周带一圈淡阴影。出现时从按钮上方展开，消失时收起；「录制中」→「已保存」是原地换内容
 * （见 [RecordingStatus]）。「已保存」的提示不打断操作：不挡读数、不用对话框，
 * 用户停止的约 [SAVED_NOTICE_MILLIS] 毫秒后自己消失（只在页面开着时计时，切到后台回来还能看到）；
 * 自动停止（离开页面、到了上限）和出错的提示一直留着，直到点关闭或开始下一次录制。
 *
 * @param enabled 主按钮能不能点（例如还没有权限、数据源打不开）。在录时始终可以点「停止」。
 * @param note 录制中多写的一行。只给离开就停的页面（相机）用，其余页面离开、锁屏都接着录，不用说。
 * @param covered 这一行被整个盖住了（照度计压暗屏幕）：录制照常，红点不闪。
 */
@Composable
fun RecordingActionRow(
    state: RecorderState,
    onToggle: () -> Unit,
    onOpenRecord: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    note: String? = null,
    covered: Boolean = false,
    secondary: (@Composable () -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth()) {
        // 状态条和按钮之间的 10 dp 算在状态条里，跟着它一起展开、收起
        RecordingStatus(state, onOpenRecord, onDismiss, gap = 10.dp, note = note, covered = covered)
        ToolActionRow(
            primary = { RecordButton(state, onToggle, Modifier.fillMaxWidth(), enabled) },
            secondary = secondary,
        )
    }
}

/**
 * 录制主按钮（设计稿 Sound / ToolGMeter 的录制按钮）：空闲时深色「● 录制」；录制中变成警示红、圆角 30 → 20、
 * 圆点变方块，文字「停止 01:23」；保存时不可点「正在保存…」。
 *
 * 触感按录制器状态的变化出（[RecordingHapticsEffect]）：开始确认、保存确认、到上限 / 数据源断了 / 出错拒绝。
 * 所在页面的数据来自加速度计、陀螺仪、磁力计或麦克风时，开始那一下不出，录制期间整个界面不出任何触感。
 */
@Composable
fun RecordButton(
    state: RecorderState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    RecordingHapticsEffect(state)
    val text = when (state) {
        RecorderState.Starting -> stringResource(R.string.recording_starting)
        is RecorderState.Recording -> stringResource(R.string.recording_stop, RecordFormat.timer(state.elapsedNanos))
        is RecorderState.Saving -> stringResource(R.string.recording_saving)
        else -> stringResource(R.string.recording_start)
    }
    val active = state is RecorderState.Starting || state is RecorderState.Recording || state is RecorderState.Saving
    PrimaryActionButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        active = active,
        recordDot = true,
        // 「录制」→「停止 00:00」→「正在保存…」→「录制」换文字时过渡；计时每秒变不算
        textKey = recordButtonPhase(state),
        // 在录时一定能停；保存那一瞬间不能再点
        enabled = when (state) {
            is RecorderState.Saving -> false
            RecorderState.Starting, is RecorderState.Recording -> true
            else -> enabled
        },
    )
}

/**
 * 操作行上面的录制状态条。空闲时不占位置。
 *
 * - 录制中：白底，闪烁红点 +「录制中 · 1,234 行 · 56.3 KB」；离开就停的页面下面多一行写明（note）。
 * - 已保存：深色底，「已保存到记录 · 2:13 · 6,650 行」，自动停止时再写一句原因；右边「查看」和关闭。
 * - 出错：警示红底，写明原因；有记录时也能「查看」已经写下的部分。
 *
 * 条里的文字在窄屏大字下会折成两三行：按均衡折行（[headingLineBreak]），不让最后一个字单独占一行。
 *
 * 动效（[dev.toolbox.ui.theme.ToolboxMotion]）：条从没有到有时展开（`expandEnter`），从有到没有时收起（`collapseExit`），
 * 收起的过程中还显示最后的内容；录制中 → 已保存 / 出错是原地换内容（`contentSwap`），不先收起再展开。
 * 换内容只按状态的种类算，录制中每 250 ms 一次的时长、行数、大小变化原地更新，不触发过渡。
 * 「正在开始」「正在保存」那一瞬间条不动，保持之前的样子（见 [recordingStrip]）。「减少动态效果」时直接出现和消失。
 *
 * @param gap 条下面和按钮之间的距离，算在条里跟着展开、收起。放在 `spacedBy` 的 Column 里时保持 0。
 * @param covered 见 [RecordingActionRow]。
 */
@Composable
fun RecordingStatus(
    state: RecorderState,
    onOpenRecord: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    gap: Dp = 0.dp,
    note: String? = null,
    covered: Boolean = false,
) {
    val motion = ToolboxTheme.motion
    val memo = remember { StripMemo() }
    val strip = recordingStrip(state, memo.current)
    memo.current = strip
    if (strip != null) memo.last = strip
    // 给阴影留的那一截在条的上方、不算进版面：高度从这一截开始长、收到这一截为止，版面上的高度才是从 0 平滑地变
    val haloTop = with(LocalDensity.current) { FloatingHaloRoom.roundToPx() }
    AnimatedVisibility(
        visible = strip != null,
        // 状态条四周的阴影算进这一层的边界：展开、收起、换内容时不会被裁掉，过渡完才出现
        modifier = modifier.haloRoom(),
        enter = motion.expandEnter(fromHeight = haloTop),
        exit = motion.collapseExit(toHeight = haloTop),
        label = "recording-status",
    ) {
        // 收起时 strip 已经是 null：画最后一次的内容
        val shown = strip ?: memo.last ?: return@AnimatedVisibility
        AnimatedContent(
            targetState = shown,
            transitionSpec = { motion.contentSwap() },
            contentKey = { it::class },
            label = "recording-status-kind",
        ) { s ->
            // 留给阴影的一圈和下面的间距都在每一份内容自己的边界里（淡入淡出按这个边界画）
            StatusStrip(s, note, covered, onOpenRecord, onDismiss, Modifier.insideHaloRoom().padding(bottom = gap))
        }
    }
    // 按真实状态计时，不按画出来的
    if (state is RecorderState.Saved && state.cause == StopCause.USER) AutoDismiss(state.recordId, onDismiss)
}

/** [RecordingStatus] 记住的状态条：现在显示的（可能为 null）和最后一次不为 null 的（收起时画它）。 */
private class StripMemo {
    var current: RecorderState? = null
    var last: RecorderState? = null
}

/**
 * 录制器在 [state] 时状态条显示哪一种（纯函数，单元测试覆盖）：录制中、已保存、出错各自显示；
 * 「正在开始」「正在保存」只停留一瞬间，保持 [shown]（现在显示的那一种，可能为 null），条不会先收起再展开；
 * 空闲时没有。
 */
internal fun recordingStrip(state: RecorderState, shown: RecorderState?): RecorderState? = when (state) {
    is RecorderState.Recording, is RecorderState.Saved, is RecorderState.Failed -> state
    RecorderState.Starting, is RecorderState.Saving -> shown
    else -> null
}

/** 录制按钮文字的种类（[PrimaryActionButton] 的 textKey）：只有这个变了才做文字过渡。 */
internal enum class RecordButtonPhase { IDLE, RUNNING, SAVING }

/** 「正在开始」和「录制中」算同一种（前者通常只有一帧），时长每秒变化不算换种类。纯函数，单元测试覆盖。 */
internal fun recordButtonPhase(state: RecorderState): RecordButtonPhase = when (state) {
    RecorderState.Starting, is RecorderState.Recording -> RecordButtonPhase.RUNNING
    is RecorderState.Saving -> RecordButtonPhase.SAVING
    else -> RecordButtonPhase.IDLE
}

@Composable
private fun StatusStrip(
    state: RecorderState,
    note: String?,
    covered: Boolean,
    onOpenRecord: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state) {
        is RecorderState.Recording -> LiveStrip(state, note, covered, modifier)
        is RecorderState.Saved -> {
            NoticeStrip(
                title = stringResource(
                    R.string.recording_saved,
                    RecordFormat.duration(state.durationMillis),
                    RecordFormat.rows(state.rows),
                ),
                detail = savedDetail(state),
                container = ToolboxTheme.colors.inkFill,
                content = ToolboxTheme.colors.onInk,
                secondaryContent = ToolboxTheme.colors.onInkSecondary,
                recordId = state.recordId,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismiss,
                modifier = modifier,
            )
        }
        is RecorderState.Failed -> NoticeStrip(
            title = stringResource(
                when (state.error) {
                    RecorderError.START_FAILED -> R.string.recording_failed_start
                    RecorderError.WRITE_FAILED -> R.string.recording_failed_write
                },
            ),
            detail = null,
            container = ToolboxTheme.colors.alert,
            content = ToolboxTheme.colors.onAlert,
            secondaryContent = ToolboxTheme.colors.onAlert,
            recordId = state.recordId,
            onOpenRecord = onOpenRecord,
            onDismiss = onDismiss,
            modifier = modifier,
        )
        else -> Unit
    }
}

/** 用户自己停的「已保存」提示多久后消失。 */
const val SAVED_NOTICE_MILLIS = 6_000L

@Composable
private fun AutoDismiss(key: String, onDismiss: () -> Unit) {
    val dismiss by rememberUpdatedState(onDismiss)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(key, lifecycle) {
        // 只在页面看得见时计时：切到后台再回来，从头再给几秒
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(SAVED_NOTICE_MILLIS)
            dismiss()
        }
    }
}

@Composable
private fun savedDetail(state: RecorderState.Saved): String? = when (state.reason) {
    RecordStopReason.ROW_LIMIT -> stringResource(R.string.recording_saved_row_limit)
    RecordStopReason.SIZE_LIMIT -> stringResource(R.string.recording_saved_size_limit)
    RecordStopReason.BUFFER_LIMIT -> stringResource(R.string.recording_saved_buffer_limit)
    else -> when (state.cause) {
        StopCause.LEFT_SCREEN -> stringResource(R.string.recording_saved_left)
        StopCause.SOURCE_LOST -> stringResource(R.string.recording_saved_source_lost)
        else -> null
    }
}

@Composable
private fun LiveStrip(state: RecorderState.Recording, note: String?, covered: Boolean, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(
        modifier = modifier
            .fillMaxWidth()
            // 浮在内容上方时和底部操作按钮一样，四周一圈淡阴影
            .floatingHalo(ToolboxTheme.shapes.card, colors.ink, LocalFloatingActions.current)
            .background(colors.card, ToolboxTheme.shapes.card)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) { },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            LiveDot(blinking = !covered)
            Text(
                text = stringResource(R.string.recording_live, RecordFormat.rows(state.rows), RecordFormat.bytes(state.bytes)),
                style = typography.sectionLabel.headingLineBreak(),
                color = colors.ink,
            )
        }
        if (note != null) Text(note, style = typography.label.headingLineBreak(), color = colors.inkSecondary)
    }
}

@Composable
private fun NoticeStrip(
    title: String,
    detail: String?,
    container: Color,
    content: Color,
    secondaryContent: Color,
    recordId: String?,
    onOpenRecord: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = modifier
            .fillMaxWidth()
            // 浮在内容上方时和底部操作按钮一样，四周一圈淡阴影
            .floatingHalo(ToolboxTheme.shapes.card, colors.ink, LocalFloatingActions.current)
            .background(container, ToolboxTheme.shapes.card)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 6.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = typography.sectionLabel.headingLineBreak(), color = content)
            if (detail != null) Text(detail, style = typography.label.headingLineBreak(), color = secondaryContent)
        }
        if (recordId != null) {
            SmallPillButton(stringResource(R.string.recording_view), onClick = { onOpenRecord(recordId) })
        }
        CircleIconButton(
            icon = ToolboxIcons.Close,
            onClick = onDismiss,
            contentDescription = stringResource(R.string.recording_dismiss),
            containerColor = Color.Transparent,
            contentColor = content,
            size = 40.dp,
            iconSize = 18.dp,
        )
    }
}

@Preview(name = "录制操作行", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "录制操作行 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun RecordingControlsPreview() {
    ToolboxTheme(reducedMotion = true) {
        CompositionLocalProvider(LocalFloatingActions provides true) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                val secondary: @Composable () -> Unit = { SecondaryActionButton("原始数据", {}) }
                RecordingActionRow(RecorderState.Idle, {}, {}, {}, secondary = secondary)
                RecordingActionRow(RecorderState.Recording("a", 83_000_000_000, 4_150, 61_234), {}, {}, {}, secondary = secondary)
                RecordingActionRow(
                    RecorderState.Saved("a", 6_650, 125_000, 133_000, RecordStopReason.USER, StopCause.USER),
                    {}, {}, {}, secondary = secondary,
                )
                RecordingActionRow(
                    RecorderState.Saved("a", 6_650, 125_000, 133_000, RecordStopReason.USER, StopCause.LEFT_SCREEN),
                    {}, {}, {}, secondary = secondary,
                )
                RecordingActionRow(RecorderState.Failed("a", RecorderError.WRITE_FAILED), {}, {}, {}, secondary = secondary)
            }
        }
    }
}
