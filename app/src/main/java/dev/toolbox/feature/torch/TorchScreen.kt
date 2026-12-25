package dev.toolbox.feature.torch

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.camera.TorchFailure
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressScale
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.ceil
import kotlin.math.floor

/** 手电入口。签名固定，导航图直接调用。 */
@Composable
fun TorchRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val vm = appViewModel { TorchViewModel(context) }
    val state by vm.state.collectAsStateWithLifecycle()

    // 退到后台、锁屏、离开页面：立即关灯
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, vm) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) vm.stopAll() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.stopAll()
        }
    }

    TorchScreen(
        state = state,
        onBack = nav::back,
        onToggle = vm::toggle,
        onSelectMode = vm::selectMode,
        onMorseText = vm::setMorseText,
        onSelectSpeed = vm::selectSpeed,
        onSelectSegment = vm::selectSegment,
    )
}

/** 手电页面（无状态）。没有设计稿，沿用照度计、频闪灯的版式：分类色主读数区 + 白色控件卡 + 底部主按钮。 */
@Composable
fun TorchScreen(
    state: TorchUiState,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onSelectMode: (TorchMode) -> Unit,
    onMorseText: (String) -> Unit,
    onSelectSpeed: (Int) -> Unit,
    onSelectSegment: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开灯 / 关灯（摩尔斯：开始发送 / 停下）各一下，按状态出：闪光灯被占用没开成时不振
    ToggleHaptic(on = state.active, origin = "torch")
    val category = Category.LIGHT_COLOR.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    ToolScaffold(
        title = stringResource(R.string.tool_flashlight),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.torch_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.hasFlash) null else {
            {
                val steady = state.mode == TorchMode.STEADY
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(
                                when {
                                    steady && state.active -> R.string.torch_turn_off
                                    steady -> R.string.torch_turn_on
                                    state.active -> R.string.torch_stop_sending
                                    else -> R.string.torch_start_sending
                                },
                            ),
                            onClick = onToggle,
                            modifier = Modifier.fillMaxWidth(),
                            active = state.active,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = state.active || state.canStart,
                        )
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.torch_info_title),
                closeContentDescription = stringResource(R.string.torch_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.torch_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.torch_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.torch_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.torch_info_failure)),
                ),
            )
        },
    ) {
        if (!state.hasFlash) {
            InstrumentPanel(containerColor = category.container) {
                Text(stringResource(R.string.torch_no_flash), style = typography.bodyStrong, color = colors.ink)
            }
            return@ToolScaffold
        }
        val modeNames = stringArrayResource(R.array.torch_modes)
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val hero = when (state.mode) {
                TorchMode.STEADY -> stringResource(if (state.active) R.string.torch_state_on else R.string.torch_state_off)
                TorchMode.MORSE -> state.sending?.text ?: state.symbols.firstOrNull { !it.isSpace }?.text ?: stringResource(R.string.value_missing)
            }
            val description = when (state.mode) {
                TorchMode.STEADY -> stringResource(if (state.active) R.string.torch_state_description_on else R.string.torch_state_description_off)
                else -> hero
            }
            // 开、关和换模式时换字有过渡；摩尔斯码一个字一个字地发，直接换
            val heroSwap = rememberValueSwap(state.active.takeIf { state.mode == TorchMode.STEADY }, hero)
            FollowedBy(
                value = panelLine(state),
                gap = PanelGap,
                above = {
                    // 灯钉在主读数区的右上角，左边一列给它让出位置：相机被占用的警示展开、收起时只有主读数跟着上下移，灯不动
                    Box(Modifier.fillMaxWidth()) {
                        // 左上角不放模式标签（下面的分段控件里已经有），只在相机被占用时出一个警示，连同下面的间距一起展开、收起
                        Column(Modifier.fillMaxWidth().padding(end = LampSize + LampGap)) {
                            AnimatedVisibility(visible = !state.available, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                                StatusChip(
                                    stringResource(R.string.torch_unavailable),
                                    tone = ChipTone.Alert,
                                    modifier = Modifier.padding(bottom = PanelGap),
                                )
                            }
                            HeroReading(
                                value = heroSwap.shown,
                                unit = null,
                                style = typography.readingPanel,
                                modifier = Modifier
                                    .graphicsLayer { alpha = heroSwap.alpha() }
                                    .semantics(mergeDescendants = true) { contentDescription = description },
                            )
                        }
                        Lamp(lit = state.lit, blinking = state.mode == TorchMode.MORSE, modifier = Modifier.align(Alignment.TopEnd))
                    }
                },
            ) { line ->
                // 不能调亮度、开灯失败都不另写一行：相机被占用时左上角的警示已经说明了
                val swap = rememberValueSwap(line.kind, line.text)
                Text(
                    text = swap.shown,
                    style = typography.bodyStrong,
                    color = category.onContainerSecondary,
                    modifier = Modifier.graphicsLayer { alpha = swap.alpha() },
                )
            }
        }
        // 换模式时摩尔斯码输入卡、速度卡连同上面的间距一起展开、收起；外层列的固定间距不跳
        val gap = ToolboxDimens.SectionGapCompact
        FollowedBy(
            value = Unit.takeIf { state.mode != TorchMode.STEADY },
            gap = gap,
            above = {
                FollowedBy(
                    value = Unit.takeIf { state.mode == TorchMode.MORSE },
                    gap = gap,
                    above = {
                        ControlCard(title = stringResource(R.string.torch_mode_title)) {
                            OptionGroup(
                                labels = modeNames.toList(),
                                selectedIndex = state.mode.ordinal,
                                onSelect = { onSelectMode(TorchMode.entries[it]) },
                            )
                        }
                    },
                ) {
                    ControlCard(title = stringResource(R.string.torch_morse_title)) {
                        MorseField(text = state.morseText, onText = onMorseText)
                    }
                }
            },
        ) {
            ControlCard(title = stringResource(R.string.torch_speed_caption)) {
                OptionGroup(
                    labels = stringArrayResource(R.array.torch_speeds).toList(),
                    selectedIndex = state.speedIndex,
                    onSelect = onSelectSpeed,
                )
            }
        }
        // 只能开关的闪光灯没有这张卡
        if (state.supportsLevels) {
            ControlCard(title = stringResource(R.string.torch_level_title)) {
                LevelBar(segment = state.segment, count = state.segments, onSelect = onSelectSegment)
            }
        }
    }
}

