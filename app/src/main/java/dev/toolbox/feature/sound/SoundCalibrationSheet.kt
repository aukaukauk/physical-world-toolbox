package dev.toolbox.feature.sound

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.CircleIconButton
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.components.scrollEdgeFade
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

/**
 * 校准卡要显示的东西，由页面从 [SoundLevelUiState] 换算（[calibrationSheetState]）。
 *
 * @property levelText 当前读数（已含校准），格式化好的；没有读数为 null。
 * @property source 校准作用的音源；不知道时为 null（按钮不可用）。
 * @property userOffsetDb 这个音源现在的用户偏移。
 * @property ready 存的偏移已读出、知道音源：微调、恢复默认可以用。
 * @property canCompare 另外还要有读数，才能「对比」。
 * @property entryMeasuredDb 对比测完时，这几秒的 LAeq 按现在的偏移换算的读数（和页面上的读数同一口径）。
 */
@Immutable
data class CalibrationSheetState(
    val levelText: String?,
    val clipping: Boolean,
    val noSignal: Boolean,
    val source: MicAudioSource?,
    val userOffsetDb: Float,
    val ready: Boolean,
    val canCompare: Boolean,
    val compare: CompareStep,
    val entryMeasuredDb: Float?,
)

/** 页面状态 → 校准卡状态。 */
internal fun calibrationSheetState(state: SoundLevelUiState): CalibrationSheetState {
    val m = state.measurement
    val ready = state.calibrationReady && state.calibrationSource != null && state.failure == null
    val entry = state.compare as? CompareStep.Entry
    return CalibrationSheetState(
        levelText = formatDb(m?.levelDb),
        clipping = m?.clipping == true,
        noSignal = m?.noSignal == true,
        source = state.calibrationSource,
        userOffsetDb = state.userOffsetDb,
        ready = ready,
        canCompare = ready && m?.levelDb != null,
        compare = state.compare,
        entryMeasuredDb = entry?.let { it.nominalDb + (state.userOffsets[it.source] ?: 0f) },
    )
}

/** 校准卡上的操作，页面转给 ViewModel。 */
@Stable
class CalibrationActions(
    val onCompare: () -> Unit,
    val onCancelCompare: () -> Unit,
    val onApplyReference: (Float) -> Unit,
    val onNudge: (Float) -> Unit,
    val onReset: () -> Unit,
) {
    companion object {
        /** 预览用：什么都不做。 */
        val Noop = CalibrationActions({}, {}, {}, {}, {})
    }
}

/**
 * 校准卡：和说明卡（`InfoSheet`）同一个样子和手感。从底部升起的深色卡片，离屏幕边缘 12 dp，圆角 32，
 * 升起带一点回弹（`sheetEnter`）；往下拖跟着手指走，松手时甩得够快或拖过卡片高度的四分之一就关掉，否则弹回；
 * 点卡片外面、按返回键、点关闭按钮也关。内容太长（大字体、键盘弹出）时卡片内部滚动，滚到顶以后再往下拖才拖卡片。
 *
 * `InfoSheet` 只收文字行，这里要放按钮和输入框，所以按它的零件另搭了一份，拖动的处理和它一样。
 * 深色底上的按钮：主操作用分类色底 + 深字（和关闭按钮一样），次要操作白底深字，不可用时深灰底（`trackOnInk`）。
 *
 * 要放在铺满整屏的容器里（`ToolScaffold` 的 overlay），自己处理系统栏和键盘的避让。
 */
