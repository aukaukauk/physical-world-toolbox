package dev.toolbox.feature.magnifier

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.CameraConfig
import dev.toolbox.core.camera.CameraDeviceInfo
import dev.toolbox.core.camera.CameraFailure
import dev.toolbox.core.camera.CameraLens
import dev.toolbox.core.camera.CameraPanelGate
import dev.toolbox.core.camera.CameraPreview
import dev.toolbox.core.camera.CameraSettings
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
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 放大镜入口。签名固定，导航图直接调用。 */
@Composable
fun MagnifierRoute(nav: AppNavigator) {
    val vm = appViewModel { MagnifierViewModel() }
    val state by vm.state.collectAsStateWithLifecycle()
    val frozenImage by vm.frozenImage.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.CAMERA)
    // 只要预览，不要逐帧分析
    val session = rememberCameraSession(
        config = CameraConfig(lens = CameraLens.BACK, preview = true, analysis = null),
        enabled = gate.state.isReady,
        settings = CameraSettings(zoomRatio = state.zoom, torch = state.torch),
    )
    val camera by session.status.collectAsStateWithLifecycle()
    val zoomRange by session.zoom.collectAsStateWithLifecycle()
    LaunchedEffect(zoomRange) { vm.onZoomRange(zoomRange) }
    // 退到后台、锁屏、离开页面：关补光
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.onBackground() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.onBackground()
        }
    }
    MagnifierScreen(
        state = state,
        frozenImage = frozenImage,
        permission = gate.state,
        camera = camera,
        onPermissionAction = gate::performNextAction,
        onRetry = session::retry,
        onBack = nav::back,
        onToggleFreeze = { if (state.frozen) vm.unfreeze() else vm.freeze(session.snapshot()) },
        onToggleTorch = vm::toggleTorch,
        onZoomIn = vm::zoomIn,
        onZoomOut = vm::zoomOut,
        onPinch = vm::pinch,
        onTransformFrozen = vm::transformFrozen,
        preview = { CameraPreview(session, Modifier.fillMaxSize()) },
    )
}

/**
 * 放大镜页面（无状态）。没有设计稿，按同类工具（色彩侦测、频闪检测）的版式：
 * 分类色主读数区里放一个高取景框，下面是倍数步进器，底部是冻结和补光。
 *
 * @param frozenImage 冻结时截下的画面；预览图里可以不传（显示深灰底）。
 * @param onZoomIn / onZoomOut 参数是取景框的像素宽高（冻结时夹平移用）。
 * @param onTransformFrozen 冻结画面上的手势：缩放、拖动 x / y、手指中点相对中心的 x / y、取景框宽高。
 */
@Composable
fun MagnifierScreen(
    state: MagnifierUiState,
    permission: PermissionUiState,
    camera: CameraStatus,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onToggleFreeze: () -> Unit,
    onToggleTorch: () -> Unit,
    onZoomIn: (Float, Float) -> Unit,
    onZoomOut: (Float, Float) -> Unit,
    onPinch: (Float) -> Unit,
    onTransformFrozen: (Float, Float, Float, Float, Float, Float, Float) -> Unit,
    modifier: Modifier = Modifier,
    frozenImage: ImageBitmap? = null,
    preview: @Composable BoxScope.() -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val info = (camera as? CameraStatus.Open)?.info
    val hasFlash = permission.isReady && info?.hasFlash == true
    ToolScaffold(
        title = stringResource(R.string.tool_magnifier),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.magnifier_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.frozen) R.string.magnifier_unfreeze else R.string.magnifier_freeze),
                        onClick = onToggleFreeze,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.frozen,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.frozen || (permission.isReady && info != null),
                    )
                },
                // 没有闪光灯的摄像头不显示补光
                secondary = if (hasFlash) {
                    {
                        SecondaryActionButton(
                            text = stringResource(if (state.torch) R.string.magnifier_light_off else R.string.magnifier_light_on),
                            onClick = onToggleTorch,
                        )
                    }
                } else {
                    null
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.magnifier_info_title),
                closeContentDescription = stringResource(R.string.magnifier_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.magnifier_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.magnifier_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.magnifier_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.magnifier_info_failure)),
                ),
            )
        },
    ) {
        CameraPanelGate(
            permission = permission,
            rationale = stringResource(R.string.magnifier_rationale),
            onPermissionAction = onPermissionAction,
            status = camera,
            onRetry = onRetry,
            containerColor = category.container,
        ) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(if (state.frozen) R.string.magnifier_status_frozen else R.string.magnifier_status_live))
                val zoomText = MagnifierMath.formatZoom(state.shownZoom)
                val pinch by rememberUpdatedState(onPinch)
                val transform by rememberUpdatedState(onTransformFrozen)
                val gestures = if (state.frozen) {
                    // 冻结画面：双指缩放（以手指中点为中心）和拖动
                    Modifier.pointerInput(FROZEN_GESTURES) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val w = size.width.toFloat()
                            val h = size.height.toFloat()
                            transform(zoom, pan.x, pan.y, centroid.x - w / 2, centroid.y - h / 2, w, h)
                        }
                    }
                } else {
                    Modifier.pinchToZoom { pinch(it) }
                }
                CameraViewfinder(
                    modifier = Modifier
                        .onSizeChanged { viewSize = it }
                        .then(gestures),
                    height = 380.dp,
                    label = if (state.frozen) stringResource(R.string.magnifier_frozen_label) else stringResource(viewfinderLabel(camera)),
                    contentDescription = stringResource(
                        if (state.frozen) R.string.magnifier_frozen_description else R.string.magnifier_live_description,
                        zoomText,
                    ),
                ) {
                    // 冻结时相机还开着（继续时马上有画面），截图盖在预览上面
                    preview()
                    if (state.frozen && frozenImage != null) {
                        val v = state.frozenView
                        Image(
                            bitmap = frozenImage,
                            contentDescription = null,
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier
                                .matchParentSize()
                                .graphicsLayer {
                                    scaleX = v.scale
                                    scaleY = v.scale
                                    translationX = v.offsetX
                                    translationY = v.offsetY
                                },
                        )
                    }
                }
                if (state.freezeFailed) Text(stringResource(R.string.magnifier_freeze_failed), style = typography.bodyStrong, color = colors.ink)
            }
        }
        ControlCard(title = stringResource(R.string.magnifier_zoom)) {
            val max = state.maxZoom
            StepperRow(
                value = stringResource(R.string.magnifier_zoom_value, MagnifierMath.formatZoom(state.shownZoom)),
                caption = when {
                    state.frozen -> stringResource(R.string.magnifier_zoom_frozen, MagnifierMath.formatZoom(MagnifierMath.FROZEN_MAX))
                    max != null && permission.isReady && max <= 1.01f -> stringResource(R.string.magnifier_zoom_none)
                    max != null && permission.isReady -> stringResource(R.string.magnifier_zoom_max, MagnifierMath.formatZoom(max))
                    else -> stringResource(R.string.camera_opening)
                },
                onDecrement = { onZoomOut(viewSize.width.toFloat(), viewSize.height.toFloat()) },
                onIncrement = { onZoomIn(viewSize.width.toFloat(), viewSize.height.toFloat()) },
                canDecrement = state.canZoomOut,
                canIncrement = state.canZoomIn,
                decrementContentDescription = stringResource(R.string.magnifier_zoom_out),
                incrementContentDescription = stringResource(R.string.magnifier_zoom_in),
            )
        }
        NoteBar(text = stringResource(R.string.magnifier_usage), label = stringResource(R.string.ui_note_usage))
    }
}

