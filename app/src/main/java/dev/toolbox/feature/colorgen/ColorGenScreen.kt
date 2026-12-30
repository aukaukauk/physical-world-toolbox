package dev.toolbox.feature.colorgen

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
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
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.controlColorState
import dev.toolbox.ui.components.filled
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** 颜色发生器入口。签名固定，导航图直接调用。 */
@Composable
fun ColorGenRoute(nav: AppNavigator) {
    val initial = lightThemeColor()
    val vm = appViewModel { ColorGenViewModel(initial) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipLabel = stringResource(R.string.colorgen_clip_label)

    ImmersiveMode(enabled = state.fullscreen)

    ColorGenScreen(
        state = state,
        onBack = nav::back,
        onColor = vm::setColor,
        onFullscreen = vm::setFullscreen,
        onCopy = {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(clipLabel, state.color.hex))
            vm.onCopied()
        },
        onPaste = {
            // 只在用户点按钮时读剪贴板；Android 12 起系统会自己提示「已从剪贴板粘贴」
            val text = runCatching {
                context.getSystemService(ClipboardManager::class.java)
                    ?.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(context)
                    ?.toString()
            }.getOrNull()
            vm.paste(text)
        },
    )
}

/** 「光学」分类的主题色（首页那块黄色）：进页面时的颜色。 */
@Composable
@ReadOnlyComposable
private fun lightThemeColor(): Rgb = ColorGenMath.rgbOf(Category.LIGHT_COLOR.color.container.toArgb())

/** 全屏纯色时隐藏状态栏和导航栏、保持亮屏；退出全屏或离开页面时恢复。 */
@Composable
private fun ImmersiveMode(enabled: Boolean) {
    KeepScreenOn(enabled)
    val activity = LocalContext.current.findActivity() ?: return
    val view = LocalView.current
    DisposableEffect(activity, view, enabled) {
        if (!enabled) return@DisposableEffect onDispose { }
        val controller = WindowCompat.getInsetsController(activity.window, view)
        val previousBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = previousBehavior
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
    onColor: (Rgb) -> Unit,
    onFullscreen: (Boolean) -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val swatch = Color(state.color.argb)
    val current = rememberUpdatedState(state.color)
    val pasteProblem = state.pasteProblem
    val fullscreen = state.fullscreen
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
                    val problem = pasteProblem
                    SecondaryActionButton(
                        text = stringResource(
                            when (problem) {
                                null -> R.string.colorgen_paste
                                PasteProblem.EMPTY -> R.string.colorgen_paste_empty
                                PasteProblem.NOT_COLOR -> R.string.colorgen_paste_not_color
                            },
                        ),
                        onClick = onPaste,
                        // 粘贴失败的原因读屏也要念；只在显示原因时播报，按钮文字恢复时不再念一遍
                        modifier = Modifier.semantics { if (problem != null) liveRegion = LiveRegionMode.Polite },
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tool_color_generator),
                what = stringResource(R.string.colorgen_info_what),
                principle = stringResource(R.string.colorgen_info_principle),
                usage = stringResource(R.string.colorgen_info_usage),
            )
            FullscreenColor(visible = fullscreen, color = current, onExit = { onFullscreen(false) })
        },
    ) {
        val fg = if (state.textOnInk) colors.ink else colors.onInk
        // 点色块空白处全屏（和底部「全屏显示」一样）；点 HEX 那几行仍是复制
        InstrumentPanel(
            containerColor = swatch,
            modifier = Modifier.pressable(onClickLabel = stringResource(R.string.colorgen_fullscreen)) { onFullscreen(true) },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(120.dp))
            HexReading(color = state.color, copied = state.copied, textColor = fg, onCopy = onCopy)
        }
        HsvPickerCard(color = state.color, onColor = onColor)
        ColorInputCard(color = current, onColor = onColor)
    }
}

/**
 * 主读数区的 HEX 和下面的 RGB：点一下复制 HEX（和取色主读数区的 HEX 一样），复制后 RGB 那一行显示「已复制」两秒。
 * 改颜色在下面的调色板和输入框里，这里只是读数。
 */
