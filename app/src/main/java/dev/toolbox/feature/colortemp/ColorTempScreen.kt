package dev.toolbox.feature.colortemp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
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
import dev.toolbox.feature.light.LightMath
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.ReferenceScale
import dev.toolbox.ui.components.ScaleMark
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.roundToInt

/** 色温估算入口。签名固定，导航图直接调用。 */
@Composable
fun ColorTempRoute(nav: AppNavigator) {
    val vm = appViewModel { ColorTempViewModel(it.sources, records = { it.records }, appScope = it.appScope) }
    // 转场走完再订阅：照度那一格背后的光线传感器不在页面展开的中途注册（相机由会话自己等转场走完）
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：停止并保存（相机这时本来就关了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_color_temperature)
    val method by vm.method.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.CAMERA)
    // 不需要取景画面，只要逐帧的颜色和拍摄参数；日光预设办法要把白平衡固定住
    val session = rememberCameraSession(
        config = CameraConfig(lens = CameraLens.BACK, preview = false, analysis = AnalysisSize.QVGA),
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

/**
 * 色温估算页面（无状态）。原稿没有取景框：只看颜色，不显示画面。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。没有相机权限、相机没打开、这台相机不能估计时不能开始（在录时总能停）。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun ColorTempScreen(
    state: ColorTempUiState,
    permission: PermissionUiState,
    camera: CameraStatus,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    modifier: Modifier = Modifier,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val missing = stringResource(R.string.value_missing)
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
                enabled = permission.isReady && camera is CameraStatus.Open && state.canRecord,
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.colortemp_info_title),
                closeContentDescription = stringResource(R.string.colortemp_close_info),
                // 采样办法因机型而异、不常看，放在说明卡里，不占主界面
                rows = listOfNotNull(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.colortemp_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.colortemp_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.colortemp_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.colortemp_info_failure)),
                    when (state.method) {
                        CctMethod.AWB_NEUTRAL -> stringResource(R.string.colortemp_method_awb)
                        CctMethod.DAYLIGHT_PRESET -> stringResource(R.string.colortemp_method_daylight)
                        CctMethod.UNSUPPORTED, null -> null
                    }?.let { InfoSheetRow(stringResource(R.string.colortemp_info_method_label), stringResource(R.string.colortemp_info_method, it)) },
                ),
            )
        },
    ) {
        CameraPanelGate(
            permission = permission,
            rationale = stringResource(R.string.colortemp_rationale),
            onPermissionAction = onPermissionAction,
            status = camera,
            onRetry = onRetry,
            containerColor = category.container,
        ) {
            ReadingPanel(state, camera)
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.colortemp_lux),
                value = when {
                    !state.luxAvailable -> missing
                    else -> state.lux?.let(LightMath::formatLux) ?: missing
                },
                size = ReadingCardSize.Small,
                caption = if (state.luxAvailable) null else stringResource(R.string.colortemp_no_light_sensor),
            )
            ReadingCard(
                label = stringResource(R.string.colortemp_duv),
                value = state.duv?.let(ColorTempMath::formatDuv) ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        SourceList(current = state.kelvin?.let(ColorTempMath::referenceIndex))
        NoteBar(text = stringResource(R.string.colortemp_usage), label = stringResource(R.string.ui_note_usage))
    }
}

/**
 * 常见光源：四档（和右上角「≈ 参照」同一套分档，[ColorTempMath.referenceIndex]），每档一个色块和典型色温，
 * 当前读数所在的那一档垫浅灰底。色块是黑体在这个色温下的颜色；6500 K 接近白色，所以色块都描一圈细边。
 */
@Composable
private fun SourceList(current: Int?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val names = stringArrayResource(R.array.colortemp_references)
    ControlCard(title = stringResource(R.string.colortemp_sources_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ColorTempMath.REFERENCE_KELVIN.forEachIndexed { i, kelvin ->
                val on = i == current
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
                        .clip(ToolboxTheme.shapes.row)
                        .background(if (on) colors.track else Color.Transparent)
                        .semantics(mergeDescendants = true) { contentDescription = description }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        Modifier
                            .size(28.dp)
                            .clip(ToolboxTheme.shapes.swatch)
                            .background(Color(ColorTempMath.kelvinArgb(kelvin)))
                            .border(1.dp, colors.track, ToolboxTheme.shapes.swatch)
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

@Composable
private fun ReadingPanel(state: ColorTempUiState, camera: CameraStatus) {
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val references = stringArrayResource(R.array.colortemp_references)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StatusChip(stringResource(R.string.colortemp_grade))
            Spacer(Modifier.weight(1f).width(8.dp))
            val ref = state.referenceIndex?.let { references.getOrNull(it) }
            if (ref != null) {
                Text(
                    stringResource(R.string.colortemp_reference, ref),
                    style = typography.sectionLabel,
                    color = category.onContainerSecondary,
                    textAlign = TextAlign.End,
                )
            }
        }
        if (state.method == CctMethod.UNSUPPORTED) {
            Text(stringResource(R.string.colortemp_unsupported), style = typography.bodyStrong, color = colors.ink)
            return@InstrumentPanel
        }
        val kelvin = state.kelvin
        val value = kelvin?.let(ColorTempMath::formatKelvin) ?: missing
        val description = when {
            kelvin != null -> stringResource(
                R.string.colortemp_reading_description,
                value,
                state.referenceIndex?.let { references.getOrNull(it) }.orEmpty(),
            )
            camera is CameraStatus.Open -> stringResource(R.string.colortemp_waiting)
            else -> stringResource(R.string.colortemp_opening)
        }
        HeroReading(
            value = value,
            unit = stringResource(R.string.colortemp_unit),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        ReferenceScale(
            position = { kelvin?.let(ColorTempMath::scalePosition) },
            marks = listOf(
                ScaleMark(0f, stringResource(R.string.colortemp_scale_low)),
                ScaleMark(ColorTempMath.scalePosition(5500.0), stringResource(R.string.colortemp_scale_mid)),
                ScaleMark(1f, stringResource(R.string.colortemp_scale_high)),
            ),
        )
        val line = when {
            kelvin == null -> description
            state.hint == ColorTempHint.DARK -> stringResource(R.string.colortemp_dark)
            state.hint == ColorTempHint.BRIGHT -> stringResource(R.string.colortemp_bright)
            state.outOfRange -> stringResource(R.string.colortemp_out_of_range)
            state.offLocus -> stringResource(R.string.colortemp_off_locus)
            else -> null
        }
        HintLine(line)
    }
}

/**
 * 主读数区最后一行的提示。这一格一直占着位置，高度是所有可能出现的提示里最高的那条：
 * 每条都按当前宽度和字号排一遍但不画、不念。长的提示折成两行（「偏离黑体轨迹」那条在常见屏宽上就要折）时，
 * 没有提示、换成短提示也留两行高，提示出现、消失、换成另一条时主读数区的高度都不跳。
 */
@Composable
private fun HintLine(line: String?) {
    val style = ToolboxTheme.typography.bodyStrong
    val candidates = listOf(
        stringResource(R.string.colortemp_waiting),
        stringResource(R.string.colortemp_opening),
        stringResource(R.string.colortemp_dark),
        stringResource(R.string.colortemp_bright),
        stringResource(R.string.colortemp_out_of_range),
        stringResource(R.string.colortemp_off_locus),
    )
    Box(Modifier.fillMaxWidth()) {
        candidates.forEach { Text(it, style = style, modifier = Modifier.alpha(0f).clearAndSetSemantics { }) }
        Text(line.orEmpty(), style = style, color = ToolboxTheme.colors.ink)
    }
}

// ── 预览 ──

private val previewInfo = CameraDeviceInfo(cameraId = "0", lens = CameraLens.BACK, hasFlash = true)

@Composable
private fun ColorTempPreviewFrame(
    state: ColorTempUiState,
    permission: PermissionUiState = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted),
    camera: CameraStatus = CameraStatus.Open(previewInfo),
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        ColorTempScreen(
            state = state,
            permission = permission,
            camera = camera,
            onPermissionAction = {},
            onRetry = {},
            onBack = {},
            onRecord = {},
            onRawData = {},
            recording = recording,
        )
    }
}

@Preview(name = "白天日光", widthDp = 390, heightDp = 844)
@Composable
private fun ColorTempDaylightPreview() = ColorTempPreviewFrame(
    ColorTempUiState(kelvin = 5240.0, duv = 0.0031, lux = 318f, method = CctMethod.AWB_NEUTRAL, cameraOpen = true),
)

@Preview(name = "暖白灯 · 日光预设 · 360 dp 大字 · 录制中", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ColorTempWarmPreview() = ColorTempPreviewFrame(
    ColorTempUiState(kelvin = 2710.0, duv = -0.0012, lux = 86f, method = CctMethod.DAYLIGHT_PRESET, cameraOpen = true),
    recording = RecorderState.Recording("p", 42_000_000_000, 168, 6_120),
)

@Preview(name = "偏离黑体轨迹 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ColorTempOffLocusPreview() = ColorTempPreviewFrame(
    ColorTempUiState(kelvin = 4130.0, duv = 0.0236, lux = 240f, method = CctMethod.AWB_NEUTRAL, cameraOpen = true),
)

@Preview(name = "估算中 · 没有光线传感器", widthDp = 390, heightDp = 844)
@Composable
private fun ColorTempWaitingPreview() = ColorTempPreviewFrame(ColorTempUiState(luxAvailable = false, method = CctMethod.AWB_NEUTRAL))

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
