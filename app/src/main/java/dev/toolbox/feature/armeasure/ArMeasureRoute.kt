package dev.toolbox.feature.armeasure

import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CameraViewfinder
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled

/** AR 测量的入口（导航图直接调用，签名固定）。 */
@Composable
fun ArMeasureRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel { ArMeasureViewModel(appContext) }
    val state by vm.state.collectAsStateWithLifecycle()
    val snapshot = vm.snapshot.collectAsStateWithLifecycle()
    val streaming = vm.streaming.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.CAMERA)

    // 前后台跟 Activity：退后台立即暂停会话、放开摄像头；从安装流程回来时接着问安装结果
    val activity = LocalActivity.current
    val host = (activity as? LifecycleOwner) ?: LocalLifecycleOwner.current
    var hostStarted by remember { mutableStateOf(host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(host, vm) {
        val observer = LifecycleEventObserver { _, event ->
            hostStarted = host.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (event == Lifecycle.Event.ON_RESUME && activity != null) vm.onHostResumed(activity)
        }
        host.lifecycle.addObserver(observer)
        onDispose { host.lifecycle.removeObserver(observer) }
    }
    // 转场走完才打开，开始离开就暂停（真正关闭在 ViewModel 清掉时，放在后台线程）
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()
    val active = state.availability == ArAvailability.Ready && gate.state.isReady && settled && !leaving && hostStarted
    LaunchedEffect(vm, active) { vm.setActive(active) }
    DisposableEffect(vm) { onDispose { vm.setActive(false) } }

    // 点和线只在画面出来以后画；在绘制阶段读，不让整页重组
    val activeState = rememberUpdatedState(active)
    val overlayVisible = remember { derivedStateOf { activeState.value && streaming.value } }

    ArMeasureScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onInstall = { activity?.let(vm::requestInstall) },
        onRecheck = vm::recheck,
        onRetry = vm::retry,
        onBack = nav::back,
        onSelectMode = vm::selectMode,
        onAdd = vm::addPoint,
        onUndo = vm::undo,
        onClear = vm::clear,
        camera = {
            ArCameraView(vm, active, Modifier.matchParentSize())
            ArOverlay(snapshot, overlayVisible, state.mode, Modifier.matchParentSize())
        },
    )
}

/**
 * AR 测量页面（无状态）。
 *
 * @param camera 取景框里的相机画面和点线；预览里不传。
 */
