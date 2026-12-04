package dev.toolbox.feature.datasource

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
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
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.ui.color
import dev.toolbox.ui.components.AxisValues
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLine
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.DataReadingPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.rememberHistoryBuffer
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.whenSettled
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.cos
import kotlin.math.sin

/** 传感器数据源页入口（麦克风以外的全部传感器）。 */
@Composable
internal fun SensorDetailRoute(key: SourceKey, nav: AppNavigator) {
    val vm = appViewModel(key = "sensor:" + key.encode()) {
        SensorDetailViewModel(key, it.sources, it.catalog, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才订阅传感器：转场里是完整的版式（读数「—」或上次的读数、空曲线），不逐帧重组、重画曲线。
    // 这里不读状态本身（读了每条读数都要重组整页），交给页面按块读；标题单独派生，只在变了时重组
    val state = vm.state.collectAsStateWhenSettled()
    val titleSource by remember(state) { derivedStateOf { state.value.title } }
    val span by vm.span.collectAsStateWhenSettled()
    // 计步器、步伐检测：和计步工具一样走权限闸门，拿到「身体活动」权限才订阅（进入页面不自己弹对话框）
    val gate = vm.permission?.let { rememberPermissionGate(it) }
    val ready = gate?.state?.isReady ?: true
    LaunchedEffect(ready) { vm.setActive(ready) }
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、打开别的页面、切到后台：停止并保存
    StopRecordingWhenHidden(vm.recorder)
    val export = rememberSourceExport(vm.exporter)
    val context = LocalContext.current
    val title = when (val t = titleSource) {
        is DetailTitle.Res -> stringResource(t.id)
        is DetailTitle.Raw -> t.text
    }
    SensorDetailContent(
        state = state,
        history = vm.history.whenSettled(),
        span = span,
        onBack = nav::back,
        onTool = nav::openTool,
        onSelectChannel = vm::selectChannel,
        onToggleCells = vm::toggleCells,
        recording = recording,
        export = export,
        actions = SourceBarActions(
            onRecord = { vm.toggleRecording(title, context::getString) },
            onOpenRecord = nav::openRecord,
            onDismissRecording = vm::dismissRecording,
            onExport = { vm.export(context, title, context::getString) },
            onDismissExport = vm::dismissExport,
        ),
        permission = gate?.state,
        permissionCategory = vm.category,
        onPermissionAction = { gate?.performNextAction() },
    )
}

/**
 * 传感器数据源页（v2 稿 Data*.dc.html）。一套布局按 [SensorLayout] 取舍：
 *
 * 1. 厂商私有 / 不认识的类型：深色说明卡。
 * 2. 主读数区（合成值、w 或单值，右边各分量）；读不到时换成原因；要申请的权限还没拿到时换成权限提示。
 * 3. 分量格（多出来的分量，或者整个原始数组；通道版式点格子切换曲线）。
 * 4. 「最近 10 秒」曲线（读不到时不画）。
 * 5. 「参照」说明和刻度条。
 * 6. 硬件信息格。
 * 7. 用到它的工具。
 * 8. 底部录制 / 导出 CSV（能读时才有；读不到了但录制还没收尾时也留着）。有了第一条读数才能开始录制
 *    （列按读数的数组长度定，见 [SensorRecording]）。
 *
 * @param history 曲线快照，在图表里收集，快照来了只重画图表。
 * @param recording 录制器的状态。
 * @param export 「导出 CSV」的状态。
 * @param permission 本应用会为这个传感器申请的权限的闸门状态（计步器、步伐检测）；不需要申请时为 null。
 * @param permissionCategory 权限提示的底色用哪个分类。
 */
@Composable
fun SensorDetailScreen(
    state: SensorDetailUiState,
    history: Flow<HistorySnapshot>,
    span: ChartSpan?,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    onSelectChannel: (Int) -> Unit,
    onToggleCells: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
    actions: SourceBarActions = SourceBarActions.Noop,
    permission: PermissionUiState? = null,
    permissionCategory: Category? = null,
    onPermissionAction: () -> Unit = {},
) {
    SensorDetailContent(
        state = rememberUpdatedState(state),
        history = history,
        span = span,
        onBack = onBack,
        onTool = onTool,
        onSelectChannel = onSelectChannel,
        onToggleCells = onToggleCells,
        recording = recording,
        export = export,
        actions = actions,
        permission = permission,
        permissionCategory = permissionCategory,
        onPermissionAction = onPermissionAction,
    )
}

/**
 * 页面里不随每条读数变的部分：标题、版式、读不到的原因、有没有读数、在不在等、曲线画哪个通道、硬件信息、工具。
 * 从页面状态派生，内容相同就不通知，读数来了不重组整页（只重组主读数区、分量格、刻度条这些真正显示读数的块）。
 */
private data class SensorFrame(
    val title: DetailTitle,
    val layout: SensorLayout,
    val typeNumber: Int,
    val blocker: Blocker?,
    val hasReading: Boolean,
    val waiting: Boolean,
    val channel: Int,
    val fields: List<InfoField>,
    val tools: List<ToolChip>,
) {
    constructor(state: SensorDetailUiState) : this(
        title = state.title,
        layout = state.layout,
        typeNumber = state.typeNumber,
        blocker = state.blocker,
        hasReading = state.reading != null,
        waiting = state.waiting,
        channel = state.channel,
        fields = state.fields,
        tools = state.tools,
    )

    val readable: Boolean get() = blocker == null
}

/** 主读数区放什么：权限提示、读不到的原因、读数（主读数区 + 分量格 + 曲线）。 */
private sealed interface SensorPanel {
    data class Prompt(val permission: PermissionUiState) : SensorPanel
    data class Blocked(val blocker: Blocker) : SensorPanel
    data object Readings : SensorPanel
}

/**
 * [SensorDetailScreen] 的实际内容。[state] 不在这一层读：整页只读派生出来的 [SensorFrame]，
 * 每条读数只让真正显示读数的几块重组（3.7）。
 */
@Composable
private fun SensorDetailContent(
    state: State<SensorDetailUiState>,
    history: Flow<HistorySnapshot>,
    span: ChartSpan?,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    onSelectChannel: (Int) -> Unit,
    onToggleCells: () -> Unit,
    recording: RecorderState,
    export: SourceExportState,
    actions: SourceBarActions,
    permission: PermissionUiState?,
    permissionCategory: Category?,
    onPermissionAction: () -> Unit,
) {
    val frame by remember(state) { derivedStateOf { SensorFrame(state.value) } }
    val layout = frame.layout
    val title = when (val t = frame.title) {
        is DetailTitle.Res -> stringResource(t.id)
        is DetailTitle.Raw -> t.text
    }
    val needsPrompt = permission != null && !permission.isReady
    val readable = frame.readable && !needsPrompt
    ToolScaffold(
        title = title,
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        bottomBar = if (showSourceBar(readable, recording)) {
            {
                val hasReading = readable && frame.hasReading
                SourceActionBar(recording, export, canRecord = hasReading, canExport = hasReading, actions = actions)
            }
        } else {
            null
        },
        sectionGap = ToolboxDimens.SectionGapCompact,
    ) {
        when (layout.family) {
            LayoutFamily.VENDOR -> RawNoteCard(
                stringResource(R.string.datasource_vendor_title),
                stringResource(R.string.datasource_vendor_body),
            )
            LayoutFamily.UNKNOWN_TYPE -> RawNoteCard(
                stringResource(R.string.datasource_unknown_title),
                stringResource(R.string.datasource_unknown_body, frame.typeNumber),
            )
            else -> Unit
        }
        val blocker = frame.blocker
        val panel = when {
            needsPrompt -> SensorPanel.Prompt(permission)
            blocker != null -> SensorPanel.Blocked(blocker)
            else -> SensorPanel.Readings
        }
        // 权限提示 / 读不到的原因 / 读数之间换：新的盖在旧的上面淡入，高度平滑过渡。
        // 只按种类（和读不到的是哪种原因）换，读数、权限进度不触发；提示和原因带着当时的值，退场的那份照旧画旧的
        PanelSwap(
            target = panel,
            key = {
                when (it) {
                    is SensorPanel.Prompt -> SensorPanel.Prompt::class
                    else -> it
                }
            },
        ) { shown ->
            when (shown) {
                // 和别的数据源页一样：权限提示占读数区的位置，用所属分类色底
                is SensorPanel.Prompt -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.datasource_activity_rationale),
                    onAction = onPermissionAction,
                    containerColor = permissionCategory?.color?.container ?: Color.Unspecified,
                )
                is SensorPanel.Blocked -> StatusPanel(stringResource(R.string.datasource_blocked_title), blockerText(shown.blocker))
                SensorPanel.Readings -> Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                    if (layout.panel != PanelKind.NONE) ReadingPanel(state)
                    if (layout.hasCells) Cells(state, onSelectChannel, onToggleCells)
                    HistoryChart(frame, title, history, span)
                }
            }
        }
        Reference(frame, state)
        InfoGrid(frame.fields)
        if (layout.showTools) UsedByRow(frame.tools, onTool)
    }
}

