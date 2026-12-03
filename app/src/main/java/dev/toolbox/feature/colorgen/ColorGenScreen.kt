package dev.toolbox.feature.colorgen

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.Rgb
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.SwatchPicker
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.delay

/** 颜色发生器入口。签名固定，导航图直接调用。 */
@Composable
fun ColorGenRoute(nav: AppNavigator) {
    val vm = appViewModel { ColorGenViewModel() }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val seed = remember(context) { ColorGenMath.seedBrightness(systemBrightness(context)) }
    val clipLabel = stringResource(R.string.colorgen_clip_label)

    WindowBrightness(percent = state.brightness)
    ImmersiveMode(enabled = state.fullscreen)

    ColorGenScreen(
        state = state,
        onBack = nav::back,
        onSelectPreset = vm::selectPreset,
        onHexInput = vm::setColor,
        onSelectChannel = vm::selectChannel,
        onStepChannel = vm::stepChannel,
        onStepBrightness = { up -> vm.stepBrightness(up, seed) },
        onFullscreen = vm::setFullscreen,
        onCopy = {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(clipLabel, state.color.hex))
            vm.onCopied()
        },
    )
}

/** 系统亮度设置（0..1）；读不到时为 null。只用来给亮度步进器定起点，不改系统设置。 */
private fun systemBrightness(context: Context): Float? =
    runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrNull()

/**
 * 把本窗口的亮度设成 [percent]；为 null 时不动。离开页面（返回、被销毁）时恢复进入前的值。
 * 只改本窗口的属性，不改系统亮度设置，app 退到后台后系统亮度不受影响。
 */
@Composable
private fun WindowBrightness(percent: Int?) {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity, percent) {
        if (percent == null) return@DisposableEffect onDispose { }
        val window = activity.window
        val previous = window.attributes.screenBrightness
        window.attributes = window.attributes.apply { screenBrightness = percent / 100f }
        onDispose { window.attributes = window.attributes.apply { screenBrightness = previous } }
    }
}

/** 全屏纯色时隐藏状态栏和导航栏、保持亮屏；退出全屏或离开页面时恢复。 */
@Composable
private fun ImmersiveMode(enabled: Boolean) {
    val activity = LocalContext.current.findActivity() ?: return
    val view = LocalView.current
    DisposableEffect(activity, view, enabled) {
        if (!enabled) return@DisposableEffect onDispose { }
        val controller = WindowCompat.getInsetsController(activity.window, view)
        val previousBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = previousBehavior
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** 颜色发生器页面（无状态）。 */
@Composable
fun ColorGenScreen(
    state: ColorGenUiState,
    onBack: () -> Unit,
    onSelectPreset: (Int) -> Unit,
    onHexInput: (Rgb) -> Unit,
    onSelectChannel: (Channel) -> Unit,
    onStepChannel: (Int) -> Unit,
    onStepBrightness: (up: Boolean) -> Unit,
    onFullscreen: (Boolean) -> Unit,
    onCopy: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val swatch = Color(state.color.argb)
    ToolScaffold(
        title = stringResource(R.string.tool_color_generator),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.colorgen_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(R.string.colorgen_fullscreen),
                        onClick = { onFullscreen(true) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (state.copied) R.string.colorgen_copied else R.string.colorgen_copy),
                        onClick = onCopy,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.colorgen_info_title),
                closeContentDescription = stringResource(R.string.colorgen_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.colorgen_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.colorgen_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.colorgen_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.colorgen_info_failure)),
                ),
            )
            FullscreenColor(visible = state.fullscreen, color = swatch, textOnInk = state.textOnInk, onExit = { onFullscreen(false) })
        },
    ) {
        val fg = if (state.textOnInk) colors.ink else colors.onInk
        InstrumentPanel(containerColor = swatch, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Spacer(Modifier.height(120.dp))
            HexField(color = state.color, textColor = fg, onColor = onHexInput)
            Text(
                stringResource(R.string.colorgen_rgb, state.color.r, state.color.g, state.color.b),
                style = ToolboxTheme.typography.bodyStrong,
                color = fg,
            )
        }
        ControlCard(title = stringResource(R.string.colorgen_presets)) {
            SwatchPicker(
                colors = ColorGenMath.PRESETS.map { Color(it.argb) },
                selectedIndex = state.presetIndex,
                onSelect = onSelectPreset,
                contentDescriptions = stringArrayResource(R.array.colorgen_preset_names).toList(),
            )
        }
        ControlCard(title = stringResource(R.string.colorgen_rgb_title)) {
            OptionGroup(
                labels = Channel.entries.map { it.name },
                selectedIndex = state.channel.ordinal,
                onSelect = { onSelectChannel(Channel.entries[it]) },
            )
            StepperRow(
                value = state.channelValue.toString(),
                caption = stringArrayResource(R.array.colorgen_channel_names)[state.channel.ordinal],
                onDecrement = { onStepChannel(-1) },
                onIncrement = { onStepChannel(1) },
                canDecrement = state.channelValue > 0,
                canIncrement = state.channelValue < 255,
            )
        }
        ControlCard {
            val b = state.brightness
            StepperRow(
                value = if (b == null) stringResource(R.string.colorgen_brightness_auto) else stringResource(R.string.colorgen_brightness_value, b),
                caption = stringResource(if (b == null) R.string.colorgen_brightness_caption_auto else R.string.colorgen_brightness),
                onDecrement = { onStepBrightness(false) },
                onIncrement = { onStepBrightness(true) },
                canDecrement = b == null || b > ColorGenMath.BRIGHTNESS_MIN,
                canIncrement = b == null || b < ColorGenMath.BRIGHTNESS_MAX,
            )
        }
    }
}

