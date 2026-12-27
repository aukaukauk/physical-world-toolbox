package dev.toolbox.feature.hid

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.feature.blescan.MenuRow
import dev.toolbox.feature.blescan.RowsTile
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SignalList
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.scrollEdgeFade
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * 蓝牙键鼠「脚本」这一档：方形里是选中的脚本全文和「运行」，下面选脚本；点纸面进编辑页。
 */

/** 脚本这一档和编辑页的回调。 */
class ScriptActions(
    val onToggle: (List<DuckyLine>) -> Unit = {},
    val onContinue: () -> Unit = {},
    val onSelect: (String) -> Unit = {},
    val onNew: () -> Unit = {},
    val onImport: () -> Unit = {},
    val onEdit: () -> Unit = {},
    val onDraftName: (String) -> Unit = {},
    val onDraftText: (String) -> Unit = {},
    val onFinishEdit: () -> Unit = {},
    val onExport: (name: String) -> Unit = {},
    val onDelete: () -> Unit = {},
)

/** 选中的脚本和「运行」。跑的时候标着做到哪一行，点纸面不进编辑。 */
@Composable
internal fun ScriptArea(scripts: ScriptsUiState, line: Int?, waiting: Boolean, actions: ScriptActions) {
    val current = scripts.current
    val lines = current?.lines.orEmpty()
    val running = line != null
    val unknown = firstUnknown(lines)
    Column(Modifier.fillMaxSize().padding(StageInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(ToolboxTheme.shapes.tile)
                .background(ToolboxTheme.colors.card)
                .pressable(enabled = scripts.loaded && !running, onClickLabel = stringResource(R.string.hid_script_edit), onClick = actions.onEdit),
        ) {
            PanelSwap(target = current, key = { it?.name }, modifier = Modifier.fillMaxSize(), label = "hid-script") { shown ->
                when {
                    shown != null && shown.lines.isNotEmpty() -> ScriptPaper(shown.lines, line.takeIf { shown == current })
                    scripts.loaded -> Text(
                        stringResource(if (shown == null) R.string.hid_script_none else R.string.hid_script_blank),
                        style = ToolboxTheme.typography.unitMedium,
                        color = ToolboxTheme.colors.inkSecondary,
                        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 18.dp),
                    )
                    else -> Box(Modifier.fillMaxSize())
                }
            }
        }
        ToolActionRow(
            primary = {
                PrimaryActionButton(
                    text = when {
                        waiting -> stringResource(R.string.hid_script_continue)
                        line != null -> stringResource(R.string.hid_typing_stop, line + 1, lines.size)
                        unknown != null -> stringResource(R.string.hid_script_unknown_line, unknown + 1)
                        else -> stringResource(R.string.hid_script_run)
                    },
                    onClick = { if (waiting) actions.onContinue() else actions.onToggle(lines) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = running || canRun(lines),
                    // 进度的数字直接换，不过渡
                    textKey = listOf(running, waiting, unknown != null),
                )
            },
            secondary = if (waiting) ({ SecondaryActionButton(stringResource(R.string.hid_stop), { actions.onToggle(lines) }) }) else null,
        )
    }
}

/** 脚本全文，一行一条，长的折行。注释和做过的行变淡，正在做的那一行垫一块分类色；跑起来时自己滚到那一行。 */
@Composable
private fun ScriptPaper(lines: List<DuckyLine>, line: Int?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val list = rememberLazyListState()
    val unknown = firstUnknown(lines)
    LaunchedEffect(line, unknown) {
        // 不能运行时直接滚到有问题的那一行
        (line ?: unknown)?.let { list.animateScrollToItem((it - LINES_ABOVE).coerceAtLeast(0)) }
    }
    LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize().scrollEdgeFade(list, colors.card),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
    ) {
        itemsIndexed(lines) { i, item ->
            val quiet = item.op == DuckyOp.Note || item.op == DuckyOp.Skipped || (line != null && i < line)
            val mark = markText(item)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(ToolboxTheme.shapes.pill)
                    .then(if (i == line) Modifier.background(Category.WIRELESS.color.container) else Modifier)
                    .padding(horizontal = 12.dp, vertical = 1.5.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    item.source,
                    Modifier.weight(1f).alignByBaseline(),
                    style = typography.bodyStrong,
                    color = if (quiet) colors.inkSecondary.copy(alpha = 0.6f) else colors.ink,
                )
                if (mark != null) {
                    Text(
                        stringResource(mark),
                        Modifier.alignByBaseline(),
                        style = typography.label,
                        color = if (item.op == DuckyOp.Unknown) colors.alert else colors.inkSecondary,
                    )
                }
            }
        }
    }
}