@Composable
fun ArMeasureScreen(
    state: ArMeasureUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onInstall: () -> Unit,
    onRecheck: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onSelectMode: (Int) -> Unit,
    onAdd: () -> Unit,
    onUndo: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    camera: @Composable BoxScope.() -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SIZE_ANGLE.color
    val missing = stringResource(R.string.value_missing)
    val labels = rememberValueLabels()
    val ready = state.availability == ArAvailability.Ready && permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_ar_measure),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.armeasure_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(R.string.armeasure_add),
                        onClick = onAdd,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = ready && state.canAdd,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(R.string.armeasure_undo),
                        onClick = onUndo,
                        enabled = ready && state.canEditPoints && state.pointCount > 0,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.armeasure_info_title),
                closeContentDescription = stringResource(R.string.armeasure_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.armeasure_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.armeasure_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.armeasure_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.armeasure_info_failure)),
                ),
            )
        },
    ) {
        val session = state.session
        if (state.availability == ArAvailability.Ready && permission.isReady && session !is ArSessionStatus.Failed) {
            // 取景框里是 GLSurfaceView：它单独合成、不跟着透明度走，淡入淡出只会一下子出现，所以测量区进出照旧直接换
            MeasurePanel(state, labels, onSelectMode, onClear, camera)
        } else {
            // 检查 ARCore / 权限提示 / 打不开相机这几种文字面板之间换：新的盖在旧的上面淡入，高度平滑过渡。
            // 带着当时的状态，退场的那一份照旧画退场前的样子
            PanelSwap(target = ArMessageTarget(permission, state), key = { it.key }) { shown ->
                val shownSession = shown.state.session
                when {
                    shown.state.availability != ArAvailability.Ready ->
                        AvailabilityPanel(shown.state.availability, onInstall, onRecheck)
                    !shown.permission.isReady -> PermissionPrompt(
                        state = shown.permission,
                        rationale = stringResource(R.string.armeasure_rationale),
                        onAction = onPermissionAction,
                        containerColor = category.container,
                    )
                    shownSession is ArSessionStatus.Failed -> MessagePanel(
                        title = null,
                        text = stringResource(
                            when (shownSession.reason) {
                                ArSessionFailure.CAMERA_IN_USE -> R.string.armeasure_failure_in_use
                                ArSessionFailure.NOT_COMPATIBLE -> R.string.armeasure_failure_incompatible
                                ArSessionFailure.ERROR -> R.string.armeasure_failure_error
                            },
                        ),
                        action = if (shownSession.reason == ArSessionFailure.NOT_COMPATIBLE) null else stringResource(R.string.camera_retry),
                        onAction = onRetry,
                    )
                }
            }
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.armeasure_points),
                value = if (ready) state.pointCount.toString() else missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(
                    when (state.mode) {
                        MeasureMode.DISTANCE -> R.string.armeasure_total
                        MeasureMode.HEIGHT -> R.string.armeasure_height_span
                        MeasureMode.AREA -> R.string.armeasure_perimeter
                    },
                ),
                value = labels.of(state.summary) ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.armeasure_surface),
                value = state.surface?.let { stringResource(surfaceText(it)) } ?: missing,
                size = ReadingCardSize.Small,
                numeric = state.surface == null,
            )
        }
        NoteBar(text = stringResource(R.string.armeasure_note_caution), label = stringResource(R.string.ui_note_caution))
        NoteBar(text = stringResource(R.string.armeasure_note_usage), label = stringResource(R.string.ui_note_usage))
    }
}

