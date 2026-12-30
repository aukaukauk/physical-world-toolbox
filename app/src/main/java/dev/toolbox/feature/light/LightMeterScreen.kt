package dev.toolbox.feature.light

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.DigitPace
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.isActive
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.feature.colortemp.CctMethod
import dev.toolbox.feature.colortemp.ColorTempHint
import dev.toolbox.feature.colortemp.ColorTempMath
import dev.toolbox.feature.colortemp.ColorTempUiState
import dev.toolbox.feature.colortemp.backCctState
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingText
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.HeroReadingOrReason
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ShownReading
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.rememberArrival
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberLiveReading
import dev.toolbox.ui.components.rememberPhrase
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberReadingSwap
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue

/** 照度计入口。签名固定，导航图直接调用。 */
@Composable
fun LightMeterRoute(nav: AppNavigator) {
    val vm = recordingViewModel { container ->
        LightMeterViewModel(
            front = container.sources.sensor(DataSourceId.LIGHT)?.let(::LightInput),
            back = container.hardware.backLight?.let { container.sources.sensor(it.key) }?.let(::LightInput),
            records = { container.records },
            appScope = container.appScope,
            options = container.options.of(ToolId.LIGHT_METER),
            cct = container.hardware.backCct?.let { container.sources.sensor(it.key) }?.let(::backCctState),
        )
    }
    // 转场走完再订阅：光线传感器不在页面展开的中途注册，读数也不在转场里逐帧重组页面。
    // 转场期间是初始状态（读数「—」、没有游标），版式和有读数时一样。
    // 数字每秒变很多次：只把 State 传下去，写数字的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    // 游标每个显示帧都可能动（平滑轨迹按帧时间求值）：只传 State，在绘制阶段读
    val luxTrajectory = vm.lux.collectAsStateWhenSettled()
    val cct = vm.cct?.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val toolName = stringResource(R.string.tool_light_meter)
    val lux = rememberTrajectoryValue { luxTrajectory.value }

    LightMeterScreen(
        state = state,
        liveLux = { lux.value },
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
        onSide = vm::selectSide,
        cct = cct,
    )
}

/** [LightMeterUiState] 里决定版式的部分，变了才重组；数字由写它的地方自己读。 */
private data class LightFrame(
    val available: Boolean,
    val present: Boolean,
    val side: LightSide,
    val hasBack: Boolean,
    val trouble: SensorUnavailable?,
) {
    constructor(s: LightMeterUiState) : this(s.available, s.lux != null, s.side, s.hasBack, s.trouble)
}

/**
 * 照度计页面，只收状态。
 *
 * 底部操作行只有录制（[RecordingActionRow]）。
 *
 * @param state 数字在写它的地方才读，页面本身只看 [LightFrame] 里的那些。
 * @param liveLux 平滑后的照度，每个显示帧都可能变；只在绘制阶段调用（刻度条游标）。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的提示。
 * @param onSide 换一面的传感器；只有背面也有光线传感器的手机才出这个切换，录制中不能换。
 * @param cct 背面色温传感器的读数；本机没有时为 null，不出那一行。
 * @param fullscreen 一开始就全屏，预览用。
 */
