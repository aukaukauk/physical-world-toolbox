package dev.toolbox.feature.dtmf

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.BackspaceIcon
import dev.toolbox.ui.components.FillViewport
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.leavingHidden
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberReadingSwap
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** DTMF 按键音入口。签名固定，导航图直接调用。 */
@Composable
fun DtmfRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { DtmfViewModel(context, it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    // 权限只在点了「听取」以后才问：发声不需要麦克风
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setMicReady(gate.state.isReady) }
    AudioPageEffects(playing = state.emitting || (state.listening && gate.state.isReady), onStop = vm::stop)
    DtmfScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onPress = vm::press,
        onRelease = vm::release,
        onTogglePlay = vm::togglePlay,
        onToggleListening = vm::toggleListening,
        onErase = vm::backspace,
        onClear = vm::clear,
        onRetryMic = vm::retryMic,
    )
}

/**
 * DTMF 按键音页面（无状态）：上面是按过的、听到的那一串键，接着两格写最后一个键的两个频率，下面是 4 × 4 的键盘。
 * 键盘沉在操作行上方（手指够得着的地方），一屏里多出来的高度都给上面的主读数区。
 * 底部「听取」切换发声和听取；听取时「播放」收起，键盘只用来标出听到的键。
 */
@Composable
fun DtmfScreen(
    state: DtmfUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onPress: (DtmfKey) -> Unit,
    onRelease: (DtmfKey) -> Unit,
    onTogglePlay: () -> Unit,
    onToggleListening: () -> Unit,
    onErase: () -> Unit,
    onClear: () -> Unit,
    onRetryMic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开始 / 停止听取、开始 / 停止按顺序播放各一下，按状态出；按键本身不振
    ToggleHaptic(on = state.listening, origin = "dtmf-listen")
    ToggleHaptic(on = state.playing, origin = "dtmf-play")
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    ToolScaffold(
        title = stringResource(R.string.tool_dtmf),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.dtmf_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            // 有无「播放」共用一个调用点：听取时它收起来，主按钮展开到整行
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.listening) R.string.dtmf_listening else R.string.dtmf_listen),
                        onClick = onToggleListening,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.listening,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                    )
                },
                secondary = if (state.listening) {
                    null
                } else {
                    {
                        SecondaryActionButton(
                            text = stringResource(if (state.playing) R.string.dtmf_stop else R.string.dtmf_play),
                            onClick = onTogglePlay,
                            enabled = state.canPlay,
                        )
                    }
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.dtmf_info_title),
                closeContentDescription = stringResource(R.string.dtmf_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.dtmf_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.dtmf_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.dtmf_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.dtmf_info_failure)),
                ),
            )
        },
    ) {
        val failure = state.micFailure
        val slot = when {
            state.listening && !permission.isReady -> PanelSlot.Permission(permission)
            state.listening && failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        FillViewport(
            stretch = {
                // 权限提示、出错、按键串之间按种类换；按键串自己变化不触发过渡。三种一样高，换的时候键盘不动
                AnimatedContent(
                    targetState = slot,
                    modifier = Modifier.fillMaxWidth(),
                    transitionSpec = { motion.swapOver() },
                    contentKey = { it::class },
                    label = "dtmf-panel",
                ) { shown ->
                    // 不用 PanelSwap：它不往里传最小高度，面板就撑不满
                    Box(Modifier.leavingHidden(this), propagateMinConstraints = true) {
                        when (shown) {
                            is PanelSlot.Permission -> PermissionPrompt(
                                state = shown.permission,
                                rationale = stringResource(R.string.dtmf_rationale),
                                onAction = onPermissionAction,
                                containerColor = category.container,
                            )
                            is PanelSlot.Failure -> MicFailurePanel(shown.failure, onRetryMic)
                            PanelSlot.Reading -> SequencePanel(state, onErase, onClear)
                        }
                    }
                }
            },
        ) {
            FrequencyCards(state.last)
            DtmfKeypad(lit = state.lit, enabled = !state.listening, onPress = onPress, onRelease = onRelease)
        }
    }
}

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/**
 * 主读数区：按过的、听到的那一串键，右边是删除（长按清空）。串是空的时候先空着、过一会儿写「—」，删除键不显示但位置留着。
 * 声音被系统停掉的原因（被抢了焦点、打不开）写在下面。面板被撑高时这些竖直居中。
 */
@Composable
private fun SequencePanel(state: DtmfUiState, onErase: () -> Unit, onClear: () -> Unit) {
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.Center) {
        FollowedBy(
            value = state.stopReason?.message,
            gap = 12.dp,
            above = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SequenceText(state.text, Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    EraseButton(visible = state.canErase, onErase = onErase, onClear = onClear)
                }
            },
        ) {
            Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
        }
    }
}

