package dev.toolbox.feature.colorpick

import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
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
import dev.toolbox.core.camera.ColorMath
import dev.toolbox.core.camera.Rgb
import dev.toolbox.core.camera.rememberCameraSession
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CameraViewfinder
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FadingNumber
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.ImmersiveMode
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.LabelLineHeight
import dev.toolbox.ui.components.LabelLineStyle
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ViewfinderBadge
import dev.toolbox.ui.components.ViewfinderOverlay
import dev.toolbox.ui.components.WindowBrightness
import dev.toolbox.ui.components.liveDrawWithCache
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.haptics.HapticKind
import dev.toolbox.ui.haptics.TransitionHaptic
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

/** 取色入口。签名固定，导航图直接调用。 */
@Composable
fun ColorPickRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel { ColorPickViewModel(PreferencesColorHistoryStore(appContext)) }
    // 颜色每秒变好几次：只把 State 传下去，写它、画它的地方自己读
    val state = vm.state.collectAsStateWithLifecycle()
    val screenVm = appViewModel { container ->
        val rawLight = container.hardware.rawLight?.let { container.sources.sensor(it.key) }
        val proximity = container.sources.sensor(DataSourceId.PROXIMITY)
        ScreenColorViewModel(
            light = rawLight?.readings?.map { r -> rawChannels(r.values)?.let { LightSample(r.timestampNanos / 1_000_000, it) } },
            near = proximity?.let { p -> p.readings.map { it.x < p.info.maximumRange } } ?: emptyFlow(),
            store = PreferencesLampCalibrationStore(appContext),
            onMeasured = vm::record,
            clock = SystemClock::elapsedRealtime,
        )
    }
    val screen by screenVm.state.collectAsStateWithLifecycle()
    ScreenColorEffects(screen, screenVm)
    val gate = rememberPermissionGate(AppPermission.CAMERA)
    val session = rememberCameraSession(
        config = CameraConfig(lens = CameraLens.BACK, analysis = AnalysisSize.VGA),
        enabled = gate.state.isReady && !screen.open,
        analyzer = vm.analyzer,
    )
    val camera by session.status.collectAsStateWithLifecycle()
    // 不跟页面生命周期：退后台时相机释放（Idle）也要让 ViewModel 知道，回来时不先显示旧颜色
    LaunchedEffect(session) { session.status.collect { vm.onCamera(it) } }
    val context = LocalContext.current
    val clipLabel = stringResource(R.string.colorpick_clip_label)
    ColorPickScreen(
        state = state,
        permission = gate.state,
        camera = camera,
        onPermissionAction = gate::performNextAction,
        onRetry = session::retry,
        onBack = nav::back,
        onToggleFreeze = vm::toggleFreeze,
        onPickHistory = { index ->
            if (screen.open) state.value.history.getOrNull(index)?.let(screenVm::show) else vm.pickHistory(index)
        },
        onClearHistory = vm::clearHistory,
        onCopy = { format ->
            (if (screen.open) screen.color else state.value.color)?.let { c ->
                val text = ColorPickMath.copyText(c, format)
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(clipLabel, text))
                vm.onCopied(format)
            }
        },
        // 屏幕底下没有能分辨颜色的光线传感器时，只有相机一种测法
        screen = screen.takeIf { screenVm.available },
        screenActions = ScreenColorActions(
            onOpen = screenVm::open,
            onClose = screenVm::close,
            onAgain = screenVm::again,
            onRest = screenVm::rest,
            onMeasureNow = screenVm::measureNow,
            onRecalibrate = screenVm::recalibrate,
        ),
        preview = { CameraPreview(session, Modifier.fillMaxSize()) },
    )
}

/**
 * 贴屏时要的屏幕亮度。不要最亮：最亮那一档系统常常中途往下压，亮度一变颜色就偏；
 * 实测反射光到这个亮度已经足够，再亮结果也不会更准。
 */
private const val LAMP_BRIGHTNESS = 0.7f

