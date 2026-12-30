package dev.toolbox.feature.datasource

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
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
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.core.source.HistorySpan
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.RollingHistory
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.ui.SourceGauge
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.FactRow
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.whenSettled
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** 传感器数据源页入口（麦克风以外的全部传感器）。 */
@Composable
internal fun SensorDetailRoute(key: SourceKey, nav: AppNavigator) {
    val vm = recordingViewModel(key = "sensor:" + key.encode()) {
        SensorDetailViewModel(key, it.sources, it.catalog, records = { it.records }, appScope = it.appScope)
    }
    // 页面展开完才订阅传感器：转场里是完整的版式（读数「—」或上次的读数、空图表），不逐帧重组、重画图表。
    // 这里不读状态本身（读了每条读数都要重组整页），交给页面按块读；标题单独派生，只在变了时重组
    val state = vm.state.collectAsStateWhenSettled()
    val titleSource by rememberStructure(state) { state.value.title }
    val span by vm.chartSpan.collectAsStateWithLifecycle()
    // 计步器、步伐检测：和计步工具一样走权限闸门，拿到「身体活动」权限才订阅（进入页面不自己弹对话框）
    val gate = vm.permission?.let { rememberPermissionGate(it) }
    val ready = gate?.state?.isReady ?: true
    LaunchedEffect(ready) { vm.setActive(ready) }
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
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
        onSpan = vm::selectSpan,
        onBack = nav::back,
        onTool = nav::openTool,
        category = vm.category,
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
        onPermissionAction = { gate?.performNextAction() },
    )
}

/**
 * 传感器数据源页。一套布局按 [SensorLayout] 取舍：
 *
 * 1. 彩色主区：大读数和小仪表；厂商私有这类没有主读数的一个分量一行。读不到时换成原因；要申请的权限还没拿到时换成权限提示。
 * 2. 三轴的一排 X / Y / Z 小卡。按住图表时，大读数和小卡都是那一刻的值。
 * 3. 图表和看多长；点图表横屏全屏。
 * 4. 资料卡：型号、厂商、采样率、量程、分辨率。其余的硬件信息和参照在右上角的说明卡里。
 * 5. 用到它的工具。
 * 6. 底部录制 / 导出 CSV（能读时才有；读不到了但录制还没收尾时也留着）。有了第一条读数才能开始录制
 *    （列按读数的数组长度定，见 [SensorRecording]）。
 *
 * @param history 图表快照，在图表里收集，快照来了只重画图表。
 * @param category 用哪个分类的颜色。
 * @param recording 录制器的状态。
 * @param export 「导出 CSV」的状态。
 * @param permission 本应用会为这个传感器申请的权限的闸门状态（计步器、步伐检测）；不需要申请时为 null。
 */
@Composable
fun SensorDetailScreen(
    state: SensorDetailUiState,
    history: Flow<HistorySnapshot>,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    category: Category,
    span: HistorySpan = HistorySpan.TEN_SECONDS,
    onSpan: (HistorySpan) -> Unit = {},
    recording: RecorderState = RecorderState.Idle,
    export: SourceExportState = SourceExportState.Idle,
    actions: SourceBarActions = SourceBarActions.Noop,
    permission: PermissionUiState? = null,
    onPermissionAction: () -> Unit = {},
) {
    SensorDetailContent(
        state = rememberUpdatedState(state),
        history = history,
        span = span,
        onSpan = onSpan,
        onBack = onBack,
        onTool = onTool,
        category = category,
        recording = recording,
        export = export,
        actions = actions,
        permission = permission,
        onPermissionAction = onPermissionAction,
    )
}

/**
 * 页面里不随每条读数变的部分：标题、版式、读不到的原因、有没有读数、在不在等、工具。
 * 从页面状态派生，内容相同就不通知，读数来了不重组整页（只更新主区、小卡这些真正显示读数的块）。
 * 硬件信息不在里面：实测的采样率正好在两个整数中间时，一秒会来回跳很多次，谁显示谁去取（[SensorFacts]）。
 */