@Composable
private fun HexReading(color: Rgb, copied: Boolean, textColor: Color, onCopy: () -> Unit) {
    val typography = ToolboxTheme.typography
    Column(
        modifier = Modifier.pressable(onClickLabel = stringResource(R.string.colorgen_copy_hex_action), onClick = onCopy),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NumericText(text = color.hex, style = typography.readingHex, color = textColor)
        val line = rememberValueSwap(
            copied,
            if (copied) stringResource(R.string.colorgen_copied) else stringResource(R.string.colorgen_rgb, color.r, color.g, color.b),
        )
        Text(
            line.shown,
            modifier = Modifier.graphicsLayer { alpha = line.alpha() },
            // 固定行高（和读数卡标签同一写法）：换成「已复制」时汉字和数字的行高不同，主卡不跟着跳
            style = typography.bodyStrong.copy(
                lineHeight = 1.5.em,
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Proportional, LineHeightStyle.Trim.None),
            ),
            color = textColor,
        )
    }
}

/**
 * 调色：和 Photoshop 的拾色器一样，上面的方块左右是饱和度、上下是明度，下面一条色相条，按住拖到哪里就是哪个颜色。
 * 调色板自己记着 HSV（[ColorGenMath.follow]）：拖出来的颜色不会因为取整到 RGB 来回跳，换成灰色、黑色时色相也不丢。
 */
@Composable
private fun HsvPickerCard(color: Rgb, onColor: (Rgb) -> Unit) {
    var held by remember { mutableStateOf(ColorGenMath.hsvOf(color)) }
    val hsv = ColorGenMath.follow(color, held)
    // 手动输入、粘贴换了颜色时，把跟出来的值记下（一样时不触发重组）
    SideEffect { held = hsv }
    val emit by rememberUpdatedState(onColor)
    fun update(next: Hsv) {
        held = next
        emit(ColorGenMath.rgbOf(next))
    }
    ControlCard {
        SaturationValueSquare(hsv, onChange = { s, v -> update(held.copy(s = s, v = v)) })
        HueBar(hsv.h, onChange = { h -> update(held.copy(h = h)) })
    }
}

/** 饱和度（左右）× 明度（上下）的方块：底色是当前色相的纯色，左边叠白、下边叠黑。 */
@Composable
private fun SaturationValueSquare(hsv: Hsv, onChange: (Float, Float) -> Unit) {
    val change by rememberUpdatedState(onChange)
    val ink = ToolboxTheme.colors.ink
    // Brush 会按尺寸复用着色器，拖动只挪滑块、换底色。
    val saturation = remember { Brush.horizontalGradient(listOf(Color.White, Color.White.copy(alpha = 0f))) }
    val brightness = remember { Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0f), Color.Black)) }
    val description = stringResource(R.string.colorgen_sv)
    val stateText = stringResource(R.string.colorgen_sv_state, (hsv.s * 100).roundToInt(), (hsv.v * 100).roundToInt())
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(SquareHeight)
            .semantics {
                contentDescription = description
                stateDescription = stateText
            }
            .pointerInput(Unit) {
                fun at(p: Offset) = change((p.x / size.width).coerceIn(0f, 1f), 1f - (p.y / size.height).coerceIn(0f, 1f))
                dragAnywhere(::at)
            },
    ) {
        val corner = CornerRadius(SquareCorner.toPx())
        drawRoundRect(Color.hsv(hsv.h, 1f, 1f), cornerRadius = corner)
        drawRoundRect(saturation, cornerRadius = corner)
        drawRoundRect(brightness, cornerRadius = corner)
        drawThumb(Offset(hsv.s * size.width, (1f - hsv.v) * size.height), Color(ColorGenMath.rgbOf(hsv).argb), ink)
    }
}

/** 色相条：红 → 黄 → 绿 → 青 → 蓝 → 品红 → 红。可点区域 48 dp 高，条本身 24 dp。读屏当作 0–359° 的滑条。 */
@Composable
private fun HueBar(hue: Float, onChange: (Float) -> Unit) {
    val change by rememberUpdatedState(onChange)
    val ink = ToolboxTheme.colors.ink
    val description = stringResource(R.string.colorgen_hue)
    val stateText = stringResource(R.string.colorgen_hue_state, hue.roundToInt() % 360)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(ToolboxDimens.MinTouchTarget)
            .semantics {
                contentDescription = description
                stateDescription = stateText
                progressBarRangeInfo = ProgressBarRangeInfo(hue, 0f..HUE_MAX)
                setProgress { target ->
                    change(target.coerceIn(0f, HUE_MAX))
                    true
                }
            }
            .pointerInput(Unit) {
                // 两头各让出半条高：滑块走到头时正好停在圆头的中心
                val inset = HueTrackHeight.toPx() / 2f
                fun at(p: Offset) = change(((p.x - inset) / (size.width - 2 * inset)).coerceIn(0f, 1f) * HUE_MAX)
                dragAnywhere(::at)
            }
            .then(HueTrack),
    ) {
        val inset = HueTrackHeight.toPx() / 2f
        drawThumb(Offset(inset + hue / HUE_MAX * (size.width - 2 * inset), size.height / 2f), Color.hsv(hue, 1f, 1f), ink)
    }
}

