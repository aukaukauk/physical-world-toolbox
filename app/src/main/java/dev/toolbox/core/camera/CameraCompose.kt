package dev.toolbox.core.camera

import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.toolbox.R
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.perf.traceMillis
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.ui.components.CameraViewfinderPlaceholder
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.theme.PageMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled
import kotlinx.coroutines.flow.collectLatest

/**
 * 页面用的相机会话。只在这一页的组合里活着：
 * - app 在前台（Activity 至少 STARTED）、页面的打开转场走完了（[rememberPageSettled]）**并且** [enabled]
 *   （一般是「相机权限已授予」，再加上页面自己的开关）时打开。转场期间不绑定相机：绑定要在主线程上做几十毫秒，
 *   放在转场中间会掉帧；这段时间取景框显示占位（[CameraPreview]）。
 * - app 退后台、锁屏立即释放，回来后自动重新打开；
 * - 页面开始离开（返回、被别的页盖住）时先静默（[rememberPageLeaving]：不分析、关补光、预览盖上占位后设为不可见），
 *   离开被打断、页面又回来时全部恢复；
 * - 页面离开组合（离开的转场走完）时也不当场解绑：交给 [CameraReleaseQueue]，等所有转场走完、主线程空闲时再放，
 *   最多再等 [CameraReleaseQueue.MAX_DELAY_MILLIS]。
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
    // 前后台跟 Activity，不跟页面（返回栈条目）的生命周期：返回时条目一开始就降到 CREATED，
    // 跟着它会在收起转场刚开始时解绑相机。离开页面由下面的 release 负责。
    val host = (LocalActivity.current as? LifecycleOwner) ?: LocalLifecycleOwner.current
    DisposableEffect(session, host) {
        val lifecycle = host.lifecycle
        val observer = LifecycleEventObserver { _, _ ->
            session.setHostStarted(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        }
        lifecycle.addObserver(observer)
        // 离开组合时不在这里报「宿主停了」：那会让会话当场同步解绑（正是收起转场的最后一帧），
        // 释放交给下面的 release。换了宿主时新的观察者一挂上就会报一次当前状态
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(session) {
        onDispose { session.release() }
    }
    // 在协程里跟着转场阶段走，页面本身不因此重组
    val settled = rememberPageSettled()
    val leaving = rememberPageLeaving()
    LaunchedEffect(session, settled, leaving) {
        snapshotFlow { settled.value to leaving.value }.collect { (s, l) ->
            session.setQuiet(l)
            session.setPageSettled(s)
        }
    }
    SideEffect {
        session.update(config, analyzer, enabled)
        session.applySettings(settings)
    }
    return session
}

/**
 * 相机预览画面，铺满父布局（一般放在 [dev.toolbox.ui.components.CameraViewfinder] 里）。
 * 用 TextureView 模式（`COMPATIBLE`）：能盖在圆角下面、能截图（[CameraSession.snapshot]）；换一帧只重画这一块（[LiveViewHost]）。
 * 画面按 FILL_CENTER 裁成父布局的比例，中心对准中心。
 *
 * 画面上盖着取景框占位（[CameraViewfinderPlaceholder]，和取景框同色、中间一个淡淡的相机图形）：
 * - 打开转场期间连预览控件都不建，只有占位，看起来就是做完的页面；
 * - 第一帧画面出来（`PreviewView.StreamState.STREAMING`）后占位在 [PageMotion.ContentFadeMillis] 内淡出；
 * - 页面开始离开时占位淡回来盖住画面，收起转场里看到的是安静的占位；退后台再回来、切换镜头时也是一样。
 *   占位盖满以后预览控件设为不可见：TextureView 不可见时不再接收新画面、不再参与合成，
 *   收起转场里缩放、裁切的页面不用每帧重新合成相机画面。离开被打断时立即恢复可见，画面出来后占位照常淡出。
 */
@Composable
fun CameraPreview(session: CameraSession, modifier: Modifier = Modifier) {
    val settled by rememberPageSettled()
    val leaving = rememberPageLeaving()
    val reduced = ToolboxTheme.motion.reduced
    val streaming = remember { mutableStateOf(false) }
    // 离开途中占位已经盖满：预览控件不可见
    val hidden = remember { mutableStateOf(false) }
    val root = LocalView.current
    Box(modifier) {
        if (settled) {
            val observer = remember { Observer<PreviewView.StreamState> { streaming.value = it == PreviewView.StreamState.STREAMING } }
            AndroidView(
                factory = { ctx ->
                    val preview = PreviewView(ctx).apply {
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        previewStreamState.observeForever(observer)
                    }
                    LiveViewHost(preview, root)
                },
                modifier = Modifier.matchParentSize(),
                update = { host ->
                    val view = host.content
                    session.attachPreview(view)
                    // 读 hidden：它变了这里会再执行一次（不经过重组）
                    val visibility = if (hidden.value) View.INVISIBLE else View.VISIBLE
                    if (view.visibility != visibility) {
                        traceMillis("CameraPreview.visibility") { view.visibility = visibility }
                    }
                },
                onRelease = {
                    traceMillis("CameraPreview.release") {
                        it.content.previewStreamState.removeObserver(observer)
                        streaming.value = false
                        session.detachPreview(it.content)
                    }
                },
            )
        }
        val cover = remember { Animatable(1f) }
        LaunchedEffect(cover, reduced) {
            snapshotFlow { streaming.value to leaving.value }.collectLatest { (live, away) ->
                if (!away) hidden.value = false
                cover.animateTo(if (live && !away) 0f else 1f, PageMotion.contentFade(reduced))
                // 走到这里说明占位已经盖满、这期间离开没被打断（被打断时上面的动画会被取消）
                if (away) hidden.value = true
            }
        }
        CameraViewfinderPlaceholder(Modifier.matchParentSize().graphicsLayer { alpha = cover.value })
    }
}

/** 打不开相机的原因文案。 */
@StringRes
fun cameraFailureText(failure: CameraFailure, lens: CameraLens = CameraLens.BACK): Int = when (failure) {
    CameraFailure.NO_CAMERA -> if (lens == CameraLens.FRONT) R.string.camera_failure_no_front else R.string.camera_failure_no_back
    CameraFailure.IN_USE -> R.string.camera_failure_in_use
    CameraFailure.DISABLED -> R.string.camera_failure_disabled
    CameraFailure.ERROR -> R.string.camera_failure_error
}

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
    val panel = when {
        !permission.isReady -> CameraPanel.Prompt(permission)
        status is CameraStatus.Failed -> CameraPanel.Failure(status.reason)
        else -> CameraPanel.Content
    }
    PanelSwap(target = panel, key = { it::class }) { shown ->
        when (shown) {
            is CameraPanel.Prompt -> PermissionPrompt(
                state = shown.permission,
                rationale = rationale,
                onAction = onPermissionAction,
                containerColor = containerColor,
            )
            is CameraPanel.Failure -> CameraFailurePanel(shown.reason, onRetry, containerColor, lens = lens)
            CameraPanel.Content -> content()
        }
    }
}

/** 相机页的主读数区放什么；带着当时的状态，淡出的那一份照旧画淡出前的样子。 */
private sealed interface CameraPanel {
    data class Prompt(val permission: PermissionUiState) : CameraPanel
    data class Failure(val reason: CameraFailure) : CameraPanel
    data object Content : CameraPanel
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