private data class SensorFrame(
    val title: DetailTitle,
    val layout: SensorLayout,
    val typeNumber: Int,
    val gauge: SourceGauge,
    val blocker: Blocker?,
    val valueCount: Int,
    val tools: List<ToolChip>,
) {
    constructor(state: SensorDetailUiState) : this(
        title = state.title,
        layout = state.layout,
        typeNumber = state.typeNumber,
        gauge = state.gauge,
        blocker = state.blocker,
        valueCount = state.reading?.values?.size ?: 0,
        tools = state.tools,
    )

    /** 图表几条线；一个分量一行时是几行。 */
    val lineCount: Int
        get() = when (layout.chart) {
            ChartKind.AXES -> layout.chartAxes
            ChartKind.QUATERNION -> 4
            ChartKind.LANES -> laneCount(valueCount)
        }
}

/** 主区放什么：权限提示、读不到的原因、读数（主区 + 小卡 + 图表）。 */
private sealed interface SensorPanel {
    data class Prompt(val permission: PermissionUiState) : SensorPanel
    data class Blocked(val blocker: Blocker) : SensorPanel
    data object Readings : SensorPanel
}

/**
 * [SensorDetailScreen] 的实际内容。[state] 不在这一层读：整页只读派生出来的 [SensorFrame]，
 * 每条读数只让真正显示读数的几块重组。
 */
@Composable
private fun SensorDetailContent(
    state: State<SensorDetailUiState>,
    history: Flow<HistorySnapshot>,
    span: HistorySpan,
    onSpan: (HistorySpan) -> Unit,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    category: Category,
    recording: RecorderState,
    export: SourceExportState,
    actions: SourceBarActions,
    permission: PermissionUiState?,
    onPermissionAction: () -> Unit,
) {
    val frame by rememberStructure(state) { SensorFrame(state.value) }
    val layout = frame.layout
    val fields = rememberStructure(state) { state.value.fields }
    val beyondCard by rememberStructure(fields, layout) {
        val onCard = cardFields(fields.value, raw = !layout.showTools).map { it.kind }.toSet()
        fields.value.filter { it.kind !in onCard }
    }
    val title = when (val t = frame.title) {
        is DetailTitle.Res -> stringResource(t.id)
        is DetailTitle.Raw -> t.text
    }
    val needsPrompt = permission != null && !permission.isReady
    val blocker = frame.blocker
    val readable = blocker == null && !needsPrompt
    val chart = rememberSourceChart(history, frame.lineCount)
    val look = sensorLook(layout)
    SourcePage(
        title = title,
        onBack = onBack,
        category = category,
        info = sensorInfoRows(layout, frame.typeNumber, beyondCard),
        bottomBar = if (showSourceBar(readable, recording)) {
            {
                val hasReading = readable && frame.valueCount > 0
                SourceActionBar(recording, export, canRecord = hasReading, canExport = hasReading, actions = actions)
            }
        } else {
            null
        },
        wide = if (readable && look != null) {
            { WideChart(chart, look, span, onSpan, title) }
        } else {
            null
        },
        chart = chart,
    ) {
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
                    containerColor = category.color.container,
                )
                is SensorPanel.Blocked -> StatusPanel(stringResource(R.string.datasource_blocked_title), blockerText(shown.blocker))
                SensorPanel.Readings -> Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                    if (look == null) {
                        LanesPanel(
                            category = category,
                            values = { state.value.reading?.values.orEmpty() },
                            meanings = layout.cellMeanings,
                            minSpan = (layout.axis as? ChartRange.Auto)?.minSpan ?: 0f,
                            buffer = chart.buffer,
                        )
                    } else {
                        SensorHead(state, chart, layout, frame.gauge, title, category)
                        SensorParts(state, chart, layout, look)
                        ChartSection(chart, look, span, onSpan, title)
                    }
                }
            }
        }
        SensorFacts(layout, fields, state)
        if (layout.showTools) UsedByRow(frame.tools, onTool)
    }
}

