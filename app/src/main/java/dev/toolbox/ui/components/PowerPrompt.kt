package dev.toolbox.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.record.RecordingPower
import dev.toolbox.ui.color
import dev.toolbox.ui.theme.ToolboxTheme

/** 开始录制前要不要提示省电限制，由 Activity 提供；预览里没有，不提示。 */
val LocalRecordingPower = staticCompositionLocalOf<RecordingPower?> { null }

/** 这一页的省电提示，[ToolScaffold] 放的。 */
internal val LocalRecordStart = staticCompositionLocalOf<RecordStart?> { null }

/** 点了「录制」、正等着用户在省电提示上选的那一次。 */
@Stable
internal class RecordStart {
    /** 选「直接录制」时要做的事；没在提示时为 null。 */
    var waiting by mutableStateOf<(() -> Unit)?>(null)
        private set

    /** 提示过没有：没提示过的页面不用放卡片。 */
    var asked by mutableStateOf(false)
        private set

    /** 开始录制；[power] 要提示时先等用户选。 */
    fun begin(power: RecordingPower?, start: () -> Unit) {
        if (power == null || !power.shouldAsk()) {
            start()
        } else {
            asked = true
            waiting = start
        }
    }

    fun dismiss() {
        waiting = null
    }

    fun skip(power: RecordingPower, dontRemind: Boolean) {
        val start = waiting ?: return
        waiting = null
        if (dontRemind) power.stopAsking()
        start()
    }
}

/** 把开始录制的 [start] 换成先看省电提示的。所有开始录制的按钮都要经过它。 */
@Composable
internal fun rememberRecordStart(start: () -> Unit): () -> Unit {
    val page = LocalRecordStart.current ?: return start
    val power = LocalRecordingPower.current
    val latest by rememberUpdatedState(start)
    return { page.begin(power) { latest() } }
}

/** [ToolScaffold] 里的省电提示。 */
@Composable
internal fun RecordStartPrompt(start: RecordStart, accentColor: Color) {
    val power = LocalRecordingPower.current ?: return
    if (!start.asked) return
    PowerPrompt(
        visible = start.waiting != null,
        accentColor = accentColor,
        onSettings = {
            start.dismiss()
            power.openSettings()
        },
        onSkip = { start.skip(power, it) },
        onDismiss = start::dismiss,
    )
}

/** 开始录制前弹：应用还受省电限制，切走以后可能被系统暂停。设好以后不再出现。 */
@Composable
fun PowerPrompt(
    visible: Boolean,
    accentColor: Color,
    onSettings: () -> Unit,
    onSkip: (dontRemind: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = accentColor,
        title = stringResource(R.string.recording_power_title),
        closeContentDescription = stringResource(R.string.recording_power_close),
    ) {
        var dontRemind by rememberSaveable { mutableStateOf(false) }
        Text(stringResource(R.string.recording_power_text), style = ToolboxTheme.typography.body, color = ToolboxTheme.colors.onInk)
        DontRemindRow(checked = dontRemind, accent = accentColor, onCheckedChange = { dontRemind = it })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // 收起途中再点不算，免得开始两次
            SheetButton(
                text = stringResource(R.string.recording_power_skip),
                onClick = { if (visible) onSkip(dontRemind) },
                accentColor = accentColor,
                primary = false,
                modifier = Modifier.weight(1f),
            )
            SheetButton(
                text = stringResource(R.string.recording_power_settings),
                onClick = { if (visible) onSettings() },
                accentColor = accentColor,
                primary = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PromptPreview(category: Category) = ToolboxTheme(reducedMotion = true) {
    PowerPrompt(true, category.color.container, {}, {}, {})
}

@Preview(name = "省电提示", widthDp = 390, heightDp = 812)
@Composable
private fun PowerPromptPreview() = PromptPreview(Category.MOTION)

@Preview(name = "省电提示 · 窄屏大字", widthDp = 360, heightDp = 812, fontScale = 1.3f)
@Composable
private fun PowerPromptLargeFontPreview() = PromptPreview(Category.DEVICE)