/**
 * 按键串，两档字号：大字一行放得下就用大字；放不下换成小一号、最多两行，两行也放不下时只留末尾，最前面是省略号。
 * 字号只在这两档之间换一次，不跟着长度一点点缩。高度始终按小字两行留着，面板不随长度变高变矮。
 */
@Composable
private fun SequenceText(text: String, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val large = ToolboxTheme.typography.readingHex
    val small = ToolboxTheme.typography.readingCardLarge
    val measurer = rememberTextMeasurer()
    val empty = text.isEmpty()
    val description = if (empty) {
        stringResource(R.string.dtmf_text_empty)
    } else {
        stringResource(R.string.dtmf_text_description, text)
    }
    val missing = stringResource(R.string.value_missing)
    val swap = rememberReadingSwap(empty, if (empty) missing else text, "")
    val face = swap.shown
    val reserved = with(LocalDensity.current) { (small.fontSize * SMALL_LINE_HEIGHT * SMALL_LINES).toDp() }
    BoxWithConstraints(
        modifier = modifier
            .heightIn(min = reserved)
            .graphicsLayer { alpha = swap.alpha() }
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.CenterStart,
    ) {
        val width = constraints.maxWidth
        val shown = remember(face, width, large, small) {
            if (measurer.measure(face, large, maxLines = 1).size.width <= width) {
                null
            } else {
                DtmfMath.tailThatFits(face) { candidate ->
                    measurer.measure(candidate, small, constraints = Constraints(maxWidth = width)).lineCount <= SMALL_LINES
                }
            }
        }
        if (shown == null) {
            NumericText(
                text = face,
                style = large,
                color = if (face == missing) colors.ink.copy(alpha = 0.35f) else colors.ink,
            )
        } else {
            // 换行的长串用普通 Text：NumericText 只管单行
            Text(shown, style = small, color = colors.ink)
        }
    }
}

/** 小字那一档最多几行、行高是字号的几倍（和样式里的一致）。 */
private const val SMALL_LINES = 2
private const val SMALL_LINE_HEIGHT = 1.1f

/** 删除最后一个键；长按清空。48 dp 的触控区，不可用时看不见、点不到，位置不变。 */
@Composable
private fun EraseButton(visible: Boolean, onErase: () -> Unit, onClear: () -> Unit) {
    val erase by rememberUpdatedState(onErase)
    val clear by rememberUpdatedState(onClear)
    val eraseLabel = stringResource(R.string.dtmf_erase)
    val clearLabel = stringResource(R.string.dtmf_clear)
    val presence = rememberPresence(visible)
    Box(
        modifier = Modifier
            .size(48.dp)
            .graphicsLayer { alpha = presence.value }
            .then(
                if (visible) {
                    Modifier
                        .pointerInput(Unit) { detectTapGestures(onTap = { erase() }, onLongPress = { clear() }) }
                        .clearAndSetSemantics {
                            role = Role.Button
                            contentDescription = eraseLabel
                            onClick {
                                erase()
                                true
                            }
                            customActions = listOf(
                                CustomAccessibilityAction(clearLabel) {
                                    clear()
                                    true
                                },
                            )
                        }
                } else {
                    Modifier.clearAndSetSemantics { }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        BackspaceIcon(ToolboxTheme.colors.ink)
    }
}

/** 最后一个键的两个频率。 */
@Composable
private fun FrequencyCards(key: DtmfKey?) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.dtmf_low),
            value = key?.let { stringResource(R.string.dtmf_hz, it.lowHz.toString()) } ?: missing,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.dtmf_high),
            value = key?.let { stringResource(R.string.dtmf_hz, it.highHz.toString()) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/**
 * 按键盘。按下就响、松开就停（不等点击确认，所以用的是按下 / 抬起，不是点击）；[lit] 的那个键立刻反色，灭的时候淡回去。
 * [enabled] 为 false 时键点不动、字变淡，只用来标出听到的键。
 */
@Composable
private fun DtmfKeypad(
    lit: DtmfKey?,
    enabled: Boolean,
    onPress: (DtmfKey) -> Unit,
    onRelease: (DtmfKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val gap = ToolboxDimens.GridGap
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        for (row in 0 until DtmfMath.LOW_HZ.size) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.CenterVertically) {
                for (column in 0 until DtmfMath.COLUMNS) {
                    val key = DtmfKey.entries[row * DtmfMath.COLUMNS + column]
                    Key(key, lit = key == lit, enabled = enabled, onPress = onPress, onRelease = onRelease)
                }
            }
        }
    }
}

/** 键是正方形（边长跟着列宽）；特别窄、特别宽的屏幕上高度限在这两个数之间。 */
private val KeyMinHeight = 64.dp
private val KeyMaxHeight = 96.dp

