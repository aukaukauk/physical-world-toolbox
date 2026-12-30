package dev.toolbox.feature.colortemp

import android.content.res.Resources
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.AnalysisSize
import dev.toolbox.core.camera.AwbSetting
import dev.toolbox.core.camera.CameraConfig
import dev.toolbox.core.camera.CameraDeviceInfo
import dev.toolbox.core.camera.CameraFailure
import dev.toolbox.core.camera.CameraLens
import dev.toolbox.core.camera.CameraPace
import dev.toolbox.core.camera.CameraPanelGate
import dev.toolbox.core.camera.CameraSettings
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.rememberCameraSession
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.core.source.SensorUnavailable
import dev.toolbox.feature.light.LightMath
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FullContent
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.HeroReadingOrReason
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.ReferenceScale
import dev.toolbox.ui.components.ScaleMark
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.filled
import dev.toolbox.ui.components.fullReadingStyle
import dev.toolbox.ui.components.fullUnitStyle
import dev.toolbox.ui.components.opensFull
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberPacedText
import dev.toolbox.ui.components.rememberPhrase
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.components.still
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.roundToInt

/** 色温计入口。签名固定，导航图直接调用。有后置色温传感器就用它，没有才用摄像头。 */
@Composable
fun ColorTempRoute(nav: AppNavigator) {
    val vm = recordingViewModel { c ->
        CctSensorViewModel(
            sensor = c.hardware.backCct?.let { c.sources.sensor(it.key) },
            frontLight = c.sources.sensor(DataSourceId.LIGHT),
            records = { c.records },
            appScope = c.appScope,
        )
    }
    // 传感器有没有在启动时就定了，不会中途换
    if (vm.available) SensorColorTempRoute(nav, vm) else CameraColorTempRoute(nav)
}