/** 不同实例各自按可用宽度计算渐变的两端。 */
private val HueTrack = Modifier.drawWithCache {
    val track = HueTrackHeight.toPx()
    val inset = track / 2f
    val brush = Brush.horizontalGradient(HueStops, startX = inset, endX = size.width - inset)
    onDrawBehind {
        drawRoundRect(
            brush,
            topLeft = Offset(0f, (size.height - track) / 2f),
            size = Size(size.width, track),
            cornerRadius = CornerRadius(inset),
        )
    }
}

/** 按下就算一次，按住拖动时一直跟着；吃掉事件，页面不跟着滚。 */
private suspend fun PointerInputScope.dragAnywhere(at: (Offset) -> Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        at(down.position)
        drag(down.id) {
            it.consume()
            at(it.position)
        }
    }
}

/** 调色板上的圆形滑块：填当前颜色，白边，外面一圈淡淡的深色细线（白色、浅色上也看得见）。 */
private fun DrawScope.drawThumb(center: Offset, fill: Color, ink: Color) {
    val r = ThumbRadius.toPx()
    drawCircle(fill, r, center)
    drawCircle(Color.White, r, center, style = Stroke(3.dp.toPx()))
    drawCircle(ink.copy(alpha = 0.35f), r + 1.5.dp.toPx(), center, style = Stroke(1.dp.toPx()))
}

private val SquareHeight = 168.dp
private val SquareCorner = 14.dp
private val HueTrackHeight = 24.dp
private val ThumbRadius = 11.dp

/** 色相最大到 359.9°（360° 和 0° 是同一个红色）。 */
private const val HUE_MAX = 359.9f
private val HueStops = listOf(0f, 60f, 120f, 180f, 240f, 300f, 0f).map { Color.hsv(it, 1f, 1f) }

/**
 * 手动输入：R、G、B 三个数字框一排，HEX 一个框单独一行。
 * 输入合法就立即换颜色（HEX 输满 6 位时；3 位简写按完成键时）；越界、位数不对时颜色不变，框换成浅红底，下面一行说明。
 * 框里的文字和当前颜色双向同步，规则见 [ColorGenMath.resyncChannel]：拖调色板、粘贴以后跟着变，
 * 正在输入的框不会被自己刚改出来的颜色改写；离开输入框时恢复成当前颜色的写法。
 */