/** 四元数的曲线：x、y、z 三条细线，w 是粗线。 */
private val QUATERNION_LINES = listOf(0, 1, 2, 3)

/** 通道版式的曲线：快照里只有选中的通道，是第 0 个分量。 */
private val SELECTED_CHANNEL_LINE = listOf(0)

/** 曲线上 X / Y / Z 三条细线的样子，分量格、右边的分量列表用同样的线样。 */
private val axisLines: List<ChartLine>
    @Composable get() = listOf(ChartLines.x, ChartLines.y, ChartLines.z)

/** 主读数区：每条读数都重组，只重组这一块。 */
@Composable
private fun ReadingPanel(stateHolder: State<SensorDetailUiState>) {
    val state = stateHolder.value
    val layout = state.layout
    // 大数字和三轴数值用平滑后的分量（不平滑的传感器就是原始读数）；下面的格子仍是原始读数
    val values = state.panelValues
    val missing = stringResource(R.string.value_missing)
    val main = values?.let { panelValue(layout, it) }?.let { DetailFormat.value(it, layout.number) } ?: missing
    val axisLabels = layout.axisLabels.map { stringResource(it) }
    val near = if (layout.known == DataSourceId.PROXIMITY) {
        values?.firstOrNull()?.let { proximityIsNear(it, layout.proximityMaxRange) }
    } else {
        null
    }
    val nearText = near?.let {
        stringResource(if (it) R.string.datasource_proximity_near else R.string.datasource_proximity_far)
    }
    val lines = axisLines
    val trailing: (@Composable () -> Unit)? = when {
        axisLabels.isNotEmpty() -> {
            {
                AxisValues(
                    labels = axisLabels,
                    lines = lines,
                    values = {
                        axisLabels.indices.map { i ->
                            values?.getOrNull(i)?.let { DetailFormat.signed(it, layout.number) } ?: missing
                        }
                    },
                )
            }
        }
        nearText != null -> {
            { Tag(nearText) }
        }
        else -> null
    }
    DataReadingPanel(
        label = layout.panelLabel?.let { stringResource(it) }.orEmpty(),
        value = { main },
        unit = layout.unit?.let { stringResource(it) },
        trailing = trailing,
    )
}