private const val FROZEN_GESTURES = "frozen"
private const val LIVE_GESTURES = "live"

/** 实时画面：只认两根手指的缩放；单指不拦，页面照常滚动。[onPinch] 要在调用处用 rememberUpdatedState 包好。 */
private fun Modifier.pinchToZoom(onPinch: (Float) -> Unit): Modifier = pointerInput(LIVE_GESTURES) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            if (event.changes.count { it.pressed } >= 2) {
                val zoom = event.calculateZoom()
                if (zoom != 1f) onPinch(zoom)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}

// ── 预览 ──

private val previewInfo = CameraDeviceInfo(cameraId = "0", lens = CameraLens.BACK, hasFlash = true)

@Composable
private fun MagnifierPreviewFrame(
    state: MagnifierUiState,
    permission: PermissionUiState = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted),
    camera: CameraStatus = CameraStatus.Open(previewInfo),
) {
    ToolboxTheme(reducedMotion = true) {
        MagnifierScreen(
            state = state,
            permission = permission,
            camera = camera,
            onPermissionAction = {},
            onRetry = {},
            onBack = {},
            onToggleFreeze = {},
            onToggleTorch = {},
            onZoomIn = { _, _ -> },
            onZoomOut = { _, _ -> },
            onPinch = {},
            onTransformFrozen = { _, _, _, _, _, _, _ -> },
        )
    }
}

@Preview(name = "实时 · 2× · 补光开", widthDp = 390, heightDp = 844)
@Composable
private fun MagnifierLivePreview() = MagnifierPreviewFrame(MagnifierUiState(zoom = 2f, maxZoom = 10f, torch = true))

@Preview(name = "已冻结 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun MagnifierFrozenPreview() = MagnifierPreviewFrame(
    MagnifierUiState(zoom = 4f, maxZoom = 10f, frozen = true, frozenView = FrozenView(scale = 3f)),
)

@Preview(name = "没有闪光灯 · 到最大倍数", widthDp = 390, heightDp = 844)
@Composable
private fun MagnifierNoFlashPreview() = MagnifierPreviewFrame(
    MagnifierUiState(zoom = 8f, maxZoom = 8f),
    camera = CameraStatus.Open(previewInfo.copy(hasFlash = false)),
)

@Preview(name = "没有相机权限", widthDp = 390, heightDp = 844)
@Composable
private fun MagnifierNoPermissionPreview() = MagnifierPreviewFrame(
    MagnifierUiState(),
    permission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.PermanentlyDenied),
    camera = CameraStatus.Idle,
)

@Preview(name = "相机打不开", widthDp = 390, heightDp = 844)
@Composable
private fun MagnifierCameraFailedPreview() = MagnifierPreviewFrame(MagnifierUiState(), camera = CameraStatus.Failed(CameraFailure.ERROR))
