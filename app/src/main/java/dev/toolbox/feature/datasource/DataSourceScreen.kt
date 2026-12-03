package dev.toolbox.feature.datasource

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.category.ToolCardGrid
import dev.toolbox.feature.category.ToolCardStatus
import dev.toolbox.feature.category.ToolCardUi
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.SectionLabel
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.CategoryColor
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.max

/** 数据源详情页入口。签名固定，导航图直接调用。 */
@Composable
fun DataSourceRoute(source: DataSourceId, nav: AppNavigator) {
    val vm = appViewModel(key = source.name) { DataSourceViewModel(source, it.sources, it.catalog) }
    val state by vm.state.collectAsStateWithLifecycle()
    val waveform = vm.waveform.collectAsStateWithLifecycle()
    // 只有麦克风页需要权限；其余页面不创建闸门。source 在这个页面里不会变，条件调用是安全的
    val permission: PermissionUiState?
    val onPermissionAction: () -> Unit
    if (source == DataSourceId.MICROPHONE) {
        val gate = rememberPermissionGate(AppPermission.MICROPHONE)
        LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
        permission = gate.state
        onPermissionAction = gate::performNextAction
    } else {
        permission = null
        onPermissionAction = {}
    }
    DataSourceScreen(
        state = state,
        waveform = { waveform.value },
        permission = permission,
        onPermissionAction = onPermissionAction,
        onBack = nav::back,
        onTool = nav::openTool,
        onRetryMicrophone = vm::retryMicrophone,
    )
}

/**
 * 数据源详情页（原型没有这一屏，按工具页的结构做）：
 * 分类色主读数区（各轴数值和合成值、单值、或麦克风电平和波形，下面一句物理参照），
 * 白色读数卡（实测采样率、精度），硬件信息卡，最后是用到这个数据源的工具。
 *
 * @param waveform 麦克风波形（见 [AudioLevelMath.minMaxEnvelope]），在绘制阶段读取。
 * @param permission 麦克风页的权限状态；其余页面为 null。
 */
@Composable
fun DataSourceScreen(
    state: DataSourceUiState,
    waveform: () -> FloatArray,
    permission: PermissionUiState?,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    onRetryMicrophone: () -> Unit = {},
) {
    ToolScaffold(
        title = stringResource(state.source.title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
    ) {
        val color = state.source.color
        if (state.present && state.needsMicrophone && permission != null && !permission.isReady) {
            // 和声级计一样：权限提示占主读数区的位置，用分类色底，不套在主读数区里面
            PermissionPrompt(
                state = permission,
                rationale = stringResource(R.string.datasource_microphone_rationale),
                onAction = onPermissionAction,
                containerColor = color.container,
            )
        } else InstrumentPanel(color.container) {
            when {
                !state.present -> Text(
                    text = stringResource(R.string.datasource_absent),
                    style = ToolboxTheme.typography.bodyStrong,
                    color = color.content,
                )
                state.needsMicrophone && state.micFailure != null -> MicrophoneFailure(state.micFailure, onRetryMicrophone)
                state.needsMicrophone -> MicrophoneReadings(state, waveform, color)
                state.source.axes == 3 -> ThreeAxisReadings(state, color)
                else -> ScalarReadings(state, color)
            }
            state.source.reference?.let {
                Text(
                    text = stringResource(it),
                    style = ToolboxTheme.typography.bodyStrong,
                    color = color.onContainerSecondary,
                )
            }
        }
        RateCards(state)
        HardwareCard(state)
        UsedBy(state.tools, onTool)
    }
}

@Composable
private fun RawChips(extra: String? = null) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StatusChip(stringResource(R.string.datasource_raw_chip))
        if (extra != null) StatusChip(extra)
    }
}