/** 分量格：每条读数都重组，只重组这一块。 */
@Composable
private fun Cells(stateHolder: State<SensorDetailUiState>, onSelect: (Int) -> Unit, onToggle: () -> Unit) {
    val state = stateHolder.value
    val cells = state.cells
    if (cells.isEmpty()) {
        // 主读数区不显示的版式，格子就是全部读数：没有读数时写明在等，不留一块空白
        if (state.layout.panel == PanelKind.NONE) {
            StatusPanel(
                stringResource(R.string.datasource_value),
                stringResource(if (state.waiting) R.string.datasource_waiting else R.string.datasource_cells_empty),
            )
        }
        return
    }
    val lines = if (state.layout.chartAxes == 1) listOf(ChartLines.primary) else axisLines
    ValueCellGrid(
        cells = cells,
        total = state.cellCount,
        expanded = state.flags.cellsExpanded,
        lines = lines,
        onSelect = onSelect,
        onToggle = onToggle,
    )
}

/** 曲线：快照在图表里收集，这一块只跟版式、通道、在不在等有关，读数来了不重组。 */
@Composable
private fun HistoryChart(state: SensorFrame, title: String, history: Flow<HistorySnapshot>, span: ChartSpan?) {
    val layout = state.layout
    val unit = layout.unit?.let { stringResource(it) }
    // 缓冲跟着页面的生命周期收集：退到后台就停，数据源随之注销
    val (buffer, lines) = when (layout.chart) {
        ChartKind.AXES_WITH_MAGNITUDE ->
            rememberHistoryBuffer(history, lineCount = 4, withMagnitude = true) to ChartLines.threeAxisWithMagnitude
        ChartKind.AXES -> if (layout.chartAxes == 1) {
            rememberHistoryBuffer(history, lineCount = 1, withMagnitude = false) to listOf(ChartLines.primary)
        } else {
            rememberHistoryBuffer(history, lineCount = layout.chartAxes, withMagnitude = false) to
                axisLines.take(layout.chartAxes)
        }
        ChartKind.QUATERNION ->
            rememberHistoryBuffer(history, axes = QUATERNION_LINES) to axisLines + ChartLines.primary
        // ViewModel 的快照只带选中的那一个通道（第 0 个分量），见 SensorDetailViewModel.history
        ChartKind.CHANNEL -> rememberHistoryBuffer(history, axes = SELECTED_CHANNEL_LINE) to listOf(ChartLines.primary)
    }
    val channel = layout.channelMode
    val legend = legendText(
        lead = if (channel) R.string.datasource_legend_channel else layout.thickLegend,
        span = span,
        unit = unit,
    )
    val legendLine = if (layout.thickLegend != null) ChartLines.primary else null
    val legendSlot: (@Composable () -> Unit)? = if (legend != null) {
        { ChartLegend(legend, line = legendLine) }
    } else {
        null
    }
    ChartCard(
        title = if (channel) {
            stringResource(R.string.datasource_chart_channel_title, state.channel)
        } else {
            stringResource(R.string.datasource_chart_title)
        },
        legend = legendSlot,
    ) {
        TimeSeriesChart(
            data = buffer,
            lines = lines,
            contentDescription = stringResource(R.string.datasource_chart_description, title),
            modifier = Modifier.fillMaxWidth(),
            range = span?.let { ChartRange.Fixed(it.lo, it.hi) } ?: ChartRange.Auto(),
            referenceLines = layout.referenceLines,
            emptyText = stringResource(if (state.waiting) R.string.datasource_waiting else R.string.ui_chart_no_data),
            height = if (channel) 90.dp else 110.dp,
        )
    }
}