@Composable
private fun SensorColorTempRoute(nav: AppNavigator, vm: CctSensorViewModel) {
    // 照度、色温每秒变很多次：只把 State 传下去，写数字的地方自己读
    val state = vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val toolName = stringResource(R.string.tool_color_temperature)
    ColorTempScreen(
        state = state,
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { vm.sourceKey?.let(nav::openDataSource) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

@Composable
private fun CameraColorTempRoute(nav: AppNavigator) {
    val vm = appViewModel { ColorTempViewModel(it.sources, records = { it.records }, appScope = it.appScope) }
    // 转场走完再订阅：照度那一格背后的光线传感器不在页面展开的中途注册（相机由会话自己等转场走完）
    val state = vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：停止并保存（相机这时本来就关了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_color_temperature)
    val method by vm.method.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.CAMERA)
    // 不需要取景画面，只要逐帧的颜色和拍摄参数；日光预设办法要把白平衡固定住
    val session = rememberCameraSession(
        config = CameraConfig(lens = CameraLens.BACK, preview = false, analysis = AnalysisSize.QVGA, pace = CameraPace.ADAPTIVE),
        enabled = gate.state.isReady,
        analyzer = vm.analyzer,
        settings = CameraSettings(awb = if (method == CctMethod.DAYLIGHT_PRESET) AwbSetting.DAYLIGHT else AwbSetting.AUTO),
    )
    val camera by session.status.collectAsStateWithLifecycle()
    // 不跟页面生命周期：退后台时相机释放（Idle）也要让 ViewModel 知道，回来时清空旧场景的读数
    LaunchedEffect(session) { session.status.collect { vm.onCamera(it) } }
    ColorTempScreen(
        state = state,
        permission = gate.state,
        camera = camera,
        onPermissionAction = gate::performNextAction,
        onRetry = session::retry,
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.LIGHT) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/** [ColorTempUiState] 里决定版式的部分，变了才重组；照度、色温由写它们的地方自己读。 */
private data class ColorTempFrame(
    val method: CctMethod?,
    val canRecord: Boolean,
    val hasLux: Boolean,
    val hasFrontLux: Boolean,
    val referenceIndex: Int?,
    val tooDark: Boolean,
    val trouble: SensorUnavailable?,
) {
    constructor(s: ColorTempUiState) : this(
        method = s.method,
        canRecord = s.canRecord,
        hasLux = s.lux != null,
        hasFrontLux = s.hasFrontLux,
        referenceIndex = s.referenceIndex,
        tooDark = s.hint == ColorTempHint.DARK,
        trouble = s.trouble,
    )
}

/**
 * 色温计页面（无状态）。原稿没有取景框：只看颜色，不显示画面。
 *
 * @param state 照度、色温在写它们的地方才读，页面本身只看 [ColorTempFrame] 里的那些。
 * @param permission 相机权限，[camera] 是相机的状态；用色温传感器时（[CctMethod.SENSOR]）都不看。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。没有相机权限、相机没打开、这台相机不能估计时不能开始（在录时总能停）。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 * @param fullscreen 一开始就全屏，预览用。
 */
@Composable
fun ColorTempScreen(
    state: State<ColorTempUiState>,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    modifier: Modifier = Modifier,
    permission: PermissionUiState = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted),
    camera: CameraStatus = CameraStatus.Idle,
    onPermissionAction: () -> Unit = {},
    onRetry: () -> Unit = {},
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
    fullscreen: Boolean = false,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val frame by rememberStructure(state) { ColorTempFrame(state.value) }
    val sensor = frame.method == CctMethod.SENSOR
    val full = rememberFullPanel(initial = fullscreen)
    // 有读数的面板才能放大；太暗、出错时面板上写的是原因
    val readable = !frame.tooDark && frame.trouble == null && frame.method != CctMethod.UNSUPPORTED &&
        (sensor || permission.isReady && camera is CameraStatus.Open)
    ToolScaffold(
        title = stringResource(R.string.tool_color_temperature),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.colortemp_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                enabled = frame.canRecord && (sensor || permission.isReady && camera is CameraStatus.Open),
                // 相机退到后台就关，这一种录不了后台
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tool_color_temperature),
                what = stringResource(R.string.colortemp_info_what),
                principle = stringResource(if (sensor) R.string.colortemp_sensor_info_principle else R.string.colortemp_info_principle),
                usage = stringResource(if (sensor) R.string.colortemp_sensor_info_usage else R.string.colortemp_info_usage),
            )
            FullPanelLayer(full, category.container, available = readable) { ColorTempFull(state) }
        },
    ) {
        if (sensor) {
            ReadingPanel(state, frame, opening = false, full, readable)
        } else {
            CameraPanelGate(
                permission = permission,
                rationale = stringResource(R.string.colortemp_rationale),
                onPermissionAction = onPermissionAction,
                status = camera,
                onRetry = onRetry,
                containerColor = category.container,
            ) {
                // 相机打开以后才知道本机能不能估计
                PanelSwap(target = frame.method == CctMethod.UNSUPPORTED, key = { it }) { unsupported ->
                    if (unsupported) UnsupportedPanel() else ReadingPanel(state, frame, opening = camera !is CameraStatus.Open, full, readable)
                }
            }
        }
        if (frame.hasFrontLux) {
            val missing = stringResource(R.string.value_missing)
            ReadingCardRow {
                ReadingCard(
                    label = stringResource(R.string.colortemp_lux_front),
                    value = { state.value.frontLux?.let(LightMath::formatLux) ?: missing },
                    size = ReadingCardSize.Small,
                )
                ReadingCard(
                    label = stringResource(R.string.colortemp_lux_back),
                    value = { state.value.lux?.let(LightMath::formatLux) ?: missing },
                    size = ReadingCardSize.Small,
                )
            }
        }
        SourceList(current = frame.referenceIndex)
    }
}

/**
 * 常见光源：四档（分档见 [ColorTempMath.referenceIndex]），每档一个色块和典型色温，
 * 当前读数所在的那一档垫浅灰底。色块是黑体在这个色温下的颜色，不描边；接近白色的压暗一点（[swatchColor]），
 * 不然在白卡片上看不出来。
 */