@Composable
private fun ColorInputCard(color: State<Rgb>, onColor: (Rgb) -> Unit) {
    val initial = remember(color) { color.value }
    val apply by rememberUpdatedState(onColor)
    // 三个框分开写：rememberSaveable 放在循环里会共用同一个保存键
    val rField = rememberTextFieldState(remember { initial.r.toString() })
    val gField = rememberTextFieldState(remember { initial.g.toString() })
    val bField = rememberTextFieldState(remember { initial.b.toString() })
    val fields = remember(rField, gField, bField) { listOf(rField, gField, bField) }
    val hexField = rememberTextFieldState(remember { initial.hex })
    var hexInvalid by remember { mutableStateOf(false) }
    val descriptions = stringArrayResource(R.array.colorgen_channel_descriptions)
    // 同一时刻只有一个框在输入，提示取第一个不合法的
    val invalidChannel by remember(fields) {
        derivedStateOf {
            Channel.entries.firstOrNull { ColorGenMath.channelInput(fields[it.ordinal].text.toString()) is ChannelInput.Invalid }
        }
    }
    ControlCard {
        FollowedBy(
            value = invalidChannel,
            gap = HINT_GAP,
            above = {
                Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                    Channel.entries.forEach { ch ->
                        ChannelField(
                            label = ch.name,
                            description = descriptions[ch.ordinal],
                            state = fields[ch.ordinal],
                            color = color,
                            channel = ch,
                            invalid = ch == invalidChannel,
                            imeAction = if (ch == Channel.B) ImeAction.Done else ImeAction.Next,
                            onValue = { apply(ColorGenMath.withChannel(color.value, ch, it)) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            },
        ) { InputHint(stringResource(R.string.colorgen_channel_invalid, it.name)) }
        FollowedBy(
            value = R.string.colorgen_hex_invalid.takeIf { hexInvalid },
            gap = HINT_GAP,
            above = { HexField(state = hexField, color = color, invalid = hexInvalid, onInvalid = { hexInvalid = it }, onColor = onColor) },
        ) { InputHint(stringResource(it)) }
    }
}

/** 一个通道的数字框：只收数字，0–255 立即生效；越界不改颜色，按完成 / 下一项时留在框里。 */
@Composable
private fun ChannelField(
    label: String,
    description: String,
    state: TextFieldState,
    color: State<Rgb>,
    channel: Channel,
    invalid: Boolean,
    imeAction: ImeAction,
    onValue: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    var focused by remember { mutableStateOf(false) }
    val update by rememberUpdatedState(onValue)
    val focus = LocalFocusManager.current
    // 颜色变了、或者离开了这个框：按同步规则换文字。放在重组之后做，拿到的是最新的颜色。
    // 跟着整个颜色而不只是这个通道的值：框里空着或越界时拖了调色板、粘贴，这个通道的值可能没变（比如还是 255），
    // 也要换成新颜色的写法
    LaunchedEffect(state, color, channel) {
        snapshotFlow { color.value to focused }.collect { (rgb, editing) ->
            ColorGenMath.resyncChannel(state.text.toString(), editing, ColorGenMath.channel(rgb, channel))
                ?.let { state.setTextAndPlaceCursorAtEnd(it) }
        }
    }
    LaunchedEffect(state, color, channel) {
        snapshotFlow { state.text.toString() }.collect { text ->
            val value = (ColorGenMath.channelInput(text) as? ChannelInput.Value)?.value
            if (value != null && value != ColorGenMath.channel(color.value, channel)) update(value)
        }
    }
    InputBox(label = label, invalid = invalid, modifier = modifier) { decorator ->
        BasicTextField(
            state = state,
            inputTransformation = ChannelInputTransformation,
            textStyle = ToolboxTheme.typography.readingRow.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = imeAction),
            onKeyboardAction = { moveOn ->
                // 不合法时留在框里改，下面有说明
                if (ColorGenMath.channelInput(state.text.toString()) !is ChannelInput.Invalid) {
                    if (imeAction == ImeAction.Next) moveOn() else focus.clearFocus()
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = description },
            decorator = decorator,
        )
    }
}

/**
 * HEX 框：输满 6 位立即生效，按完成键时 3 位简写也生效；按完成键时位数不对，颜色不变、留在框里并提示。
 * 没按完成就离开，恢复成当前颜色。
 */
@Composable
private fun HexField(state: TextFieldState, color: State<Rgb>, invalid: Boolean, onInvalid: (Boolean) -> Unit, onColor: (Rgb) -> Unit) {
    val colors = ToolboxTheme.colors
    var focused by remember { mutableStateOf(false) }
    val apply by rememberUpdatedState(onColor)
    val setInvalid by rememberUpdatedState(onInvalid)
    val focus = LocalFocusManager.current
    val description = stringResource(R.string.colorgen_hex_field_description)
    LaunchedEffect(state, color) {
        snapshotFlow { color.value to focused }.collect { (rgb, editing) ->
            ColorGenMath.resyncHex(state.text.toString(), editing, rgb)?.let { state.setTextAndPlaceCursorAtEnd(it) }
        }
    }
    LaunchedEffect(state, color) {
        snapshotFlow { state.text.toString() }.collect { text ->
            setInvalid(false)
            ColorGenMath.parseInput(text, final = false)?.takeIf { it != color.value }?.let(apply)
        }
    }
    InputBox(label = stringResource(R.string.colorgen_hex_label), invalid = invalid) { decorator ->
        BasicTextField(
            state = state,
            inputTransformation = HexInputTransformation,
            textStyle = ToolboxTheme.typography.readingRow.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done,
            ),
            onKeyboardAction = {
                when (val commit = ColorGenMath.commitHex(state.text.toString())) {
                    is HexCommit.Apply -> {
                        apply(commit.color)
                        focus.clearFocus()
                    }
                    HexCommit.Revert -> focus.clearFocus()
                    HexCommit.Invalid -> setInvalid(true)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged {
                    focused = it.isFocused
                    if (!it.isFocused) setInvalid(false)
                }
                .semantics { contentDescription = description },
            decorator = decorator,
        )
    }
}

/**
 * 输入框外壳：上面一个小标签，下面浅灰底的框（和红外遥控的输入框一样）；不合法时换成浅红底。
 * 浅灰框交给输入框当装饰（[field] 拿到的 decorator），整个框都是输入框：点框里任何地方都能开始输入，
 * 不只是点在数字上。小标签不给读屏，框自己的说明里已经有通道名。
 */
@Composable
private fun InputBox(label: String, invalid: Boolean, modifier: Modifier = Modifier, field: @Composable (decorator: TextFieldDecorator) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val shape = ToolboxTheme.shapes.card
    // 底色在绘制阶段读
    val background = controlColorState(
        if (invalid) colors.alert.copy(alpha = 0.12f) else colors.track,
        ToolboxTheme.motion.controlColor(),
        label = "colorgen-field",
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = typography.label, color = colors.inkSecondary, modifier = Modifier.clearAndSetSemantics { })
        field(
            TextFieldDecorator { inner ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = ToolboxDimens.MinTouchTarget)
                        .filled(shape) { background.value }
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) { inner() }
            },
        )
    }
}

@Composable
private fun InputHint(text: String) {
    Text(
        text,
        style = ToolboxTheme.typography.label,
        color = ToolboxTheme.colors.alert,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

private val HINT_GAP = 6.dp

/** 通道框只收数字（全角转半角），最多 4 位。 */
private object ChannelInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = ColorGenMath.sanitizeChannelInput(original)
        if (clean != original) replace(0, length, clean)
    }
}

/** HEX 框只接受十六进制数字，最多 6 位，大写，开头补「#」。 */
private object HexInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = ColorGenMath.sanitizeHexInput(original)
        if (clean != original) replace(0, length, clean)
    }
}