@Composable
private fun ThreeAxisReadings(state: DataSourceUiState, color: CategoryColor) {
    val live = state.sensor
    val unit = state.source.unit?.let { stringResource(it) }
    val missing = stringResource(R.string.value_missing)
    RawChips()
    PanelLabel(stringResource(R.string.datasource_magnitude), color)
    HeroReading(
        value = live?.magnitude?.let { SourceFormat.format(state.source, it) } ?: missing,
        unit = unit,
        style = ToolboxTheme.typography.readingLarge,
    )
    val axisLabels = listOf(
        stringResource(R.string.datasource_axis_x),
        stringResource(R.string.datasource_axis_y),
        stringResource(R.string.datasource_axis_z),
    )
    ReadingCardRow(modifier = Modifier.padding(top = 4.dp)) {
        axisLabels.forEachIndexed { i, label ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PanelLabel(label, color)
                NumericText(
                    text = live?.axes?.getOrNull(i)?.let { SourceFormat.format(state.source, it) } ?: missing,
                    style = ToolboxTheme.typography.readingStat,
                    color = color.content,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ScalarReadings(state: DataSourceUiState, color: CategoryColor) {
    val value = state.sensor?.axes?.firstOrNull()
    val near = if (state.source == DataSourceId.PROXIMITY && value != null) {
        proximityIsNear(value, state.proximityMaxRange)
    } else {
        null
    }
    RawChips(
        extra = near?.let {
            stringResource(if (it) R.string.datasource_proximity_near else R.string.datasource_proximity_far)
        },
    )
    PanelLabel(stringResource(R.string.datasource_value), color)
    HeroReading(
        value = value?.let { SourceFormat.format(state.source, it) } ?: stringResource(R.string.value_missing),
        unit = state.source.unit?.let { stringResource(it) },
        style = ToolboxTheme.typography.readingLarge,
    )
}

@Composable
private fun MicrophoneReadings(state: DataSourceUiState, waveform: () -> FloatArray, color: CategoryColor) {
    val audio = state.audio
    RawChips()
    PanelLabel(stringResource(R.string.datasource_level), color)
    HeroReading(
        value = audio?.let { SourceFormat.format(DataSourceId.MICROPHONE, it.levelDbfs) }
            ?: stringResource(R.string.value_missing),
        unit = stringResource(R.string.unit_dbfs),
        style = ToolboxTheme.typography.readingLarge,
    )
    PanelLabel(stringResource(R.string.datasource_waveform), color)
    Waveform(waveform, Modifier.fillMaxWidth().height(96.dp))
    if (audio == null) {
        Text(
            text = stringResource(R.string.datasource_microphone_waiting),
            style = ToolboxTheme.typography.label,
            color = color.onContainerSecondary,
        )
    }
}

/** 麦克风打不开或中途断了：说明原因、给「重试」，不显示断流前的电平和波形。 */
@Composable
private fun MicrophoneFailure(failure: MicFailure, onRetry: () -> Unit) {
    Text(
        text = stringResource(
            when (failure) {
                MicFailure.OPEN_FAILED -> R.string.datasource_microphone_open_failed
                MicFailure.STREAM_ERROR -> R.string.datasource_microphone_stream_error
            },
        ),
        style = ToolboxTheme.typography.cardTitle,
        color = ToolboxTheme.colors.ink,
    )
    PrimaryActionButton(
        text = stringResource(R.string.datasource_microphone_retry),
        onClick = onRetry,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * 波形：每段一根竖线，从这一段的最小值画到最大值，满幅占满上下。中间一条参考线。
 * 数据在绘制阶段读取，新帧到来只重绘这块画布。没有数据时只有参考线。
 */
@Composable
private fun Waveform(envelope: () -> FloatArray, modifier: Modifier = Modifier) {
    val ink = ToolboxTheme.colors.ink
    val guide = ToolboxTheme.colors.guide
    Canvas(modifier) {
        val mid = size.height / 2f
        drawLine(guide, Offset(0f, mid), Offset(size.width, mid), strokeWidth = 1.dp.toPx())
        val data = envelope()
        val count = data.size / 2
        if (count == 0) return@Canvas
        val step = size.width / count
        val stroke = max(1.dp.toPx(), step * 0.6f)
        // 极小的信号也至少画出一点高度，不然看起来像没有数据
        val minHalf = 1.dp.toPx()
        for (i in 0 until count) {
            val x = (i + 0.5f) * step
            var top = mid - data[i * 2 + 1] * mid
            var bottom = mid - data[i * 2] * mid
            if (bottom - top < minHalf * 2) {
                val c = (top + bottom) / 2f
                top = c - minHalf
                bottom = c + minHalf
            }
            drawLine(ink, Offset(x, top), Offset(x, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun PanelLabel(text: String, color: CategoryColor) {
    Text(text = text, style = ToolboxTheme.typography.label, color = color.onContainerSecondary)
}

/** 实测采样率和精度。没有有效值的格不出现，两格都没有时整行不出现。 */
@Composable
private fun RateCards(state: DataSourceUiState) {
    val sensor = state.sensor
    val audio = state.audio
    val rateLabel = stringResource(R.string.datasource_sample_rate)
    val hz = stringResource(R.string.datasource_hz)
    if (sensor == null && audio == null) return
    ReadingCardRow {
        when {
            sensor != null -> {
                val rate = sensor.sampleRateHz
                if (rate != null) {
                    ReadingCard(rateLabel, SourceFormat.number(rate, 1), caption = hz)
                } else if (state.reportsOnChange) {
                    ReadingCard(rateLabel, stringResource(R.string.datasource_on_change), numeric = false)
                }
                ReadingCard(
                    label = stringResource(R.string.datasource_accuracy),
                    value = stringResource(sensor.accuracy.label),
                    numeric = false,
                )
            }
            audio != null -> ReadingCard(
                label = stringResource(R.string.datasource_audio_sample_rate),
                value = audio.sampleRateHz.toString(),
                caption = hz,
            )
        }
    }
}

/** 系统报告的硬件信息。只列有效的项，一项都没有时整张卡不出现。 */
@Composable
private fun HardwareCard(state: DataSourceUiState) {
    if (state.hardware.isEmpty()) return
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val unit = state.source.unit?.let { stringResource(it) }
    // 标签最长三个字；按字号算列宽，大字体下值的一列仍然对齐
    val labelWidth = with(LocalDensity.current) { (typography.note.fontSize * 3).toDp() } + 12.dp
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.card)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.datasource_hardware),
            style = typography.cardTitle,
            color = colors.ink,
            modifier = Modifier.semantics { heading() },
        )
        state.hardware.forEach { field ->
            Row {
                Text(
                    text = stringResource(field.kind.label),
                    style = typography.note,
                    color = colors.inkSecondary,
                    modifier = Modifier
                        .widthIn(min = labelWidth)
                        .padding(end = 12.dp)
                        .alignByBaseline(),
                )
                val value = field.value.ifEmpty { stringResource(R.string.value_missing) }
                if (field.kind.numeric) {
                    NumericText(
                        text = if (unit != null) "$value $unit" else value,
                        style = typography.numericLabel,
                        color = colors.ink,
                        modifier = Modifier
                            .weight(1f)
                            .alignByBaseline(),
                    )
                } else {
                    Text(
                        text = value,
                        style = typography.bodyStrong,
                        color = colors.ink,
                        modifier = Modifier
                            .weight(1f)
                            .alignByBaseline(),
                    )
                }
            }
        }
    }
}

@Composable
private fun UsedBy(tools: List<ToolCardUi>, onTool: (ToolId) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel(stringResource(R.string.datasource_used_by))
        if (tools.isEmpty()) {
            Text(
                text = stringResource(R.string.datasource_used_by_none),
                style = ToolboxTheme.typography.note,
                color = ToolboxTheme.colors.inkSecondary,
            )
        } else {
            ToolCardGrid(tools, onTool)
        }
    }
}

// ── 预览 ──

private fun previewTools(id: DataSourceId) =
    ToolCatalog.usingSource(id).map {
        ToolCardUi(it, if (it.implemented) ToolCardStatus.READY else ToolCardStatus.TODO)
    }

@Preview(name = "数据源 · 磁力计", widthDp = 390, heightDp = 1100)
@Composable
private fun DataSourceMagneticPreview() {
    ToolboxTheme(reducedMotion = true) {
        DataSourceScreen(
            state = DataSourceUiState(
                source = DataSourceId.MAGNETIC_FIELD,
                present = true,
                hardware = listOf(
                    HardwareField(HardwareFieldKind.NAME, "Goldfish 3-axis Magnetic field sensor"),
                    HardwareField(HardwareFieldKind.VENDOR, "The Android Open Source Project"),
                    HardwareField(HardwareFieldKind.RANGE, "2000"),
                    HardwareField(HardwareFieldKind.RESOLUTION, "0.5"),
                ),
                tools = previewTools(DataSourceId.MAGNETIC_FIELD),
                sensor = SensorLiveUi(listOf(20f, 30f, -40f), 53.85f, 50.2f, SensorAccuracy.HIGH),
            ),
            waveform = { FloatArray(0) },
            permission = null,
            onPermissionAction = {},
            onBack = {},
            onTool = {},
        )
    }
}

@Preview(name = "数据源 · 接近（窄屏大字）", widthDp = 360, heightDp = 1100, fontScale = 1.5f)
@Composable
private fun DataSourceProximityPreview() {
    ToolboxTheme(reducedMotion = true) {
        DataSourceScreen(
            state = DataSourceUiState(
                source = DataSourceId.PROXIMITY,
                present = true,
                hardware = listOf(HardwareField(HardwareFieldKind.RANGE, "5")),
                reportsOnChange = true,
                proximityMaxRange = 5f,
                sensor = SensorLiveUi(listOf(0f), null, null, SensorAccuracy.HIGH),
            ),
            waveform = { FloatArray(0) },
            permission = null,
            onPermissionAction = {},
            onBack = {},
            onTool = {},
        )
    }
}

@Preview(name = "数据源 · 麦克风（未授权）", widthDp = 390, heightDp = 844)
@Composable
private fun DataSourceMicrophonePromptPreview() {
    ToolboxTheme(reducedMotion = true) {
        DataSourceScreen(
            state = DataSourceUiState(
                source = DataSourceId.MICROPHONE,
                present = true,
                needsMicrophone = true,
                tools = previewTools(DataSourceId.MICROPHONE),
            ),
            waveform = { FloatArray(0) },
            permission = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
            onPermissionAction = {},
            onBack = {},
            onTool = {},
        )
    }
}

@Preview(name = "数据源 · 麦克风（有数据）", widthDp = 390, heightDp = 844)
@Composable
private fun DataSourceMicrophonePreview() {
    val samples = FloatArray(WAVEFORM_WINDOW_SAMPLES) { i ->
        (0.4 * kotlin.math.sin(i * 2 * Math.PI * 440 / 48_000) * (1 + 0.5 * kotlin.math.sin(i / 300.0))).toFloat()
    }
    val envelope = AudioLevelMath.minMaxEnvelope(samples, WAVEFORM_BUCKETS)
    ToolboxTheme(reducedMotion = true) {
        DataSourceScreen(
            state = DataSourceUiState(
                source = DataSourceId.MICROPHONE,
                present = true,
                needsMicrophone = true,
                tools = previewTools(DataSourceId.MICROPHONE),
                audio = AudioLiveUi(AudioLevelMath.levelDbfs(samples), 48_000),
            ),
            waveform = { envelope },
            permission = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted),
            onPermissionAction = {},
            onBack = {},
            onTool = {},
        )
    }
}
