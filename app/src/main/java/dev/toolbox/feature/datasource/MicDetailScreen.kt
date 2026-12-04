package dev.toolbox.feature.datasource

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.DataReadingPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.rememberHistoryBuffer
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.whenSettled
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.sin

/** 麦克风曲线的纵轴（v2 稿 DataMic：−90 到 0 dBFS）。 */
private val MIC_SPAN = ChartSpan(-90f, 0f)

/** 电平保留一位小数。 */
private val LEVEL_STYLE = NumberStyle(1)

/** 麦克风数据源页入口。 */
@Composable
internal fun MicDetailRoute(nav: AppNavigator) {
    val vm = appViewModel(key = "microphone") {
        MicDetailViewModel(it.sources.microphone, it.catalog, it.hardware, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才收集，麦克风也就那时才打开（setActive 只是开关，要有人收集才真的订阅）
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：停止并保存
    StopRecordingWhenHidden(vm.recorder)
    val export = rememberSourceExport(vm.exporter)
    val context = LocalContext.current
    val title = stringResource(DataSourceId.MICROPHONE.title)
    MicDetailScreen(
        state = state,
        history = vm.history.whenSettled(),
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onTool = nav::openTool,
        onRetry = vm::retry,
        recording = recording,
        export = export,
        actions = SourceBarActions(
            onRecord = { vm.toggleRecording(title) },
            onOpenRecord = nav::openRecord,
            onDismissRecording = vm::dismissRecording,
            onExport = { vm.export(context, title) },
            onDismissExport = vm::dismissExport,
        ),
    )
}

/**
 * 麦克风数据源页（v2 稿 DataMic）：电平读数区、最近 10 秒电平曲线、参照、硬件信息、用到它的工具、录制 / 导出。
 *
 * 行为沿用 v0.0.1：没有权限时读数区换成权限提示（进入页面不自己弹系统对话框）；打不开或中途断了说明原因、
 * 给「重试」，不显示断流前的电平；「音频源」写实际打开的那个。收到的全是 0（模拟器）时多一条说明。
 */
@Composable
fun MicDetailScreen(
    state: MicDetailUiState,
    history: Flow<HistorySnapshot>,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    onRetry: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
    actions: SourceBarActions = SourceBarActions.Noop,
) {
    val title = stringResource(DataSourceId.MICROPHONE.title)
    val readable = state.present && permission.isReady && state.failure == null
    ToolScaffold(
        title = title,
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        bottomBar = if (showSourceBar(readable, recording)) {
            {
                // 麦克风打开、有了第一帧才能开始（音源这时才确定）
                val live = readable && state.live != null
                SourceActionBar(recording, export, canRecord = live, canExport = live, actions = actions)
            }
        } else {
            null
        },
        sectionGap = ToolboxDimens.SectionGapCompact,
    ) {
        val failure = state.failure
        when {
            !state.present -> StatusPanel(
                stringResource(R.string.datasource_blocked_title),
                stringResource(R.string.datasource_blocked_absent),
            )
            // 和声级计一样：权限提示占读数区的位置，用分类色底
            !permission.isReady -> PermissionPrompt(
                state = permission,
                rationale = stringResource(R.string.datasource_microphone_rationale),
                onAction = onPermissionAction,
                containerColor = Category.SOUND.color.container,
            )
            failure != null -> StatusPanel(
                title = stringResource(R.string.datasource_blocked_title),
                text = stringResource(
                    when (failure) {
                        MicFailure.OPEN_FAILED -> R.string.datasource_microphone_open_failed
                        MicFailure.STREAM_ERROR -> R.string.datasource_microphone_stream_error
                    },
                ),
            ) {
                PrimaryActionButton(
                    text = stringResource(R.string.datasource_microphone_retry),
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            else -> {
                val level = state.live?.levelDbfs?.let { DetailFormat.value(it, LEVEL_STYLE) }
                    ?: stringResource(R.string.value_missing)
                DataReadingPanel(
                    label = stringResource(R.string.datasource_level),
                    value = { level },
                    unit = stringResource(R.string.unit_dbfs),
                )
                if (state.silent) {
                    NoteBar(
                        stringResource(R.string.datasource_microphone_silent),
                        label = stringResource(R.string.ui_note_caution),
                    )
                }
                LevelChart(state, title, history)
            }
        }
        NoteBar(stringResource(R.string.source_microphone_reference), label = stringResource(R.string.ui_note_reference))
        InfoGrid(micInfoFields(state))
        UsedByRow(state.tools, onTool)
    }
}

@Composable
private fun LevelChart(state: MicDetailUiState, title: String, history: Flow<HistorySnapshot>) {
    val buffer = rememberHistoryBuffer(history, lineCount = 1, withMagnitude = false)
    val legend = legendText(lead = null, span = MIC_SPAN, unit = stringResource(R.string.unit_dbfs)).orEmpty()
    ChartCard(
        title = stringResource(R.string.datasource_chart_title),
        legend = { ChartLegend(legend) },
    ) {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.datasource_chart_description, title),
            modifier = Modifier.fillMaxWidth(),
            range = ChartRange.Fixed(MIC_SPAN.lo, MIC_SPAN.hi),
            emptyText = stringResource(
                if (state.waiting) R.string.datasource_microphone_waiting else R.string.ui_chart_no_data,
            ),
        )
    }
}

// ── 预览 ──

private val previewTools = toolChips(ToolCatalog.usingSource(DataSourceId.MICROPHONE)) { true }

@Composable
private fun MicPreview(
    state: MicDetailUiState,
    status: PermissionStatus = PermissionStatus.Granted,
    history: Flow<HistorySnapshot>? = null,
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        MicDetailScreen(
            state = state,
            history = history ?: MutableStateFlow(HistorySnapshot.empty(1)),
            permission = PermissionUiState(AppPermission.MICROPHONE, status),
            onPermissionAction = {},
            onBack = {},
            onTool = {},
            onRetry = {},
            recording = recording,
            export = export,
        )
    }
}

private fun levelHistory(): Flow<HistorySnapshot> {
    val h = RollingHistory(1)
    for (i in 0..200) h.add(i * 50_000_000L, floatArrayOf(-42f + 12f * sin(i * 0.12f) + 4f * sin(i * 0.9f)))
    return MutableStateFlow(h.snapshot())
}

@Preview(name = "数据源 · 麦克风（有声音）", widthDp = 390, heightDp = 1100)
@Composable
private fun MicRunningPreview() = MicPreview(
    MicDetailUiState(
        live = MicLive(-38.4f, 960, clipping = false, lastClipNanos = null),
        sourceName = "未处理",
        sampleRateHz = 48_000,
        tools = previewTools,
    ),
    history = levelHistory(),
)

@Preview(name = "数据源 · 麦克风（数字静音，窄屏大字）", widthDp = 360, heightDp = 1500, fontScale = 1.5f)
@Composable
private fun MicSilentPreview() = MicPreview(
    MicDetailUiState(
        live = MicLive(AudioLevelMath.FLOOR_DBFS, 960, clipping = false, lastClipNanos = null),
        sourceName = "语音识别",
        sampleRateHz = 48_000,
        tools = previewTools,
    ),
    export = SourceExportState.Done(500),
)

@Preview(name = "数据源 · 麦克风（未授权）", widthDp = 390, heightDp = 900)
@Composable
private fun MicPromptPreview() = MicPreview(MicDetailUiState(tools = previewTools), PermissionStatus.NotRequested)

@Preview(name = "数据源 · 麦克风（打不开）", widthDp = 390, heightDp = 900)
@Composable
private fun MicFailedPreview() = MicPreview(MicDetailUiState(failure = MicFailure.OPEN_FAILED, tools = previewTools))
