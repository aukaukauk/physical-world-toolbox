package dev.toolbox.feature.datasource

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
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
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.SourceGauge
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.whenSettled
import kotlin.math.sin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** 麦克风图表的纵轴：−90 到 0 dBFS，比 0 还响时放开。 */
private val MIC_RANGE = ChartRange.AtLeast(-90f, 0f)

/** 电平保留一位小数。 */
private val LEVEL_STYLE = NumberStyle(1)

/** 麦克风数据源页入口。 */
@Composable
internal fun MicDetailRoute(nav: AppNavigator) {
    val vm = recordingViewModel(key = "microphone") {
        MicDetailViewModel(it.sources.microphone, it.catalog, it.hardware, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才收集，麦克风也就那时才打开（setActive 只是开关，要有人收集才真的订阅）。
    // 电平每个音频帧都变，这里不读，交给页面里写数字、画仪表的地方去读
    val state = vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val export = rememberSourceExport(vm.exporter)
    val context = LocalContext.current
    val title = stringResource(DataSourceId.MICROPHONE.title)
    val span by vm.chartSpan.collectAsStateWithLifecycle()
    MicDetailScreen(
        state = state,
        history = vm.history.whenSettled(),
        span = span,
        onSpan = vm::selectSpan,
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
 * 页面里不随电平变的部分：有没有麦克风、读不到的原因、有没有读数、是不是全 0、硬件信息、工具。
 * 内容相同就不通知，每个音频帧来了只更新大读数、小仪表和图表，整页不重组。
 */
private data class MicFrame(
    val present: Boolean,
    val failure: MicFailure?,
    val hasReading: Boolean,
    val silent: Boolean,
    val fields: List<InfoField>,
    val tools: List<ToolChip>,
) {
    constructor(state: MicDetailUiState) : this(
        present = state.present,
        failure = state.failure,
        hasReading = state.live != null,
        silent = state.silent,
        fields = micInfoFields(state),
        tools = state.tools,
    )
}

/**
 * 麦克风数据源页：电平、图表、硬件信息、用到它的工具、录制 / 导出，样子和别的数据源一样（DetailLook.kt）。
 *
 * 行为沿用 v0.0.1：没有权限时读数区换成权限提示（进入页面不自己弹系统对话框）；打不开或中途断了说明原因、
 * 给「重试」，不显示断流前的电平；「音频源」写实际打开的那个。收到的全是 0（模拟器）时多一条说明。
 */
@Composable
fun MicDetailScreen(
    state: State<MicDetailUiState>,
    history: Flow<HistorySnapshot>,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    onRetry: () -> Unit,
    span: HistorySpan = HistorySpan.TEN_SECONDS,
    onSpan: (HistorySpan) -> Unit = {},
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
    actions: SourceBarActions = SourceBarActions.Noop,
) {
    val title = stringResource(DataSourceId.MICROPHONE.title)
    val frame by rememberStructure(state) { MicFrame(state.value) }
    val failure = frame.failure
    val readable = frame.present && permission.isReady && failure == null
    val chart = rememberSourceChart(history, 1)
    val look = singleLook(ChartLines.primary, stringResource(R.string.unit_dbfs), MIC_RANGE, LEVEL_STYLE)
    SourcePage(
        title = title,
        onBack = onBack,
        category = Category.SOUND,
        info = listOf(referenceRow(stringResource(R.string.source_microphone_reference))),
        bottomBar = if (showSourceBar(readable, recording)) {
            {
                // 麦克风打开、有了第一帧才能开始（音源这时才确定）
                val live = readable && frame.hasReading
                SourceActionBar(recording, export, canRecord = live, canExport = live, actions = actions)
            }
        } else {
            null
        },
        wide = if (readable) ({ WideChart(chart, look, span, onSpan, title) }) else null,
        chart = chart,
    ) {
        when {
            !frame.present -> StatusPanel(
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
                val missing = stringResource(R.string.value_missing)
                Column {
                    HeadPanel(
                        title = title,
                        category = Category.SOUND,
                        gauge = SourceGauge.SOUND,
                        value = { (chart.held(0) ?: state.value.live?.levelDbfs)?.let { DetailFormat.value(it, LEVEL_STYLE) } ?: missing },
                        unit = stringResource(R.string.unit_dbfs),
                        gaugeValues = { state.value.live?.let { floatArrayOf(it.levelDbfs) } },
                    )
                    ExpandingBelow(frame.silent, gap = ToolboxDimens.SectionGapCompact) {
                        NoteBar(
                            stringResource(R.string.datasource_microphone_silent),
                            label = stringResource(R.string.ui_note_caution),
                        )
                    }
                }
                ChartSection(chart, look, span, onSpan, title)
            }
        }
        // 还没打开过麦克风时，只列已经知道的几项，不列一排「—」
        FactCard(factsOf(frame.fields.filter { permission.isReady || it.value != InfoValue.Missing }))
        UsedByRow(frame.tools, onTool)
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
            state = rememberUpdatedState(state),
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
