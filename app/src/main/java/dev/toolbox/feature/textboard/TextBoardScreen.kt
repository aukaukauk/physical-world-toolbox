package dev.toolbox.feature.textboard

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FullPanel
import dev.toolbox.ui.components.FullPanelLayer
import dev.toolbox.ui.components.LocalPanelBackdrop
import dev.toolbox.ui.components.PanelBackdrop
import dev.toolbox.ui.components.recedes
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.rememberRowFades
import dev.toolbox.ui.components.PasteClearButton
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolTopBar
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.WindowBrightness
import dev.toolbox.ui.components.controlColorState
import dev.toolbox.ui.components.fullPanelSource
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberFullPanel
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import dev.toolbox.ui.theme.rememberPageSettled

/** 一句话最多多少个字符。 */
internal const val MAX_TEXT = 500

/** 大字板入口。签名固定，导航图直接调用。 */
@Composable
fun TextBoardRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val defaults = stringArrayResource(R.array.textboard_default_phrases).toList()
    val vm = appViewModel { TextBoardViewModel(PreferencesTextBoardStore(appContext), defaults) }
    val state by vm.state.collectAsStateWithLifecycle()
    val field = rememberTextFieldState()

    // 只有展示时调到最亮
    WindowBrightness(1f.takeIf { state.showing })
    BackHandler(enabled = state.page == BoardPage.PHRASES) { vm.back() }

    TextBoardScreen(
        state = state,
        field = field,
        actions = TextBoardActions(
            onBack = nav::back,
            onShow = vm::show,
            onExitShow = vm::exitToTyping,
            onTurn = vm::turn,
            onChoosePalette = vm::choosePalette,
            onPalette = vm::setPalette,
            onClear = {
                vm.onCleared(field.text.toString())
                field.clearText()
            },
            onUndo = { vm.undoClear()?.let(field::setTextAndPlaceCursorAtEnd) },
            onPhrases = vm::openPhrases,
            onType = vm::closePhrases,
            onPickPhrase = {
                field.setTextAndPlaceCursorAtEnd(it)
                vm.closePhrases()
            },
            onSavePhrase = vm::savePhrase,
            onEditPhrases = vm::setEditing,
            onDeletePhrase = vm::deletePhrase,
        ),
    )
}

/** 页面的全部回调。 */
class TextBoardActions(
    val onBack: () -> Unit = {},
    val onShow: (String) -> Unit = {},
    val onExitShow: () -> Unit = {},
    val onTurn: () -> Unit = {},
    val onChoosePalette: () -> Unit = {},
    val onPalette: (BoardPalette) -> Unit = {},
    val onClear: () -> Unit = {},
    val onUndo: () -> Unit = {},
    val onPhrases: () -> Unit = {},
    val onType: () -> Unit = {},
    val onPickPhrase: (String) -> Unit = {},
    val onSavePhrase: (String) -> Unit = {},
    val onEditPhrases: (Boolean) -> Unit = {},
    val onDeletePhrase: (String) -> Unit = {},
)

/**
 * 大字板页面（无状态）：打字代替说话，字撑满屏幕给对方看。
 * 展示从黄色卡片长大铺满、退出时缩回去，下面那一页一直在，不用重新排。
 */
@Composable
fun TextBoardScreen(
    state: TextBoardUiState,
    field: TextFieldState,
    actions: TextBoardActions,
    modifier: Modifier = Modifier,
) {
    val motion = ToolboxTheme.motion
    // 打开由「展示」按钮带着打好的字去开
    val full = rememberFullPanel(state.showing) { if (!it) actions.onExitShow() }
    val backdrop = remember { PanelBackdrop() }
    Box(
        modifier
            .fillMaxSize()
            .background(ToolboxTheme.colors.background),
    ) {
        AnimatedContent(
            targetState = state.page,
            modifier = Modifier.recedes(backdrop),
            transitionSpec = { motion.contentSwap() },
            label = "textboard-page",
        ) { page ->
            when (page) {
                BoardPage.TYPE -> TypePage(state, field, actions, full)
                BoardPage.PHRASES -> PhrasesPage(state, field, actions)
            }
        }
        CompositionLocalProvider(LocalPanelBackdrop provides backdrop) { ShowLayer(full, state, actions) }
    }
}