/** 用「贴屏」时窗口要配合的：调亮、当灯时隐藏系统栏并保持亮屏、返回先收起灯。 */
@Composable
private fun ScreenColorEffects(state: ScreenColorUiState, vm: ScreenColorViewModel) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state.open) {
        if (state.open) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.run() }
    }
    // 看结果时也不改：调暗再调亮，屏幕就不是量过的那个亮度了，每测一个都要重新量
    // 用户下拉通知栏调了亮度后，有的系统就不再理会应用要的亮度。下拉时先放开，回来再要一次，并重新量
    val focused = LocalWindowInfo.current.isWindowFocused
    WindowBrightness(LAMP_BRIGHTNESS.takeIf { state.open && focused })
    val seenFocus = remember { booleanArrayOf(focused) }
    LaunchedEffect(focused) {
        if (focused && !seenFocus[0]) vm.relight()
        seenFocus[0] = focused
    }
    ImmersiveMode(state.lampOn)
    KeepScreenOn(state.lampOn && !state.unreadable)
    TransitionHaptic(state.shots, "ScreenColor") { from, to -> HapticKind.CONFIRM.takeIf { to > from } }
    BackHandler(enabled = state.lampOn) { vm.rest() }
}

/** 取色的状态里决定版式的部分，变了才重组；颜色本身每秒变好几次，由写它、画它的地方自己读。 */
private data class ColorPickFrame(
    val hasColor: Boolean,
    val frozen: Boolean,
    val exposure: SampleExposure,
    val history: List<Rgb>,
    val copied: ColorFormat?,
)

/**
 * 取色页面（无状态）。两种测法共用一页：相机对准远处的东西，贴屏测贴在屏幕上的东西本身的颜色
 * （测的过程见 [ScreenColorHost]，测完的色卡放在取景框的位置）。
 *
 * @param state 颜色在写它、画它的地方才读，页面本身只看 [ColorPickFrame] 里的那些。
 * @param camera 相机会话的状态（打开中 / 已打开 / 打不开）。
 * @param onCopy 按给的写法复制当前颜色：底部按钮和主读数区的 HEX 复制 HEX，RGB、HSL 各复制自己的写法。
 * @param screen 贴屏的状态；null 表示本机用不了，页面上没有切换。
 * @param preview 取景框里的相机画面；预览图里不传。
 */
@Composable
internal fun ColorPickScreen(
    state: State<ColorPickUiState>,
    permission: PermissionUiState,
    camera: CameraStatus,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onToggleFreeze: () -> Unit,
    onPickHistory: (Int) -> Unit,
    onClearHistory: () -> Unit,
    onCopy: (ColorFormat) -> Unit,
    modifier: Modifier = Modifier,
    screen: ScreenColorUiState? = null,
    screenActions: ScreenColorActions = ScreenColorActions(),
    preview: @Composable BoxScope.() -> Unit = {},
) {
    ScreenColorHost(screen ?: ScreenColorUiState(), screenActions, modifier) { onSwatchPlaced ->
        ColorPickPage(
            state, permission, camera, onPermissionAction, onRetry, onBack, onToggleFreeze, onPickHistory, onClearHistory, onCopy,
            screen, screenActions, onSwatchPlaced, preview,
        )
    }
}

