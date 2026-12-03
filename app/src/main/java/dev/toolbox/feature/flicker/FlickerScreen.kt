package dev.toolbox.feature.flicker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.AnalysisSize
import dev.toolbox.core.camera.CameraConfig
import dev.toolbox.core.camera.CameraDeviceInfo
import dev.toolbox.core.camera.CameraFailure
import dev.toolbox.core.camera.CameraLens
import dev.toolbox.core.camera.CameraPanelGate
import dev.toolbox.core.camera.CameraPreview
import dev.toolbox.core.camera.CameraStatus
import dev.toolbox.core.camera.rememberCameraSession
import dev.toolbox.core.camera.viewfinderLabel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CameraViewfinder
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 频闪检测入口。签名固定，导航图直接调用。 */
@Composable
fun FlickerRoute(nav: AppNavigator) {
    val vm = appViewModel { FlickerViewModel() }
    val state by vm.state.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.CAMERA)
    val session = rememberCameraSession(
        config = CameraConfig(lens = state.lens, analysis = AnalysisSize.VGA),
        enabled = gate.state.isReady,
        analyzer = vm.analyzer,
        settings = settings,
    )
    val camera by session.status.collectAsStateWithLifecycle()
    LaunchedEffect(camera) { vm.onCamera(camera) }
    // 退到后台、锁屏、离开页面：停止检测，保留上次结果
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.stop() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.stop()
        }
    }
    FlickerScreen(
        state = state,
        permission = gate.state,
        camera = camera,
        onPermissionAction = gate::performNextAction,
        onRetry = session::retry,
        onBack = nav::back,
        onToggle = vm::toggle,
        onSwitchLens = vm::switchLens,
        preview = { CameraPreview(session, Modifier.fillMaxSize()) },
    )
}

/**
 * 频闪检测页面（无状态）。
 *
 * @param preview 取景框里的相机画面；预览图里不传。
 */
@Composable
fun FlickerScreen(
    state: FlickerUiState,
    permission: PermissionUiState,
    camera: CameraStatus,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onSwitchLens: () -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable BoxScope.() -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    val canStart = permission.isReady && camera is CameraStatus.Open && !state.manualUnsupported
    val result = state.result
    ToolScaffold(
        title = stringResource(R.string.tool_flicker_detector),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.flicker_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.running) R.string.flicker_stop else R.string.flicker_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.running,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.running || canStart,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(R.string.flicker_switch_lens),
                        onClick = onSwitchLens,
                        enabled = permission.isReady,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.flicker_info_title),
                closeContentDescription = stringResource(R.string.flicker_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.flicker_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.flicker_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.flicker_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.flicker_info_failure)),
                ),
            )
        },
    ) {
        CameraPanelGate(
            permission = permission,
            rationale = stringResource(R.string.flicker_rationale),
            onPermissionAction = onPermissionAction,
            status = camera,
            onRetry = onRetry,
            containerColor = category.container,
            lens = state.lens,
        ) {
            ReadingPanel(state, camera, preview)
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.flicker_frequency),
                value = result?.let { FlickerMath.formatHz(it.frequencyHz) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.flicker_depth),
                value = result?.let { FlickerMath.formatPercent(it.percentFlicker) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.flicker_index),
                value = result?.let { FlickerMath.formatIndex(it.flickerIndex) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        NoteBar(text = stringResource(R.string.flicker_reference_text), label = stringResource(R.string.ui_note_reference))
    }
}

@Composable
private fun ReadingPanel(state: FlickerUiState, camera: CameraStatus, preview: @Composable BoxScope.() -> Unit) {
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(
            stringResource(
                when {
                    state.running -> R.string.flicker_status_running
                    state.verdict != null -> R.string.flicker_status_last
                    else -> R.string.flicker_status_idle
                },
            ),
        )
        CameraViewfinder(
            height = 200.dp,
            label = stringResource(viewfinderLabel(camera)),
            contentDescription = stringResource(R.string.flicker_viewfinder_description),
            content = preview,
        )
        if (state.manualUnsupported) {
            Text(stringResource(R.string.flicker_unsupported), style = typography.bodyStrong, color = colors.ink)
            return@InstrumentPanel
        }
        val result = state.result
        val heroDescription = result?.let {
            stringResource(
                R.string.flicker_reading_description,
                FlickerMath.formatHz(it.frequencyHz),
                FlickerMath.formatPercent(it.percentFlicker),
                FlickerMath.formatIndex(it.flickerIndex),
            )
        }
        // 结果变化时读屏会念出来
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 80.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            contentAlignment = Alignment.BottomStart,
        ) {
            when (val v = state.verdict) {
                is FlickerVerdict.Detected -> HeroReading(
                    value = FlickerMath.formatHz(v.result.frequencyHz),
                    unit = stringResource(R.string.flicker_unit),
                    style = typography.readingPanelCompact,
                    modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = heroDescription.orEmpty() },
                )
                FlickerVerdict.None -> Text(stringResource(R.string.flicker_none), style = typography.displayTitle, color = colors.ink)
                FlickerVerdict.TooDark -> Text(stringResource(R.string.flicker_too_dark), style = typography.displayTitle, color = colors.ink)
                null -> if (state.running) {
                    Text(stringResource(R.string.flicker_collecting), style = typography.displayTitle, color = colors.ink)
                } else {
                    HeroReading(value = stringResource(R.string.value_missing), unit = stringResource(R.string.flicker_unit), style = typography.readingPanelCompact)
                }
            }
        }
        val hint = when {
            state.verdict == FlickerVerdict.TooDark -> R.string.flicker_hint_too_dark
            state.verdict == FlickerVerdict.None -> R.string.flicker_hint_none
            state.collecting -> R.string.flicker_hint_collecting
            !state.running && state.verdict == null -> R.string.flicker_hint_idle
            else -> null
        }
        if (hint != null) Text(stringResource(hint), style = typography.bodyStrong, color = colors.ink)
        CaptureLine(state)
    }
}

