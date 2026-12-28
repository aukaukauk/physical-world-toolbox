package dev.toolbox.ui.components

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxTheme

/** 输入框右边给 [PasteClearButton] 留多宽。按钮不在时也留着，文字不会忽然重排。 */
val PasteClearWidth = 48.dp

/** 单行输入框的高度，也是按钮默认的高度：多行时按钮放在右上角，正好对着第一行。 */
private val FieldHeight = 52.dp

private enum class FieldAction { PASTE, CLEAR }

/**
 * 输入框右边的小图标：空着、剪贴板里又有文字时是「粘贴」，有内容时在同一个位置变成「清空」。剪贴板里没有文字时什么也不画。
 *
 * 放在输入框外层 `Box` 的右上角（[Alignment.TopEnd]），文字那边留出 [PasteClearWidth]。
 * 只在点的时候读剪贴板的内容，平时只看里面有没有文字；Android 12 起，点了以后系统会自己提示一句。
 *
 * @param clearable 有内容时给不给「清空」。页面上另有清空按钮，或者内容很长、误点了可惜时传 false。
 * @param singleLine 单行输入框：粘贴时去掉换行，见 [pastedText]。
 * @param transformation 输入框的 `inputTransformation`。用代码改内容时系统不会过它，粘贴时要自己过一遍。
 */
@Composable
fun PasteClearButton(
    field: TextFieldState,
    modifier: Modifier = Modifier,
    height: Dp = FieldHeight,
    enabled: Boolean = true,
    clearable: Boolean = true,
    singleLine: Boolean = false,
    transformation: InputTransformation? = null,
) {
    val clipboard = rememberTextClipboard()
    val empty by remember(field) { derivedStateOf { field.text.isEmpty() } }
    val action = when {
        !enabled -> null
        empty -> FieldAction.PASTE.takeIf { clipboard.hasText }
        else -> FieldAction.CLEAR.takeIf { clearable }
    }
    val swap = rememberValueSwap(action, action)
    val label = when (action) {
        FieldAction.PASTE -> stringResource(R.string.ui_field_paste)
        FieldAction.CLEAR -> stringResource(R.string.ui_field_clear)
        null -> null
    }
    val click = if (label == null) {
        Modifier
    } else {
        Modifier
            .pressable {
                if (action == FieldAction.CLEAR) field.clearText() else clipboard.read()?.let { field.paste(pastedText(it, singleLine), transformation) }
            }
            .semantics { contentDescription = label }
    }
    Box(modifier.width(PasteClearWidth).height(height).then(click), contentAlignment = Alignment.Center) {
        swap.shown?.let {
            Icon(
                imageVector = if (it == FieldAction.PASTE) ToolboxIcons.Paste else ToolboxIcons.Close,
                contentDescription = null,
                tint = ToolboxTheme.colors.inkSecondary,
                modifier = Modifier.size(22.dp).graphicsLayer { alpha = swap.alpha() },
            )
        }
    }
}

/** 粘进输入框的文字。单行输入框去掉头尾的换行，中间的换成空格；空格本身不动，Wi-Fi 密码里可能就有。 */
internal fun pastedText(raw: String, singleLine: Boolean): String =
    if (singleLine) raw.trim('\r', '\n').replace(LineBreaks, " ") else raw

private val LineBreaks = Regex("[\\r\\n]+")

private fun TextFieldState.paste(text: String, transformation: InputTransformation?) {
    edit {
        replace(0, length, text)
        if (transformation != null) with(transformation) { transformInput() }
        placeCursorAtEnd()
    }
}

private class TextClipboard(private val manager: ClipboardManager?, preview: Boolean) {
    var hasText by mutableStateOf(preview || check())
        private set

    fun refresh() {
        hasText = check()
    }

    /** 只看说明，不读内容：读内容才会触发系统的提示。 */
    private fun check(): Boolean = manager?.primaryClipDescription?.hasMimeType("text/*") == true

    fun read(): String? = manager?.primaryClip
        ?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)
        ?.text
        ?.toString()
        ?.takeIf { it.isNotEmpty() }
}

/** 剪贴板里有没有文字，变了会跟着更新。没有焦点的窗口看不到剪贴板，所以从别的应用回来时再看一次。预览里当作有。 */
@Composable
private fun rememberTextClipboard(): TextClipboard {
    val preview = LocalInspectionMode.current
    val context = LocalContext.current
    val manager = remember(context) { if (preview) null else context.getSystemService(ClipboardManager::class.java) }
    val clipboard = remember(manager) { TextClipboard(manager, preview) }
    if (preview) return clipboard
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(clipboard, focused) { if (focused) clipboard.refresh() }
    DisposableEffect(clipboard) {
        val listener = ClipboardManager.OnPrimaryClipChangedListener { clipboard.refresh() }
        manager?.addPrimaryClipChangedListener(listener)
        onDispose { manager?.removePrimaryClipChangedListener(listener) }
    }
    return clipboard
}
