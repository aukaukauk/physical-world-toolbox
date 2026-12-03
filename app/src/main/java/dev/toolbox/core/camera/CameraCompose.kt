package dev.toolbox.core.camera

import androidx.annotation.StringRes
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 页面用的相机会话。只在这一页的组合里活着：
 * - 页面可见（生命周期至少 STARTED）**并且** [enabled]（一般是「相机权限已授予」，再加上页面自己的开关）时打开；
 * - 页面不可见（跳到别的页、app 退后台、锁屏）立即释放，回来后自动重新打开；
 * - 页面离开组合（返回、被销毁）时彻底释放。
 *
 * [config] 变了（例如切换前后镜头）会先释放再按新配置打开。[analyzer] 在分析线程上被调用，
 * 一般由 ViewModel 提供；[settings] 每次重组都声明一遍，没变就什么都不做。
 *
 * ```
 * val gate = rememberPermissionGate(AppPermission.CAMERA)
 * val session = rememberCameraSession(
 *     config = CameraConfig(lens = CameraLens.BACK, analysis = AnalysisSize.VGA),
 *     enabled = gate.state.isReady,
 *     analyzer = vm.analyzer,                       // FrameAnalyzer：取中心色块、逐行亮度……
 *     settings = CameraSettings(awb = AwbSetting.LOCKED),
 * )
 * val status by session.status.collectAsStateWithLifecycle()
 * CameraViewfinder { CameraPreview(session) }
 * ```
 */
@Composable
fun rememberCameraSession(
    config: CameraConfig,
    enabled: Boolean,
    analyzer: FrameAnalyzer? = null,
    settings: CameraSettings = CameraSettings(),
): CameraSession {
    val context = LocalContext.current.applicationContext
    val session = remember(context) { CameraSession(context) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(session, lifecycleOwner) {
        val lifecycle = lifecycleOwner.lifecycle
        val observer = LifecycleEventObserver { _, _ ->
            session.setHostStarted(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            session.setHostStarted(false)
        }
    }
    DisposableEffect(session) {
        onDispose { session.release() }
    }
    SideEffect {
        session.update(config, analyzer, enabled)
        session.applySettings(settings)
    }
    return session
}

/**
 * 相机预览画面，铺满父布局（一般放在 [dev.toolbox.ui.components.CameraViewfinder] 里）。
 * 用 TextureView 模式（`COMPATIBLE`）：能跟着圆角裁切、能截图（[CameraSession.snapshot]）。
 * 画面按 FILL_CENTER 裁成父布局的比例，中心对准中心。
 */
@Composable
fun CameraPreview(session: CameraSession, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ctx ->
            PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                scaleType = PreviewView.ScaleType.FILL_CENTER
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        },
        modifier = modifier,
        update = { session.attachPreview(it) },
        onRelease = { session.detachPreview(it) },
    )
}

/** 打不开相机的原因文案。 */
@StringRes
fun cameraFailureText(failure: CameraFailure, lens: CameraLens = CameraLens.BACK): Int = when (failure) {
    CameraFailure.NO_CAMERA -> if (lens == CameraLens.FRONT) R.string.camera_failure_no_front else R.string.camera_failure_no_back
    CameraFailure.IN_USE -> R.string.camera_failure_in_use
    CameraFailure.DISABLED -> R.string.camera_failure_disabled
    CameraFailure.ERROR -> R.string.camera_failure_error
}

/** 取景框左上角的小字：打开中是「正在打开摄像头」，打开后是「相机画面」。 */
@StringRes
fun viewfinderLabel(status: CameraStatus): Int =
    if (status is CameraStatus.Open) R.string.camera_preview_label else R.string.camera_opening

/**
 * 相机类工具的主读数区：没有相机权限时显示权限提示（申请 / 去设置），相机打不开时显示原因和「重试」，
 * 都没问题才显示 [content]。三种情况占同一个位置，页面其余部分不变。
 */
@Composable
fun CameraPanelGate(
    permission: PermissionUiState,
    rationale: String,
    onPermissionAction: () -> Unit,
    status: CameraStatus,
    onRetry: () -> Unit,
    containerColor: Color,
    lens: CameraLens = CameraLens.BACK,
    content: @Composable () -> Unit,
) {
    when {
        !permission.isReady -> PermissionPrompt(
            state = permission,
            rationale = rationale,
            onAction = onPermissionAction,
            containerColor = containerColor,
        )
        status is CameraStatus.Failed -> CameraFailurePanel(status.reason, onRetry, containerColor, lens = lens)
        else -> content()
    }
}

/**
 * 相机打不开时占主读数区的位置：说明原因，给「重试」。和声级计的麦克风出错面板一样的样子。
 * 被占用时相机空出来后会自动恢复，重试只是让用户不必等。
 */
@Composable
fun CameraFailurePanel(
    failure: CameraFailure,
    onRetry: () -> Unit,
    containerColor: Color,
    modifier: Modifier = Modifier,
    lens: CameraLens = CameraLens.BACK,
) {
    InstrumentPanel(
        containerColor = containerColor,
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(cameraFailureText(failure, lens)),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.camera_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
