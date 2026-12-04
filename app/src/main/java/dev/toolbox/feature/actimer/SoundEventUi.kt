package dev.toolbox.feature.actimer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.theme.ToolboxTheme
import java.util.Locale
import kotlin.math.abs

// 声学秒表、混响时间、校表仪三页共用的界面小件（三个包都是同一个人维护的，放在声学秒表包里）。

/** 麦克风打不开或中途断了：占主读数区的位置，说明原因，给「重试」。同声级计。 */
@Composable
internal fun MicFailurePanel(failure: MicFailure, onRetry: () -> Unit) {
    InstrumentPanel(
        containerColor = Category.SOUND.color.container,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(
                when (failure) {
                    MicFailure.OPEN_FAILED -> R.string.actimer_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.actimer_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.actimer_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 主读数区里的一段说明：粗体一句、下面一句小字。用于「没有收到声音」「这次作废」之类的状态。 */
@Composable
internal fun PanelNote(title: String, detail: String? = null) {
    val category = Category.SOUND.color
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = ToolboxTheme.typography.bodyStrong, color = category.content)
        if (detail != null) {
            Text(detail, style = ToolboxTheme.typography.label, color = category.onContainerSecondary)
        }
    }
}

/** 数字静音（麦克风送来的全是 0）：不给读数，说明可能的原因。 */
@Composable
internal fun NoSignalNote() = PanelNote(
    title = stringResource(R.string.actimer_no_signal),
    detail = stringResource(R.string.actimer_no_signal_hint),
)

/** 固定小数位，负号用 U+2212。 */
internal fun formatFixed(value: Double, decimals: Int): String =
    String.format(Locale.ROOT, "%.${decimals}f", value).replace('-', '−')

/** 带符号（正数前面加「+」，负号用 U+2212），固定小数位；四舍五入后是 0 时不带符号。 */
internal fun formatSigned(value: Double, decimals: Int): String {
    val text = String.format(Locale.ROOT, "%.${decimals}f", abs(value))
    val zero = text.all { it == '0' || it == '.' }
    return when {
        zero -> text
        value < 0 -> "−$text"
        else -> "+$text"
    }
}
