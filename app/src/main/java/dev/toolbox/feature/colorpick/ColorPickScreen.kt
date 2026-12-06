package dev.toolbox.feature.colorpick

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import dev.toolbox.core.camera.Rgb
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
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ViewfinderOverlay
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 色彩侦测入口。签名固定，导航图直接调用。 */
@Composable
fun ColorPickRoute(nav: AppNavigator) {
    val vm = appViewModel { ColorPickViewModel() }
    val state by vm.state.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.CAMERA)
    val session = rememberCameraSession(
        config = CameraConfig(lens = CameraLens.BACK, analysis = AnalysisSize.VGA),
        enabled = gate.state.isReady,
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
        onPickHistory = vm::pickHistory,
        onCopy = { format ->
            state.color?.let { c ->
                val text = ColorPickMath.copyText(c, format)
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(clipLabel, text))
                vm.onCopied(format)
            }
        },
        preview = { CameraPreview(session, Modifier.fillMaxSize()) },
    )
}

/**
 * 色彩侦测页面（无状态）。
 *
 * @param camera 相机会话的状态（打开中 / 已打开 / 打不开）。
 * @param onCopy 按给的写法复制当前颜色：底部按钮和主读数区的 HEX 复制 HEX，RGB、HSL 两格各复制自己的写法。
 * @param preview 取景框里的相机画面；预览图里不传。
 */