/** 图表画哪几条线。一个分量一行的版式没有共用的图表，为 null。 */
@Composable
private fun sensorLook(layout: SensorLayout): ChartLook? {
    if (layout.chart == ChartKind.LANES) return null
    val unit = layout.unit?.let { stringResource(it) }
    val names = layout.axisLabels.map { stringResource(it) }
    val axes = listOf(ChartLines.x, ChartLines.y, ChartLines.z)
    val main = ChartLines.primary
    val w = stringResource(R.string.axis_qw)
    return remember(layout, unit, names, axes, main, w) {
        val (lines, labels) = when {
            layout.chart == ChartKind.QUATERNION -> axes + main to names + w
            layout.chartAxes == 1 -> listOf(main) to listOf("")
            else -> axes.take(layout.chartAxes) to names
        }
        ChartLook(lines, labels, unit, layout.axis) { v ->
            if (lines.size > 1) DetailFormat.signed(v, layout.number) else DetailFormat.value(v, layout.number)
        }
    }
}

/** 按着图表时那一刻的主读数：合成值、w 或单值。没按着时为 null。 */
private fun heldMain(chart: SourceChart, layout: SensorLayout): Float? {
    if (!chart.hold.active) return null
    // 只画一条线的，画的就是主读数
    if (chart.buffer.lineCount == 1) return chart.held(0)
    val values = List(chart.buffer.lineCount) { chart.held(it) ?: return null }
    return panelValue(layout, values)
}

/** 彩色主区：读数来了只更新大数字和小仪表。大读数是平滑后的（不平滑的传感器就是原始读数），小仪表也是。 */
@Composable
private fun SensorHead(
    state: State<SensorDetailUiState>,
    chart: SourceChart,
    layout: SensorLayout,
    gauge: SourceGauge,
    title: String,
    category: Category,
) {
    val missing = stringResource(R.string.value_missing)
    HeadPanel(
        title = title,
        category = category,
        gauge = gauge,
        value = {
            val main = heldMain(chart, layout) ?: state.value.panelValues?.let { panelValue(layout, it) }
            main?.let { DetailFormat.value(it, layout.number) } ?: missing
        },
        unit = layout.unit?.let { stringResource(it) },
        // 色温太暗、激光不可信时没有主读数，小仪表也当没有
        gaugeValues = { state.value.panelValues?.takeIf { panelValue(layout, it) != null }?.toFloatArray() },
    )
}

/** X / Y / Z 三张小卡；单值的传感器没有。 */
@Composable
private fun SensorParts(state: State<SensorDetailUiState>, chart: SourceChart, layout: SensorLayout, look: ChartLook) {
    if (layout.axisLabels.isEmpty()) return
    val missing = stringResource(R.string.value_missing)
    PartCards(
        layout.axisLabels.indices.map { i ->
            PartValue(look.names[i], look.lines[i]) {
                (chart.held(i) ?: state.value.panelValues?.getOrNull(i))?.let { DetailFormat.signed(it, layout.number) } ?: missing
            }
        },
    )
}

/** 资料卡。图上不画的分量（偏差估计）跟在后面，这几个数变了才重组这一块，不跟着别的读数走。 */
@Composable
private fun SensorFacts(layout: SensorLayout, fields: State<List<InfoField>>, state: State<SensorDetailUiState>) {
    val all = fields.value
    if (all.isEmpty()) return
    val facts = factsOf(remember(all, layout) { cardFields(all, raw = !layout.showTools) })
    if (!hasExtras(layout)) {
        FactCard(facts)
        return
    }
    val missing = stringResource(R.string.value_missing)
    val values by rememberStructure(state, layout) { extraValues(layout, state.value.reading?.values.orEmpty()) }
    val extras = values.map { extra ->
        val name = extra.meaning?.let { stringResource(it) } ?: stringResource(R.string.datasource_value_index, extra.index)
        val unit = extra.unit?.let { stringResource(it) }
        val number = extraNumber(layout, extra)
        name to if (number == null) missing else if (unit == null) number else quantityText(number, unit)
    }
    // 这几项要有了读数才知道有几个
    FactCard(facts + extras, Modifier.animateContentSize(ToolboxTheme.motion.layoutChange(IntSize.VisibilityThreshold)))
}