/** 大字的样式；字号和行高由 [rememberBigTextFit] 定。 */
private val BigStyle = TextStyle(fontWeight = FontWeight.ExtraBold, lineHeight = LINE_HEIGHT.em)

// ── 打字 ──

/**
 * 打字页不滚动：黄色卡片占满顶栏和底栏之间的高度，键盘弹出时跟着变矮，里面的字按剩下的地方自动变大变小。
 * 一进来（等转场走完）、从展示或常用语回来时都直接弹键盘；展示、看说明卡时收起。
 */
@Composable
private fun TypePage(state: TextBoardUiState, field: TextFieldState, actions: TextBoardActions, full: FullPanel) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val settled by rememberPageSettled()
    val typing = settled && !showInfo && !state.showing && state.page == BoardPage.TYPE
    LaunchedEffect(typing) {
        if (typing) {
            // 输入框在 BoxWithConstraints 里，排版时才进组合：等这一帧排完再要焦点
            withFrameNanos {}
            // 这一页正好在换走（输入框已经不在了）时不算错
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        } else {
            focusManager.clearFocus()
        }
    }
    val category = Category.OTHER.color
    val empty = field.text.isEmpty()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(ToolboxDimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact),
        ) {
            ToolTopBar(
                title = stringResource(R.string.tool_text_board),
                onBack = actions.onBack,
                backContentDescription = stringResource(R.string.action_back),
                onInfo = { showInfo = true },
                infoContentDescription = stringResource(R.string.textboard_show_info),
            )
            BigTextField(
                field,
                focusRequester,
                Modifier.weight(1f).fullPanelSource(full, ToolboxTheme.shapes.panel, category.container),
            )
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(R.string.textboard_show),
                        onClick = { actions.onShow(field.text.toString()) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = field.text.isNotBlank(),
                    )
                },
                secondary = {
                    Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                        val undo = empty && state.canUndo
                        SecondaryActionButton(
                            text = stringResource(if (undo) R.string.textboard_undo else R.string.textboard_clear),
                            onClick = if (undo) actions.onUndo else actions.onClear,
                            enabled = undo || !empty,
                        )
                        SecondaryActionButton(
                            text = stringResource(R.string.textboard_phrases),
                            onClick = actions.onPhrases,
                        )
                    }
                },
                secondaryMaxFraction = 0.62f,
            )
        }
        InfoSheet(
            visible = showInfo,
            onDismiss = { showInfo = false },
            accentColor = category.container,
            title = stringResource(R.string.tool_text_board),
            what = stringResource(R.string.textboard_info_what),
            principle = null,
            usage = stringResource(R.string.textboard_info_usage),
        )
    }
}

/** 黄色卡片，整块都是输入框，空着时不放提示文字。最小字号还放不下时在框里滚动。空着时右上角有「粘贴」，清空在下面。 */
@Composable
private fun BigTextField(field: TextFieldState, focusRequester: FocusRequester, modifier: Modifier = Modifier) {
    val category = Category.OTHER.color
    val ink = ToolboxTheme.colors.ink
    val description = stringResource(R.string.textboard_field)
    // 只垫底色、不裁切：里面的东西都离开圆角，光标一闪就要重画一次
    Box(modifier.fillMaxWidth().background(category.container, ToolboxTheme.shapes.panel)) {
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(ToolboxDimens.PanelPadding),
        ) {
            // 光标要占一点宽度，留出来，免得字号刚好时多折一行。还没打字时光标就是第一个字的高度
            val fit = rememberBigTextFit(field.text.toString(), BigStyle, maxWidth - 4.dp, maxHeight)
            val style = BigStyle.copy(fontSize = fit.size)
            BasicTextField(
                state = field,
                inputTransformation = InputTransformation.maxLengthReject(MAX_TEXT),
                textStyle = style.copy(color = ink),
                cursorBrush = SolidColor(ink),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier
                    .fillMaxSize()
                    .focusRequester(focusRequester)
                    .semantics { contentDescription = description },
            )
        }
        PasteClearButton(
            field = field,
            modifier = Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp),
            clearable = false,
            transformation = InputTransformation.maxLengthTrim(MAX_TEXT),
        )
    }
}

