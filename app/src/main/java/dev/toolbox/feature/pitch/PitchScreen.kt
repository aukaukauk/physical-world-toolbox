package dev.toolbox.feature.pitch

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 音调侦测入口。签名固定，导航图直接调用。 */
@Composable
fun PitchRoute(nav: AppNavigator) {
    val vm = appViewModel { PitchViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    PitchScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggleLock = vm::toggleLock,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onRetry = vm::retry,
        onSelectReference = vm::selectReference,
    )
}

/**
 * 音调侦测页面（无状态）：主读数区（参考音高、音名、频率、±50 音分的偏差条）、三格读数（偏差、八度、清晰度）、
 * 参考音高的选择、参照说明。
 */
@Composable
fun PitchScreen(
    state: PitchUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggleLock: () -> Unit,
    onRawData: () -> Unit,
    onRetry: () -> Unit = {},
    onSelectReference: (Int) -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val locked = state.locked
    val canLock = locked || (permission.isReady && state.reading != null)
    ToolScaffold(
        title = stringResource(R.string.tool_pitch),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.pitch_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (locked) R.string.pitch_locked else R.string.pitch_lock),
                        onClick = onToggleLock,
                        modifier = Modifier.fillMaxWidth(),
                        active = locked,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = canLock,
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.pitch_info_title),
                closeContentDescription = stringResource(R.string.pitch_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.pitch_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.pitch_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.pitch_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.pitch_info_failure)),
                ),
            )
        },
    ) {
        val failure = state.failure
        val motion = ToolboxTheme.motion
        val slot = when {
            !permission.isReady && !locked -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、读数区之间按种类换（淡出淡入、高度过渡）；读数变化不触发过渡
        AnimatedContent(
            targetState = slot,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = { it::class },
            label = "pitch-panel",
        ) { shown ->
            when (shown) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.pitch_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> MicFailurePanel(shown.failure, onRetry)
                PanelSlot.Reading -> PitchPanel(state.reading, state.status, state.referenceHz)
            }
        }
        val reading = state.reading
        val missing = stringResource(R.string.value_missing)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.pitch_deviation),
                value = reading?.let { PitchMath.formatCents(it.centsShown) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.pitch_octave),
                value = reading?.let { PitchMath.formatOctave(it.midi) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                label = stringResource(R.string.pitch_clarity),
                value = reading?.let { PitchMath.formatClarity(it.clarity) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ControlCard(title = stringResource(R.string.pitch_reference_title)) {
            OptionGroup(
                labels = PitchMath.REFERENCE_OPTIONS_HZ.map { stringResource(R.string.pitch_hz, PitchMath.formatReference(it)) },
                selectedIndex = state.referenceIndex,
                onSelect = onSelectReference,
            )
        }
        NoteBar(text = stringResource(R.string.pitch_reference_text), label = stringResource(R.string.ui_note_reference))
    }
}

/**
 * 主读数区：参考音高标签和状态、音名 + 频率、偏差条（±50 音分）。
 * 没有读数时音名和频率是「—」，偏差条上没有圆点，右上角说明原因（声音太小、没有明确的音高……）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PitchPanel(reading: PitchReading?, status: PitchStatus, referenceHz: Int) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(stringResource(R.string.pitch_reference_chip, PitchMath.formatReference(referenceHz)))
            val statusText = when {
                reading != null -> null
                status == PitchStatus.QUIET -> R.string.pitch_status_quiet
                status == PitchStatus.UNCLEAR -> R.string.pitch_status_unclear
                status == PitchStatus.NO_SIGNAL -> R.string.pitch_no_signal
                else -> R.string.pitch_status_listening
            }
            if (statusText != null) {
                Text(
                    text = stringResource(statusText),
                    style = typography.sectionLabel,
                    color = category.onContainerSecondary,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
        }
        val note = reading?.let { PitchMath.noteLabel(it.midi) } ?: missing
        val hz = reading?.let { PitchMath.formatHz(it.frequencyHz) } ?: missing
        val description = if (reading != null) {
            stringResource(
                R.string.pitch_reading_description,
                note,
                hz,
                PitchMath.formatCents(reading.centsShown),
            )
        } else {
            stringResource(R.string.pitch_no_reading_description)
        }
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = description }) {
            NumericText(
                text = note,
                style = typography.readingHero,
                color = colors.ink,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .alignByBaseline(),
            )
            Spacer(Modifier.width(12.dp))
            NumericText(
                text = stringResource(R.string.pitch_hz, hz),
                style = typography.readingStat,
                color = colors.ink,
                modifier = Modifier.alignByBaseline(),
                autoShrink = false,
            )
        }
        CentsBar(reading?.cents)
        // 「没有信号」的说明（数字静音，进入有延时、退出立刻，不会来回闪）连同上面的间距一起展开、收起
        val noSignal = (reading == null && status == PitchStatus.NO_SIGNAL).takeIf { it }
        FollowedBy(
            value = noSignal,
            gap = PanelGap,
            above = {
                Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, horizontalArrangement = Arrangement.SpaceBetween) {
                    val axis = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
                    Text(stringResource(R.string.pitch_cents_axis_low), style = axis, color = category.onContainerSecondary)
                    Text(stringResource(R.string.pitch_cents_axis_label), style = typography.labelSmall, color = category.onContainerSecondary)
                    Text(stringResource(R.string.pitch_cents_axis_high), style = axis, color = category.onContainerSecondary)
                }
            },
        ) {
            Text(
                text = stringResource(R.string.pitch_no_signal_hint),
                style = typography.label,
                color = category.onContainerSecondary,
            )
        }
    }
}

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/** 读数区里各块之间的间距。 */
private val PanelGap = 12.dp