/** 拍摄参数一行（曝光、ISO、读出时间），让人知道读数建立在什么条件上。 */
@Composable
private fun CaptureLine(state: FlickerUiState) {
    val category = Category.LIGHT_COLOR.color
    val typography = ToolboxTheme.typography
    val exposure = state.exposureNanos ?: return
    val iso = state.iso ?: return
    val parts = buildList {
        add(stringResource(R.string.flicker_capture, FlickerMath.formatExposure(exposure), iso))
        state.readoutNanos?.let {
            add(stringResource(if (state.readoutEstimated) R.string.flicker_readout_estimated else R.string.flicker_readout, FlickerMath.formatMillis(it)))
        }
    }
    Text(parts.joinToString(" · "), style = typography.label, color = category.onContainerSecondary)
    state.reducedLimitHz?.let {
        Text(stringResource(R.string.flicker_upper_limit, FlickerMath.formatHz(it)), style = typography.label, color = category.onContainerSecondary)
    }
}

// ── 预览 ──

private val previewInfo = CameraDeviceInfo(cameraId = "0", lens = CameraLens.BACK, hasFlash = true, manualSensor = true)
private val previewResult = FlickerResult(frequencyHz = 120.04, percentFlicker = 0.38, flickerIndex = 0.11, amplitude = 0.19, fit = 0.92)

@Composable
private fun FlickerPreviewFrame(
    state: FlickerUiState,
    permission: PermissionUiState = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted),
    camera: CameraStatus = CameraStatus.Open(previewInfo),
) {
    ToolboxTheme(reducedMotion = true) {
        FlickerScreen(
            state = state,
            permission = permission,
            camera = camera,
            onPermissionAction = {},
            onRetry = {},
            onBack = {},
            onToggle = {},
            onSwitchLens = {},
        )
    }
}

@Preview(name = "检测中 · 测到 120 Hz", widthDp = 390, heightDp = 844)
@Composable
private fun FlickerDetectedPreview() = FlickerPreviewFrame(
    FlickerUiState(running = true, verdict = FlickerVerdict.Detected(previewResult), exposureNanos = 250_000, iso = 1600, readoutNanos = 30_200_000),
)

@Preview(name = "上次结果 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun FlickerLastResultPreview() = FlickerPreviewFrame(
    FlickerUiState(verdict = FlickerVerdict.Detected(previewResult.copy(frequencyHz = 1250.0)), exposureNanos = 250_000, iso = 800, readoutNanos = 30_200_000),
)

@Preview(name = "未检测到闪烁", widthDp = 390, heightDp = 844)
@Composable
private fun FlickerNonePreview() = FlickerPreviewFrame(
    FlickerUiState(running = true, verdict = FlickerVerdict.None, exposureNanos = 250_000, iso = 400, readoutNanos = 30_200_000),
)

@Preview(name = "太暗 · 曝光已加长 · 读出时间是估计的", widthDp = 390, heightDp = 844)
@Composable
private fun FlickerTooDarkPreview() = FlickerPreviewFrame(
    FlickerUiState(running = true, verdict = FlickerVerdict.TooDark, exposureNanos = 1_000_000, iso = 6400, readoutNanos = 30_000_000, readoutEstimated = true),
)

@Preview(name = "未开始", widthDp = 390, heightDp = 844)
@Composable
private fun FlickerIdlePreview() = FlickerPreviewFrame(FlickerUiState(exposureNanos = 250_000, iso = 1600))

@Preview(name = "摄像头不能手动曝光", widthDp = 390, heightDp = 844)
@Composable
private fun FlickerUnsupportedPreview() = FlickerPreviewFrame(FlickerUiState(manualUnsupported = true))

@Preview(name = "没有相机权限", widthDp = 390, heightDp = 844)
@Composable
private fun FlickerNoPermissionPreview() = FlickerPreviewFrame(
    FlickerUiState(),
    permission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Denied),
    camera = CameraStatus.Idle,
)

@Preview(name = "前置摄像头打不开", widthDp = 390, heightDp = 844)
@Composable
private fun FlickerCameraFailedPreview() = FlickerPreviewFrame(
    FlickerUiState(lens = CameraLens.FRONT),
    camera = CameraStatus.Failed(CameraFailure.NO_CAMERA),
)