/** 正在做的那一行上面至少留几行。 */
private const val LINES_ABOVE = 3

/** 写在行尾的话：不会照着做的行才有。 */
@StringRes
private fun markText(line: DuckyLine): Int? = when {
    line.op == DuckyOp.Skipped -> R.string.hid_script_skipped
    line.op == DuckyOp.Unknown -> R.string.hid_script_unknown
    line.partial -> R.string.hid_script_partial
    else -> null
}

/** 全部脚本，点一份就换上去；跑的时候不能换。 */
@Composable
internal fun ScriptList(scripts: ScriptsUiState, enabled: Boolean, onSelect: (String) -> Unit) {
    if (scripts.scripts.isEmpty()) return
    SignalList {
        scripts.scripts.forEach { script ->
            key(script.name) { ScriptRow(script, chosen = script.name == scripts.selected, enabled = enabled) { onSelect(script.name) } }
        }
    }
}

/** 一份脚本：名称，下面是那个快捷键或者一共几行；选中的右边打勾。 */
@Composable
private fun ScriptRow(script: HidScript, chosen: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val caption = singleAction(script.lines) ?: stringResource(R.string.hid_script_lines, script.lines.size)
    val description = stringResource(R.string.hid_host_description, script.name, caption)
    Row(
        modifier = Modifier
            .pressable(enabled = enabled, onClick = onClick)
            .semantics {
                contentDescription = description
                selected = chosen
            }
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(script.name, style = typography.cardTitle, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(caption, style = typography.label, color = colors.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (chosen) {
            Canvas(Modifier.size(20.dp)) {
                val tick = Path().apply {
                    moveTo(size.width * 0.1f, size.height * 0.55f)
                    lineTo(size.width * 0.4f, size.height * 0.82f)
                    lineTo(size.width * 0.92f, size.height * 0.2f)
                }
                drawPath(tick, colors.ink, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

// ── 编辑 ──

/** 编辑一份脚本：上面写内容，下面写名称。文字由输入框自己拿着，改一次回调一次。 */
@Composable
internal fun ScriptEditor(draft: ScriptDraft, actions: ScriptActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(Category.WIRELESS.color.container, contentPadding = PaddingValues(StageInset)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(EditorHeight)
                .clip(ToolboxTheme.shapes.tile)
                .background(colors.card)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) { key(draft.id) { DraftText(draft.text, actions.onDraftText) } }
    }
    Column(Modifier.whiteTile().padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.hid_script_name), Modifier.clearAndSetSemantics {}, style = typography.label, color = colors.inkSecondary)
        key(draft.id) { DraftName(draft.name, actions.onDraftName) }
    }
}

private val EditorHeight = 330.dp

@Composable
private fun DraftText(initial: String, onText: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    // 行距和「运行」上面的全文差不多
    val style = ToolboxTheme.typography.bodyStrong.copy(lineHeight = 1.4.em)
    val field = rememberTextFieldState(initial)
    val update by rememberUpdatedState(onText)
    val description = stringResource(R.string.hid_script_text)
    LaunchedEffect(field) { snapshotFlow { field.text.toString() }.collect { update(it) } }
    if (field.text.isEmpty()) Text(stringResource(R.string.hid_script_hint), style = style, color = colors.inkSecondary.copy(alpha = 0.6f))
    BasicTextField(
        state = field,
        textStyle = style.copy(color = colors.ink),
        lineLimits = TextFieldLineLimits.MultiLine(),
        cursorBrush = SolidColor(colors.ink),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Text),
        // 点框里哪儿都能开始写
        modifier = Modifier.fillMaxSize().semantics { contentDescription = description },
    )
}

@Composable
private fun DraftName(initial: String, onName: (String) -> Unit) {
    val colors = ToolboxTheme.colors
    val style = ToolboxTheme.typography.unitMedium
    val field = rememberTextFieldState(initial)
    val update by rememberUpdatedState(onName)
    val description = stringResource(R.string.hid_script_name)
    val focus = LocalFocusManager.current
    LaunchedEffect(field) { snapshotFlow { field.text.toString() }.collect { update(it) } }
    Box {
        if (field.text.isEmpty()) Text(stringResource(R.string.hid_script_untitled), style = style, color = colors.inkSecondary.copy(alpha = 0.6f))
        BasicTextField(
            state = field,
            inputTransformation = InputTransformation.maxLengthTrim(MAX_SCRIPT_NAME),
            textStyle = style.copy(color = colors.ink),
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            onKeyboardAction = { focus.clearFocus() },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = description },
        )
    }
}

// ── 卡片菜单 ──

/** 从底下升起的两种菜单：往列表里加一份，对正在编辑的这一份做别的事。 */
internal enum class ScriptSheet(@StringRes val title: Int) { ADD(R.string.hid_script_add), MORE(R.string.hid_script_more) }

@Composable
internal fun ScriptMenu(open: ScriptSheet?, draftName: String, actions: ScriptActions, onDismiss: () -> Unit) {
    // 收起的过程中照旧画刚才那一种
    val shown = rememberLastNonNull(open) ?: return
    ToolSheet(
        visible = open != null,
        onDismiss = onDismiss,
        accentColor = Category.WIRELESS.color.container,
        title = stringResource(shown.title),
        closeContentDescription = stringResource(R.string.hid_script_close),
    ) {
        RowsTile {
            when (shown) {
                ScriptSheet.ADD -> {
                    MenuRow(stringResource(R.string.hid_script_write)) { onDismiss(); actions.onNew() }
                    MenuRow(stringResource(R.string.hid_script_import)) { onDismiss(); actions.onImport() }
                }
                ScriptSheet.MORE -> {
                    val name = cleanScriptName(draftName).ifEmpty { stringResource(R.string.hid_script_untitled) }
                    MenuRow(stringResource(R.string.hid_script_export)) { onDismiss(); actions.onExport(name) }
                    MenuRow(stringResource(R.string.hid_script_delete)) { onDismiss(); actions.onDelete() }
                }
            }
        }
    }
}

/** 编辑页底部：「完成」和「更多」。 */
@Composable
internal fun EditorBar(actions: ScriptActions, onMore: () -> Unit) = ToolActionRow(
    primary = { PrimaryActionButton(stringResource(R.string.hid_script_done), actions.onFinishEdit, Modifier.fillMaxWidth()) },
    secondary = { SecondaryActionButton(stringResource(R.string.hid_script_more), onMore) },
    spacing = ToolboxDimens.GridGap,
)

@StringRes
internal fun noticeText(notice: ScriptNotice): Int = when (notice) {
    ScriptNotice.NOT_TEXT -> R.string.hid_script_not_text
    ScriptNotice.TOO_BIG -> R.string.hid_script_too_big
    ScriptNotice.UNREADABLE -> R.string.hid_script_unreadable
    ScriptNotice.NO_PICKER -> R.string.hid_script_no_picker
    ScriptNotice.NOT_SAVED -> R.string.hid_script_not_saved
    ScriptNotice.NOT_EXPORTED -> R.string.hid_script_not_exported
}