@Composable
fun LightMeterScreen(
    state: State<LightMeterUiState>,
    liveLux: () -> Float?,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    modifier: Modifier = Modifier,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
    onSide: (LightSide) -> Unit = {},
    cct: State<ColorTempUiState>? = null,
    fullscreen: Boolean = false,
) {
    val full = rememberFullPanel(initial = fullscreen)
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val missing = stringResource(R.string.value_missing)
    val frame by rememberStructure(state) { LightFrame(state.value) }
    val readable = frame.available && frame.trouble == null
    ToolScaffold(
        title = stringResource(R.string.tool_light_meter),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.light_show_info),
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                // 没有光线传感器时不能开始（在录时总能停）
                enabled = frame.available,
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tool_light_meter),
                what = stringResource(R.string.light_info_what),
                principle = stringResource(R.string.light_info_principle),
                usage = stringResource(if (frame.hasBack) R.string.light_both_info_usage else R.string.light_info_usage),
            )
            FullPanelLayer(full, category.container, available = readable) { LightFull(state, liveLux, live = frame.present) }
        },
    ) {
        // 「屏幕亮度会影响读数」不在这里标：写在说明卡里
        InstrumentPanel(
            containerColor = category.container,
            modifier = Modifier.opensFull(full, ToolboxTheme.shapes.panel, category.container, enabled = readable),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!frame.available) {
                Text(
                    text = stringResource(R.string.light_no_sensor),
                    style = ToolboxTheme.typography.bodyStrong,
                    color = ToolboxTheme.colors.ink,
                )
                return@InstrumentPanel
            }
            val still = full.still(state)
            HeroReadingOrReason(
                value = { still.value.lux?.let(LightMath::formatLux) },
                unit = stringResource(R.string.light_unit),
                reason = if (!frame.present) frame.trouble?.let { stringResource(it.label) } else null,
            )
            // 被全屏盖住时停在最后的位置
            LogScale(liveLux = { if (full.covered) null else liveLux() }, live = frame.present)
        }
        if (!frame.available) return@ToolScaffold
        if (frame.hasBack) {
            SegmentedToggle(
                labels = listOf(stringResource(R.string.light_side_front), stringResource(R.string.light_side_back)),
                selectedIndex = frame.side.ordinal,
                onSelect = { onSide(LightSide.entries[it]) },
                modifier = Modifier.fillMaxWidth(),
                disabledIndices = if (recording.isActive) LightSide.entries.filter { it != frame.side }.map { it.ordinal }.toSet() else emptySet(),
            )
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.light_min),
                value = { state.value.min?.let(LightMath::formatLux) ?: missing },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.light_avg),
                value = { state.value.average?.let(LightMath::formatLux) ?: missing },
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.light_max),
                value = { state.value.max?.let(LightMath::formatLux) ?: missing },
                size = ReadingCardSize.Small,
            )
        }
        // 本机没有背面的色温传感器时不出这一行：摄像头也能估，但照度计不为它要相机权限
        if (cct != null) CctRow(cct)
    }
}

/** 横过来的大图：铺满的照度，下面还是那条刻度，粗一些。 */
@Composable
private fun LightFull(state: State<LightMeterUiState>, liveLux: () -> Float?, live: Boolean) = FullContent {
    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
        HeroReading(
            value = { state.value.lux?.let(LightMath::formatLux) },
            unit = stringResource(R.string.light_unit),
            style = fullReadingStyle(220.dp),
            unitStyle = fullUnitStyle(),
        )
    }
    LogScale(liveLux, live, scale = 1.5f)
}

/**
 * 1 到 100 k 的对数刻度条和游标。游标位置在绘制阶段读，每帧直接画最新读数，不加过渡动画
 * （读数已经按帧合并，再补过渡只会让游标落后）。还没有读数时不画游标，[live] 变成 true 时淡入。
 */
@Composable
private fun LogScale(liveLux: () -> Float?, live: Boolean, scale: Float = 1f) {
    val cursor = rememberPresence(live)
    val arrival = rememberArrival(live)
    val colors = ToolboxTheme.colors
    val category = Category.LIGHT_COLOR.color
    // 最后画过的位置（0..1，NaN 表示还没有读数）；只在绘制阶段读写，不是状态
    val lastPosition = remember { floatArrayOf(Float.NaN) }
    val description = stringResource(R.string.light_scale_description)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
        LiveCanvas(
            Modifier
                .fillMaxWidth()
                .height(28.dp * scale)
                .semantics { contentDescription = description },
        ) {
            val track = 8.dp.toPx() * scale
            val r = 14.dp.toPx() * scale
            drawRoundRect(
                color = colors.scaleTrack,
                topLeft = Offset(0f, (size.height - track) / 2),
                size = Size(size.width, track),
                cornerRadius = CornerRadius(track / 2),
            )
            val position = liveLux()?.let { LightMath.scalePosition(it) }?.also { lastPosition[0] = it } ?: lastPosition[0]
            if (!position.isNaN()) {
                // 游标中心按位置落在整条宽度上，两端收进半个游标，免得伸出色块
                val x = (position * arrival.value * size.width).coerceIn(r, size.width - r)
                drawCircle(colors.ink, radius = r, center = Offset(x, size.height / 2), alpha = cursor.value)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            stringArrayResource(R.array.light_scale_labels).forEach {
                Text(it, style = ToolboxTheme.typography.numericAxis, color = category.onContainerSecondary)
            }
        }
    }
}

