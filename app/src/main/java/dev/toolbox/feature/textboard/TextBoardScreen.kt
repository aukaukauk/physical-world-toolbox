package dev.toolbox.feature.textboard

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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
import dev.toolbox.ui.components.ImmersiveMode
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolTopBar
import dev.toolbox.ui.components.WindowBrightness
import dev.toolbox.ui.components.pressable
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
    val vm = appViewModel { TextBoardViewModel(PreferencesPhraseStore(appContext), defaults) }
    val state by vm.state.collectAsStateWithLifecycle()
    val field = rememberTextFieldState()

    // 只有展示时调到最亮、隐藏系统栏、保持亮屏
    WindowBrightness(1f.takeIf { state.showing })
    ImmersiveMode(state.showing)
    KeepScreenOn(state.showing)
    BackHandler(enabled = state.showing || state.page == BoardPage.PHRASES) { vm.back() }

    TextBoardScreen(
        state = state,
        field = field,
        actions = TextBoardActions(
            onBack = nav::back,
            onShow = vm::show,
            onExitShow = vm::exitToTyping,
            onTurn = vm::turn,
            onInvert = vm::invert,
            onClear = {
                vm.onCleared(field.text.toString())
                field.clearText()
            },
            onUndo = { vm.undoClear()?.let(field::setTextAndPlaceCursorAtEnd) },
            onPhrases = vm::openPhrases,
            onType = vm::closePhrases,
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
    val onInvert: () -> Unit = {},
    val onClear: () -> Unit = {},
    val onUndo: () -> Unit = {},
    val onPhrases: () -> Unit = {},
    val onType: () -> Unit = {},
    val onSavePhrase: (String) -> Unit = {},
    val onEditPhrases: (Boolean) -> Unit = {},
    val onDeletePhrase: (String) -> Unit = {},
)

/**
 * 大字板页面（无状态）：打字代替说话，字撑满屏幕给对方看。
 * 展示盖在打字页、常用语上面淡入淡出，下面那一页一直在，退出时不用重新排。
 */
@Composable
fun TextBoardScreen(
    state: TextBoardUiState,
    field: TextFieldState,
    actions: TextBoardActions,
    modifier: Modifier = Modifier,
) {
    val motion = ToolboxTheme.motion
    Box(
        modifier
            .fillMaxSize()
            .background(ToolboxTheme.colors.background),
    ) {
        AnimatedContent(
            targetState = state.page,
            transitionSpec = { motion.contentSwap() },
            label = "textboard-page",
        ) { page ->
            when (page) {
                BoardPage.TYPE -> TypePage(state, field, actions)
                BoardPage.PHRASES -> PhrasesPage(state, field, actions)
            }
        }
        AnimatedVisibility(visible = state.showing, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
            ShowPage(state, actions)
        }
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
private fun TypePage(state: TextBoardUiState, field: TextFieldState, actions: TextBoardActions) {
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
    val category = Category.LIGHT_COLOR.color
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
            BigTextField(field, focusRequester, Modifier.weight(1f))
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
            title = stringResource(R.string.textboard_info_title),
            closeContentDescription = stringResource(R.string.textboard_close_info),
            rows = listOf(
                InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.textboard_info_does)),
                InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.textboard_info_range)),
                InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.textboard_info_caution)),
                InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.textboard_info_failure)),
            ),
        )
    }
}