@Composable
private fun panelLine(state: TorchUiState): PanelLine? = when (state.mode) {
    TorchMode.STEADY ->
        if (state.supportsLevels) {
            PanelLine(LineKind.LEVEL, stringResource(R.string.torch_level_line, state.segment, state.segments))
        } else {
            null
        }
    TorchMode.MORSE -> {
        val symbols = state.symbols
        val sending = state.sending
        when {
            symbols.none { !it.isSpace } -> PanelLine(LineKind.EMPTY, stringResource(R.string.torch_morse_empty))
            sending != null -> PanelLine(
                LineKind.SENDING,
                stringResource(R.string.torch_sending_line, Morse.display(sending.code), state.sendingIndex + 1, symbols.size),
            )
            else -> PanelLine(LineKind.READY, stringResource(R.string.torch_ready_line))
        }
    }
}

/** 主读数下面那一行：换成另一种说明才过渡，同一种里的档位、第几个字直接换。 */
private data class PanelLine(val kind: LineKind, val text: String)

private enum class LineKind { LEVEL, EMPTY, READY, SENDING }

/** 主读数区里各块之间的间距。 */
private val PanelGap = 12.dp

/** 右上角的灯多大，左边的警示和主读数离它至少多远。 */
private val LampSize = 28.dp
private val LampGap = 8.dp

/**
 * 亮度分段条：[count] 格并排，像电量条一样从左往右填满到选中的那一段，点哪格就到哪格。
 * 每格的可点区域 48 dp 高，格子 40 dp 高（和选项组的胶囊一样）。
 * 读屏把整条当作一个可调的进度条：念「亮度，第 3 段，共 5 段」，上下滑动一次调一段。
 */