/** 背面色温传感器的读数，只占一行，不抢上面照度的位置。太暗、读不到时在数字的位置写原因，高度不变。 */
@Composable
private fun CctRow(state: State<ColorTempUiState>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    val reason by rememberStructure(state) {
        val s = state.value
        s.trouble?.label ?: if (s.hint == ColorTempHint.DARK) R.string.colortemp_too_dark else null
    }
    val missing = stringResource(R.string.value_missing)
    val kelvinText = rememberPhrase(R.string.colortemp_source_kelvin)
    val kelvin = rememberLiveReading(null, DigitPace.CALM) { state.value.shownKelvin?.let { kelvinText(ColorTempMath.formatKelvin(it)) } }
    val absent = kelvin.absent
    val swap = rememberReadingSwap(absent, if (absent) ({ missing }) else kelvin.text, ShownReading.Blank.text)
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.card, ToolboxTheme.shapes.tile)
            .padding(horizontal = 18.dp, vertical = 14.dp)
            .spoken {
                val shown = state.value.shownKelvin
                val r = reason
                resources.getString(
                    R.string.light_cct_description,
                    when {
                        shown != null -> resources.getString(R.string.colortemp_source_kelvin, ColorTempMath.formatKelvin(shown))
                        r != null -> resources.getString(r)
                        else -> resources.getString(R.string.colortemp_waiting)
                    },
                )
            },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.light_cct), style = typography.cardTitle, color = colors.ink)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            NumericText(
                text = swap.shown,
                style = typography.readingStat,
                color = colors.ink,
                modifier = Modifier.graphicsLayer { alpha = if (reason == null) swap.alpha() else 0f },
            )
            FadingText(text = reason?.let { stringResource(it) }, style = typography.bodyStrong)
        }
    }
}


// ── 预览 ──

@Composable
private fun LightPreviewFrame(state: LightMeterUiState, recording: RecorderState = RecorderState.Idle, cct: ColorTempUiState? = null, fullscreen: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        LightMeterScreen(
            rememberUpdatedState(state), liveLux = { state.lux }, onBack = {}, onRecord = {},
            recording = recording,
            cct = cct?.let { rememberUpdatedState(it) },
            fullscreen = fullscreen,
        )
    }
}

private val sampleCct = ColorTempUiState(kelvin = 5430.0, method = CctMethod.SENSOR)

private val sample = LightMeterUiState(lux = 318f, min = 41f, average = 296f, max = 1_204f)

@Preview(name = "室内", widthDp = 390, heightDp = 844)
@Composable
private fun LightIndoorPreview() = LightPreviewFrame(sample)

@Preview(name = "有后置传感器 · 选后置", widthDp = 390, heightDp = 845)
@Composable
private fun LightBackPreview() = LightPreviewFrame(sample.copy(hasBack = true, side = LightSide.BACK), cct = sampleCct)

@Preview(name = "有后置传感器 · 背面太暗", widthDp = 390, heightDp = 845)
@Composable
private fun LightDarkCctPreview() = LightPreviewFrame(sample.copy(hasBack = true), cct = sampleCct.copy(hint = ColorTempHint.DARK))

@Preview(name = "有后置传感器 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun LightLargePreview() = LightPreviewFrame(sample.copy(hasBack = true), cct = sampleCct)

@Preview(name = "有后置传感器 · 录制中", widthDp = 390, heightDp = 846)
@Composable
private fun LightBackRecordingPreview() = LightPreviewFrame(
    sample.copy(hasBack = true),
    recording = RecorderState.Recording("p", 83_000_000_000, 412, 9_876),
)

@Preview(name = "全屏", widthDp = 390, heightDp = 844)
@Composable
private fun LightFullPreview() = LightPreviewFrame(sample, fullscreen = true)

@Preview(name = "全屏 · 直射日光", widthDp = 390, heightDp = 844)
@Composable
private fun LightFullSunPreview() = LightPreviewFrame(sample.copy(lux = 98_765f), fullscreen = true)

@Preview(name = "直射日光 · 360 dp · 录制中", widthDp = 360, heightDp = 740)
@Composable
private fun LightSunPreview() = LightPreviewFrame(
    sample.copy(lux = 98_765f, max = 100_000f),
    recording = RecorderState.Recording("p", 83_000_000_000, 412, 9_876),
)

@Preview(name = "后置读不到", widthDp = 390, heightDp = 847)
@Composable
private fun LightTroublePreview() = LightPreviewFrame(
    LightMeterUiState(hasBack = true, side = LightSide.BACK, trouble = SensorUnavailable.REGISTER_FAILED),
)

@Preview(name = "没有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun LightNoSensorPreview() = LightPreviewFrame(LightMeterUiState(available = false))
