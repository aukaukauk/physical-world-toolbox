package dev.toolbox.feature.colorpick

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.Crossfade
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import dev.toolbox.ui.components.LabelLineHeight
import dev.toolbox.ui.components.LabelLineStyle
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ViewfinderOverlay
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 取色入口。签名固定，导航图直接调用。 */
@Composable
fun ColorPickRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel { ColorPickViewModel(PreferencesColorHistoryStore(appContext)) }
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
        onClearHistory = vm::clearHistory,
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
 * 取色页面（无状态）。
 *
 * @param camera 相机会话的状态（打开中 / 已打开 / 打不开）。
 * @param onCopy 按给的写法复制当前颜色：底部按钮和主读数区的 HEX 复制 HEX，RGB、HSL 各复制自己的写法。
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
    onClearHistory: () -> Unit,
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
        val luminanceText = state.luminance?.let(ColorPickMath::percentText)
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
                // 冻结、太暗、过曝不再另起一行：在取景框角上挂一个小标签，主读数区高度不跳。读屏念在取景框的描述里
                val (badge, hint) = when {
                    state.frozen -> R.string.colorpick_badge_frozen to R.string.colorpick_frozen_hint
                    state.exposure == SampleExposure.DARK -> R.string.colorpick_badge_dark to R.string.colorpick_dark
                    state.exposure == SampleExposure.BRIGHT -> R.string.colorpick_badge_bright to R.string.colorpick_bright
                    else -> null to null
                }
                val viewfinderDescription = stringResource(R.string.colorpick_viewfinder_description).let { base ->
                    if (hint != null) stringResource(R.string.colorpick_viewfinder_with_hint, base, stringResource(hint)) else base
                }
                CameraViewfinder(
                    overlay = ViewfinderOverlay.SampleRing { ringColor },
                    contentDescription = viewfinderDescription,
                ) {
                    preview()
                    CornerBadge(badge?.let { stringResource(it) })
                }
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
            }
        }
        val rgb = color?.let(ColorPickMath::rgbParts) ?: List(3) { missing }
        val hsl = state.hsl?.let(ColorPickMath::hslParts) ?: List(3) { missing }
        val rgbCopy = if (color != null) ({ onCopy(ColorFormat.RGB) }) else null
        val hslCopy = if (color != null) ({ onCopy(ColorFormat.HSL) }) else null
        val rgbAction = stringResource(R.string.colorpick_copy_rgb_action)
        val hslAction = stringResource(R.string.colorpick_copy_hsl_action)
        val rgbLetters = stringArrayResource(R.array.colorpick_rgb_channels).toList()
        val hslLetters = stringArrayResource(R.array.colorpick_hsl_channels).toList()
        // RGB、HSL 两张卡结构一样，三个分量横排三列，一一对应；亮度不是颜色的写法，放在下面一根细条里，不可点
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                ChannelCard(
                    label = stringResource(R.string.colorpick_rgb),
                    letters = stringArrayResource(R.array.colorpick_rgb_channels).toList(),
                    values = color?.let(ColorPickMath::rgbParts) ?: List(3) { missing },
                    copied = state.copied == ColorFormat.RGB,
                    onClick = if (color != null) ({ onCopy(ColorFormat.RGB) }) else null,
                    onClickLabel = stringResource(R.string.colorpick_copy_rgb_action),
                    modifier = Modifier.weight(1f),
                )
                ChannelCard(
                    label = stringResource(R.string.colorpick_hsl),
                    letters = stringArrayResource(R.array.colorpick_hsl_channels).toList(),
                    values = state.hsl?.let(ColorPickMath::hslParts) ?: List(3) { missing },
                    copied = state.copied == ColorFormat.HSL,
                    onClick = if (color != null) ({ onCopy(ColorFormat.HSL) }) else null,
                    onClickLabel = stringResource(R.string.colorpick_copy_hsl_action),
                    modifier = Modifier.weight(1f),
                )
            }
            LuminanceStrip(state.luminance, luminanceText ?: missing)
        }
        // 先留一排 4 格；记到第 5 个时长出第二排，卡片高度平滑过渡（「减少动态效果」时直接变）
        ControlCard(
            title = stringResource(R.string.colorpick_history),
            modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange()),
            // 纯文字的「清空」，不画按钮底色；可点区域仍有 48 dp 高。一直放着，没有历史时变淡、不可点
            trailing = {
                val canClear = state.history.isNotEmpty()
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
            HistoryGrid(state.history, onPickHistory)
        }
    }
}

