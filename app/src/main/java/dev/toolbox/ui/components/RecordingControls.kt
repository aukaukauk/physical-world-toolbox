package dev.toolbox.ui.components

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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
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
 * 状态条浮在内容上方，和按钮一样带一层淡阴影。「已保存」的提示不打断操作：不挡读数、不用对话框，
 * 用户停止的约 [SAVED_NOTICE_MILLIS] 毫秒后自己消失（只在页面开着时计时，切到后台回来还能看到）；
 * 自动停止（离开页面、到了上限）和出错的提示一直留着，直到点关闭或开始下一次录制。
 *
 * @param enabled 主按钮能不能点（例如还没有权限、数据源打不开）。在录时始终可以点「停止」。
 */
@Composable
fun RecordingActionRow(
    state: RecorderState,
    onToggle: () -> Unit,
    onOpenRecord: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    secondary: (@Composable () -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RecordingStatus(state, onOpenRecord, onDismiss)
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
        // 在录时一定能停；保存那一瞬间不能再点
        enabled = when (state) {
            is RecorderState.Saving -> false
            RecorderState.Starting, is RecorderState.Recording -> true
            else -> enabled
        },
    )
}

/**
 * 操作行上面的录制状态条。空闲、正在开始时不占位置。
 *
 * - 录制中：白底，闪烁红点 +「录制中 · 1,234 行 · 56.3 KB」，下面一行写明只在这一页开着时录制。
 * - 已保存：深色底，「已保存到记录 · 2:13 · 6,650 行」，自动停止时再写一句原因；右边「查看」和关闭。
 * - 出错：警示红底，写明原因；有记录时也能「查看」已经写下的部分。
 *
 * 条里的文字在窄屏大字下会折成两三行：按均衡折行（[headingLineBreak]），不让最后一个字单独占一行。
 */
@Composable
fun RecordingStatus(
    state: RecorderState,
    onOpenRecord: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state) {
        is RecorderState.Recording -> LiveStrip(state, modifier)
        is RecorderState.Saved -> {
            NoticeStrip(
                title = stringResource(
                    R.string.recording_saved,
                    RecordFormat.duration(state.durationMillis),
                    RecordFormat.rows(state.rows),
                ),
                detail = savedDetail(state),
                container = ToolboxTheme.colors.ink,
                content = ToolboxTheme.colors.onInk,
                secondaryContent = ToolboxTheme.colors.onInkSecondary,
                recordId = state.recordId,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismiss,
                modifier = modifier,
            )
            if (state.cause == StopCause.USER) AutoDismiss(state.recordId, onDismiss)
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

/** 浮在内容上方（[LocalFloatingActions]）时的淡阴影，和底部操作按钮一样（[FloatingActionElevation]）。 */
private fun Modifier.stripShadow(floating: Boolean, shape: Shape, color: Color): Modifier =
    if (!floating) this else shadow(FloatingActionElevation, shape, clip = false, ambientColor = color, spotColor = color)

@Composable
private fun LiveStrip(state: RecorderState.Recording, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(
        modifier = modifier
            .fillMaxWidth()
            .stripShadow(LocalFloatingActions.current, ToolboxTheme.shapes.card, colors.ink)
            .clip(ToolboxTheme.shapes.card)
            .background(colors.card)
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) { },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            LiveDot()
            Text(
                text = stringResource(R.string.recording_live, RecordFormat.rows(state.rows), RecordFormat.bytes(state.bytes)),
                style = typography.sectionLabel.headingLineBreak(),
                color = colors.ink,
            )
        }
        Text(stringResource(R.string.recording_live_hint), style = typography.label.headingLineBreak(), color = colors.inkSecondary)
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
            .stripShadow(LocalFloatingActions.current, ToolboxTheme.shapes.card, colors.ink)
            .clip(ToolboxTheme.shapes.card)
            .background(container)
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

@Preview(name = "录制操作行", widthDp = 360, backgroundColor = 0xFFF2F4F7, showBackground = true)
@Preview(name = "录制操作行 · 窄屏大字", widthDp = 360, fontScale = 1.5f, backgroundColor = 0xFFF2F4F7, showBackground = true)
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
