package dev.toolbox.feature.irlibrary

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.components.ToolField
import dev.toolbox.ui.components.rememberFieldText
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 一行名字输入：上面一个小标题，下面浅灰底的框；空着时框里淡淡地写 [placeholder]。
 * 输入框自己持有文字，每次改动回调 [onText]；要换一份初始文字（换了选中的键、存好清空）时，调用方用 `key` 重建它。
 *
 * @param maxLength 最多能输入几个字符。
 */
@Composable
internal fun IrNameField(
    label: String,
    text: String,
    placeholder: String,
    onText: (String) -> Unit,
    maxLength: Int,
    modifier: Modifier = Modifier,
) = Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(
        label,
        style = ToolboxTheme.typography.label,
        color = ToolboxTheme.colors.inkSecondary,
        modifier = Modifier.clearAndSetSemantics {},
    )
    ToolField(
        field = rememberFieldText(text, onText = onText),
        description = label,
        hint = placeholder,
        transformation = InputTransformation.maxLengthReject(maxLength),
        keyboard = KeyboardOptions(imeAction = ImeAction.Done),
        containerColor = ToolboxTheme.colors.background,
    )
}