/** 「参照」：稿子里的一句话（接近传感器按本机量程写），下面按需要加刻度条（读不到时不画圆点）。 */
@Composable
private fun Reference(state: SensorFrame, live: State<SensorDetailUiState>) {
    val layout = state.layout
    val text = when {
        layout.proximityMaxRange != null -> stringResource(
            R.string.datasource_proximity_reference,
            DetailFormat.smart(layout.proximityMaxRange).orEmpty(),
        )
        layout.note != null -> stringResource(layout.note)
        else -> return
    }
    val label = stringResource(R.string.ui_note_reference)
    val scale = layout.scale?.takeIf { state.readable }
    if (scale == null) {
        NoteBar(text, label = label)
    } else {
        NoteBar(text, label = label) {
            ScaleFor(scale) { live.value.panelValues?.let { panelValue(layout, it) } }
        }
    }
}

/**
 * 主读数区换一种内容（权限提示、说明、读数区）：新的盖在旧的上面淡入，高度平滑过渡（[swapOver]）。
 * 只在 [key] 变了时过渡，读数变化不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 */
@Composable
private fun <S> PanelSwap(target: S, key: (S) -> Any?, content: @Composable (S) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = "sensor-panel",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics { } else Modifier) { content(shown) }
    }
}

/**
 * 同一个位置换两块底色相同的内容（权限提示和读数区都是分类色底）：新的盖在旧的上面淡入，旧的等新的完全不透明再拿掉，
 * 尺寸用 layoutChange 过渡、过渡中按当前尺寸裁切。[ToolboxMotion.contentSwap] 是先淡出再淡入，同色的大色块中间会闪一下页面底色。
 * 「减少动态效果」时和 contentSwap 一样瞬间换。私有规格，建议收进 Motion.kt。
 */
private fun ToolboxMotion.swapOver(): ContentTransform =
    if (reduced) {
        contentSwap()
    } else {
        ContentTransform(
            targetContentEnter = fadeIn(tween(ToolboxDurations.ContentFadeIn, easing = ToolboxEasing.EaseOut)),
            initialContentExit = fadeOut(snap(ToolboxDurations.ContentFadeIn)),
            sizeTransform = SizeTransform(clip = true) { _, _ -> layoutChange(IntSize.VisibilityThreshold) },
        )
    }

