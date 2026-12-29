package dev.toolbox.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import dev.toolbox.core.Phrase

/**
 * 带占位符的字符串资源，给一直在变的读数拼「峰值 98 Hz」「+4 dB」这类字用：`phrase(数字)`，数字先自己格式化好。
 *
 * 写出来和 `resources.getString(id, …)` 一样。后者每次都走 `String.format`，读数一秒变几十次时要占主线程的百分之五到十。
 */
@Composable
internal fun rememberPhrase(@StringRes id: Int): Phrase {
    val pattern = stringResource(id)
    return remember(pattern) { Phrase(pattern) }
}