@Composable
fun SoundCalibrationSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    state: CalibrationSheetState,
    actions: CalibrationActions,
    modifier: Modifier = Modifier,
) {
    val motion = ToolboxTheme.motion
    Box(modifier.fillMaxSize()) {
        if (visible) {
            BackHandler(onBack = onDismiss)
            // 卡片外的透明层：点一下关闭，同时挡住后面页面的点击（和说明卡一样，不加遮罩颜色）
            Box(
                Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics { }
                    .pointerInput(onDismiss) { detectTapGestures { onDismiss() } },
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = motion.sheetEnter(),
            exit = motion.sheetExit(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                // safeDrawing 含键盘：输参照读数时卡片整个让到键盘上方
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(12.dp),
        ) {
            CalibrationCard(onDismiss, state, actions)
        }
    }
}

@Composable
private fun CalibrationCard(onDismiss: () -> Unit, state: CalibrationSheetState, actions: CalibrationActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val accent = Category.SOUND.color.container
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val dismissVelocity = with(LocalDensity.current) { DismissVelocity.toPx() }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val drag = remember(scope, motion, dismissVelocity) {
        CalibrationSheetDrag(scope, motion, dismissVelocity) { currentOnDismiss() }
    }
    val title = stringResource(R.string.sound_cal_title)
    val step = state.compare
    val scroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { drag.height = it.height }
            // 只在绘制阶段读拖动距离：拖的时候不重组
            .graphicsLayer { translationY = drag.offset }
            .clip(ToolboxTheme.shapes.sheet)
            .background(colors.inkFill)
            // 吃掉卡片上的点击（免得落到后面的透明层把卡片关掉）；点空白处收起键盘
            .pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }
            .nestedScroll(drag)
            .draggable(
                state = rememberDraggableState { delta -> drag.dragBy(delta) },
                orientation = Orientation.Vertical,
                onDragStopped = { velocity -> drag.release(velocity) },
            )
            .semantics { paneTitle = title }
            // 和说明卡一样：大字体下内容要滚时，滚上去的部分在卡片上沿淡进深色底
            .scrollEdgeFade(scroll, colors.inkFill)
            .verticalScroll(scroll)
            .animateContentSize(motion.control())
            .padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = typography.sheetTitle.headingLineBreak(),
                color = colors.onInk,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            CircleIconButton(
                icon = ToolboxIcons.Close,
                onClick = onDismiss,
                contentDescription = stringResource(R.string.sound_cal_close),
                containerColor = accent,
                contentColor = colors.ink,
                size = 44.dp,
            )
        }
        LiveReading(state.levelText, state.clipping, state.noSignal)
        when (step) {
            CompareStep.Idle -> {
                Instructions()
                SheetButton(
                    text = stringResource(R.string.sound_cal_compare),
                    onClick = actions.onCompare,
                    primary = true,
                    enabled = state.canCompare,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            is CompareStep.Measuring -> {
                Instructions()
                MeasuringBlock(step.progress, step.secondsLeft, actions.onCancelCompare)
            }
            is CompareStep.Entry -> key(step) {
                ReferenceEntry(
                    measuredDb = state.entryMeasuredDb ?: step.nominalDb,
                    nominalDb = step.nominalDb,
                    onApply = actions.onApplyReference,
                    onCancel = actions.onCancelCompare,
                )
            }
        }
        OffsetBlock(
            offsetDb = state.userOffsetDb,
            enabled = state.ready && step == CompareStep.Idle,
            onNudge = actions.onNudge,
            onReset = actions.onReset,
        )
        state.source?.let { SourceLine(it, state.userOffsetDb) }
    }
}

/** 当前读数（已含校准）。削波、没有信号时在下面说明。 */
@Composable
private fun LiveReading(levelText: String?, clipping: Boolean, noSignal: Boolean) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.sound_cal_current), style = typography.label, color = colors.onInkSecondary)
        val value = levelText ?: stringResource(R.string.value_missing)
        val description = stringResource(R.string.sound_level_description_calibrated, value)
        HeroReading(
            value = value,
            unit = stringResource(R.string.sound_unit_dba),
            style = typography.readingStepper,
            color = colors.onInk,
            unitStyle = typography.unitMedium,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        if (clipping) {
            StatusChip(stringResource(R.string.sound_clipping), tone = ChipTone.Alert, modifier = Modifier.padding(top = 4.dp))
        } else if (noSignal) {
            Text(stringResource(R.string.sound_no_signal), style = typography.bodyStrong, color = colors.onInkSecondary)
        }
    }
}

/** 四条简短的做法，前面是分类色的序号。 */
@Composable
private fun Instructions() {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val accent = Category.SOUND.color.container
    val steps = listOf(
        R.string.sound_cal_step_place,
        R.string.sound_cal_step_distance,
        R.string.sound_cal_step_sound,
        R.string.sound_cal_step_wait,
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        steps.forEachIndexed { i, res ->
            Row(Modifier.semantics(mergeDescendants = true) { }) {
                Text(
                    text = (i + 1).toString(),
                    style = typography.body.copy(fontWeight = typography.sheetTitle.fontWeight),
                    color = accent,
                    modifier = Modifier.widthIn(min = 20.dp),
                )
                Text(stringResource(res), style = typography.body, color = colors.onInk)
            }
        }
    }
}

