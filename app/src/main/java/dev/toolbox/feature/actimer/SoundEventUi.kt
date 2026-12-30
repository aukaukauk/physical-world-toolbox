package dev.toolbox.feature.actimer

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.fixed
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.theme.ToolboxTheme

// 声级计、频谱、示波器、音高、声学秒表共用的界面小件（放在声学秒表包里，别的包直接 import）。

/** 麦克风打不开或中途断了：占主读数区的位置，说明原因，给「重试」。不显示出错前的读数。 */
@Composable
private fun MicFailurePanel(failure: MicFailure, @StringRes streamError: Int, onRetry: () -> Unit) {
    InstrumentPanel(
        containerColor = Category.SOUND.color.container,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(
                when (failure) {
                    MicFailure.OPEN_FAILED -> R.string.actimer_mic_open_failed
                    MicFailure.STREAM_ERROR -> streamError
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
        /** [held] 是画面锁定着：没有权限也照样看锁定的那一份。 */
        fun of(permission: PermissionUiState, failure: MicFailure?, held: Boolean = false): MicPanelSlot = when {
            !permission.isReady && !held -> Permission(permission)
            failure != null -> Failure(failure)
            else -> Reading
        }
    }
}

/**
 * 主读数区的位置：没有权限时是权限提示，麦克风出错时是出错面板，否则是 [reading]。
 * 几种之间换的时候新的盖在旧的上面淡入，高度平滑过渡（[PanelSwap]）；
 * 只按种类换，读数、计时文字变化不触发过渡。
 *
 * @param streamError 中途断了时写的话：停下的是读数、波形还是监听，各页不一样。
 */
@Composable
internal fun MicPanelSwitch(
    slot: MicPanelSlot,
    rationale: String,
    @StringRes streamError: Int,
    onPermissionAction: () -> Unit,
    onRetry: () -> Unit,
    label: String,
    reading: @Composable () -> Unit,
) {
    PanelSwap(target = slot, key = { it::class }, modifier = Modifier.fillMaxWidth(), label = label) { shown ->
        when (shown) {
            is MicPanelSlot.Permission -> PermissionPrompt(
                state = shown.permission,
                rationale = rationale,
                onAction = onPermissionAction,
                containerColor = Category.SOUND.color.container,
            )
            is MicPanelSlot.Failure -> MicFailurePanel(shown.failure, streamError, onRetry)
            MicPanelSlot.Reading -> reading()
        }
    }
}

/** 固定小数位，负号用 U+2212。 */
internal fun formatFixed(value: Double, decimals: Int): String =
    fixed(value, decimals).replace('-', '−')