// ── 展示 ──

/** 一套配色的底色和字色。都取主题里现成的颜色：暖白、深靛蓝、光学的淡黄，比纯黑纯白柔和，对比度仍在 9:1 以上。 */
private class PaletteColors(val background: Color, val text: Color)

@Composable
private fun BoardPalette.colors(): PaletteColors {
    val colors = ToolboxTheme.colors
    val yellow = Category.LIGHT_COLOR.color.container
    // 深色底用 ink 而不是 inkFill：整屏是给人隔着距离读的字，要对比度（11.9:1），inkFill 上只有 7 左右
    return when (this) {
        BoardPalette.PAPER -> PaletteColors(colors.background, colors.ink)
        BoardPalette.YELLOW -> PaletteColors(yellow, colors.ink)
        BoardPalette.DARK -> PaletteColors(colors.ink, colors.background)
        BoardPalette.DARK_YELLOW -> PaletteColors(colors.ink, yellow)
    }
}

@Composable
private fun BoardPalette.label(): String = stringResource(
    when (this) {
        BoardPalette.PAPER -> R.string.textboard_palette_paper
        BoardPalette.YELLOW -> R.string.textboard_palette_yellow
        BoardPalette.DARK -> R.string.textboard_palette_dark
        BoardPalette.DARK_YELLOW -> R.string.textboard_palette_dark_yellow
    },
)

/** 全屏展示那一层。换配色时底色渐变，只有这里跟着重组。 */
@Composable
private fun ShowLayer(full: FullPanel, state: TextBoardUiState, actions: TextBoardActions) {
    val background by controlColorState(state.palette.colors().background, ToolboxTheme.motion.stateChange(), label = "textboard-bg")
    FullPanelLayer(full, background) { ShowPage(state, actions) }
}

/**
 * 全屏展示：点字的地方回去打字。下面一排给拿手机的人用，不跟着字转：左边「旋转」（屏幕方向锁着时手动转），
 * 右边一个圆点是现在的配色，点开选别的。配色不跟主题：对方要看得清楚。
 */
@Composable
private fun ShowPage(state: TextBoardUiState, actions: TextBoardActions) {
    val palette = state.palette.colors()
    // 换配色时大字和底色（[ShowLayer]）一起渐变，只在绘制阶段读
    val fg = controlColorState(palette.text, ToolboxTheme.motion.stateChange(), label = "textboard-fg")
    // 转过去时先淡出，转好再淡入
    val turn = rememberValueSwap(state.turns, state.turns)
    Column(
        Modifier
            .fillMaxSize()
            // 只避开挖孔：键盘、系统栏正在收起，算进去的话字会跟着一路变大
            .windowInsetsPadding(WindowInsets.displayCutout)
            .padding(ToolboxDimens.ScreenPadding),
    ) {
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            // 转 90°、270° 时按横过来的宽高排，再整块转过去
            val sideways = turn.shown % 2 == 1
            val width = if (sideways) maxHeight else maxWidth
            val height = if (sideways) maxWidth else maxHeight
            val base = BigStyle.headingLineBreak()
            val fit = rememberBigTextFit(state.shown, base, width, height)
            Box(
                Modifier
                    .requiredSize(width, height)
                    .graphicsLayer {
                        rotationZ = 90f * turn.shown
                        alpha = turn.alpha()
                    }
                    .then(if (fit.fits) Modifier else Modifier.verticalScroll(rememberScrollState())),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    state.shown,
                    modifier = Modifier.fillMaxWidth(),
                    // 一行居中，多行靠左读起来更顺；没写的（字体、内边距）和 Text 一样取正文样式
                    style = ToolboxTheme.typography.body.merge(
                        base.copy(fontSize = fit.size, textAlign = if (fit.lines == 1) TextAlign.Center else TextAlign.Start),
                    ),
                    color = { fg.value },
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            RotateButton({ fg.value }, actions.onTurn)
            PalettePicker(state, palette.text, actions)
        }
    }
}