/** 说明卡：参照、厂商私有和不认识的类型的说法，再加资料卡里没有的硬件信息 [rest]。 */
@Composable
private fun sensorInfoRows(layout: SensorLayout, typeNumber: Int, rest: List<InfoField>): List<FactRow> {
    val lead = when {
        layout.family == LayoutFamily.VENDOR ->
            FactRow(stringResource(R.string.datasource_vendor_title), stringResource(R.string.datasource_vendor_body))
        layout.family == LayoutFamily.UNKNOWN_TYPE ->
            FactRow(stringResource(R.string.datasource_unknown_title), stringResource(R.string.datasource_unknown_body, typeNumber))
        layout.proximityMaxRange != null ->
            referenceRow(stringResource(R.string.datasource_proximity_reference, DetailFormat.smart(layout.proximityMaxRange).orEmpty()))
        layout.note != null -> referenceRow(stringResource(layout.note))
        else -> null
    }
    return listOfNotNull(lead) + factsOf(rest).map { (name, value) -> FactRow(name, value) }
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
): SensorDetailUiState {
    val type = info?.type ?: (key as? SourceKey.Sensor)?.type ?: key.builtinId?.let { SensorTypes.typeOf(it) } ?: -1
    val typeInfo = SensorTypes.of(type, info?.stringType.orEmpty())
    val layout = SensorLayouts.of(key, type, typeInfo, info?.maximumRange)
    val static = SensorStatic(
        title = titleOf(key, typeInfo, info?.stringType.orEmpty()),
        layout = layout,
        info = info,
        type = type,
        kind = sensorKindOf(type, typeInfo),
        basedOn = typeInfo?.takeIf { it.composite }?.basedOn?.mapNotNull { SensorTypes[it]?.title }.orEmpty(),
        permission = typeInfo?.permission,
        tools = if (layout.showTools) {
            toolChips(key.builtinId?.let(ToolCatalog::usingSource) ?: typeInfo?.tools?.map { ToolCatalog[it] }.orEmpty()) { true }
        } else {
            emptyList()
        },
        showIdentity = key !is SourceKey.Builtin,
    )
    val reading = values?.let { SensorReading(it, 0L, SensorAccuracy.HIGH, rate) }
    return static.reduce(status, reading)
}

/** 预览用的 10 秒历史：[axes] 个分量，每 83 ms 一个点。 */
private fun previewHistory(
    axes: Int,
    value: (i: Int, axis: Int) -> Float,
): Flow<HistorySnapshot> {
    val h = RollingHistory(axes)
    for (i in 0..120) h.add(i * 83_000_000L, FloatArray(axes) { a -> value(i, a) })
    return MutableStateFlow(h.snapshot())
}

@Composable
private fun SensorPreview(
    state: SensorDetailUiState,
    history: Flow<HistorySnapshot> = MutableStateFlow(HistorySnapshot.empty(1)),
    permission: PermissionUiState? = null,
    recording: RecorderState = RecorderState.Idle,
    category: Category = SensorTypes[state.typeNumber]?.category ?: Category.DEVICE,
) {
    ToolboxTheme(reducedMotion = true) {
        SensorDetailScreen(
            state = state,
            history = history,
            onBack = {},
            onTool = {},
            category = category,
            recording = recording,
            permission = permission,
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
)

@Preview(name = "数据源 · 后置照度", widthDp = 390, heightDp = 1100)
@Composable
private fun BackLightPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(65_600, "Back Light", "Vendor", wakeUp = false),
        previewInfo("Back Light", 65_600, 60_000f, 1f, mode = ReportingMode.ON_CHANGE, vendor = "Vendor", stringType = SensorTypes.BACK_LIGHT),
        floatArrayOf(318f, 0f, 0f),
        rate = null,
    ),
    previewHistory(1) { i, _ -> 300f + 40f * sin(i * 0.1f) },
    category = Category.LIGHT_COLOR,
)

private fun cctState(vararg values: Float) = previewState(
    SourceKey.Sensor(65_601, "Back CCT", "Vendor", wakeUp = false),
    previewInfo("Back CCT", 65_601, 60_000f, 1f, vendor = "Vendor", stringType = SensorTypes.BACK_CCT),
    values,
    rate = 5f,
)