@Composable
private fun ColorPickPage(
    state: State<ColorPickUiState>,
    permission: PermissionUiState,
    camera: CameraStatus,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onToggleFreeze: () -> Unit,
    onPickHistory: (Int) -> Unit,
    onClearHistory: () -> Unit,
    onCopy: (ColorFormat) -> Unit,
    screen: ScreenColorUiState?,
    screenActions: ScreenColorActions,
    onSwatchPlaced: (Rect) -> Unit,
    preview: @Composable BoxScope.() -> Unit,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    // 贴屏测出过颜色才换成色卡；还在测第一个时下面仍是相机这一套，反正被整屏的光盖着
    val byScreen = screen?.hasResult == true
    val screenColor = if (byScreen) screen.color else null
    // 相机每次发布都带着新的亮度，颜色不一定变了
    val cameraColor = remember(state) { derivedStateOf { state.value.color } }
    val color = remember(byScreen, screenColor, cameraColor) { { if (byScreen) screenColor else cameraColor.value } }
    val rgb = remember(color) { derivedStateOf { color()?.let(ColorPickMath::rgbParts) } }
    val hsl = remember(color) { derivedStateOf { color()?.let { ColorPickMath.hslParts(ColorMath.rgbToHsl(it)) } } }
    val frame by rememberStructure(state, color) {
        val s = state.value
        ColorPickFrame(hasColor = color() != null, frozen = s.frozen, exposure = s.exposure, history = s.history, copied = s.copied)
    }
    val cameraReady = permission.isReady && camera !is CameraStatus.Failed
    ToolScaffold(
        title = stringResource(R.string.tool_color_picker),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.colorpick_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = frame.frozen,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(
                            when {
                                byScreen -> R.string.screencolor_again
                                frame.frozen -> R.string.colorpick_frozen
                                else -> R.string.colorpick_freeze
                            },
                        ),
                        onClick = if (byScreen) screenActions.onAgain else onToggleFreeze,
                        modifier = Modifier.fillMaxWidth(),
                        active = frame.frozen && !byScreen,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = byScreen || frame.frozen || (cameraReady && frame.hasColor),
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (frame.copied == ColorFormat.HEX) R.string.colorpick_copied else R.string.colorpick_copy),
                        onClick = { onCopy(ColorFormat.HEX) },
                        enabled = frame.hasColor,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.colorpick_info_title),
                closeContentDescription = stringResource(R.string.colorpick_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(if (byScreen) R.string.screencolor_info_what else R.string.colorpick_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(if (byScreen) R.string.screencolor_info_range else R.string.colorpick_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(if (byScreen) R.string.screencolor_info_error else R.string.colorpick_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(if (byScreen) R.string.screencolor_info_failure else R.string.colorpick_info_failure)),
                ),
            )
        },
    ) {
        PanelSwap(target = byScreen, key = { it }) { screenPanel ->
            if (screenPanel) {
                // 切回相机、正在淡出时 color 已经是相机的了，这里自己拿
                InstrumentPanel(containerColor = category.container) {
                    screen?.color?.let { SwatchCard(it, onClick = { onCopy(ColorFormat.HEX) }, onSwatchPlaced = onSwatchPlaced) }
                }
            } else {
                CameraPanelGate(
                    permission = permission,
                    rationale = stringResource(R.string.colorpick_rationale),
                    onPermissionAction = onPermissionAction,
                    status = camera,
                    onRetry = onRetry,
                    containerColor = category.container,
                ) {
                    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // 取到第一个颜色时，取样圈和色块从取景框的底色淡到它；之后每次直接换。画的时候才读
                        val lastSwatch = remember { LastSwatch() }
                        val presence = rememberPresence(frame.hasColor)
                        val sampleColor = {
                            color()?.let { lastSwatch.value = Color(it.argb) }
                            if (lastSwatch.value.isSpecified) lerp(colors.viewfinder, lastSwatch.value, presence.value) else colors.viewfinder
                        }
                        // 冻结、太暗、过曝不再另起一行：在取景框角上挂一个小标签，主读数区高度不跳。读屏念在取景框的描述里
                        val (badge, hint) = when {
                            frame.frozen -> R.string.colorpick_badge_frozen to R.string.colorpick_frozen_hint
                            frame.exposure == SampleExposure.DARK -> R.string.colorpick_badge_dark to R.string.colorpick_dark
                            frame.exposure == SampleExposure.BRIGHT -> R.string.colorpick_badge_bright to R.string.colorpick_bright
                            else -> null to null
                        }
                        val viewfinderDescription = stringResource(R.string.colorpick_viewfinder_description).let { base ->
                            if (hint != null) stringResource(R.string.colorpick_viewfinder_with_hint, base, stringResource(hint)) else base
                        }
                        CameraViewfinder(
                            overlay = ViewfinderOverlay.SampleRing(sampleColor),
                            contentDescription = viewfinderDescription,
                            outside = category.container,
                        ) {
                            preview()
                            ViewfinderBadge(badge?.let { stringResource(it) })
                        }
                        // 有颜色时点色块和 HEX 读数这一行也复制 HEX（反馈在底部「复制 HEX」按钮上）；还没取到时只是一句提示，不可点
                        val copyHexLabel = stringResource(R.string.colorpick_copy_hex_action)
                        Row(
                            modifier = Modifier
                                .then(if (frame.hasColor) Modifier.pressable(onClickLabel = copyHexLabel) { onCopy(ColorFormat.HEX) } else Modifier)
                                .spoken(clear = false) {
                                    val hex = color()?.hex
                                    val name = state.value.nameIndex?.let { resources.getStringArray(R.array.colorpick_names).getOrNull(it) }
                                    if (hex != null && name != null) {
                                        resources.getString(R.string.colorpick_reading_description, hex, name)
                                    } else {
                                        resources.getString(R.string.colorpick_waiting)
                                    }
                                },
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val swatchShape = ToolboxTheme.shapes.row
                            Box(
                                Modifier
                                    .size(56.dp)
                                    .liveDrawWithCache {
                                        val outline = swatchShape.createOutline(size, layoutDirection, this)
                                        onDrawBehind { drawOutline(outline, sampleColor()) }
                                    },
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                FadingNumber(
                                    value = { color()?.hex },
                                    style = typography.readingHex.copy(fontSize = 40.sp, lineHeight = 40.sp),
                                    color = colors.ink,
                                )
                                ColorNameLine(cameraColor)
                            }
                        }
                    }
                }
            }
        }
        // 最顶上留给取景框和色卡，切换放在它们下面
        if (screen != null) {
            SegmentedToggle(
                labels = listOf(stringResource(R.string.screencolor_mode_camera), stringResource(R.string.screencolor_mode_screen)),
                selectedIndex = if (screen.open) 1 else 0,
                onSelect = { index ->
                    if (index == 0) screenActions.onClose() else if (!screen.open) screenActions.onOpen()
                },
            )
        }
        // RGB、HSL 两张卡结构一样，三个分量横排三列，一一对应；亮度不是颜色的写法，放在下面一根细条里，不可点
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                ChannelCard(
                    label = stringResource(R.string.colorpick_rgb),
                    letters = stringArrayResource(R.array.colorpick_rgb_channels).toList(),
                    parts = rgb,
                    copied = frame.copied == ColorFormat.RGB,
                    onClick = if (frame.hasColor) ({ onCopy(ColorFormat.RGB) }) else null,
                    onClickLabel = stringResource(R.string.colorpick_copy_rgb_action),
                    modifier = Modifier.weight(1f),
                )
                ChannelCard(
                    label = stringResource(R.string.colorpick_hsl),
                    letters = stringArrayResource(R.array.colorpick_hsl_channels).toList(),
                    parts = hsl,
                    copied = frame.copied == ColorFormat.HSL,
                    onClick = if (frame.hasColor) ({ onCopy(ColorFormat.HSL) }) else null,
                    onClickLabel = stringResource(R.string.colorpick_copy_hsl_action),
                    modifier = Modifier.weight(1f),
                )
            }
            LuminanceStrip({ color()?.let(ColorMath::relativeLuminance) })
        }
        FollowedBy(
            value = Unit.takeIf { byScreen },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                // 先留一排 4 格；记到第 5 个时长出第二排，卡片高度平滑过渡（「减少动态效果」时直接变）
                ControlCard(
                    title = stringResource(R.string.colorpick_history),
                    modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange()),
                    // 纯文字的「清空」，不画按钮底色；可点区域仍有 48 dp 高。一直放着，没有历史时变淡、不可点
                    trailing = {
                        val canClear = frame.history.isNotEmpty()
                        Box(
                            Modifier
                                .heightIn(min = ToolboxDimens.MinTouchTarget)
                                .pressable(enabled = canClear, onClickLabel = stringResource(R.string.colorpick_history_clear_action), onClick = onClearHistory)
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.colorpick_history_clear),
                                style = typography.pillButton,
                                color = if (canClear) colors.ink else colors.inkSecondary.copy(alpha = DISABLED_ALPHA),
                            )
                        }
                    },
                ) {
                    HistoryGrid(frame.history, onPickHistory)
                }
            },
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                // 切回相机、正在收起时不算
                SmallPillButton(
                    text = stringResource(R.string.screencolor_recalibrate),
                    onClick = { if (byScreen) screenActions.onRecalibrate() },
                )
            }
        }
    }
}