/** 淡淡的底：比字淡，不抢字。 */
@Composable
private fun Modifier.faintPill(color: Color): Modifier = clip(ToolboxTheme.shapes.pill).background(color.copy(alpha = 0.08f))

/** 配色：平时只有一个圆点（现在这套），点开是全部几套，选一个就收起。 */
@Composable
private fun PalettePicker(state: TextBoardUiState, fg: Color, actions: TextBoardActions) {
    val label = stringResource(R.string.textboard_palette)
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = state.choosingPalette,
        transitionSpec = { motion.contentSwap() },
        contentAlignment = Alignment.CenterEnd,
        label = "textboard-palette",
    ) { choosing ->
        if (choosing) {
            Row(Modifier.faintPill(fg).padding(horizontal = 4.dp)) {
                BoardPalette.entries.forEach { palette ->
                    PaletteDot(palette, selected = palette == state.palette, fg, onPick = { actions.onPalette(palette) })
                }
            }
        } else {
            val dot = state.palette.colors()
            Box(
                Modifier
                    .size(ToolboxDimens.MinTouchTarget)
                    .semantics { contentDescription = label }
                    .pressable(onClick = actions.onChoosePalette)
                    .faintPill(fg)
                    .drawBehind { drawPaletteDot(dot, fg, 12.dp.toPx()) },
            )
        }
    }
}