@Composable
private fun MeasurePanel(
    state: ArMeasureUiState,
    labels: ValueLabels,
    onSelectMode: (Int) -> Unit,
    onClear: () -> Unit,
    camera: @Composable BoxScope.() -> Unit,
) {
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val headline = labels.of(state.headline)
    val guide = guideText(state)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(stringResource(chipText(state)))
            SmallPillButton(
                text = stringResource(R.string.armeasure_clear),
                onClick = onClear,
                enabled = state.canEditPoints && state.pointCount > 0,
            )
        }
        CameraViewfinder(
            height = 330.dp,
            label = stringResource(if (state.session == ArSessionStatus.Running) R.string.camera_preview_label else R.string.camera_opening),
            contentDescription = if (headline != null) {
                stringResource(R.string.armeasure_viewfinder_reading, headline, guide)
            } else {
                stringResource(R.string.armeasure_viewfinder_description, guide)
            },
        ) {
            camera()
            if (headline != null) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 36.dp)
                        .clip(ToolboxTheme.shapes.pill)
                        .background(colors.card)
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    NumericText(headline, style = typography.readingCard, color = colors.ink)
                }
            }
        }
        SegmentedToggle(
            labels = listOf(
                stringResource(R.string.armeasure_mode_distance),
                stringResource(R.string.armeasure_mode_height),
                stringResource(R.string.armeasure_mode_area),
            ),
            selectedIndex = state.mode.ordinal,
            onSelect = onSelectMode,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = guide,
            style = typography.bodyStrong,
            color = colors.ink,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** ARCore 还不能用时占主读数区的位置：说明，加上能做的那一步（安装、重新检查）。 */
/**
 * 文字面板换内容时带上画这一份要用的状态，退场的那份照旧画旧的。
 * [key] 只看换成了哪一种面板（ARCore 的哪种状态、权限提示、哪种打不开），权限进度和其它状态变化不触发过渡。
 */
private data class ArMessageTarget(val permission: PermissionUiState, val state: ArMeasureUiState) {
    val key: Any
        get() = when {
            state.availability != ArAvailability.Ready -> state.availability
            !permission.isReady -> "prompt"
            else -> (state.session as? ArSessionStatus.Failed)?.reason ?: "measure"
        }
}

@Composable
private fun AvailabilityPanel(availability: ArAvailability, onInstall: () -> Unit, onRecheck: () -> Unit) {
    when (availability) {
        ArAvailability.Checking -> MessagePanel(
            title = stringResource(R.string.armeasure_checking_title),
            text = stringResource(R.string.armeasure_checking_text),
        )
        ArAvailability.Unsupported -> MessagePanel(
            title = stringResource(R.string.armeasure_unsupported_title),
            text = stringResource(R.string.armeasure_unsupported_text),
        )
        is ArAvailability.NeedsInstall -> MessagePanel(
            title = stringResource(R.string.armeasure_install_title),
            text = stringResource(if (availability.update) R.string.armeasure_update_text else R.string.armeasure_install_text),
            action = stringResource(if (availability.update) R.string.armeasure_update else R.string.armeasure_install),
            onAction = onInstall,
        )
        ArAvailability.Installing -> MessagePanel(
            title = stringResource(R.string.armeasure_installing_title),
            text = stringResource(R.string.armeasure_installing_text),
            action = stringResource(R.string.armeasure_installing_continue),
            onAction = onRecheck,
        )
        ArAvailability.Declined -> MessagePanel(
            title = stringResource(R.string.armeasure_declined_title),
            text = stringResource(R.string.armeasure_declined_text),
            action = stringResource(R.string.armeasure_install),
            onAction = onInstall,
        )
        ArAvailability.Unknown -> MessagePanel(
            title = stringResource(R.string.armeasure_unknown_title),
            text = stringResource(R.string.armeasure_unknown_text),
            action = stringResource(R.string.armeasure_recheck),
            onAction = onRecheck,
        )
        ArAvailability.Ready -> Unit
    }
}

@Composable
private fun MessagePanel(title: String?, text: String, action: String? = null, onAction: () -> Unit = {}) {
    val category = Category.SIZE_ANGLE.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        StatusChip(stringResource(R.string.tool_ar_measure_tag))
        if (title != null) Text(title, style = typography.cardTitle, color = colors.ink)
        Text(text, style = typography.body, color = colors.ink)
        if (action != null) {
            PrimaryActionButton(text = action, onClick = onAction, modifier = Modifier.fillMaxWidth())
        }
    }
}

@StringRes
private fun chipText(state: ArMeasureUiState): Int = when {
    state.session != ArSessionStatus.Running || state.guide == ArGuide.STARTING -> R.string.armeasure_chip_starting
    state.guide in PAUSED_GUIDES -> R.string.armeasure_chip_paused
    state.planesDetected -> R.string.armeasure_chip_ready
    else -> R.string.armeasure_chip_searching
}

private val PAUSED_GUIDES = setOf(ArGuide.LOW_LIGHT, ArGuide.TOO_FAST, ArGuide.FEW_FEATURES, ArGuide.CAMERA_UNAVAILABLE, ArGuide.LOST)

@Composable
private fun guideText(state: ArMeasureUiState): String = when (state.guide) {
    ArGuide.STARTING -> stringResource(R.string.armeasure_guide_starting)
    ArGuide.SEARCHING_PLANES -> stringResource(R.string.armeasure_guide_searching)
    ArGuide.NO_HIT -> stringResource(R.string.armeasure_guide_no_hit)
    ArGuide.AIM_FIRST -> stringResource(R.string.armeasure_guide_aim_first)
    ArGuide.AIM_NEXT -> stringResource(
        when (state.mode) {
            MeasureMode.DISTANCE -> R.string.armeasure_guide_aim_next
            MeasureMode.HEIGHT -> R.string.armeasure_guide_aim_next_height
            MeasureMode.AREA -> R.string.armeasure_guide_aim_next_area
        },
    )
    ArGuide.MAX_POINTS -> stringResource(R.string.armeasure_guide_max_points, ArGuides.MAX_POINTS)
    ArGuide.LOW_LIGHT -> stringResource(R.string.armeasure_guide_low_light)
    ArGuide.TOO_FAST -> stringResource(R.string.armeasure_guide_too_fast)
    ArGuide.FEW_FEATURES -> stringResource(R.string.armeasure_guide_few_features)
    ArGuide.CAMERA_UNAVAILABLE -> stringResource(R.string.armeasure_guide_camera)
    ArGuide.LOST -> stringResource(R.string.armeasure_guide_lost)
}