/**
 * 取景框左上角的状态小标签（冻结 / 太暗 / 过曝）：深蓝底白字，和底部主按钮同色。出现和消失淡入淡出；
 * 按状态种类切换，不按读数。
 */
@Composable
private fun BoxScope.CornerBadge(text: String?) {
    Crossfade(
        targetState = text,
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(12.dp),
        animationSpec = ToolboxTheme.motion.stateChange(),
        label = "colorpick-badge",
    ) { t ->
        if (t != null) StatusChip(t, ToolboxTheme.colors.inkFill, ToolboxTheme.colors.onInk)
    }
}

/**
 * RGB / HSL 卡：三列，每列上面一个字母（R G B / H° S% L%），下面一个数，两张卡结构一样、一一对应。
 * 字母已经说明是哪种写法，不再另写「RGB」「HSL」标题；[label] 只给读屏念。点卡复制这种写法，复制后字母那一行显示「已复制」。
 *
 * 三列的数用同一个字号：按这一列放得下三位数（「888」）算，放不下时整张卡一起缩小，
 * 不会一列大一列小，也不会挤到一起。两张卡一样宽，所以两张卡的数也一样大。
 */
@Composable
private fun ChannelCard(
    label: String,
    letters: List<String>,
    values: List<String>,
    copied: Boolean,
    onClick: (() -> Unit)?,
    onClickLabel: String,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val copiedText = stringResource(R.string.colorpick_copied)
    val description = "$label ${values.joinToString(" ")}"
    // 和读数卡一样固定行高：「已复制」是中文字体，不固定时这一行比旁边只有「HSL」的那张卡高几个像素
    val labelStyle = typography.label.copy(lineHeight = LabelLineHeight, lineHeightStyle = LabelLineStyle)
    Column(
        modifier = modifier
            .then(if (onClick != null) Modifier.pressable(onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .clip(ToolboxTheme.shapes.card)
            .background(colors.card)
            .semantics(mergeDescendants = true) { contentDescription = description }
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
                if (copied) {
                    Text(copiedText, style = labelStyle, color = colors.inkSecondary)
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(ColumnGap)) {
                        letters.forEach { Text(it, style = labelStyle, color = colors.inkSecondary, modifier = Modifier.weight(1f)) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(ColumnGap)) {
                    values.forEach { NumericText(it, style = style, color = colors.ink, modifier = Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** 一列最多放三位数：等宽数字下「888」和任何三位数一样宽。 */
private const val WIDEST_VALUE = "888"
private val ColumnGap = 10.dp

/** 相对亮度：一行，左边标签，中间一根条，右边百分数。 */
@Composable
private fun LuminanceStrip(luminance: Double?, text: String, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val label = stringResource(R.string.colorpick_luminance_caption)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.card)
            .semantics(mergeDescendants = true) { contentDescription = "$label $text" }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, style = typography.label, color = colors.inkSecondary)
        LuminanceBar(luminance, Modifier.weight(1f))
        NumericText(text, style = typography.readingRow, color = colors.ink)
    }
}

@Composable
private fun LuminanceBar(luminance: Double?, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    Box(
        modifier
            .height(6.dp)
            .clip(ToolboxTheme.shapes.pill)
            .background(colors.track)
            .clearAndSetSemantics {},
    ) {
        if (luminance != null) {
            Box(
                Modifier
                    .fillMaxWidth(luminance.toFloat().coerceIn(0f, 1f))
                    .height(6.dp)
                    .clip(ToolboxTheme.shapes.pill)
                    .background(colors.inkFill),
            )
        }
    }
}

/**
 * 取色历史：每行 4 格，高 48 dp（可点区域不小于 48 dp）。先留一排 4 个空格，第一次冻结时卡片不会突然长出来；
 * 记到第 5 个才多出第二排（最多 [ColorPickMath.HISTORY_MAX] 个）。记下的颜色从第一格往后填，没填的是浅灰空格。
 * 点有颜色的格子冻结在那个颜色上。
 */
@Composable
private fun HistoryGrid(history: List<Rgb>, onPick: (Int) -> Unit) {
    val empty = ToolboxTheme.colors.track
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
                        .clip(ToolboxTheme.shapes.swatch)
                    if (c != null) {
                        val description = stringResource(R.string.colorpick_history_item, c.hex)
                        Box(
                            slot
                                .background(Color(c.argb))
                                .clickable(role = Role.Button, onClickLabel = description) { onPick(index) }
                                .semantics { contentDescription = description },
                        )
                    } else {
                        Box(slot.background(empty).clearAndSetSemantics {})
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
            state = state,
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
