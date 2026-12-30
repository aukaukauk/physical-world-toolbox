package dev.toolbox.feature.datasource

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecorderState
import dev.toolbox.ui.color
import dev.toolbox.ui.components.PillRow
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolPill
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * 数据源页共用的小部件。彩色主区、图表、资料卡在 DetailLook.kt。
 */

// ── 读不到读数 ──

@Composable
internal fun blockerText(blocker: Blocker): String = when (blocker) {
    Blocker.Absent -> stringResource(R.string.datasource_blocked_absent)
    Blocker.TriggerOnly -> stringResource(R.string.datasource_blocked_trigger_only)
    is Blocker.NeedsPermission -> blocker.permission
        ?.let {
            stringResource(
                if (blocker.requested) R.string.datasource_blocked_permission_requested else R.string.datasource_blocked_permission,
                stringResource(it),
            )
        }
        ?: stringResource(R.string.datasource_blocked_permission_unknown)
    Blocker.RegisterFailed -> stringResource(R.string.datasource_blocked_register_failed)
}

/**
 * 主读数区的位置换成「无法读取」和原因：白卡片、圆角 32，
 * 一眼看得出这里本该是读数。
 */
@Composable
internal fun StatusPanel(title: String, text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.dataPanel)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = ToolboxTheme.typography.label, color = ToolboxTheme.colors.inkSecondary)
        Text(text, style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink)
        action?.invoke()
    }
}

// ── 硬件信息 ──

/** 数字带单位：「9.81 m/s²」「22 °C」中间空一格；角度的「°」紧跟数字（「360°」），见 [DetailFormat.unitHugsNumber]。 */
@Composable
internal fun quantityText(number: String, unit: String): String =
    if (DetailFormat.unitHugsNumber(unit)) number + unit else stringResource(R.string.datasource_quantity, number, unit)

@Composable
internal fun DetailTitle.text(): String = when (this) {
    is DetailTitle.Res -> stringResource(id)
    is DetailTitle.Raw -> text
}

@Composable
internal fun InfoValue.text(): String = when (this) {
    is InfoValue.Text -> text
    is InfoValue.Res -> stringResource(id)
    is InfoValue.ResList -> ids.map { stringResource(it) }.joinToString(stringResource(R.string.datasource_list_separator))
    is InfoValue.Quantity -> {
        val n = when (style) {
            RangeStyle.SYMMETRIC -> stringResource(R.string.datasource_range_symmetric, number)
            RangeStyle.FROM_ZERO -> stringResource(R.string.datasource_range_from_zero, number)
            RangeStyle.PLAIN -> number
        }
        unit?.let { quantityText(n, stringResource(it)) } ?: n
    }
    is InfoValue.Count -> stringResource(format, count)
    InfoValue.Missing -> stringResource(R.string.value_missing)
}

// ── 用到它的工具 ──

/** 用到这个数据源的工具，一排药丸，点了打开。没做的、本机缺硬件的是浅灰的，后面写原因，不可点。没有工具时什么也不放。 */
@Composable
internal fun UsedByRow(tools: List<ToolChip>, onTool: (ToolId) -> Unit, modifier: Modifier = Modifier) {
    if (tools.isEmpty()) return
    PillRow(modifier = modifier) {
        tools.forEach { tool ->
            ToolPill(
                text = stringResource(tool.name),
                containerColor = tool.category.color.container,
                onClick = { onTool(tool.id) },
                statusLabel = when (tool.state) {
                    ToolState.READY -> null
                    ToolState.TODO -> stringResource(R.string.datasource_tool_todo)
                    ToolState.UNSUPPORTED -> stringResource(R.string.datasource_tool_unsupported)
                },
            )
        }
    }
}

// ── 底部按钮 ──

/** 底部按钮行的回调。预览里用 [Noop]。 */
class SourceBarActions(
    /** 没在录 → 开始；在录 → 停止。 */
    val onRecord: () -> Unit,
    /** 录制状态条上的「查看」：打开记录详情。 */
    val onOpenRecord: (String) -> Unit,
    /** 关掉「已保存」「出错」的提示。 */
    val onDismissRecording: () -> Unit,
    /** 「导出 CSV」。 */
    val onExport: () -> Unit,
    /** 关掉导出的提示。 */
    val onDismissExport: () -> Unit = {},
) {
    companion object {
        val Noop = SourceBarActions({}, {}, {}, {})
    }
}

/** 接到 [vm] 上的按钮行回调。[title] 是页面标题，做记录的默认标题和导出的文件名。 */
@Composable
internal fun sourceBarActions(vm: SourceDetailViewModel, title: String, nav: AppNavigator): SourceBarActions {
    val context = LocalContext.current
    return SourceBarActions(
        onRecord = { vm.toggleRecording(title) },
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
        onExport = { vm.export(context, title) },
        onDismissExport = vm::dismissExport,
    )
}

/**
 * 数据源页底部的「● 录制」+「导出 CSV」（v2 稿 Data*：深色主按钮、白色次要按钮），五个数据源页共用。
 *
 * - 录制用工具页同一套 [RecordingActionRow]：录制中、已保存、出错的状态条在按钮上面。
 * - 「导出 CSV」放在 `secondary`，导出最近 10 秒的读数；写文件时文字换成「正在导出…」。
 *   导出完（分享面板弹出来以后）、没有读数、失败时，在按钮上面短暂写一句（[ExportNotice]）。
 *
 * @param canRecord 能不能开始录制（权限、数据源、读数都到位）。在录时总能停。
 * @param canExport 能不能导出（有读数）。
 */
@Composable
internal fun SourceActionBar(
    recording: RecorderState,
    export: SourceExportState,
    canRecord: Boolean,
    canExport: Boolean,
    actions: SourceBarActions,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ExportNotice(export, actions.onDismissExport)
        val working = export == SourceExportState.Working
        RecordingActionRow(
            state = recording,
            onToggle = actions.onRecord,
            onOpenRecord = actions.onOpenRecord,
            onDismiss = actions.onDismissRecording,
            enabled = canRecord,
            secondary = {
                SecondaryActionButton(
                    text = stringResource(if (working) R.string.datasource_exporting else R.string.datasource_export_csv),
                    onClick = actions.onExport,
                    enabled = canExport && !working,
                )
            },
        )
    }
}

/** 底部按钮行要不要出现：页面能读数时；读不到了但录制还没收尾、提示还没看时也留着（停止按钮、「已保存」不能消失）。 */
internal fun showSourceBar(readable: Boolean, recording: RecorderState): Boolean =
    readable || recording != RecorderState.Idle

/** 导出后的一句话：导出了最近 10 秒的几行（深色）、没有读数（深色）、失败（警示红）。点一下关掉。 */
@Composable
internal fun ExportNotice(state: SourceExportState, onDismiss: () -> Unit) {
    val text = when (state) {
        is SourceExportState.Done -> stringResource(R.string.datasource_export_done, state.rows)
        SourceExportState.Empty -> stringResource(R.string.datasource_export_empty)
        SourceExportState.Failed -> stringResource(R.string.datasource_export_failed)
        else -> return
    }
    val colors = ToolboxTheme.colors
    val failed = state == SourceExportState.Failed
    Text(
        text = text,
        style = ToolboxTheme.typography.label,
        color = if (failed) colors.onAlert else colors.onInk,
        modifier = Modifier
            .fillMaxWidth()
            .background(if (failed) colors.alert else colors.inkFill, ToolboxTheme.shapes.card)
            .pressable(onClickLabel = stringResource(R.string.datasource_export_dismiss), onClick = onDismiss)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