@Composable
private fun SourceList(current: Int?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val names = stringArrayResource(R.array.colortemp_references)
    ControlCard {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ColorTempMath.REFERENCE_KELVIN.forEachIndexed { i, kelvin ->
                val on = i == current
                val highlight = animateColorAsState(
                    if (on) colors.track else colors.track.copy(alpha = 0f),
                    ToolboxTheme.motion.controlColor(),
                    label = "colortemp-source",
                )
                val k = kelvin.roundToInt().toString()
                val name = names.getOrNull(i).orEmpty()
                val description = stringResource(
                    if (on) R.string.colortemp_source_current_description else R.string.colortemp_source_description,
                    name,
                    k,
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .filled(ToolboxTheme.shapes.row) { highlight.value }
                        .semantics(mergeDescendants = true) { contentDescription = description }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier
                            .size(28.dp)
                            .background(swatchColor(Color(ColorTempMath.kelvinArgb(kelvin))), ToolboxTheme.shapes.swatch)
                            .clearAndSetSemantics {},
                    )
                    Text(
                        name,
                        style = if (on) typography.bodyStrong else typography.body,
                        color = colors.ink,
                        modifier = Modifier.weight(1f),
                    )
                    NumericText(
                        stringResource(R.string.colortemp_source_kelvin, k),
                        style = typography.numericLabel,
                        color = if (on) colors.ink else colors.inkSecondary,
                    )
                }
            }
        }
    }
}

/**
 * 参照色块的显示色：三个通道里最小的超过 0.6 时（接近白色）按比例压暗，越白压得越多，纯白压到 0.85；
 * 暖色（蓝通道低）不动。只为在白卡片上看得清，色相不变。
 */
private fun swatchColor(c: Color): Color {
    val m = minOf(c.red, c.green, c.blue)
    val k = 1f - SWATCH_MAX_DIM * ((m - SWATCH_DIM_FROM) / (1f - SWATCH_DIM_FROM)).coerceIn(0f, 1f)
    return Color(c.red * k, c.green * k, c.blue * k)
}

private const val SWATCH_DIM_FROM = 0.6f
private const val SWATCH_MAX_DIM = 0.15f

/** 这台相机不能估计色温。上面空着一行，和有读数时一样。 */
@Composable
private fun UnsupportedPanel() {
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = Category.LIGHT_COLOR.color.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("", style = typography.sectionLabel)
        Text(stringResource(R.string.colortemp_unsupported), style = typography.bodyStrong, color = ToolboxTheme.colors.ink)
    }
}

/** 主读数念成一整句：多少 K、像哪种光；没有读数时念原因。 */
private fun describeReading(resources: Resources, state: ColorTempUiState, opening: Boolean): String {
    val kelvin = state.shownKelvin
    val trouble = state.trouble
    val reading = when {
        kelvin != null -> resources.getString(
            R.string.colortemp_reading_description,
            ColorTempMath.formatKelvin(kelvin),
            state.referenceIndex?.let { resources.getStringArray(R.array.colortemp_references).getOrNull(it) }.orEmpty(),
        )
        trouble != null -> resources.getString(trouble.label)
        state.hint == ColorTempHint.DARK -> resources.getString(R.string.colortemp_dark)
        opening -> resources.getString(R.string.colortemp_opening)
        else -> resources.getString(R.string.colortemp_waiting)
    }
    // 太亮、超量程、偏离黑体轨迹这几种提示不在面板上占一行（数字和刻度已经够了），只让读屏念出来
    val hint = when {
        kelvin == null -> null
        state.hint == ColorTempHint.BRIGHT -> resources.getString(R.string.colortemp_bright)
        state.outOfRange -> resources.getString(R.string.colortemp_out_of_range)
        state.offLocus -> resources.getString(R.string.colortemp_off_locus)
        else -> null
    }
    return if (hint != null) resources.getString(R.string.colortemp_reading_with_hint, reading, hint) else reading
}