/** 最后一次取到的颜色：颜色没了、淡出的时候画的还是它。不是状态，画的时候顺手记。 */
private class LastSwatch(var value: Color = Color.Unspecified)

/** HEX 下面那一行：最接近的色名。颜色马上就来，久了还没有才说在等；色名一秒变好几次，直接换。 */
@Composable
private fun ColorNameLine(color: State<Rgb?>) {
    val names = stringArrayResource(R.array.colorpick_names)
    val index by rememberStructure(color) { color.value?.let(ColorNames::nearestIndex) }
    val name = index?.let { names.getOrNull(it) }
    val longWait = rememberLongWait(name == null)
    val line = rememberValueSwap(
        (name != null) to longWait,
        when {
            name != null -> stringResource(R.string.colorpick_name, name)
            longWait -> stringResource(R.string.colorpick_waiting)
            else -> ""
        },
    )
    Text(
        text = line.shown,
        style = ToolboxTheme.typography.sectionLabel,
        color = Category.LIGHT_COLOR.color.onContainerSecondary,
        modifier = Modifier.graphicsLayer { alpha = line.alpha() },
    )
}

/**
 * RGB / HSL 卡：三列，每列上面一个字母（R G B / H° S% L%），下面一个数，两张卡结构一样、一一对应。
 * 字母已经说明是哪种写法，不再另写「RGB」「HSL」标题；[label] 只给读屏念。点卡复制这种写法，复制后字母那一行显示「已复制」。
 *
 * 三列的数用同一个字号：按这一列放得下三位数（「888」）算，放不下时整张卡一起缩小，
 * 不会一列大一列小，也不会挤到一起。两张卡一样宽，所以两张卡的数也一样大。
 *
 * @param parts 三个分量的文字，还没有颜色时是 null；写数字的地方自己读。
 */