@StringRes
private fun surfaceText(surface: HitSurface): Int = when (surface) {
    HitSurface.HORIZONTAL -> R.string.armeasure_surface_horizontal
    HitSurface.VERTICAL -> R.string.armeasure_surface_vertical
    HitSurface.DEPTH -> R.string.armeasure_surface_depth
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
        label = "armeasure-panel",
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

@Composable
private fun ArMeasurePreviewFrame(
    state: ArMeasureUiState,
    permission: PermissionUiState = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted),
) {
    ToolboxTheme(reducedMotion = true) {
        ArMeasureScreen(
            state = state,
            permission = permission,
            onPermissionAction = {},
            onInstall = {},
            onRecheck = {},
            onRetry = {},
            onBack = {},
            onSelectMode = {},
            onAdd = {},
            onUndo = {},
            onClear = {},
        )
    }
}

private val previewMeasuring = ArMeasureUiState(
    availability = ArAvailability.Ready,
    session = ArSessionStatus.Running,
    guide = ArGuide.AIM_NEXT,
    tracking = true,
    planesDetected = true,
    pointCount = 2,
    canAdd = true,
    canEditPoints = true,
    headline = MeasureText("1.42", MeasureUnit.M),
    summary = MeasureText("87.3", MeasureUnit.CM),
    surface = HitSurface.HORIZONTAL,
)

@Preview(name = "测量中 · 距离", widthDp = 390, heightDp = 1100)
@Composable
private fun ArMeasuringPreview() = ArMeasurePreviewFrame(previewMeasuring)

@Preview(name = "面积 · 360 dp 大字", widthDp = 360, heightDp = 1300, fontScale = 1.3f)
@Composable
private fun ArAreaPreview() = ArMeasurePreviewFrame(
    previewMeasuring.copy(mode = MeasureMode.AREA, pointCount = 3, headline = MeasureText("1.96", MeasureUnit.M2), summary = MeasureText("5.62", MeasureUnit.M)),
)

@Preview(name = "跟踪暂停 · 太暗", widthDp = 390, heightDp = 1100)
@Composable
private fun ArLowLightPreview() = ArMeasurePreviewFrame(
    previewMeasuring.copy(guide = ArGuide.LOW_LIGHT, tracking = false, canAdd = false, headline = null, surface = null),
)

@Preview(name = "需要安装", widthDp = 390, heightDp = 900)
@Composable
private fun ArNeedsInstallPreview() = ArMeasurePreviewFrame(ArMeasureUiState(availability = ArAvailability.NeedsInstall(update = false)))

@Preview(name = "本机不支持", widthDp = 390, heightDp = 900)
@Composable
private fun ArUnsupportedPreview() = ArMeasurePreviewFrame(ArMeasureUiState(availability = ArAvailability.Unsupported))

@Preview(name = "没有相机权限", widthDp = 390, heightDp = 900)
@Composable
private fun ArNoPermissionPreview() = ArMeasurePreviewFrame(
    ArMeasureUiState(availability = ArAvailability.Ready),
    permission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Denied),
)

@Preview(name = "摄像头被占用", widthDp = 390, heightDp = 900)
@Composable
private fun ArCameraInUsePreview() = ArMeasurePreviewFrame(
    ArMeasureUiState(availability = ArAvailability.Ready, session = ArSessionStatus.Failed(ArSessionFailure.CAMERA_IN_USE)),
)