/** 高度取自己的宽度，限在 [KeyMinHeight]、[KeyMaxHeight] 之间。放在 weight 后面：这时宽度已经定了。 */
private fun Modifier.keySize(): Modifier =
    layout { measurable, constraints ->
        val side = constraints.maxWidth.coerceIn(KeyMinHeight.roundToPx(), KeyMaxHeight.roundToPx())
        val placeable = measurable.measure(constraints.copy(minHeight = side, maxHeight = side))
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }

@Composable
private fun RowScope.Key(
    key: DtmfKey,
    lit: Boolean,
    enabled: Boolean,
    onPress: (DtmfKey) -> Unit,
    onRelease: (DtmfKey) -> Unit,
) {
    val colors = ToolboxTheme.colors
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    val name = when (key) {
        DtmfKey.STAR -> stringResource(R.string.dtmf_key_star)
        DtmfKey.HASH -> stringResource(R.string.dtmf_key_hash)
        else -> key.label.toString()
    }
    val description = stringResource(R.string.dtmf_key_description, name, key.lowHz.toString(), key.highHz.toString())
    val motion = ToolboxTheme.motion
    // 亮要和声音同时，不加过渡；灭、变淡才过渡
    val fill = animateColorAsState(
        if (lit) colors.ink else colors.card,
        if (lit) snap() else motion.controlColor(),
        label = "dtmf-key-bg",
    )
    val content by animateColorAsState(
        when {
            lit -> colors.onInk
            enabled -> colors.ink
            else -> colors.ink.copy(alpha = 0.35f)
        },
        if (lit) snap() else motion.controlColor(),
        label = "dtmf-key-fg",
    )
    Box(
        modifier = Modifier
            .weight(1f)
            .keySize()
            .clip(ToolboxTheme.shapes.row)
            .drawBehind { drawRect(fill.value) }
            .then(
                if (enabled) {
                    Modifier.pointerInput(key) {
                        awaitEachGesture {
                            awaitFirstDown()
                            press(key)
                            waitForUpOrCancellation()
                            release(key)
                        }
                    }
                } else {
                    Modifier
                },
            )
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = description
                if (enabled) {
                    onClick {
                        // 读屏的「点按」：响最短的一下
                        press(key)
                        release(key)
                        true
                    }
                } else {
                    disabled()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = key.label.toString(),
            style = ToolboxTheme.typography.readingCardLarge,
            color = content,
        )
    }
}

/** 麦克风打不开或中途断了：占主读数区的位置，说明原因，给「重试」。 */
@Composable
private fun MicFailurePanel(failure: MicFailure, onRetry: () -> Unit) {
    InstrumentPanel(
        containerColor = Category.SOUND.color.container,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(
                when (failure) {
                    MicFailure.OPEN_FAILED -> R.string.dtmf_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.dtmf_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.dtmf_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

@Composable
private fun DtmfPreview(state: DtmfUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        DtmfScreen(state, permission, {}, {}, {}, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "DTMF · 空", widthDp = 390, heightDp = 844)
@Composable
private fun DtmfEmptyPreview() = DtmfPreview(DtmfUiState())

@Preview(name = "DTMF · 按着 5", widthDp = 390, heightDp = 844)
@Composable
private fun DtmfPressedPreview() = DtmfPreview(DtmfUiState(text = "13800138005", sounding = DtmfKey.FIVE, emitting = true))

@Preview(name = "DTMF · 短串大字", widthDp = 390, heightDp = 844)
@Composable
private fun DtmfShortPreview() = DtmfPreview(DtmfUiState(text = "95588"))

@Preview(name = "DTMF · 听取中", widthDp = 390, heightDp = 844)
@Composable
private fun DtmfListeningPreview() = DtmfPreview(DtmfUiState(text = "10086 1#", listening = true, heard = DtmfKey.HASH))

@Preview(name = "DTMF · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun DtmfPermissionPreview() = DtmfPreview(
    DtmfUiState(text = "10086", listening = true),
    permission = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)

@Preview(name = "DTMF · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun DtmfMicFailedPreview() = DtmfPreview(DtmfUiState(listening = true, micFailure = MicFailure.OPEN_FAILED))

@Preview(name = "DTMF · 播放中 · 很长 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun DtmfNarrowPreview() = DtmfPreview(
    DtmfUiState(text = "13800138000 95588 1#2*ABCD 0123456789", playing = true, sounding = DtmfKey.NINE, emitting = true),
)

// 一屏放不下：主读数区保持自己的高度，键盘排在下面，整页能滚
@Preview(name = "DTMF · 矮屏大字", widthDp = 360, heightDp = 640, fontScale = 1.3f)
@Composable
private fun DtmfShortScreenPreview() = DtmfPreview(DtmfUiState(text = "10086", sounding = DtmfKey.SIX, emitting = true))

@Preview(name = "DTMF · 声音打不开", widthDp = 390, heightDp = 844)
@Composable
private fun DtmfOpenFailedPreview() = DtmfPreview(DtmfUiState(text = "112", stopReason = StopReason.OPEN_FAILED))