/** 正在测：倒计时、进度条、「取消」。 */
@Composable
private fun MeasuringBlock(progress: Float, secondsLeft: Int, onCancel: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val accent = Category.SOUND.color.container
    val progressLabel = stringResource(R.string.sound_cal_measuring_description)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.sound_cal_measuring, secondsLeft.toString()),
            style = typography.bodyStrong,
            color = colors.onInk,
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(ToolboxTheme.shapes.pill)
                .background(colors.trackOnInk)
                .semantics {
                    contentDescription = progressLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(progress, 0f..1f)
                }
                // 进度每帧（20 ms）一变，只重画这一条
                .drawBehind {
                    drawRoundRect(
                        color = accent,
                        size = Size(size.width * progress.coerceIn(0f, 1f), size.height),
                        cornerRadius = CornerRadius(size.height / 2f),
                    )
                },
        )
        SheetButton(
            text = stringResource(R.string.sound_cal_cancel),
            onClick = onCancel,
            primary = false,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 测完了：显示这几秒的平均，让用户照参照设备输入它的读数（可以直接打字，也可以用 ±1、±0.1 调），
 * 下面实时显示「偏移将设为 …」。
 *
 * @param measuredDb 这几秒的 LAeq，按现在的偏移换算（和页面上的读数同一口径），也是输入框的初始值。
 * @param nominalDb 同一个 LAeq 只按标称灵敏度换算，算新偏移用。
 */
@Composable
private fun ReferenceEntry(measuredDb: Float, nominalDb: Float, onApply: (Float) -> Unit, onCancel: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val focus = LocalFocusManager.current
    val initial = CalibrationMath.initialReference(measuredDb)
    val field = rememberTextFieldState(formatTenth(initial))
    // 在组合里读文字：打字、按步进器时这一块重组，算出新的预览
    val reference = CalibrationMath.parseReference(field.text.toString())
    fun step(delta: Float) {
        val base = reference ?: initial
        field.setTextAndPlaceCursorAtEnd(formatTenth(CalibrationMath.stepReference(base, delta)))
    }
    val apply = {
        if (reference != null) {
            focus.clearFocus()
            onApply(reference)
        }
    }
    val unit = stringResource(R.string.sound_unit_dba)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.sound_cal_measured),
                style = typography.bodyStrong,
                color = colors.onInkSecondary,
                modifier = Modifier.weight(1f),
            )
            NumericText(
                text = "${formatTenth(measuredDb)} $unit",
                style = typography.readingRow,
                color = colors.onInk,
            )
        }
        Text(
            text = stringResource(R.string.sound_cal_reference),
            style = typography.body.copy(fontWeight = typography.sheetTitle.fontWeight),
            color = Category.SOUND.color.container,
        )
        val fieldDescription = stringResource(R.string.sound_cal_reference_description)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicTextField(
                state = field,
                inputTransformation = ReferenceInputTransformation,
                textStyle = typography.readingStepper.copy(color = colors.onInk, textAlign = TextAlign.Center),
                lineLimits = TextFieldLineLimits.SingleLine,
                cursorBrush = SolidColor(colors.onInk),
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Decimal,
                    imeAction = ImeAction.Done,
                ),
                onKeyboardAction = { apply() },
                modifier = Modifier
                    .weight(1f)
                    .clip(ToolboxTheme.shapes.card)
                    .background(colors.trackOnInk)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .semantics { contentDescription = fieldDescription },
            )
            Text(unit, style = typography.unitMedium, color = colors.onInk)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StepPill(R.string.sound_cal_minus_1, R.string.sound_cal_minus_1_description, Modifier.weight(1f)) {
                step(-CalibrationMath.REFERENCE_COARSE_STEP_DB)
            }
            StepPill(R.string.sound_cal_minus_01, R.string.sound_cal_minus_01_description, Modifier.weight(1f)) {
                step(-CalibrationMath.REFERENCE_FINE_STEP_DB)
            }
            StepPill(R.string.sound_cal_plus_01, R.string.sound_cal_plus_01_description, Modifier.weight(1f)) {
                step(CalibrationMath.REFERENCE_FINE_STEP_DB)
            }
            StepPill(R.string.sound_cal_plus_1, R.string.sound_cal_plus_1_description, Modifier.weight(1f)) {
                step(CalibrationMath.REFERENCE_COARSE_STEP_DB)
            }
        }
        val preview = when {
            reference == null -> stringResource(R.string.sound_cal_reference_invalid)
            CalibrationMath.exceedsLimit(reference, nominalDb) ->
                stringResource(R.string.sound_cal_preview_clamped, formatOffset(CalibrationMath.offsetFromReference(reference, nominalDb)))
            else -> stringResource(R.string.sound_cal_preview, formatOffset(CalibrationMath.offsetFromReference(reference, nominalDb)))
        }
        Text(
            text = preview,
            style = typography.body,
            color = colors.onInk,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SheetButton(
                text = stringResource(R.string.sound_cal_apply),
                onClick = apply,
                primary = true,
                enabled = reference != null,
                modifier = Modifier.weight(1f),
            )
            SheetButton(
                text = stringResource(R.string.sound_cal_cancel),
                onClick = onCancel,
                primary = false,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 偏移微调（±0.5 dB，立即生效）和「恢复默认」。 */
@Composable
private fun OffsetBlock(offsetDb: Float, enabled: Boolean, onNudge: (Float) -> Unit, onReset: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val step = CalibrationMath.FINE_STEP_DB
    val max = CalibrationMath.MAX_OFFSET_DB
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.sound_cal_offset),
            style = typography.body.copy(fontWeight = typography.sheetTitle.fontWeight),
            color = Category.SOUND.color.container,
            modifier = Modifier.semantics { heading() },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetCircleButton(
                icon = ToolboxIcons.Minus,
                contentDescription = stringResource(R.string.sound_cal_offset_down),
                enabled = enabled && offsetDb > -max,
                onClick = { onNudge(-step) },
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                NumericText(
                    text = stringResource(R.string.sound_cal_offset_value, formatOffset(offsetDb)),
                    style = typography.readingCard,
                    color = colors.onInk,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.sound_cal_offset_step),
                    style = typography.label,
                    color = colors.onInkSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            SheetCircleButton(
                icon = ToolboxIcons.Plus,
                contentDescription = stringResource(R.string.sound_cal_offset_up),
                enabled = enabled && offsetDb < max,
                onClick = { onNudge(step) },
            )
        }
        SheetButton(
            text = stringResource(R.string.sound_cal_reset),
            onClick = onReset,
            primary = false,
            enabled = enabled && offsetDb != 0f,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 一行小字：音源、按哪个标称灵敏度换算、总偏移（标称 + 用户）。 */
@Composable
private fun SourceLine(source: MicAudioSource, userOffsetDb: Float) {
    val basis = stringResource(
        when (source) {
            MicAudioSource.UNPROCESSED -> R.string.sound_cal_basis_unprocessed
            MicAudioSource.VOICE_RECOGNITION -> R.string.sound_cal_basis_voice_recognition
        },
    )
    Text(
        text = stringResource(
            R.string.sound_cal_source_line,
            stringResource(source.label),
            basis,
            formatOffset(SoundMath.levelOffset(source, userOffsetDb)),
        ),
        style = ToolboxTheme.typography.label,
        color = ToolboxTheme.colors.onInkSecondary,
    )
}

/**
 * 深色卡片上的胶囊按钮，高 52（可点区域 ≥ 48）：[primary] 是分类色底深字，否则白底深字；不可用时深灰底、浅灰字。
 */
@Composable
private fun SheetButton(text: String, onClick: () -> Unit, primary: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val accent = Category.SOUND.color.container
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> colors.trackOnInk
            primary -> accent
            else -> colors.card
        },
        animationSpec = motion.controlColor(),
        label = "sheet-button-bg",
    )
    val fg by animateColorAsState(if (enabled) colors.ink else colors.onInkSecondary, motion.controlColor(), label = "sheet-button-fg")
    Box(
        modifier = modifier
            .heightIn(min = 52.dp)
            .pressable(enabled = enabled, onClick = onClick)
            .clip(ToolboxTheme.shapes.pill)
            .background(bg)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = ToolboxTheme.typography.secondaryButton, color = fg, textAlign = TextAlign.Center)
    }
}