// ── 预览 ──

private fun previewInfo(
    name: String,
    type: Int,
    range: Float,
    resolution: Float,
    power: Float = 0.17f,
    mode: ReportingMode = ReportingMode.CONTINUOUS,
    vendor: String = "STMicroelectronics",
    stringType: String = "",
) = SensorHardwareInfo(
    name = name,
    vendor = vendor,
    version = 1,
    maximumRange = range,
    resolution = resolution,
    powerMilliAmps = power,
    minDelayMicros = if (mode == ReportingMode.CONTINUOUS) 2_500 else 0,
    reportingMode = mode,
    isWakeUp = false,
    requestedPeriodMicros = 20_000,
    type = type,
    stringType = stringType,
)

private fun previewState(
    key: SourceKey,
    info: SensorHardwareInfo?,
    values: FloatArray?,
    status: SensorStatus? = SensorStatus.Listening,
    rate: Float? = 50f,
    flags: DetailFlags = DetailFlags(),
    waited: Boolean = false,
): SensorDetailUiState {
    val type = info?.type ?: (key as? SourceKey.Sensor)?.type ?: key.builtinId?.let { SensorTypes.typeOf(it) } ?: -1
    val typeInfo = SensorTypes[type]
    val layout = SensorLayouts.of(key, type, typeInfo, info?.maximumRange)
    val static = SensorStatic(
        title = titleOf(key, typeInfo),
        layout = layout,
        info = info,
        type = type,
        kind = sensorKindOf(type, typeInfo),
        basedOn = typeInfo?.takeIf { it.composite }?.basedOn?.mapNotNull { SensorTypes[it]?.title }.orEmpty(),
        permission = typeInfo?.permission,
        tools = if (layout.showTools) {
            key.builtinId?.let { id -> toolChips(ToolCatalog.usingSource(id)) { true } }.orEmpty()
        } else {
            emptyList()
        },
        showIdentity = key !is SourceKey.Builtin,
    )
    val reading = values?.let { SensorReading(it, 0L, SensorAccuracy.HIGH, rate) }
    return static.reduce(status, reading, waited, flags)
}

/** 预览用的 10 秒历史：[axes] 个分量，每 83 ms 一个点。[select] 同 [RollingHistory.snapshot]（通道版式只带选中的通道）。 */
private fun previewHistory(
    axes: Int,
    select: IntArray? = null,
    value: (i: Int, axis: Int) -> Float,
): Flow<HistorySnapshot> {
    val h = RollingHistory(axes)
    for (i in 0..120) h.add(i * 83_000_000L, FloatArray(axes) { a -> value(i, a) })
    return MutableStateFlow(h.snapshot(select = select))
}

@Composable
private fun SensorPreview(
    state: SensorDetailUiState,
    history: Flow<HistorySnapshot> = MutableStateFlow(HistorySnapshot.empty(1)),
    span: ChartSpan? = null,
    permission: PermissionUiState? = null,
    permissionCategory: Category? = null,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        SensorDetailScreen(
            state = state,
            history = history,
            span = span ?: resolveSpan(state.layout.axis, null, null),
            onBack = {},
            onTool = {},
            onSelectChannel = {},
            onToggleCells = {},
            recording = recording,
            permission = permission,
            permissionCategory = permissionCategory,
        )
    }
}

@Preview(name = "数据源 · 加速度计", widthDp = 390, heightDp = 1200)
@Composable
private fun AccelerometerPreview() = SensorPreview(
    previewState(
        DataSourceId.ACCELEROMETER.key,
        previewInfo("LSM6DSO Accelerometer", 1, 78.4532f, 0.0023956f),
        floatArrayOf(0.21f, 0.08f, 9.80f),
    ),
    previewHistory(3) { i, a ->
        when (a) {
            0 -> 0.21f + 0.4f * sin(i * 0.3f)
            1 -> 0.08f + 0.3f * cos(i * 0.2f)
            else -> 9.8f + 0.2f * sin(i * 0.5f)
        }
    },
)

@Preview(name = "数据源 · 磁力计（录制中）", widthDp = 390, heightDp = 1200)
@Composable
private fun RecordingPreview() = SensorPreview(
    previewState(
        DataSourceId.MAGNETIC_FIELD.key,
        previewInfo("AK09918 Magnetometer", 2, 4912f, 0.15f, vendor = "AKM"),
        floatArrayOf(21.3f, -4.2f, -38.9f),
    ),
    recording = RecorderState.Recording("preview", 83_000_000_000, 4_150, 312_000),
)