@Composable
fun ColorPickScreen(
    state: ColorPickUiState,
    permission: PermissionUiState,
    camera: CameraStatus,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onToggleFreeze: () -> Unit,
    onPickHistory: (Int) -> Unit,
    onCopy: (ColorFormat) -> Unit,
    modifier: Modifier = Modifier,
    preview: @Composable BoxScope.() -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val names = stringArrayResource(R.array.colorpick_names)
    val color = state.color
    val swatch = color?.let { Color(it.argb) }
    val cameraReady = permission.isReady && camera !is CameraStatus.Failed
    ToolScaffold(
        title = stringResource(R.string.tool_color_picker),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.colorpick_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.frozen) R.string.colorpick_frozen else R.string.colorpick_freeze),
                        onClick = onToggleFreeze,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.frozen,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.frozen || (cameraReady && color != null),
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (state.copied == ColorFormat.HEX) R.string.colorpick_copied else R.string.colorpick_copy),
                        onClick = { onCopy(ColorFormat.HEX) },
                        enabled = color != null,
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
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.colorpick_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.colorpick_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.colorpick_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.colorpick_info_failure)),
                ),
            )
        },
    ) {
        CameraPanelGate(
            permission = permission,
            rationale = stringResource(R.string.colorpick_rationale),
            onPermissionAction = onPermissionAction,
            status = camera,
            onRetry = onRetry,
            containerColor = category.container,
        ) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val ringColor = swatch ?: colors.viewfinder
                CameraViewfinder(
                    label = stringResource(viewfinderLabel(camera)),
                    overlay = ViewfinderOverlay.SampleRing { ringColor },
                    contentDescription = stringResource(R.string.colorpick_viewfinder_description),
                    content = preview,
                )
                val name = state.nameIndex?.let { names.getOrNull(it) }
                val description = if (color != null && name != null) {
                    stringResource(R.string.colorpick_reading_description, color.hex, name)
                } else {
                    stringResource(R.string.colorpick_waiting)
                }
                // 有颜色时点色块和 HEX 读数这一行也复制 HEX（反馈在底部「复制 HEX」按钮上）；还没取到时只是一句提示，不可点
                val copyHexLabel = stringResource(R.string.colorpick_copy_hex_action)
                Row(
                    modifier = Modifier
                        .then(if (color != null) Modifier.pressable(onClickLabel = copyHexLabel) { onCopy(ColorFormat.HEX) } else Modifier)
                        .semantics(mergeDescendants = true) { contentDescription = description },
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(56.dp)
                            .clip(ToolboxTheme.shapes.row)
                            .background(swatch ?: colors.viewfinder),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        NumericText(
                            text = color?.hex ?: missing,
                            style = typography.readingHex.copy(fontSize = 40.sp, lineHeight = 40.sp),
                            color = colors.ink,
                        )
                        Text(
                            text = if (name != null) stringResource(R.string.colorpick_name, name) else stringResource(R.string.colorpick_waiting),
                            style = typography.sectionLabel,
                            color = category.onContainerSecondary,
                        )
                    }
                }
                val hint = when {
                    state.frozen -> R.string.colorpick_frozen_hint
                    state.exposure == SampleExposure.DARK -> R.string.colorpick_dark
                    state.exposure == SampleExposure.BRIGHT -> R.string.colorpick_bright
                    else -> null
                }
                if (hint != null) Text(stringResource(hint), style = typography.bodyStrong, color = colors.ink)
            }
        }
        val hsl = state.hsl
        val copied = stringResource(R.string.colorpick_copied)
        // 这一排只放 RGB、HSL 两格：三格一排时大字下 RGB 的三个数到了最小字号也放不下。
        // 点这两格复制各自的写法；复制后那一格的说明行显示「已复制」两秒。亮度不是颜色的写法，单独一张放在下面，不可点
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
            ReadingCardRow {
                ReadingCard(
                    label = stringResource(R.string.colorpick_rgb),
                    value = color?.let(ColorPickMath::rgbText) ?: missing,
                    size = ReadingCardSize.Compact,
                    caption = copied.takeIf { state.copied == ColorFormat.RGB },
                    onClick = if (color != null) ({ onCopy(ColorFormat.RGB) }) else null,
                    onClickLabel = stringResource(R.string.colorpick_copy_rgb_action),
                )
                ReadingCard(
                    label = stringResource(R.string.colorpick_hsl),
                    value = hsl?.let(ColorPickMath::hueSaturationText) ?: missing,
                    size = ReadingCardSize.Compact,
                    caption = if (state.copied == ColorFormat.HSL) {
                        copied
                    } else {
                        hsl?.let { stringResource(R.string.colorpick_hsl_lightness, ColorPickMath.percentText(it.l)) }
                    },
                    onClick = if (color != null) ({ onCopy(ColorFormat.HSL) }) else null,
                    onClickLabel = stringResource(R.string.colorpick_copy_hsl_action),
                )
            }
            ReadingCard(
                label = stringResource(R.string.colorpick_luminance),
                value = state.luminance?.let(ColorPickMath::percentText) ?: missing,
                modifier = Modifier.fillMaxWidth(),
                size = ReadingCardSize.Compact,
                caption = stringResource(R.string.colorpick_luminance_caption),
            )
        }
        // 记下一个颜色、多出一行时卡片高度平滑过渡（「减少动态效果」时直接变）
        ControlCard(
            title = stringResource(R.string.colorpick_history),
            modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange()),
        ) {
            if (state.history.isEmpty()) {
                Text(stringResource(R.string.colorpick_history_empty), style = typography.note, color = colors.inkSecondary)
            } else {
                HistoryGrid(state.history, onPickHistory)
            }
        }
    }
}

/** 取色历史：每行 4 个色块，高 48 dp（可点区域不小于 48 dp）；点一下冻结在那个颜色上。 */
@Composable
private fun HistoryGrid(history: List<Rgb>, onPick: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        history.chunked(HISTORY_COLUMNS).forEachIndexed { row, items ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items.forEachIndexed { col, c ->
                    val index = row * HISTORY_COLUMNS + col
                    val description = stringResource(R.string.colorpick_history_item, c.hex)
                    Box(
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(ToolboxTheme.shapes.swatch)
                            .background(Color(c.argb))
                            .clickable(role = Role.Button, onClickLabel = description) { onPick(index) }
                            .semantics { contentDescription = description },
                    )
                }
                repeat(HISTORY_COLUMNS - items.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private const val HISTORY_COLUMNS = 4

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
            state = state,
            permission = permission,
            camera = camera,
            onPermissionAction = {},
            onRetry = {},
            onBack = {},
            onToggleFreeze = {},
            onPickHistory = {},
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