@Preview(name = "数据源 · 后置色温", widthDp = 390, heightDp = 1100)
@Composable
private fun BackCctPreview() = SensorPreview(
    cctState(318f, 4_870f, 1_200f, 900f, 640f),
    previewHistory(1) { i, _ -> 4_800f + 90f * sin(i * 0.1f) },
    category = Category.LIGHT_COLOR,
)

@Preview(name = "数据源 · 后置色温（太暗，窄屏大字）", widthDp = 360, heightDp = 1300, fontScale = 1.3f)
@Composable
private fun BackCctDarkPreview() = SensorPreview(
    cctState(3f, 662_000f, 12f, 9f, 6f),
    previewHistory(1) { i, _ -> if (i > 70) Float.NaN else 4_800f + 90f * sin(i * 0.1f) },
    category = Category.LIGHT_COLOR,
)

private fun tofState(vararg values: Float) = previewState(
    SourceKey.Sensor(65_602, "ToF", "Vendor", wakeUp = false),
    previewInfo("ToF", 65_602, 5_000f, 1f, vendor = "Vendor", stringType = SensorTypes.TOF),
    values,
    rate = 30f,
)

@Preview(name = "数据源 · 激光测距", widthDp = 390, heightDp = 1100)
@Composable
private fun LaserPreview() = SensorPreview(
    tofState(843f, 0f, 840f, 846f, 0.8f, 0.9f),
    previewHistory(1) { i, _ -> 800f + 60f * sin(i * 0.1f) },
    category = Category.LIGHT_COLOR,
)

@Preview(name = "数据源 · 激光测距（回光太弱，窄屏大字）", widthDp = 360, heightDp = 1300, fontScale = 1.3f)
@Composable
private fun LaserLostPreview() = SensorPreview(
    tofState(1346f, 0f, 1294.25f, 1397.75f, 0.002f, 17.3f),
    previewHistory(1) { i, _ -> if (i > 70) Float.NaN else 800f + 60f * sin(i * 0.1f) },
    category = Category.LIGHT_COLOR,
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
)

/** 厂商私有：名称很长、数组有 40 个分量。 */
@Preview(name = "数据源 · 厂商私有（长数组）", widthDp = 390, heightDp = 1800)
@Composable
private fun VendorPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(
            33_171_095, "vendor.sensor.aod.ambient_light_and_proximity_fusion Non-wakeup", "Vendor", wakeUp = false,
        ),
        previewInfo(
            "vendor.sensor.aod.ambient_light_and_proximity_fusion Non-wakeup", 33_171_095, 1f, 1f,
            power = 0.5f, mode = ReportingMode.ON_CHANGE, vendor = "Vendor",
            stringType = "vendor.sensor.aod.ambient_light_and_proximity_fusion",
        ),
        FloatArray(40) { if (it % 7 == 0) 0f else (it * 13 % 17) * 1.37f - 4f },
        rate = 12.5f,
    ),
    previewHistory(40) { i, a -> a * 0.5f + sin(i * 0.15f + a) },
)

@Preview(name = "数据源 · 厂商私有（窄屏大字）", widthDp = 360, heightDp = 2600, fontScale = 1.5f)
@Composable
private fun VendorNarrowPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(65_570, "Motion Gesture", "Vendor", wakeUp = true),
        previewInfo(
            "Motion Gesture", 65_570, 1f, 1f, mode = ReportingMode.SPECIAL, vendor = "Vendor",
            stringType = "vendor.sensor.motion_gesture",
        ),
        FloatArray(20) { it.toFloat() * 1234.5f },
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

@Preview(name = "数据源 · 环境温度（还没有读数）", widthDp = 390, heightDp = 1000)
@Composable
private fun WaitingPreview() = SensorPreview(
    previewState(
        SourceKey.Sensor(13, "Ambient Temperature", "AOSP", wakeUp = false),
        previewInfo(
            "Ambient Temperature", 13, 80f, 1f, mode = ReportingMode.ON_CHANGE, vendor = "AOSP",
            stringType = "android.sensor.ambient_temperature",
        ),
        values = null,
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
