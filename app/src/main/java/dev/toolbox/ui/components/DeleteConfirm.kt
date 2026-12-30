package dev.toolbox.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 删除前再问一次：标题是问句，下面一个「删除」。删记录、脚本、特征、红外文件共用。放在铺满整屏的容器里
 * （`ToolScaffold` 的 overlay）；叠在别的弹层上时写在它后面，取消后那一层还在。
 */
@Composable
fun DeleteConfirm(visible: Boolean, question: String, onDelete: () -> Unit, onDismiss: () -> Unit) {
    // 落下去的途中写的还是刚才那一句
    val shown = rememberLastNonNull(question.takeIf { visible }) ?: question
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = ToolboxTheme.colors.track,
        title = shown,
        closeContentDescription = stringResource(R.string.ui_delete_cancel),
    ) {
        // 收起途中再点不算，免得删两次
        PrimaryActionButton(stringResource(R.string.ui_delete), { if (visible) onDelete() }, Modifier.fillMaxWidth(), active = true)
    }
}