/** 参照读数的步进胶囊（「−1」「+0.1」…）：白底深字，高 48。 */
@Composable
private fun StepPill(label: Int, description: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val text = stringResource(label)
    val spoken = stringResource(description)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = spoken }
            .pressable(onClick = onClick)
            .clip(ToolboxTheme.shapes.pill)
            .background(colors.card)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        NumericText(text, style = ToolboxTheme.typography.pillButton, color = colors.ink, textAlign = TextAlign.Center)
    }
}

/** 深色卡片上的圆形步进按钮，48 dp：白底深色图标；不可用时深灰底、浅灰图标。 */
@Composable
private fun SheetCircleButton(icon: ImageVector, contentDescription: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = ToolboxTheme.colors
    val bg by animateColorAsState(if (enabled) colors.card else colors.trackOnInk, ToolboxTheme.motion.controlColor(), label = "sheet-step-bg")
    Box(
        modifier = Modifier
            .size(48.dp)
            .semantics { this.contentDescription = contentDescription }
            .pressable(enabled = enabled, onClick = onClick)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = if (enabled) colors.ink else colors.onInkSecondary, modifier = Modifier.size(22.dp))
    }
}

/** 输入框只收数字和一个小数点（逗号当小数点），整数最多 3 位、小数 1 位。 */
private object ReferenceInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = CalibrationMath.sanitizeReferenceInput(original)
        if (clean != original) replace(0, length, clean)
    }
}