/** 黄色卡片，整块都是输入框。最小字号还放不下时在框里滚动。 */
@Composable
private fun BigTextField(field: TextFieldState, focusRequester: FocusRequester, modifier: Modifier = Modifier) {
    val category = Category.LIGHT_COLOR.color
    val ink = ToolboxTheme.colors.ink
    val description = stringResource(R.string.textboard_field)
    val placeholder = stringResource(R.string.textboard_placeholder)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.panel)
            .background(category.container)
            .padding(ToolboxDimens.PanelPadding),
    ) {
        val text = field.text.toString()
        // 光标要占一点宽度，留出来，免得字号刚好时多折一行
        val fit = rememberBigTextFit(text.ifEmpty { placeholder }, BigStyle, maxWidth - 4.dp, maxHeight)
        val style = BigStyle.copy(fontSize = fit.size)
        if (text.isEmpty()) {
            Text(
                placeholder,
                style = style,
                color = category.onContainerSecondary.copy(alpha = 0.4f),
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        BasicTextField(
            state = field,
            inputTransformation = InputTransformation.maxLength(MAX_TEXT),
            textStyle = style.copy(color = ink),
            cursorBrush = SolidColor(ink),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(focusRequester)
                .semantics { contentDescription = description },
        )
    }
}

// ── 展示 ──

/**
 * 全屏展示：白底黑字（或反过来），点字的地方回去打字；右下角「转向」「反色」两个淡淡的按钮，给拿手机的人用，不跟着转。
 * 黑白不跟主题：对方要看得最清楚。
 */
@Composable
private fun ShowPage(state: TextBoardUiState, actions: TextBoardActions) {
    val bg = if (state.inverted) Color.Black else Color.White
    val fg = if (state.inverted) Color.White else Color.Black
    Column(
        Modifier
            .fillMaxSize()
            .background(bg)
            // 整屏不做按下缩放
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClickLabel = stringResource(R.string.textboard_exit_show),
                onClick = actions.onExitShow,
            )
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
            val sideways = state.turns % 2 == 1
            val width = if (sideways) maxHeight else maxWidth
            val height = if (sideways) maxWidth else maxHeight
            val base = BigStyle.headingLineBreak()
            val fit = rememberBigTextFit(state.shown, base, width, height)
            Box(
                Modifier
                    .requiredSize(width, height)
                    .graphicsLayer { rotationZ = 90f * state.turns }
                    .then(if (fit.fits) Modifier else Modifier.verticalScroll(rememberScrollState())),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    state.shown,
                    style = base.copy(fontSize = fit.size),
                    color = fg,
                    // 一行居中，多行靠左读起来更顺
                    textAlign = if (fit.lines == 1) TextAlign.Center else TextAlign.Start,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Row(
            Modifier
                .align(Alignment.End)
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FaintButton(stringResource(R.string.textboard_turn), fg, actions.onTurn)
            FaintButton(stringResource(R.string.textboard_invert), fg, actions.onInvert)
        }
    }
}

/** 展示页的按钮：很淡，不抢字。 */
@Composable
private fun FaintButton(text: String, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(onClick = onClick)
            .clip(ToolboxTheme.shapes.pill)
            .background(color.copy(alpha = 0.06f))
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = ToolboxTheme.typography.secondaryButton, color = color.copy(alpha = 0.55f))
    }
}

// ── 常用语 ──

/** 常用语：点一句直接全屏展示；编辑时每行右边是「删除」。 */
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
                Column {
                    phrases.forEachIndexed { i, phrase -> PhraseRow(phrase, divider = i > 0, state.editingPhrases, actions) }
                }
            }
        }
    }
}

@Composable
private fun PhraseRow(phrase: String, divider: Boolean, editing: Boolean, actions: TextBoardActions) {
    val colors = ToolboxTheme.colors
    val line = colors.background
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .drawBehind { if (divider) drawRect(line, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .pressable(
                enabled = !editing,
                onClickLabel = stringResource(R.string.textboard_phrase_show),
                onClick = { actions.onShow(phrase) },
            )
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(phrase, style = ToolboxTheme.typography.cardTitle, color = colors.ink, modifier = Modifier.weight(1f))
        if (editing) {
            SmallPillButton(
                text = stringResource(R.string.textboard_delete),
                onClick = { actions.onDeletePhrase(phrase) },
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

@Preview(name = "展示 · 倒过来 · 反色", widthDp = 390, heightDp = 844)
@Composable
private fun TextBoardShowFlippedPreview() =
    TextBoardPreviewFrame(TextBoardUiState(showing = true, shown = PreviewPhrases[3], turns = 2, inverted = true))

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