@Composable
private fun ChannelCard(
    label: String,
    letters: List<String>,
    parts: State<List<String>?>,
    copied: Boolean,
    onClick: (() -> Unit)?,
    onClickLabel: String,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val copiedText = stringResource(R.string.colorpick_copied)
    val missing = stringResource(R.string.value_missing)
    // 和读数卡一样固定行高：「已复制」是中文字体，不固定时这一行比旁边只有「HSL」的那张卡高几个像素
    val labelStyle = typography.label.copy(lineHeight = LabelLineHeight, lineHeightStyle = LabelLineStyle)
    Column(
        modifier = modifier
            .then(if (onClick != null) Modifier.pressable(onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .background(colors.card, ToolboxTheme.shapes.card)
            .spoken(clear = false) { "$label ${(parts.value ?: List(COMPONENTS) { missing }).joinToString(" ")}" }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val measurer = rememberTextMeasurer()
            val base = typography.readingRow
            val density = LocalDensity.current
            val widest = remember(base, density) { measurer.measure(WIDEST_VALUE, base).size.width }
            val column = with(density) { ((maxWidth - ColumnGap * 2) / 3).toPx() }
            val scale = if (widest > 0) (column / widest).coerceAtMost(1f) else 1f
            val style = if (scale < 1f) {
                base.copy(fontSize = base.fontSize * scale, lineHeight = if (base.lineHeight.isSp) base.lineHeight * scale else base.lineHeight)
            } else {
                base
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // 复制后字母那一行换成「已复制」两秒，卡片高度不变
                val header = rememberValueSwap(copied, copied)
                if (header.shown) {
                    Text(copiedText, style = labelStyle, color = colors.inkSecondary, modifier = Modifier.graphicsLayer { alpha = header.alpha() })
                } else {
                    Row(
                        modifier = Modifier.graphicsLayer { alpha = header.alpha() },
                        horizontalArrangement = Arrangement.spacedBy(ColumnGap),
                    ) {
                        letters.forEach { Text(it, style = labelStyle, color = colors.inkSecondary, modifier = Modifier.weight(1f)) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(ColumnGap)) {
                    repeat(COMPONENTS) { i ->
                        FadingNumber({ parts.value?.get(i) }, style = style, color = colors.ink, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** 一种写法有几个分量，也就是几列。 */
private const val COMPONENTS = 3

/** 一列最多放三位数：等宽数字下「888」和任何三位数一样宽。 */
private const val WIDEST_VALUE = "888"
private val ColumnGap = 10.dp

/** 相对亮度：一行，左边标签，中间一根条，右边百分数。[luminance] 由画条、写数的地方自己读，还没有颜色时给 null。 */
@Composable
private fun LuminanceStrip(luminance: () -> Double?, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val label = stringResource(R.string.colorpick_luminance_caption)
    val missing = stringResource(R.string.value_missing)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.card, ToolboxTheme.shapes.card)
            .spoken(clear = false) { "$label ${luminance()?.let(ColorPickMath::percentText) ?: missing}" }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, style = typography.label, color = colors.inkSecondary)
        LuminanceBar(luminance, Modifier.weight(1f))
        // 先占好两位数的宽度，读数来了中间那根条不变短
        Box(contentAlignment = Alignment.CenterEnd) {
            NumericText(WIDEST_PERCENT, Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics {}, typography.readingRow)
            FadingNumber({ luminance()?.let(ColorPickMath::percentText) }, style = typography.readingRow, color = colors.ink)
        }
    }
}

private const val WIDEST_PERCENT = "88%"

/** 条的长短在画的时候才算：颜色一直在变，不用跟着重新布局。 */
@Composable
private fun LuminanceBar(luminance: () -> Double?, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val pill = ToolboxTheme.shapes.pill
    val present by rememberStructure(luminance) { luminance() != null }
    val presence = rememberPresence(present)
    // 最后一次的亮度占整根条的几分之几：颜色没了、淡出的时候画的还是它
    val last = remember { FloatArray(1) }
    Box(
        modifier
            .height(6.dp)
            .liveDrawWithCache {
                val inside = Path().apply { addOutline(pill.createOutline(size, layoutDirection, this@liveDrawWithCache)) }
                val bar = SmoothRoundRectPath()
                onDrawBehind {
                    luminance()?.let { last[0] = it.toFloat().coerceIn(0f, 1f) }
                    val width = (size.width * last[0]).roundToInt()
                    // 很暗时条比圆头还窄，会伸到圆头外面，和底下的槽一起按槽的形状裁
                    clipPath(inside) {
                        drawRect(colors.track)
                        if (width > 0) {
                            drawPath(bar.update(pill, Size(width.toFloat(), size.height), layoutDirection, this), colors.inkFill, alpha = presence.value)
                        }
                    }
                }
            }
            .clearAndSetSemantics {},
    )
}

/**
 * 取色历史：每行 4 格，高 48 dp（可点区域不小于 48 dp）。先留一排 4 个空格，第一次冻结时卡片不会突然长出来；
 * 记到第 5 个才多出第二排（最多 [ColorPickMath.HISTORY_MAX] 个）。记下的颜色从第一格往后填，没填的是浅灰空格。
 * 点有颜色的格子冻结在那个颜色上。
 */
@Composable
private fun HistoryGrid(history: List<Rgb>, onPick: (Int) -> Unit) {
    val empty = ToolboxTheme.colors.track
    val shape = ToolboxTheme.shapes.swatch
    val rows = maxOf(1, (history.size + HISTORY_COLUMNS - 1) / HISTORY_COLUMNS)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(rows) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(HISTORY_COLUMNS) { col ->
                    val index = row * HISTORY_COLUMNS + col
                    val c = history.getOrNull(index)
                    val slot = Modifier
                        .weight(1f)
                        .height(48.dp)
                    if (c != null) {
                        val description = stringResource(R.string.colorpick_history_item, c.hex)
                        Box(
                            slot
                                .background(Color(c.argb), shape)
                                .clickable(role = Role.Button, onClickLabel = description) { onPick(index) }
                                .semantics { contentDescription = description },
                        )
                    } else {
                        Box(slot.background(empty, shape).clearAndSetSemantics {})
                    }
                }
            }
        }
    }
}

private const val HISTORY_COLUMNS = 4

/** 「清空」不可点时的文字透明度。 */
private const val DISABLED_ALPHA = 0.45f

// ── 预览 ──

private val previewInfo = CameraDeviceInfo(cameraId = "0", lens = CameraLens.BACK, hasFlash = true)
private val grantedCamera = PermissionUiState(AppPermission.CAMERA, PermissionStatus.Granted)

@Composable
private fun ColorPickPreviewFrame(
    state: ColorPickUiState,
    permission: PermissionUiState = grantedCamera,
    camera: CameraStatus = CameraStatus.Open(previewInfo),
) {
    ToolboxTheme(reducedMotion = true) {
        ColorPickScreen(
            state = rememberUpdatedState(state),
            permission = permission,
            camera = camera,
            onPermissionAction = {},
            onRetry = {},
            onBack = {},
            onToggleFreeze = {},
            onPickHistory = {},
            onClearHistory = {},
            onCopy = {},
        )
    }
}

private val previewHistory = listOf(Rgb(0x5E, 0x8D, 0xB5), Rgb(0xC9, 0xA4, 0x6B), Rgb(0x3F, 0x6B, 0x4E), Rgb(0xD9, 0xD4, 0xC7), Rgb(0x8A, 0x4B, 0x3C))

@Preview(name = "取色中", widthDp = 390, heightDp = 844)
@Composable
private fun ColorPickLivePreview() = ColorPickPreviewFrame(ColorPickUiState(color = Rgb(0x5E, 0x8D, 0xB5), luma = 132.0))

@Preview(name = "已冻结 · 有历史 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ColorPickFrozenPreview() = ColorPickPreviewFrame(
    ColorPickUiState(color = Rgb(0xC9, 0xA4, 0x6B), luma = 170.0, frozen = true, history = previewHistory, copied = ColorFormat.RGB),
)

@Preview(name = "太暗", widthDp = 390, heightDp = 844)
@Composable
private fun ColorPickDarkPreview() = ColorPickPreviewFrame(ColorPickUiState(color = Rgb(18, 16, 20), luma = 17.0))

@Preview(name = "没有相机权限", widthDp = 390, heightDp = 844)
@Composable
private fun ColorPickNoPermissionPreview() = ColorPickPreviewFrame(
    ColorPickUiState(),
    permission = PermissionUiState(AppPermission.CAMERA, PermissionStatus.NotRequested),
    camera = CameraStatus.Idle,
)

@Preview(name = "相机打不开", widthDp = 390, heightDp = 844)
@Composable
private fun ColorPickCameraFailedPreview() = ColorPickPreviewFrame(ColorPickUiState(), camera = CameraStatus.Failed(CameraFailure.IN_USE))

@Preview(name = "能贴屏的手机 · 相机", widthDp = 390, heightDp = 844)
@Composable
private fun ColorPickWithScreenPreview() = ScreenFrame(ScreenColorUiState())

@Preview(name = "贴屏 · 等东西贴上来", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorReadyPreview() = ScreenFrame(ScreenColorUiState(open = true, step = LampStep.READY))

@Preview(name = "贴屏 · 暗一圈", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorSpotPreview() = ScreenFrame(ScreenColorUiState(open = true, step = LampStep.FLASH, lamp = Lamp.BLACK))

@Preview(name = "贴屏 · 颜色涌出", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorPourPreview() = ScreenFrame(screenResult.copy(step = LampStep.SHOW), pour = 0.5f, fold = 0f)

@Preview(name = "贴屏 · 铺满", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorFullPreview() = ScreenFrame(screenResult.copy(step = LampStep.SHOW), pour = 1f, fold = 0f)

@Preview(name = "贴屏 · 核对亮度", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorCheckPreview() = ScreenFrame(screenResult.copy(step = LampStep.CHECK), pour = 1f, fold = 0f, peek = 1f)

@Preview(name = "贴屏 · 作废的颜色擦掉一半", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorWipePreview() =
    ScreenFrame(screenResult.copy(step = LampStep.CHECK, shifted = true), pour = 1f, fold = 0f, peek = 1.4f)

@Preview(name = "贴屏 · 亮度变了", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorShiftedPreview() = ScreenFrame(ScreenColorUiState(open = true, step = LampStep.READY, shifted = true))

@Preview(name = "贴屏 · 收起一半", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorFoldPreview() = ScreenFrame(screenResult, pour = 1f, fold = 0.5f)

@Preview(name = "贴屏 · 结果", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorResultPreview() = ScreenFrame(screenResult)

@Preview(name = "贴屏 · 结果 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ScreenColorResultNarrowPreview() = ScreenFrame(screenResult)

@Preview(name = "贴屏 · 第一次用", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorFirstPreview() = ScreenFrame(ScreenColorUiState(open = true, calibrated = false))

@Preview(name = "贴屏 · 校准白纸 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun ScreenColorPaperPreview() = ScreenFrame(ScreenColorUiState(open = true, step = LampStep.WAIT_PAPER, calibrated = false))

@Preview(name = "贴屏 · 屏幕太暗", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorDimPreview() = ScreenFrame(ScreenColorUiState(open = true, step = LampStep.CLEAR, dim = true))

@Preview(name = "贴屏 · 没贴紧", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorLoosePreview() = ScreenFrame(ScreenColorUiState(open = true, step = LampStep.READY, loose = true))

@Preview(name = "贴屏 · 上沿盖着东西", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorClearPreview() = ScreenFrame(ScreenColorUiState(open = true, step = LampStep.CLEAR))

@Preview(name = "贴屏 · 没有读数", widthDp = 390, heightDp = 844)
@Composable
private fun ScreenColorUnreadablePreview() = ScreenFrame(ScreenColorUiState(open = true, unreadable = true))

private val screenResult = ScreenColorUiState(open = true, step = LampStep.REST, color = Rgb(0x57, 0x1E, 0x52), shots = 1)

/** 贴屏的各种样子。[pour]、[fold] 停在动画的某一刻。 */
@Composable
private fun ScreenFrame(screen: ScreenColorUiState, pour: Float = 0f, fold: Float = 1f, peek: Float = 0f) {
    val state = ColorPickUiState(color = Rgb(0x5E, 0x8D, 0xB5), luma = 132.0, history = listOfNotNull(screen.color) + previewHistory.take(3))
    ToolboxTheme(reducedMotion = true) {
        ScreenColorLayers(screen, ScreenColorActions(), { pour }, { fold }, { peek }) { onSwatchPlaced ->
            ColorPickPage(
                rememberUpdatedState(state), grantedCamera, CameraStatus.Open(previewInfo), {}, {}, {}, {}, {}, {}, {},
                screen, ScreenColorActions(), onSwatchPlaced, {},
            )
        }
    }
}