/** 一位小数，负号 U+2212。 */
internal fun formatTenth(value: Float): String =
    String.format(Locale.ROOT, "%.1f", CalibrationMath.roundToTenth(value)).replace('-', '−')

/** 带符号的偏移：「+3.5」「−17.5」「0.0」。 */
internal fun formatOffset(db: Float): String {
    val v = CalibrationMath.roundToTenth(db)
    val digits = String.format(Locale.ROOT, "%.1f", abs(v))
    return when {
        v > 0f -> "+$digits"
        v < 0f -> "−$digits"
        else -> digits
    }
}

/**
 * 卡片往下拖：[offset] 跟着手指（只能往下），松手时按速度和距离决定关掉还是弹回。
 * 同时是卡片内容滚动的 [NestedScrollConnection]：内容滚到顶以后剩下的下拉交给卡片，卡片被拖下去时上推先把卡片推回去。
 * 和 `InfoSheet` 里的同一套规则（那边是私有的）。
 */
@Stable
private class CalibrationSheetDrag(
    private val scope: CoroutineScope,
    private val motion: ToolboxMotion,
    private val dismissVelocity: Float,
    private val onDismiss: () -> Unit,
) : NestedScrollConnection {

    /** 卡片往下移了多少（px）。 */
    var offset by mutableFloatStateOf(0f)
        private set

    /** 卡片高度（px）。 */
    var height = 0

    private var settling: Job? = null

    fun dragBy(delta: Float): Float {
        settling?.cancel()
        val next = (offset + delta).coerceAtLeast(0f)
        val used = next - offset
        offset = next
        return used
    }

    fun release(velocity: Float) {
        if (offset <= 0f) return
        val dismiss = velocity > dismissVelocity || (velocity > -dismissVelocity && offset > height * DismissFraction)
        if (dismiss) onDismiss()
        val target = if (dismiss) height.toFloat() else 0f
        settling?.cancel()
        settling = scope.launch {
            animate(offset, target, initialVelocity = velocity, animationSpec = motion.sheetSettle()) { value, _ ->
                offset = value
            }
        }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y < 0f && offset > 0f) Offset(0f, dragBy(available.y)) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0f) Offset(0f, dragBy(available.y)) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (offset <= 0f) return Velocity.Zero
        release(available.y)
        return available
    }
}

/** 拖过卡片高度的这个比例，松手就关掉（同说明卡）。 */
private const val DismissFraction = 0.25f

/** 往下甩的速度超过这个就关掉（同说明卡）。 */
private val DismissVelocity = 900.dp

// ---- 预览 ----

private val previewState = CalibrationSheetState(
    levelText = "62.4",
    clipping = false,
    noSignal = false,
    source = MicAudioSource.UNPROCESSED,
    userOffsetDb = -2.5f,
    ready = true,
    canCompare = true,
    compare = CompareStep.Idle,
    entryMeasuredDb = null,
)

@Composable
private fun SheetPreview(state: CalibrationSheetState) {
    ToolboxTheme(reducedMotion = true) {
        SoundCalibrationSheet(visible = true, onDismiss = {}, state = state, actions = CalibrationActions.Noop)
    }
}

@Preview(name = "校准卡", widthDp = 390, heightDp = 900, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun CalibrationSheetPreview() = SheetPreview(previewState)

@Preview(name = "校准卡 · 测量中", widthDp = 390, heightDp = 900, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun CalibrationMeasuringPreview() =
    SheetPreview(previewState.copy(compare = CompareStep.Measuring(1, 0.42f, 3)))

@Preview(name = "校准卡 · 输入参照 · 窄屏大字", widthDp = 360, heightDp = 900, fontScale = 1.3f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun CalibrationEntryPreview() = SheetPreview(
    previewState.copy(
        compare = CompareStep.Entry(MicAudioSource.UNPROCESSED, -67.6f),
        entryMeasuredDb = 59.9f,
    ),
)
