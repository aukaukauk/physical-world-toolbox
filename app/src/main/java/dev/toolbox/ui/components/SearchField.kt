package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 搜索输入框，搜索页、传感器列表、蓝牙筛选共用。和首页的圆形搜索按钮、数据源列表行同一套样子（白底、全圆角、48 高、无描边无阴影），
 * 左边放大镜，右边有字时一个浅灰小圆的清空按钮（看起来 32，点击区 48）。不是 Material 的搜索栏。
 *
 * 用 [TextFieldState]：输入法组合输入（拼音还没上屏）时，组合中的字母也算在文字里，边打边出结果。
 *
 * @param containerColor 放在白卡片里时传 `colors.background`。
 * @param onSearchAction 键盘上的「搜索」键：收起键盘。
 */
@Composable
fun SearchField(
    state: TextFieldState,
    placeholder: String,
    onClear: () -> Unit,
    onSearchAction: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = ToolboxTheme.colors.card,
    focusRequester: FocusRequester? = null,
) {
    val colors = ToolboxTheme.colors
    val textStyle = ToolboxTheme.typography.segment.copy(color = colors.ink)
    BasicTextField(
        state = state,
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .semantics { contentDescription = placeholder },
        textStyle = textStyle,
        cursorBrush = SolidColor(colors.ink),
        lineLimits = TextFieldLineLimits.SingleLine,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Search,
            autoCorrectEnabled = false,
        ),
        onKeyboardAction = { onSearchAction() },
        decorator = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(containerColor, ToolboxTheme.shapes.pill)
                    .heightIn(min = ToolboxDimens.MinTouchTarget)
                    .padding(start = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = ToolboxIcons.Search,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(20.dp),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (state.text.isEmpty()) {
                        Text(placeholder, style = textStyle, color = colors.inkSecondary, maxLines = 1)
                    }
                    innerTextField()
                }
                if (state.text.isNotEmpty()) {
                    CircleIconButton(
                        icon = ToolboxIcons.Close,
                        onClick = onClear,
                        contentDescription = stringResource(R.string.ui_field_clear),
                        containerColor = colors.track,
                        size = 32.dp,
                        iconSize = 16.dp,
                    )
                } else {
                    Spacer(Modifier.width(6.dp))
                }
            }
        },
    )
}

/** 同上，自己拿着文字，每次改动回调 [onQuery]；清空和键盘上的「搜索」都收起键盘。 */
@Composable
fun SearchField(query: String, onQuery: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, containerColor: Color = ToolboxTheme.colors.card) {
    val field = rememberFieldText(query, onText = onQuery)
    val focus = LocalFocusManager.current
    SearchField(
        state = field,
        placeholder = placeholder,
        onClear = {
            field.clearText()
            focus.clearFocus()
        },
        onSearchAction = { focus.clearFocus() },
        modifier = modifier.fillMaxWidth(),
        containerColor = containerColor,
    )
}
