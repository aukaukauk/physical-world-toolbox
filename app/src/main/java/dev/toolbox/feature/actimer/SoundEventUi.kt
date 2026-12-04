package dev.toolbox.feature.actimer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionUiState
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

/** 主读数区的位置上放什么：权限提示、麦克风出错面板、读数区。按种类过渡（[MicPanelSwitch]）。 */
internal sealed interface MicPanelSlot {
    data class Permission(val permission: PermissionUiState) : MicPanelSlot
    data class Failure(val failure: MicFailure) : MicPanelSlot
    data object Reading : MicPanelSlot

    companion object {
        fun of(permission: PermissionUiState, failure: MicFailure?): MicPanelSlot = when {
            !permission.isReady -> Permission(permission)
            failure != null -> Failure(failure)
            else -> Reading
        }
    }
}

/**
 * 主读数区的位置：没有权限时是权限提示，麦克风出错时是出错面板，否则是 [reading]。
 * 几种之间换的时候旧的淡出、新的淡入，高度平滑过渡（[dev.toolbox.ui.theme.ToolboxMotion.contentSwap]）；
 * 只按种类换，读数、计时文字变化不触发过渡。
 */
@Composable
internal fun MicPanelSwitch(
    permission: PermissionUiState,
    failure: MicFailure?,
    rationale: String,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    label: String,
    reading: @Composable () -> Unit,
) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = MicPanelSlot.of(permission, failure),
        modifier = Modifier.fillMaxWidth(),
        transitionSpec = { motion.contentSwap() },
        contentKey = { it::class },
        label = label,
    ) { slot ->
        when (slot) {
            is MicPanelSlot.Permission -> PermissionPrompt(
                state = slot.permission,
                rationale = rationale,
                onAction = onPermissionAction,
                containerColor = Category.SOUND.color.container,
            )
            is MicPanelSlot.Failure -> MicFailurePanel(slot.failure, onRetry)
            MicPanelSlot.Reading -> reading()
        }
    }
}

/** 主读数区下面那段说明的内容；[key] 是说明的种类，换种类时才过渡，同一种里的文字（拍数、秒数）直接更新。 */
internal data class PanelNoteText(val key: Any, val title: String, val detail: String? = null)

/** 主读数区下面的那段说明：换一种说明时旧的淡出、新的淡入，高度平滑过渡。 */
@Composable
internal fun SwappingPanelNote(note: PanelNoteText, label: String) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = note,
        modifier = Modifier.fillMaxWidth(),
        transitionSpec = { motion.contentSwap() },
        contentKey = { it.key },
        label = label,
    ) { PanelNote(it.title, it.detail) }
}

/**
 * [above] 下面跟一块可有可无的内容（[value] 为 null 时没有）：出现、消失时连同上面的间距 [gap] 一起展开、收起，
 * 外层列的固定间距不会在动画开始或结束时跳一下。收起的过程中画的是最后一次的值。「减少动态效果」时直接出现、消失。
 */
@Composable
internal fun <T : Any> FollowedBy(value: T?, gap: Dp, above: @Composable () -> Unit, below: @Composable (T) -> Unit) {
    val motion = ToolboxTheme.motion
    val last = remember { arrayOfNulls<Any>(1) }
    if (value != null) last[0] = value
    Column(Modifier.fillMaxWidth()) {
        above()
        AnimatedVisibility(visible = value != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            @Suppress("UNCHECKED_CAST")
            val shown = last[0] as T?
            if (shown != null) {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(gap))
                    below(shown)
                }
            }
        }
    }
}

/** 「没有收到声音」那一段说明（数字静音）。 */
@Composable
internal fun noSignalNoteText(): PanelNoteText = PanelNoteText(
    key = NoSignalKey,
    title = stringResource(R.string.actimer_no_signal),
    detail = stringResource(R.string.actimer_no_signal_hint),
)

private object NoSignalKey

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