@Preview(name = "数据源 · 光线", widthDp = 390, heightDp = 1100)
@Composable
private fun LightPreview() = SensorPreview(
    previewState(
        DataSourceId.LIGHT.key,
        previewInfo("TCS3701 Light", 5, 60_000f, 1f, mode = ReportingMode.ON_CHANGE, vendor = "AMS"),
        floatArrayOf(318f),
        rate = null,
    ),
    previewHistory(1) { i, _ -> 300f + 40f * sin(i * 0.1f) },
    ChartSpan(0f, 600f),
)

@Preview(name = "数据源 · 旋转向量", widthDp = 390, heightDp = 1100)
@Composable
private fun RotationPreview() = SensorPreview(
    previewState(
        DataSourceId.ROTATION_VECTOR.key,
        previewInfo("Rotation Vector", 11, 1f, 5.96e-8f, power = 1.5f, vendor = "Google"),
        floatArrayOf(0.012f, -0.034f, 0.707f, 0.706f, 0.52f),
    ),
    previewHistory(4) { i, a -> if (a == 3) 0.706f + 0.05f * sin(i * 0.1f) else 0.3f * sin(i * 0.1f + a) },
)

@Preview(name = "数据源 · 接近（窄屏大字）", widthDp = 360, heightDp = 1400, fontScale = 1.5f)
@Composable
private fun ProximityPreview() = SensorPreview(
    previewState(
        DataSourceId.PROXIMITY.key,
        previewInfo("TMD2755 Proximity", 8, 5f, 1f, mode = ReportingMode.ON_CHANGE, vendor = "AMS"),
        floatArrayOf(0f),
        rate = null,
    ),
    previewHistory(1) { i, _ -> if (i in 40..80) 0f else 5f },
)

@Preview(name = "数据源 · 未校准陀螺仪（通用）", widthDp = 390, heightDp = 1300)
@Composable
private fun GenericUncalibratedPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(16, "Gyroscope Uncalibrated", "STMicroelectronics", wakeUp = false),
        previewInfo(
            "Gyroscope Uncalibrated", 16, 34.9f, 0.0012f,
            stringType = "android.sensor.gyroscope_uncalibrated",
        ),
        floatArrayOf(0.01f, -0.02f, 0.003f, 0.0011f, -0.0004f, 0.0002f),
    ),
    previewHistory(3) { i, a -> 0.02f * sin(i * 0.2f + a) },
    ChartSpan(-0.03f, 0.03f),
)

@Preview(name = "数据源 · 方向（通用，无主读数）", widthDp = 390, heightDp = 1200)
@Composable
private fun GenericOrientationPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(3, "Goldfish Orientation sensor", "The Android Open Source Project", wakeUp = false),
        previewInfo(
            "Goldfish Orientation sensor", 3, 360f, 1f, vendor = "The Android Open Source Project",
            stringType = "android.sensor.orientation",
        ),
        floatArrayOf(123.4f, -5.2f, 2.0f),
    ),
    previewHistory(3) { i, a -> listOf(123.4f, -5.2f, 2f)[a] + sin(i * 0.1f) },
    ChartSpan(-50f, 150f),
)

/** 厂商私有：名称很长、数组有 40 个分量、选中了折叠线以外的第 18 个。 */
@Preview(name = "数据源 · 厂商私有（长数组）", widthDp = 390, heightDp = 1800)
@Composable
private fun VendorPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(
            33_171_095, "xiaomi.sensor.aod.ambient_light_and_proximity_fusion Non-wakeup", "xiaomi", wakeUp = false,
        ),
        previewInfo(
            "xiaomi.sensor.aod.ambient_light_and_proximity_fusion Non-wakeup", 33_171_095, 1f, 1f,
            power = 0.5f, mode = ReportingMode.ON_CHANGE, vendor = "xiaomi",
            stringType = "xiaomi.sensor.aod.ambient_light_and_proximity_fusion",
        ),
        FloatArray(40) { if (it % 7 == 0) 0f else (it * 13 % 17) * 1.37f - 4f },
        flags = DetailFlags(selectedChannel = 18),
        rate = 12.5f,
    ),
    previewHistory(40, select = intArrayOf(18)) { i, a -> a * 0.5f + sin(i * 0.15f + a) },
    ChartSpan(7f, 11f),
)

