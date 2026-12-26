package dev.toolbox.feature.pitch

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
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
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberValueSwap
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
 * 音调侦测页面（无状态）：主读数区（音名、频率、±50 音分的偏差条）、三格读数（偏差、八度、清晰度）、
 * 参考音高的选择。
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
        val slot = when {
            !permission.isReady && !locked -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Reading
        }
        // 权限提示、出错面板、读数区之间按种类换（淡出淡入、高度过渡）；读数变化不触发过渡
        PanelSwap(target = slot, key = { it::class }, modifier = Modifier.fillMaxWidth(), label = "pitch-panel") { shown ->
            when (shown) {
                is PanelSlot.Permission -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.pitch_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                is PanelSlot.Failure -> MicFailurePanel(shown.failure, onRetry)
                PanelSlot.Reading -> PitchPanel(state.reading, state.status)
            }
        }
        val reading = state.reading
        val missing = stringResource(R.string.value_missing)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.pitch_deviation),
                value = reading?.let { PitchMath.formatCents(it.centsShown) } ?: missing,
                size = ReadingCardSize.Small,
                // 单位写在说明行，标签只写「偏差」，三格标签都是一行，读数对齐
                caption = stringResource(R.string.pitch_cents_axis_label),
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
    }
}

/**
 * 主读数区：音名 + 频率、偏差条（±50 音分）。
 * 没有读数时先空着；等久了音名写「—」，频率的位置说明原因（声音太小、没有明确的音高……）。偏差条上没有圆点。
 * 「听到了 ↔ 没听到」之间淡入淡出，一直有声时换音名直接换。
 */
@Composable
private fun PitchPanel(reading: PitchReading?, status: PitchStatus) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val colors = ToolboxTheme.colors
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 为什么没有读数，只在没有读数时显示
        val statusText = stringResource(
            when (status) {
                PitchStatus.QUIET -> R.string.pitch_status_quiet
                PitchStatus.UNCLEAR -> R.string.pitch_status_unclear
                PitchStatus.NO_SIGNAL -> R.string.pitch_no_signal
                else -> R.string.pitch_status_listening
            },
        )
        val note = reading?.let { PitchMath.noteLabel(it.midi) } ?: missing
        val description = if (reading != null) {
            stringResource(
                R.string.pitch_reading_description,
                note,
                PitchMath.formatHz(reading.frequencyHz),
                PitchMath.formatCents(reading.centsShown),
            )
        } else {
            stringResource(R.string.pitch_no_reading_description, statusText)
        }
        val longWait = rememberLongWait(reading == null)
        val line = when {
            reading != null -> NoteLine(note, stringResource(R.string.pitch_hz, PitchMath.formatHz(reading.frequencyHz)), "")
            // 没有信号时不写字，只留「—」（读屏照样念原因）
            longWait -> NoteLine(missing, null, if (status == PitchStatus.NO_SIGNAL) "" else statusText)
            else -> NoteLine("", null, "")
        }
        val swap = rememberValueSwap(if (reading != null) PitchStatus.PITCHED else status.takeIf { longWait }, line, waiting = reading == null)
        val (shownNote, shownHz, shownStatus) = swap.shown
        Row(
            Modifier
                .fillMaxWidth()
                .graphicsLayer { alpha = swap.alpha() }
                .semantics(mergeDescendants = true) { contentDescription = description },
        ) {
            // 带升号的音名（A#2）更宽，放不下时字号缩小；行高仍按原字号占着，主读数区不随音名变矮
            NumericText(
                text = shownNote,
                style = typography.readingHero,
                color = colors.ink,
                keepLineHeight = true,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .alignByBaseline(),
            )
            Spacer(Modifier.width(12.dp))
            if (shownHz != null) {
                NumericText(
                    text = shownHz,
                    style = typography.readingStat,
                    color = colors.ink,
                    modifier = Modifier.alignByBaseline(),
                    autoShrink = false,
                )
            } else {
                // 和音名底边对齐；它比音名先量，太长时自己折行，音名的「—」用剩下的宽度
                Text(
                    text = shownStatus,
                    style = typography.bodyStrong,
                    color = category.onContainerSecondary,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        CentsBar(reading?.cents)
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { }, horizontalArrangement = Arrangement.SpaceBetween) {
            val axis = remember(typography) { typography.numericAxis.copy(fontWeight = FontWeight.Bold) }
            Text(stringResource(R.string.pitch_cents_axis_low), style = axis, color = category.onContainerSecondary)
            Text(stringResource(R.string.pitch_cents_axis_label), style = typography.labelSmall, color = category.onContainerSecondary)
            Text(stringResource(R.string.pitch_cents_axis_high), style = axis, color = category.onContainerSecondary)
        }
    }
}

/** 主读数区那一行写什么：音名和频率，或者「—」和原因；[hz] 为 null 时写 [status]。 */
private data class NoteLine(val note: String, val hz: String?, val status: String)

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Reading : PanelSlot
}

/**
 * 偏差条：浅色底轨、正中一条竖线（音准），白色圆点在 −50..+50 音分之间移动，超出的贴边。
 * 圆点位置按读数过渡（不回弹）追着读数走，在绘制阶段读，读数变化只重画这一条。
 * 听到声音时圆点在当时的位置淡入，没声音了停在原处淡出。
 */
@Composable
private fun CentsBar(cents: Double?) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val spec = remember(motion) { motion.readingFollow<Float>() }
    val presence = rememberPresence(cents != null)
    val position = remember { Animatable(cents?.let(PitchMath::centsPosition) ?: 0.5f) }
    LaunchedEffect(cents) {
        if (cents == null) return@LaunchedEffect
        val target = PitchMath.centsPosition(cents)
        // 还看不见时直接放到位，不从上一次停的地方滑过来
        if (presence.value == 0f) position.snapTo(target) else position.animateTo(target, spec)
    }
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
        val alpha = presence.value
        if (alpha > 0f) {
            // 圆点的圆心在两端各留半个圆点，贴边时也是完整的
            val x = inset + position.value * (size.width - 2f * inset)
            val center = Offset(x, size.height / 2f)
            drawCircle(colors.card, radius = dot / 2f, center = center, alpha = alpha)
            drawCircle(colors.ink, radius = dot / 2f - ring.width / 2f, center = center, alpha = alpha, style = ring)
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

@Preview(name = "音调侦测 · 升号 A#2", widthDp = 390, heightDp = 844)
@Composable
private fun PitchSharpPreview() = PitchPreview(
    PitchUiState(
        reading = PitchReading(frequencyHz = 116.5, midi = 46, cents = -7.0, centsShown = -7, clarity = 0.91f),
        status = PitchStatus.PITCHED,
    ),
)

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