/** 「旋转」：每点一次顺时针转 90°。 */
@Composable
private fun RotateButton(currentColor: () -> Color, onClick: () -> Unit) {
    val color = currentColor()
    Row(
        Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(onClick = onClick)
            .faintPill(color)
            .padding(start = 14.dp, end = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = color.copy(alpha = 0.7f)
        Icon(ToolboxIcons.Rotate, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(stringResource(R.string.textboard_rotate), style = ToolboxTheme.typography.secondaryButton, color = tint)
    }
}

/**
 * 一套配色的圆点：左上半是底色，右下半是字色。
 *
 * @param outline 当前展示的字色，用来描边：圆点和页面底色一样时也看得出来。
 */
private fun DrawScope.drawPaletteDot(colors: PaletteColors, outline: Color, radius: Float, selected: Boolean = false) {
    val topLeft = Offset(center.x - radius, center.y - radius)
    val box = Size(radius * 2, radius * 2)
    drawArc(colors.background, 135f, 180f, useCenter = true, topLeft = topLeft, size = box)
    drawArc(colors.text, -45f, 180f, useCenter = true, topLeft = topLeft, size = box)
    drawCircle(outline.copy(alpha = 0.3f), radius, style = Stroke(1.5.dp.toPx()))
    if (selected) drawCircle(outline, radius + 4.5.dp.toPx(), style = Stroke(2.dp.toPx()))
}

/** 可以点的配色圆点，选中的外面多一圈。 */
@Composable
private fun PaletteDot(palette: BoardPalette, selected: Boolean, outline: Color, onPick: () -> Unit) {
    val colors = palette.colors()
    val label = palette.label()
    Box(
        Modifier
            .size(ToolboxDimens.MinTouchTarget)
            .pressable(role = Role.RadioButton, onClick = onPick)
            .semantics {
                contentDescription = label
                this.selected = selected
            }
            .drawBehind { drawPaletteDot(colors, outline, 12.dp.toPx(), selected) },
    )
}

// ── 常用语 ──

/** 常用语：点一句填进输入框（换掉原来打的），回到打字；编辑时每行右边是「删除」。 */
@Composable
private fun PhrasesPage(state: TextBoardUiState, field: TextFieldState, actions: TextBoardActions) {
    val colors = ToolboxTheme.colors
    val typed = field.text.toString().trim()
    val phrases = state.phrases
    ToolScaffold(
        title = stringResource(R.string.textboard_phrases),
        onBack = actions.onType,
        backContentDescription = stringResource(R.string.textboard_phrases_back),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(R.string.textboard_type),
                        onClick = actions.onType,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                secondary = {
                    Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                        SecondaryActionButton(
                            text = stringResource(R.string.textboard_save_phrase),
                            onClick = { actions.onSavePhrase(typed) },
                            enabled = typed.isNotEmpty() && phrases != null && typed !in phrases,
                        )
                        SecondaryActionButton(
                            text = stringResource(if (state.editingPhrases) R.string.textboard_done else R.string.textboard_edit),
                            onClick = { actions.onEditPhrases(!state.editingPhrases) },
                            enabled = !phrases.isNullOrEmpty(),
                        )
                    }
                },
                secondaryMaxFraction = 0.62f,
            )
        },
    ) {
        // 还没读出来（一瞬间）时先不画
        if (phrases != null) ControlCard {
            if (phrases.isEmpty()) {
                Text(
                    stringResource(R.string.textboard_phrases_empty),
                    style = ToolboxTheme.typography.note,
                    color = colors.inkSecondary,
                )
            } else {
                // 删掉一句时下面的滑上来补位
                val fades = rememberRowFades()
                val rowMotion = rememberRowMotion()
                LookaheadScope {
                    val lookahead = this.takeIf { rowMotion }
                    Column {
                        phrases.forEachIndexed { i, phrase ->
                            key(phrase) { fades.MotionRow(lookahead) { PhraseRow(phrase, divider = i > 0, state.editingPhrases, actions) } }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhraseRow(phrase: String, divider: Boolean, editing: Boolean, actions: TextBoardActions) {
    val colors = ToolboxTheme.colors
    val line = colors.background
    val motion = ToolboxTheme.motion
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .drawBehind { if (divider) drawRect(line, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(
                enabled = !editing,
                onClickLabel = stringResource(R.string.textboard_phrase_use),
                onClick = { actions.onPickPhrase(phrase) },
            )
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(phrase, style = ToolboxTheme.typography.cardTitle, color = colors.ink, modifier = Modifier.weight(1f))
        AnimatedVisibility(visible = editing, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
            SmallPillButton(
                text = stringResource(R.string.textboard_delete),
                // 点了「完成」、正在淡出时不算
                onClick = { if (editing) actions.onDeletePhrase(phrase) },
                containerColor = colors.track,
            )
        }
    }
}

// ── 预览 ──

private val PreviewPhrases = listOf(
    "我嗓子哑了，打字跟你说",
    "我听不见，麻烦你打字给我看",
    "请问洗手间在哪里？",
    "不用袋子，谢谢",
    "麻烦在前面路口停一下",
)

private const val PREVIEW_LONG =
    "你好，我预约了今天下午三点的号，但是路上堵车，大概会晚到二十分钟。请问还能看吗？如果不行的话，麻烦帮我改到明天上午，几点都可以。"

@Composable
private fun TextBoardPreviewFrame(state: TextBoardUiState, text: String = "") {
    ToolboxTheme(reducedMotion = true) {
        TextBoardScreen(state, rememberTextFieldState(text), TextBoardActions())
    }
}

// 高 544 是键盘弹出时剩下的高度
@Preview(name = "打字 · 还没打 · 键盘弹出", widthDp = 390, heightDp = 544)
@Composable
private fun TextBoardEmptyPreview() = TextBoardPreviewFrame(TextBoardUiState())

@Preview(name = "打字 · 一句 · 键盘弹出", widthDp = 390, heightDp = 544)
@Composable
private fun TextBoardTypingPreview() = TextBoardPreviewFrame(TextBoardUiState(), PreviewPhrases[0])

@Preview(name = "打字 · 很长 · 键盘弹出", widthDp = 390, heightDp = 544)
@Composable
private fun TextBoardTypingLongPreview() = TextBoardPreviewFrame(TextBoardUiState(), PREVIEW_LONG)

@Preview(name = "打字 · 刚清空 · 360 dp 大字", widthDp = 360, heightDp = 520, fontScale = 1.3f)
@Composable
private fun TextBoardLargeFontPreview() = TextBoardPreviewFrame(TextBoardUiState(canUndo = true))

@Preview(name = "展示 · 竖着", widthDp = 390, heightDp = 844)
@Composable
private fun TextBoardShowPreview() = TextBoardPreviewFrame(TextBoardUiState(showing = true, shown = PreviewPhrases[0]))

@Preview(name = "展示 · 横过来", widthDp = 390, heightDp = 844)
@Composable
private fun TextBoardShowSidewaysPreview() =
    TextBoardPreviewFrame(TextBoardUiState(showing = true, shown = PreviewPhrases[0], turns = 1))

@Preview(name = "展示 · 倒过来 · 深色底", widthDp = 390, heightDp = 844)
@Composable
private fun TextBoardShowFlippedPreview() = TextBoardPreviewFrame(
    TextBoardUiState(showing = true, shown = PreviewPhrases[3], turns = 2, palette = BoardPalette.DARK),
)

@Preview(name = "展示 · 淡黄底 · 选配色", widthDp = 390, heightDp = 844)
@Composable
private fun TextBoardShowYellowPreview() = TextBoardPreviewFrame(
    TextBoardUiState(showing = true, shown = PreviewPhrases[2], palette = BoardPalette.YELLOW, choosingPalette = true),
)

@Preview(name = "展示 · 横过来 · 深色底黄字 · 选配色 · 360 dp 大字", widthDp = 360, heightDp = 760, fontScale = 1.3f)
@Composable
private fun TextBoardShowDarkYellowPreview() = TextBoardPreviewFrame(
    TextBoardUiState(
        showing = true,
        shown = PreviewPhrases[4],
        turns = 1,
        palette = BoardPalette.DARK_YELLOW,
        choosingPalette = true,
    ),
)

@Preview(name = "展示 · 很长", widthDp = 390, heightDp = 844)
@Composable
private fun TextBoardShowLongPreview() = TextBoardPreviewFrame(TextBoardUiState(showing = true, shown = PREVIEW_LONG))

@Preview(name = "常用语", widthDp = 390, heightDp = 844)
@Composable
private fun TextBoardPhrasesPreview() =
    TextBoardPreviewFrame(TextBoardUiState(BoardPage.PHRASES, phrases = PreviewPhrases), "这个多少钱？")

@Preview(name = "常用语 · 编辑 · 360 dp 大字", widthDp = 360, heightDp = 900, fontScale = 1.3f)
@Composable
private fun TextBoardPhrasesEditPreview() =
    TextBoardPreviewFrame(TextBoardUiState(BoardPage.PHRASES, phrases = PreviewPhrases, editingPhrases = true))

@Preview(name = "常用语 · 空", widthDp = 390, heightDp = 844)
@Composable
private fun TextBoardPhrasesEmptyPreview() = TextBoardPreviewFrame(TextBoardUiState(BoardPage.PHRASES, phrases = emptyList()))
