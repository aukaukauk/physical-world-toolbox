package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 工具页的输入框：圆角块、占位字，右边空着时是粘贴、有字时是清空（[PasteClearButton]）。全应用共用这一种样子，
 * 直接放在页面上是白底；放在白卡片里时 [containerColor] 传 `colors.background`，否则看不见。
 *
 * 多行时在给它的高度里从上往下写；单行按完成键收起键盘。整块底都算输入框，点哪里都能开始打字。
 *
 * @param description 读屏念的名称。
 * @param lead 写在框里左边的名称（「服务」），和内容同一行。
 * @param paste 为 false 时右边没有粘贴和清空。
 * @param onDone 单行时按键盘上的完成键；为 null 时收起键盘。
 */
@Composable
fun ToolField(
    field: TextFieldState,
    description: String,
    modifier: Modifier = Modifier,
    hint: String = "",
    lead: String? = null,
    lineLimits: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
    keyboard: KeyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
    transformation: InputTransformation? = null,
    containerColor: Color = ToolboxTheme.colors.card,
    textStyle: TextStyle = ToolboxTheme.typography.cardTitle,
    readOnly: Boolean = false,
    paste: Boolean = true,
    onDone: (() -> Unit)? = null,
) {
    val colors = ToolboxTheme.colors
    val focus = LocalFocusManager.current
    val single = lineLimits == TextFieldLineLimits.SingleLine
    BasicTextField(
        state = field,
        readOnly = readOnly,
        inputTransformation = transformation,
        textStyle = textStyle.copy(color = colors.ink),
        lineLimits = lineLimits,
        cursorBrush = SolidColor(colors.ink),
        keyboardOptions = keyboard,
        onKeyboardAction = if (single || onDone != null) KeyboardActionHandler { if (onDone != null) onDone() else focus.clearFocus() } else null,
        decorator = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(containerColor, ToolboxTheme.shapes.card)
                    .heightIn(min = 52.dp),
                contentAlignment = if (single) Alignment.CenterStart else Alignment.TopStart,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 18.dp, end = if (paste) PasteClearWidth else 18.dp, top = 14.dp, bottom = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (lead != null) Text(lead, Modifier.clearAndSetSemantics { }, style = textStyle, color = colors.inkSecondary)
                    Box(Modifier.weight(1f)) {
                        if (field.text.isEmpty()) {
                            Text(
                                hint,
                                style = textStyle,
                                color = colors.inkSecondary,
                                maxLines = if (single) 1 else Int.MAX_VALUE,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                }
                if (paste) {
                    PasteClearButton(field, Modifier.align(Alignment.TopEnd), enabled = !readOnly, singleLine = single, transformation = transformation)
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = description },
    )
}

/**
 * 从 [initial] 开始、每次改动回调 [onText] 的输入框内容。要换一份初始文字时由调用方用 `key` 重建。
 *
 * [saveable] 为 false 时内容不进页面保存状态：密码不该写进系统保存的状态里，很长的文字会超出它的上限。
 */
@Composable
fun rememberFieldText(initial: String, saveable: Boolean = true, onText: (String) -> Unit): TextFieldState {
    val field = if (saveable) rememberTextFieldState(initial) else remember { TextFieldState(initial) }
    val update by rememberUpdatedState(onText)
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    return field
}

@Preview(name = "输入框", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ToolFieldPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            ToolField(TextFieldState(), "网络名称", hint = "网络名称")
            ToolField(TextFieldState("第一行\n第二行"), "内容", lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6))
            ControlCard {
                ToolField(TextFieldState("180F"), "服务", lead = "服务", containerColor = ToolboxTheme.colors.background)
            }
        }
    }
}

/** 输入框下面的一行出错说明，出来时读屏会念。 */
@Composable
internal fun InputError(text: String) {
    Text(
        text,
        style = ToolboxTheme.typography.label,
        color = ToolboxTheme.colors.alert,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** 边输入边整理：打字、粘贴后的内容换成 [clean] 的结果（只留能用的字符、限制长度），没变就不动。 */
internal class CleanInput(private val clean: (String) -> String) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val cleaned = clean(original)
        if (cleaned != original) replace(0, length, cleaned)
    }
}