/**
 * 主色块里的 HEX：看起来就是读数，点一下就能改。输满 6 位立即生效，按完成键时 3 位简写也生效；
 * 没输完就离开输入框，恢复成当前颜色。
 */
@Composable
private fun HexField(color: Rgb, textColor: Color, onColor: (Rgb) -> Unit) {
    val field = rememberTextFieldState(color.hex)
    var focused by remember { mutableStateOf(false) }
    val currentColor by rememberUpdatedState(color)
    val apply by rememberUpdatedState(onColor)
    val focus = LocalFocusManager.current
    val description = stringResource(R.string.colorgen_hex_description)
    // 外面换了颜色（点预设、微调通道）且没在输入时，同步显示
    LaunchedEffect(color, focused) {
        if (!focused && field.text.toString() != color.hex) field.setTextAndPlaceCursorAtEnd(color.hex)
    }
    // 输满 6 位立即生效
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { text ->
            ColorGenMath.parseInput(text, final = false)?.takeIf { it != currentColor }?.let(apply)
        }
    }
    BasicTextField(
        state = field,
        inputTransformation = HexInputTransformation,
        textStyle = ToolboxTheme.typography.readingHex.copy(color = textColor),
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(textColor),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Done,
        ),
        onKeyboardAction = {
            val final = ColorGenMath.parseInput(field.text.toString(), final = true)
            if (final != null) apply(final)
            focus.clearFocus()
        },
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged {
                focused = it.isFocused
                // 没输完就离开：恢复成当前颜色
                if (!it.isFocused) field.setTextAndPlaceCursorAtEnd(currentColor.hex)
            }
            .semantics { contentDescription = description },
    )
}

/** 输入框只接受十六进制数字，最多 6 位，大写，开头补「#」。 */
private object HexInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = ColorGenMath.sanitizeHexInput(original)
        if (clean != original) replace(0, length, clean)
    }
}

/** 全屏纯色：盖住整个窗口；点任意处或按返回退出。开头几秒显示退出提示，随后淡出，只留纯色。 */
@Composable
private fun FullscreenColor(visible: Boolean, color: Color, textOnInk: Boolean, onExit: () -> Unit) {
    if (!visible) return
    BackHandler(onBack = onExit)
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    var hint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(HINT_MILLIS)
        hint = false
    }
    val exitLabel = stringResource(R.string.colorgen_exit_fullscreen)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(color)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = exitLabel,
                onClick = onExit,
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(20.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(visible = hint, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
            Text(
                stringResource(R.string.colorgen_fullscreen_hint),
                style = ToolboxTheme.typography.sectionLabel,
                color = if (textOnInk) colors.ink else colors.onInk,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 24.dp),
            )
        }
    }
}

private const val HINT_MILLIS = 3_000L

// ── 预览 ──

@Composable
private fun ColorGenPreviewFrame(state: ColorGenUiState) {
    ToolboxTheme(reducedMotion = true) {
        ColorGenScreen(
            state = state,
            onBack = {},
            onSelectPreset = {},
            onHexInput = {},
            onSelectChannel = {},
            onStepChannel = {},
            onStepBrightness = {},
            onFullscreen = {},
            onCopy = {},
        )
    }
}

@Preview(name = "白色 · 跟随系统亮度", widthDp = 390, heightDp = 844)
@Composable
private fun ColorGenWhitePreview() = ColorGenPreviewFrame(ColorGenUiState())

@Preview(name = "自定蓝色 · 亮度 70%", widthDp = 390, heightDp = 844)
@Composable
private fun ColorGenBluePreview() = ColorGenPreviewFrame(ColorGenUiState(color = Rgb(10, 80, 200), channel = Channel.B, brightness = 70, copied = true))

@Preview(name = "360 dp 大字", widthDp = 360, heightDp = 740, fontScale = 1.3f)
@Composable
private fun ColorGenLargeFontPreview() = ColorGenPreviewFrame(ColorGenUiState(color = Rgb(0x1C, 0x1C, 0x1E)))

@Preview(name = "全屏", widthDp = 390, heightDp = 844)
@Composable
private fun ColorGenFullscreenPreview() = ColorGenPreviewFrame(ColorGenUiState(color = Rgb(255, 214, 10), fullscreen = true))