/**
 * [above] 下面跟一块可有可无的内容（[value] 为 null 时没有）：出现、消失时连同间距 [gap] 一起展开、收起，
 * 外层列的固定间距不会跳。收起的过程中画的是最后一次的值。「减少动态效果」时直接出现、消失。
 */
@Composable
private fun <T : Any> FollowedBy(value: T?, gap: Dp, above: @Composable () -> Unit, below: @Composable (T) -> Unit) {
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

/**
 * 偏差条：浅色底轨、正中一条竖线（音准），白色圆点在 −50..+50 音分之间移动，超出的贴边。
 * 圆点位置按读数过渡（不回弹）追着读数走，在绘制阶段读，读数变化只重画这一条。没有读数时不画圆点。
 */
@Composable
private fun CentsBar(cents: Double?) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val spec = remember(motion) { motion.readingFollow<Float>() }
    val position = remember { Animatable(0.5f) }
    LaunchedEffect(cents) {
        if (cents == null) {
            position.snapTo(0.5f)
        } else {
            position.animateTo(PitchMath.centsPosition(cents), spec)
        }
    }
    val visible = cents != null
    // 圆点的描边每帧都一样，按像素宽记住，不在绘制里每帧新建
    val borderPx = with(LocalDensity.current) { 4.dp.toPx() }
    val ring = remember(borderPx) { Stroke(borderPx) }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(32.dp),
    ) {
        val trackH = 8.dp.toPx()
        val dot = 24.dp.toPx()
        val inset = dot / 2f
        drawRoundRect(
            color = colors.meterOff,
            topLeft = Offset(0f, (size.height - trackH) / 2f),
            size = Size(size.width, trackH),
            cornerRadius = CornerRadius(trackH / 2f),
        )
        val markW = 4.dp.toPx()
        val markH = 28.dp.toPx()
        drawRoundRect(
            color = colors.ink,
            topLeft = Offset(size.width / 2f - markW / 2f, (size.height - markH) / 2f),
            size = Size(markW, markH),
            cornerRadius = CornerRadius(markW / 2f),
        )
        if (visible) {
            // 圆点的圆心在两端各留半个圆点，贴边时也是完整的
            val x = inset + position.value * (size.width - 2f * inset)
            val center = Offset(x, size.height / 2f)
            drawCircle(colors.card, radius = dot / 2f, center = center)
            drawCircle(colors.ink, radius = dot / 2f - ring.width / 2f, center = center, style = ring)
        }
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
                    MicFailure.OPEN_FAILED -> R.string.pitch_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.pitch_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.pitch_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

private val sampleReading = PitchReading(frequencyHz = 444.6, midi = 69, cents = 18.0, centsShown = 18, clarity = 0.94f)

@Composable
private fun PitchPreview(state: PitchUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        PitchScreen(state, permission, {}, {}, {}, {})
    }
}

@Preview(name = "音调侦测 · 有读数", widthDp = 390, heightDp = 844)
@Composable
private fun PitchReadingPreview() = PitchPreview(PitchUiState(reading = sampleReading, status = PitchStatus.PITCHED))

@Preview(name = "音调侦测 · 已锁定 · 442 Hz", widthDp = 390, heightDp = 844)
@Composable
private fun PitchLockedPreview() = PitchPreview(
    PitchUiState(referenceIndex = 1, reading = sampleReading.withReference(442.0), status = PitchStatus.PITCHED, locked = true),
)

@Preview(name = "音调侦测 · 声音太小", widthDp = 390, heightDp = 844)
@Composable
private fun PitchQuietPreview() = PitchPreview(PitchUiState(status = PitchStatus.QUIET))

@Preview(name = "音调侦测 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun PitchNoSignalPreview() = PitchPreview(PitchUiState(status = PitchStatus.NO_SIGNAL))

@Preview(name = "音调侦测 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun PitchFailedPreview() = PitchPreview(PitchUiState(failure = MicFailure.OPEN_FAILED))

@Preview(name = "音调侦测 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun PitchPermissionPreview() =
    PitchPreview(PitchUiState(), PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested))

@Preview(name = "音调侦测 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun PitchNarrowPreview() = PitchPreview(
    PitchUiState(reading = sampleReading.copy(midi = 61, frequencyHz = 1108.7, centsShown = -7, cents = -7.0), status = PitchStatus.PITCHED),
)