@Composable
private fun LevelBar(segment: Int, count: Int, onSelect: (Int) -> Unit) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val shape = ToolboxTheme.shapes.swatch
    // 和选项组一样：选中的段真的变了才振
    val selectionHaptic = rememberSelectionHaptic(segment, "TorchLevelBar")
    val description = stringResource(R.string.torch_level_title)
    val stateText = stringResource(R.string.torch_level_state, segment, count)
    val current by rememberUpdatedState(segment)
    val select by rememberUpdatedState(onSelect)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = stateText
                progressBarRangeInfo = ProgressBarRangeInfo(segment.toFloat(), 1f..count.toFloat(), steps = (count - 2).coerceAtLeast(0))
                setProgress { target ->
                    // 往调的方向取整：只有两段时读屏的步长很小，四舍五入会回到原处
                    val next = (if (target > current) ceil(target) else floor(target)).toInt().coerceIn(1, count)
                    if (next != current) select(next)
                    true
                }
            },
        horizontalArrangement = Arrangement.spacedBy(LevelGap),
    ) {
        for (index in 1..count) {
            val fill = animateColorAsState(if (index <= segment) colors.inkFill else colors.track, motion.controlColor(), label = "torch-level")
            val interaction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .weight(1f)
                    .height(ToolboxDimens.MinTouchTarget)
                    .clickable(interactionSource = interaction, indication = null) {
                        selectionHaptic.noteTap(index, segment)
                        onSelect(index)
                    }
                    .padding(vertical = 4.dp)
                    .pressScale(interaction)
                    .clip(shape)
                    // 颜色过渡只重画，不重组
                    .drawBehind { drawRect(fill.value) },
            )
        }
    }
}

/** 亮度条各格之间的间距。 */
private val LevelGap = 6.dp

/** 右上角的灯：亮着是白色，灭着是浅浅的深色圆。跟随系统报告的实际状态。 */
@Composable
private fun Lamp(lit: Boolean, blinking: Boolean, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val target = if (lit) colors.onInk else colors.ink.copy(alpha = 0.18f)
    val glow = animateColorAsState(target, ToolboxTheme.motion.controlColor(), label = "torch-lamp")
    val description = stringResource(if (lit) R.string.torch_lamp_on else R.string.torch_lamp_off)
    Canvas(
        modifier
            .size(LampSize)
            .semantics { contentDescription = description },
    ) {
        // 发摩尔斯码时跟着灯一亮一灭，不过渡
        drawCircle(if (blinking) target else glow.value)
    }
}

/** 摩尔斯码内容输入：自动转大写，只收支持的字符。 */
@Composable
private fun MorseField(text: String, onText: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val field = rememberTextFieldState(text)
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    val description = stringResource(R.string.torch_morse_field)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (field.text.isEmpty()) {
            Text(stringResource(R.string.torch_morse_hint), style = ToolboxTheme.typography.cardTitle, color = colors.inkSecondary)
        }
        BasicTextField(
            state = field,
            inputTransformation = MorseInputTransformation,
            textStyle = ToolboxTheme.typography.cardTitle.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Done,
            ),
            onKeyboardAction = { focus.clearFocus() },
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

private object MorseInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = Morse.sanitize(original)
        if (clean != original) replace(0, length, clean)
    }
}

// ── 预览 ──

@Composable
private fun TorchPreviewFrame(state: TorchUiState) {
    ToolboxTheme(reducedMotion = true) {
        TorchScreen(state, onBack = {}, onToggle = {}, onSelectMode = {}, onMorseText = {}, onSelectSpeed = {}, onSelectSegment = {})
    }
}

@Preview(name = "常亮 · 已打开 · 100 档分 5 段", widthDp = 390, heightDp = 844)
@Composable
private fun TorchOnPreview() = TorchPreviewFrame(TorchUiState(maxLevel = 100, segment = 3, lit = true, active = true))

@Preview(name = "常亮 · 只有 3 档 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun TorchThreeLevelsPreview() = TorchPreviewFrame(TorchUiState(maxLevel = 3, segment = 2))

@Preview(name = "常亮 · 不能调亮度", widthDp = 390, heightDp = 844)
@Composable
private fun TorchOffPreview() = TorchPreviewFrame(TorchUiState())

@Preview(name = "摩尔斯码发送中 · 360 dp 大字", widthDp = 360, heightDp = 740, fontScale = 1.3f)
@Composable
private fun TorchMorsePreview() = TorchPreviewFrame(
    TorchUiState(mode = TorchMode.MORSE, morseText = "HELLO", active = true, lit = true, sendingIndex = 1),
)

@Preview(name = "相机被占用", widthDp = 390, heightDp = 844)
@Composable
private fun TorchBusyPreview() = TorchPreviewFrame(TorchUiState(available = false, failure = TorchFailure.IN_USE))

@Preview(name = "没有闪光灯", widthDp = 390, heightDp = 844)
@Composable
private fun TorchNoFlashPreview() = TorchPreviewFrame(TorchUiState(hasFlash = false))