@Composable
private fun ReadingPanel(live: State<ColorTempUiState>, frame: ColorTempFrame, opening: Boolean, full: FullPanel, readable: Boolean) {
    val state = full.still(live)
    val category = Category.LIGHT_COLOR.color
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    InstrumentPanel(
        containerColor = category.container,
        modifier = Modifier.opensFull(full, ToolboxTheme.shapes.panel, category.container, enabled = readable),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 下面没有前后照度两张卡时，照度写在数字上面；还没有时空着，但照样占一行，读数区高度不跳
        if (!frame.hasFrontLux) {
            val lux = rememberPhrase(R.string.colortemp_lux)
            NumericText(
                text = rememberPacedText { state.value.lux?.let { lux(LightMath.formatLux(it)) }.orEmpty() },
                style = typography.sectionLabel,
                color = category.onContainerSecondary,
                modifier = if (frame.hasLux) {
                    Modifier.spoken(clear = false) {
                        state.value.lux?.let { resources.getString(R.string.colortemp_lux_description, LightMath.formatLux(it)) }.orEmpty()
                    }
                } else {
                    Modifier
                },
            )
        }
        val trouble = frame.trouble
        HeroReadingOrReason(
            value = { state.value.shownKelvin?.let(ColorTempMath::formatKelvin) },
            unit = stringResource(R.string.colortemp_unit),
            reason = when {
                trouble != null -> stringResource(trouble.label)
                frame.tooDark -> stringResource(R.string.colortemp_too_dark)
                else -> null
            },
            style = typography.readingPanel,
            reasonStyle = if (trouble != null) typography.bodyStrong else typography.pageTitle,
            modifier = Modifier.spoken { describeReading(resources, state.value, opening) },
        )
        KelvinScale(state)
    }
}

/** 全屏：横过来的大数字和刻度。 */
@Composable
private fun ColorTempFull(state: State<ColorTempUiState>) = FullContent {
    val resources = LocalResources.current
    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
        HeroReading(
            value = { state.value.shownKelvin?.let(ColorTempMath::formatKelvin) },
            unit = stringResource(R.string.colortemp_unit),
            style = fullReadingStyle(220.dp),
            unitStyle = fullUnitStyle(),
            modifier = Modifier.spoken { describeReading(resources, state.value, opening = false) },
        )
    }
    // 刻度整条放大，不跟系统字号
    val density = LocalDensity.current.density
    CompositionLocalProvider(LocalDensity provides Density(density * FULL_SCALE, fontScale = 1f)) { KelvinScale(state) }
}

private const val FULL_SCALE = 1.5f

@Composable
private fun KelvinScale(state: State<ColorTempUiState>) = ReferenceScale(
    position = { state.value.shownKelvin?.let(ColorTempMath::scalePosition) },
    marks = listOf(
        ScaleMark(0f, stringResource(R.string.colortemp_scale_low)),
        ScaleMark(ColorTempMath.scalePosition(5500.0), stringResource(R.string.colortemp_scale_mid)),
        ScaleMark(1f, stringResource(R.string.colortemp_scale_high)),
    ),
)

// ── 预览 ──

private val previewInfo = CameraDeviceInfo(cameraId = "0", lens = CameraLens.BACK, hasFlash = true)

@Composable
private fun ColorTempPreviewFrame(
    state: ColorTempUiState,
    permission: PermissionUiState = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted),
    camera: CameraStatus = CameraStatus.Open(previewInfo),
    recording: RecorderState = RecorderState.Idle,
    fullscreen: Boolean = false,
) {
    ToolboxTheme(reducedMotion = true) {
        ColorTempScreen(
            state = rememberUpdatedState(state),
            permission = permission,
            camera = camera,
            onPermissionAction = {},
            onRetry = {},
            onBack = {},
            onRecord = {},
            onRawData = {},
            recording = recording,
            fullscreen = fullscreen,
        )
    }
}