@Preview(name = "数据源 · 厂商私有（展开，窄屏大字）", widthDp = 360, heightDp = 2600, fontScale = 1.5f)
@Composable
private fun VendorExpandedPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(65_570, "Motion Gesture", "oplus", wakeUp = true),
        previewInfo(
            "Motion Gesture", 65_570, 1f, 1f, mode = ReportingMode.SPECIAL, vendor = "oplus",
            stringType = "oplus.sensor.motion_gesture",
        ),
        FloatArray(20) { it.toFloat() * 1234.5f },
        flags = DetailFlags(selectedChannel = 2, cellsExpanded = true),
        rate = null,
    ),
)

@Preview(name = "数据源 · 不认识的类型编号", widthDp = 390, heightDp = 1100)
@Composable
private fun UnknownTypePreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(43, "Future Sensor", "AOSP", wakeUp = false),
        previewInfo("Future Sensor", 43, 10f, 0.1f, vendor = "AOSP", stringType = "android.sensor.future"),
        floatArrayOf(1f, 2.5f, -0.25f),
    ),
)

@Preview(name = "数据源 · 环境温度（等待读数）", widthDp = 390, heightDp = 1000)
@Composable
private fun WaitingPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(13, "Ambient Temperature", "AOSP", wakeUp = false),
        previewInfo(
            "Ambient Temperature", 13, 80f, 1f, mode = ReportingMode.ON_CHANGE, vendor = "AOSP",
            stringType = "android.sensor.ambient_temperature",
        ),
        values = null,
        waited = true,
    ),
)

@Preview(name = "数据源 · 计步器：权限提示", widthDp = 390, heightDp = 900)
@Composable
private fun NeedsPermissionPreview() = SensorPreview(
    previewState(
        DataSourceId.STEP_COUNTER.key,
        previewInfo("Step Counter", 19, 1e9f, 1f, mode = ReportingMode.ON_CHANGE, vendor = "Google"),
        values = null,
        status = SensorStatus.Idle,
    ),
    permission = PermissionUiState(AppPermission.ACTIVITY_RECOGNITION, PermissionStatus.NotRequested),
    permissionCategory = SensorTypes[19]?.category,
)

@Preview(name = "数据源 · 读不到：需要权限（心率，不申请）", widthDp = 390, heightDp = 900)
@Composable
private fun BodySensorsPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(21, "Heart Rate", "Google", wakeUp = false),
        previewInfo("Heart Rate", 21, 300f, 1f, mode = ReportingMode.ON_CHANGE, vendor = "Google"),
        values = null,
        status = SensorStatus.Unavailable(SensorUnavailable.NEEDS_PERMISSION),
    ),
)

@Preview(name = "数据源 · 读不到：一次性触发", widthDp = 390, heightDp = 900)
@Composable
private fun TriggerOnlyPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(17, "Significant Motion", "Google", wakeUp = true),
        previewInfo("Significant Motion", 17, 1f, 1f, mode = ReportingMode.ONE_SHOT, vendor = "Google"),
        values = null,
        status = SensorStatus.Unavailable(SensorUnavailable.TRIGGER_ONLY),
    ),
)

@Preview(name = "数据源 · 读不到：系统拒绝注册（窄屏大字）", widthDp = 360, heightDp = 1200, fontScale = 1.5f)
@Composable
private fun RegisterFailedPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(65_600, "qti.sensor.amd Wakeup", "Qualcomm Technologies, Inc.", wakeUp = true),
        previewInfo(
            "qti.sensor.amd Wakeup", 65_600, 1f, 1f, mode = ReportingMode.ON_CHANGE,
            vendor = "Qualcomm Technologies, Inc.", stringType = "qti.sensor.amd",
        ),
        values = null,
        status = SensorStatus.Unavailable(SensorUnavailable.REGISTER_FAILED),
    ),
)

@Preview(name = "数据源 · 读不到：本机没有", widthDp = 390, heightDp = 700)
@Composable
private fun AbsentPreview() = SensorPreview(
    previewState(DataSourceId.PRESSURE.key, info = null, values = null, status = null),
)