/**
 * 全屏纯色：盖住整个窗口；点任意处或按返回退出。进入、退出时整块淡入淡出（「减少动态效果」时直接出现、消失）。
 * 开头几秒显示退出提示，随后淡出，只留纯色。
 */
@Composable
private fun FullscreenColor(visible: Boolean, color: State<Rgb>, onExit: () -> Unit) {
    // 返回键只在全屏时拦（同原来：不全屏时不拦）
    BackHandler(enabled = visible, onBack = onExit)
    val motion = ToolboxTheme.motion
    AnimatedVisibility(visible = visible, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        val rgb = color.value
        FullscreenColorContent(Color(rgb.argb), ColorGenMath.textOnInk(rgb), onExit)
    }
}

@Composable
private fun FullscreenColorContent(color: Color, textOnInk: Boolean, onExit: () -> Unit) {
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

/** [state] 拿到「光学」的主题色（进页面时的颜色），按它给出要预览的状态。 */
@Composable
private fun ColorGenPreviewFrame(state: (default: Rgb) -> ColorGenUiState) {
    ToolboxTheme(reducedMotion = true) {
        ColorGenScreen(
            state = state(lightThemeColor()),
            onBack = {},
            onColor = {},
            onFullscreen = {},
            onCopy = {},
            onPaste = {},
        )
    }
}

@Preview(name = "进页面 · 光的黄色", widthDp = 390, heightDp = 844)
@Composable
private fun ColorGenDefaultPreview() = ColorGenPreviewFrame { ColorGenUiState(color = it) }

@Preview(name = "自定蓝色 · 已复制", widthDp = 390, heightDp = 844)
@Composable
private fun ColorGenBluePreview() = ColorGenPreviewFrame { ColorGenUiState(color = Rgb(10, 80, 200), copied = true) }

@Preview(name = "白色 · 粘贴认不出", widthDp = 390, heightDp = 844)
@Composable
private fun ColorGenPasteFailedPreview() = ColorGenPreviewFrame { ColorGenUiState(color = Rgb(255, 255, 255), pasteProblem = PasteProblem.NOT_COLOR) }

@Preview(name = "360 dp 大字", widthDp = 360, heightDp = 740, fontScale = 1.3f)
@Composable
private fun ColorGenLargeFontPreview() = ColorGenPreviewFrame { ColorGenUiState(color = Rgb(0x1C, 0x1C, 0x1E)) }

@Preview(name = "全屏", widthDp = 390, heightDp = 844)
@Composable
private fun ColorGenFullscreenPreview() = ColorGenPreviewFrame { ColorGenUiState(color = it, fullscreen = true) }

@Preview(name = "调色卡 · 橙色、白色", widthDp = 390)
@Composable
private fun HsvPickerCardPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(
            Modifier.background(ToolboxTheme.colors.background).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGap),
        ) {
            HsvPickerCard(color = Rgb(0xFF, 0x9F, 0x0A), onColor = {})
            HsvPickerCard(color = Rgb(255, 255, 255), onColor = {})
        }
    }
}