private const val PREVIEW_PHONE = "spec:width=1120px,height=2436px,dpi=480"

@Preview(name = "传感器 · 白天日光", device = PREVIEW_PHONE)
@Composable
private fun ColorTempSensorPreview() = ColorTempPreviewFrame(ColorTempUiState(kelvin = 5430.0, lux = 812f, frontLux = 96f, hasFrontLux = true, method = CctMethod.SENSOR))

@Preview(name = "全屏", device = PREVIEW_PHONE)
@Composable
private fun ColorTempFullPreview() = ColorTempPreviewFrame(
    ColorTempUiState(kelvin = 5430.0, lux = 812f, frontLux = 96f, hasFrontLux = true, method = CctMethod.SENSOR),
    fullscreen = true,
)

@Preview(name = "传感器 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ColorTempSensorLargePreview() =
    ColorTempPreviewFrame(ColorTempUiState(kelvin = 5430.0, lux = 12_800f, frontLux = 9_600f, hasFrontLux = true, method = CctMethod.SENSOR))

@Preview(name = "传感器 · 太暗", device = PREVIEW_PHONE)
@Composable
private fun ColorTempDarkPreview() =
    ColorTempPreviewFrame(ColorTempUiState(kelvin = 3457.0, lux = 2.1f, frontLux = 96f, hasFrontLux = true, method = CctMethod.SENSOR, hint = ColorTempHint.DARK))

@Preview(name = "传感器 · 读不到", device = PREVIEW_PHONE)
@Composable
private fun ColorTempTroublePreview() =
    ColorTempPreviewFrame(ColorTempUiState(frontLux = 96f, hasFrontLux = true, method = CctMethod.SENSOR, trouble = SensorUnavailable.REGISTER_FAILED))

@Preview(name = "白天日光", widthDp = 390, heightDp = 844)
@Composable
private fun ColorTempDaylightPreview() = ColorTempPreviewFrame(
    ColorTempUiState(kelvin = 5240.0, lux = 318f, method = CctMethod.AWB_NEUTRAL, cameraOpen = true),
)

@Preview(name = "暖白灯 · 日光预设 · 360 dp 大字 · 录制中", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ColorTempWarmPreview() = ColorTempPreviewFrame(
    ColorTempUiState(kelvin = 2710.0, lux = 86f, method = CctMethod.DAYLIGHT_PRESET, cameraOpen = true),
    recording = RecorderState.Recording("p", 42_000_000_000, 168, 6_120),
)

@Preview(name = "偏离黑体轨迹 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ColorTempOffLocusPreview() = ColorTempPreviewFrame(
    ColorTempUiState(kelvin = 4130.0, lux = 240f, method = CctMethod.AWB_NEUTRAL, cameraOpen = true, offLocus = true),
)

@Preview(name = "估算中 · 没有光线传感器", widthDp = 390, heightDp = 844)
@Composable
private fun ColorTempWaitingPreview() = ColorTempPreviewFrame(ColorTempUiState(method = CctMethod.AWB_NEUTRAL))

@Preview(name = "相机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun ColorTempUnsupportedPreview() = ColorTempPreviewFrame(ColorTempUiState(lux = 120f, method = CctMethod.UNSUPPORTED))

@Preview(name = "没有相机权限", widthDp = 390, heightDp = 844)
@Composable
private fun ColorTempNoPermissionPreview() = ColorTempPreviewFrame(
    ColorTempUiState(lux = 318f),
    permission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.PermanentlyDenied),
    camera = CameraStatus.Idle,
)

@Preview(name = "相机打不开", widthDp = 390, heightDp = 844)
@Composable
private fun ColorTempCameraFailedPreview() = ColorTempPreviewFrame(ColorTempUiState(lux = 318f), camera = CameraStatus.Failed(CameraFailure.DISABLED))
