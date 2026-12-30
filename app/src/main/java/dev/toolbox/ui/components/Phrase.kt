package dev.toolbox.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import java.util.Locale

/** 带占位符（`%s`）的文案，参数是已经格式化好的字：`phrase("98")` 写成「98 Hz」。 */
internal class Phrase(private val pattern: String) {
    operator fun invoke(vararg args: String): String = String.format(Locale.ROOT, pattern, *args)
}

/** 给一直在变的读数拼「峰值 98 Hz」「+4 dB」这类字：字在组合外面才拼，不带着页面重组。 */
@Composable
internal fun rememberPhrase(@StringRes id: Int): Phrase {
    val pattern = stringResource(id)
    return remember(pattern) { Phrase(pattern) }
}
