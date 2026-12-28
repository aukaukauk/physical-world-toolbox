package dev.toolbox.feature.ruler

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 直尺入口。签名固定，导航图直接调用。 */
@Composable
fun RulerRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel { RulerViewModel(PreferencesRulerCalibrationStore(appContext), options = it.options.of(ToolId.RULER)) }
    val state by vm.state.collectAsStateWithLifecycle()
    val display = rememberRulerDisplay()
    LaunchedEffect(vm, display) { vm.onDisplay(display) }
    // 校准中按返回：先退出校准，不离开页面
    BackHandler(enabled = state.calibration != null, onBack = vm::cancelCalibration)
    val calibration = remember(vm) {
        RulerCalibrationActions(
            onStart = vm::startCalibration,
            onSelectReference = vm::selectReference,
            onMoveLine = vm::setCalibrationLine,
            onNudge = vm::nudgeCalibrationLine,
            onStepCustom = vm::stepCustomLength,
            onSave = vm::saveCalibration,
            onCancel = vm::cancelCalibration,
            onReset = vm::resetCalibration,
        )
    }
    RulerScreen(
        state = state,
        onBack = nav::back,
        onSelectUnit = vm::selectUnit,
        onMoveCursor = vm::setCursor,
        onToggleLock = vm::toggleLock,
        calibration = calibration,
    )
}

/** 校准的几个动作。`usablePx` 是直尺区从零线往下能用的长度（像素）。 */
class RulerCalibrationActions(
    val onStart: (usablePx: Float) -> Unit,
    val onSelectReference: (CalibrationReference, usablePx: Float) -> Unit,
    val onMoveLine: (px: Float) -> Unit,
    val onNudge: (steps: Int, usablePx: Float) -> Unit,
    val onStepCustom: (steps: Int, usablePx: Float) -> Unit,
    val onSave: () -> Unit,
    val onCancel: () -> Unit,
    val onReset: () -> Unit,
) {
    companion object {
        val Noop = RulerCalibrationActions({}, { _, _ -> }, {}, { _, _ -> }, { _, _ -> }, {}, {}, {})
    }
}

/**
 * 系统报告的屏幕信息。纵向物理密度 ydpi 换算长度；当前显示模式的物理分辨率区分屏幕和分辨率档位（校准按它存）。
 * 配置变化（换屏、换分辨率）时重新读。
 */
@Composable
private fun rememberRulerDisplay(): RulerDisplay {
    val resources = LocalResources.current
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    return remember(resources, view, configuration) {
        val metrics = resources.displayMetrics
        val mode = view.display?.mode
        RulerDisplay(
            xdpi = metrics.xdpi,
            ydpi = metrics.ydpi,
            densityDpi = metrics.densityDpi,
            widthPx = mode?.physicalWidth ?: metrics.widthPixels,
            heightPx = mode?.physicalHeight ?: metrics.heightPixels,
        )
    }
}

/**
 * 直尺页面（无状态）。
 *
 * 直尺区的长度按窗口高度定：除去顶栏、单位卡和底部按钮，剩下的都给直尺，一屏放得下就不用滚动。
 * 直尺区里按住上下拖动移动横线（相对移动：手指可以离开横线，不挡住要对的位置）；拖动不会带着页面滚动。
 */
@Composable
fun RulerScreen(
    state: RulerUiState,
    onBack: () -> Unit,
    onSelectUnit: (RulerUnit) -> Unit,
    onMoveCursor: (Float) -> Unit,
    onToggleLock: () -> Unit,
    calibration: RulerCalibrationActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.OTHER.color
    val colors = ToolboxTheme.colors
    val panelHeight = rulerPanelHeight()
    val usablePx = with(LocalDensity.current) { (panelHeight - ZeroInset - BottomInset).toPx() }.coerceAtLeast(0f)
    val draft = state.calibration
    ToolScaffold(
        title = stringResource(R.string.tool_ruler),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.ruler_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            // 进入、退出校准：两组按钮交叉淡入淡出（高度一样，位置不动）
            RulerSwap(target = draft != null, key = { it }) { calibrating ->
                if (!calibrating) {
                    ToolActionRow(
                        primary = {
                            PrimaryActionButton(
                                text = stringResource(if (state.locked) R.string.ruler_locked else R.string.ruler_lock),
                                onClick = onToggleLock,
                                modifier = Modifier.fillMaxWidth(),
                                active = state.locked,
                                activeContainerColor = category.container,
                                activeContentColor = colors.ink,
                                enabled = state.scale != null,
                            )
                        },
                        secondary = {
                            SecondaryActionButton(
                                text = stringResource(R.string.ruler_calibrate),
                                onClick = { calibration.onStart(usablePx) },
                                enabled = state.scale != null && usablePx > 0f,
                            )
                        },
                    )
                } else {
                    ToolActionRow(
                        primary = {
                            PrimaryActionButton(
                                text = stringResource(R.string.ruler_save_calibration),
                                onClick = calibration.onSave,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        },
                        secondary = {
                            SecondaryActionButton(text = stringResource(R.string.ruler_cancel_calibration), onClick = calibration.onCancel)
                        },
                    )
                }
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.ruler_info_title),
                closeContentDescription = stringResource(R.string.ruler_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.ruler_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.ruler_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.ruler_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.ruler_info_failure)),
                ),
            )
        },
    ) {
        RulerPanel(
            state = state,
            height = panelHeight,
            usablePx = usablePx,
            onMoveCursor = onMoveCursor,
            onMoveLine = calibration.onMoveLine,
        )
        // 进入、退出校准：单位卡和校准卡交叉淡入淡出，高度平滑过渡。淡出的校准卡照旧画淡出前的草稿
        RulerSwap(target = draft, key = { it != null }) { shownDraft ->
            Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                if (shownDraft == null) {
                    ControlCard(title = stringResource(R.string.ruler_unit_title)) {
                        OptionGroup(
                            labels = listOf(stringResource(R.string.ruler_unit_option_mm), stringResource(R.string.ruler_unit_option_inch)),
                            selectedIndex = state.unit.ordinal,
                            onSelect = { onSelectUnit(RulerUnit.entries[it]) },
                        )
                    }
                    state.scale?.let { NoteBar(text = referenceText(it), label = stringResource(R.string.ui_note_reference)) }
                } else {
                    state.scale?.let { CalibrationCard(it, shownDraft, usablePx, calibration) }
                    NoteBar(text = stringResource(R.string.ruler_calibration_usage), label = stringResource(R.string.ui_note_usage))
                }
            }
        }
    }
}

/**
 * 同一个位置换一组内容（进入、退出校准）：新的盖在旧的上面淡入，高度平滑过渡（[swapOver]）。
 * 只在 [key] 变了时过渡（拖动横线、点步进器不触发）；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 */
@Composable
private fun <S> RulerSwap(target: S, key: (S) -> Any?, content: @Composable (S) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = "ruler-mode",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics { } else Modifier) { content(shown) }
    }
}

/** 直尺区的高度：窗口高度减去顶栏、单位卡、底部按钮和间距，夹在 [MinRulerHeight]..[MaxRulerHeight]。 */
@Composable
private fun rulerPanelHeight(): Dp {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val available = with(density) { (window.height - insets.getTop(this) - insets.getBottom(this)).coerceAtLeast(0).toDp() }
    return (available - RulerChrome).coerceIn(MinRulerHeight, MaxRulerHeight)
}

/**
 * 直尺区：左边是刻度（毫米尺每 1 mm 一条、整厘米标数字；英寸尺每 1/16 英寸一条），顶部是零线，
 * 一条可拖动的测量横线（校准时是校准横线），读数跟在横线旁边，右下角是用法提示。
 */
@Composable
private fun RulerPanel(
    state: RulerUiState,
    height: Dp,
    usablePx: Float,
    onMoveCursor: (Float) -> Unit,
    onMoveLine: (Float) -> Unit,
) {
    val category = Category.OTHER.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val density = LocalDensity.current
    val zeroPx = with(density) { ZeroInset.toPx() }
    val scale = state.scale
    val draft = state.calibration
    val maxMm = scale?.let { RulerMath.maxLengthMm(usablePx, it.pxPerMm) } ?: 0f
    val ticks = remember(state.unit, maxMm) { RulerMath.ticks(state.unit, maxMm) }
    // 横线离零线多远（像素）：测量横线按毫米存，夹在直尺区里；校准横线直接是像素
    val linePx = when {
        scale == null -> null
        draft != null -> draft.linePx.coerceIn(0f, usablePx)
        else -> min(state.cursorMm, maxMm) * scale.pxPerMm
    }
    val shownMm = if (scale != null) min(state.cursorMm, maxMm) else Float.NaN

    val latestState by rememberUpdatedState(state)
    val latestUsable by rememberUpdatedState(usablePx)
    val moveCursor by rememberUpdatedState(onMoveCursor)
    val moveLine by rememberUpdatedState(onMoveLine)

    val description = stringResource(R.string.ruler_description)
    val stateText = when {
        scale == null -> stringResource(R.string.value_missing)
        draft != null -> stringResource(R.string.ruler_state_calibrating, RulerMath.formatReference(draft.referenceMm))
        state.unit == RulerUnit.MM -> stringResource(R.string.ruler_state_mm, RulerMath.formatLength(shownMm, RulerUnit.MM))
        else -> stringResource(R.string.ruler_state_inch, RulerMath.formatLength(shownMm, RulerUnit.INCH))
    }
    val adjustable = scale != null && draft == null && !state.locked && maxMm > 0f

    val textMeasurer = rememberTextMeasurer()
    val labelStyle = typography.numericLabel.copy(color = colors.ink)
    // 刻度数字（整厘米、整英寸）的排版按数字缓存：拖动横线时每帧都重画，不再每帧逐个量字、拼字符串。
    // 字号、颜色、密度变了（换了样式或测量器）才重新量
    val labelLayouts = remember(textMeasurer, labelStyle) { HashMap<Int, TickLabel>() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(ToolboxTheme.shapes.panel)
            .background(category.container)
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = stateText
                if (adjustable) {
                    progressBarRangeInfo = ProgressBarRangeInfo(shownMm, 0f..maxMm)
                    setProgress { v ->
                        moveCursor(v.coerceIn(0f, maxMm))
                        true
                    }
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val s = latestState
                    val sc = s.scale ?: return@awaitEachGesture
                    val d = s.calibration
                    // 锁定时不拦手势：在直尺区上也能滚动页面
                    if (d == null && s.locked) return@awaitEachGesture
                    down.consume()
                    val usable = latestUsable
                    val start = if (d != null) d.linePx.coerceIn(0f, usable) else min(s.cursorMm * sc.pxPerMm, usable)
                    drag(down.id) { change ->
                        val px = (start + change.position.y - down.position.y).coerceIn(0f, usable)
                        if (d != null) moveLine(px) else moveCursor(px / sc.pxPerMm)
                        change.consume()
                    }
                }
            },
    ) {
        Canvas(Modifier.matchParentSize()) {
            val sc = scale ?: return@Canvas
            val ppm = sc.pxPerMm
            ticks.forEach { t ->
                val y = zeroPx + t.mm * ppm
                val len = tickLength(t.level).toPx()
                val width = (if (t.level == TickLevel.MAJOR || t.level == TickLevel.HALF) MajorTickWidth else MinorTickWidth).toPx()
                drawRect(colors.ink, Offset(0f, y - width / 2f), Size(len, width))
            }
            val zeroW = ZeroLineWidth.toPx()
            drawRect(colors.ink, Offset(0f, zeroPx - zeroW / 2f), Size(size.width, zeroW))
            val cursorW = CursorWidth.toPx()
            if (linePx != null) {
                drawRect(colors.ink, Offset(0f, zeroPx + linePx - cursorW / 2f), Size(size.width, cursorW))
            }
            // 刻度数字最后画：横线压到数字（字形上下各外扩 2 dp）时先垫一块底色，横线在数字处断开，数字完整
            val pad = 2.dp.toPx()
            val labelX = LabelStart.toPx()
            ticks.forEach { t ->
                // 零线本身就是一条通栏的线，不再标 0
                val label = t.label
                if (label != null && label > 0) {
                    val y = zeroPx + t.mm * ppm
                    val text = labelLayouts.getOrPut(label) { TickLabel(textMeasurer.measure(label.toString(), labelStyle)) }
                    val top = y - text.layout.size.height / 2f
                    if (linePx != null) {
                        val lineY = zeroPx + linePx
                        val inkTop = top + text.ink.top - pad
                        val inkBottom = top + text.ink.bottom + pad
                        val lineTop = lineY - cursorW / 2f
                        val lineBottom = lineY + cursorW / 2f
                        if (lineBottom > inkTop && lineTop < inkBottom) {
                            // 底色上下包住整条横线：横线在数字处整段断开，不会只被啃掉半边
                            val coverTop = min(inkTop, lineTop)
                            val coverBottom = max(inkBottom, lineBottom)
                            drawRect(
                                category.container,
                                Offset(labelX + text.ink.left - pad, coverTop),
                                Size(text.ink.width + pad * 2f, coverBottom - coverTop),
                            )
                        }
                    }
                    drawText(text.layout, topLeft = Offset(labelX, top))
                }
            }
        }
        val hint = stringResource(
            when {
                draft != null -> R.string.ruler_hint_calibrating
                state.locked -> R.string.ruler_hint_locked
                else -> R.string.ruler_hint
            },
        )
        RulerOverlay(lineY = { linePx?.let { zeroPx + it } ?: zeroPx }, modifier = Modifier.matchParentSize()) {
            Readout(state, shownMm)
            StatusChip(hint)
        }
    }
}

/**
 * 直尺区上的两样东西：读数（右侧，跟着横线，下面放得下就在横线下面，否则在上面，并且不压到提示）和右下角的提示。
 * 横线位置在布局阶段读。
 */
@Composable
private fun RulerOverlay(lineY: () -> Float, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val readout = measurables[0].measure(loose.copy(maxWidth = (width - ReadoutStartReserve.roundToPx()).coerceAtLeast(0)))
        val chip = measurables[1].measure(loose.copy(maxWidth = (width - 2 * ChipMargin.roundToPx()).coerceAtLeast(0)))
        val margin = ChipMargin.roundToPx()
        val gap = ReadoutGap.roundToPx()
        val chipTop = height - margin - chip.height
        val y = lineY().roundToInt()
        val below = y + gap
        // 放在横线上面时也不能压到提示：横线落在提示那一截里（量到直尺区最底下）时，读数停在提示上方
        val top = if (below + readout.height <= chipTop - gap / 2) below else minOf(y - gap, chipTop - gap / 2) - readout.height
        layout(width, height) {
            readout.place(width - ReadoutEnd.roundToPx() - readout.width, top.coerceIn(0, (height - readout.height).coerceAtLeast(0)))
            chip.place(width - margin - chip.width, chipTop)
        }
    }
}

/** 横线旁的读数：测量时是长度和单位；校准时是参照物和它的长度。 */
@Composable
private fun Readout(state: RulerUiState, shownMm: Float) {
    val category = Category.OTHER.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val draft = state.calibration
    Column(horizontalAlignment = Alignment.End) {
        if (draft != null) {
            Text(referenceLabel(draft.reference), style = typography.sectionLabel, color = category.onContainerSecondary)
            NumericText(RulerMath.formatReference(draft.referenceMm), style = typography.readingLarge, color = colors.ink)
            Text(stringResource(R.string.ruler_unit_mm), style = typography.unitMedium, color = colors.ink)
        } else {
            val value = if (state.scale == null) stringResource(R.string.value_missing) else RulerMath.formatLength(shownMm, state.unit)
            NumericText(value, style = typography.readingLarge, color = colors.ink)
            Text(
                stringResource(if (state.unit == RulerUnit.MM) R.string.ruler_unit_mm else R.string.ruler_unit_inch),
                style = typography.unitMedium,
                color = colors.ink,
            )
        }
    }
}

/** 校准卡：选参照物（放不下的不能选）、自定长度、按像素微调横线，显示算出的 dpi 和系统报告的差。 */
@Composable
private fun CalibrationCard(scale: RulerScale, draft: CalibrationDraft, usablePx: Float, actions: RulerCalibrationActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val references = CalibrationReference.entries
    val disabled = references.indices.filter { i ->
        val mm = references[i].mm
        i != draft.reference.ordinal && mm != null && !RulerMath.fits(mm, usablePx, scale.pxPerMm)
    }.toSet()
    ControlCard(
        title = stringResource(R.string.ruler_calibration_title),
        trailing = if (scale.source == ScaleSource.CALIBRATED) {
            { SmallPillButton(stringResource(R.string.ruler_reset_calibration), onClick = actions.onReset, containerColor = colors.track) }
        } else {
            null
        },
    ) {
        OptionGroup(
            labels = references.map { referenceLabel(it) },
            selectedIndex = draft.reference.ordinal,
            onSelect = { actions.onSelectReference(references[it], usablePx) },
            disabledIndices = disabled,
        )
        Text(
            stringResource(
                if (draft.reference == CalibrationReference.CUSTOM) R.string.ruler_reference_custom_caption else R.string.ruler_reference_card_caption,
            ),
            style = typography.note,
            color = colors.inkSecondary,
        )
        if (draft.reference == CalibrationReference.CUSTOM) {
            val longer = RulerMath.stepCustom(draft.customMm, 1)
            StepperRow(
                value = String.format(Locale.ROOT, "%.1f", draft.customMm),
                caption = stringResource(R.string.ruler_custom_length_caption),
                onDecrement = { actions.onStepCustom(-1, usablePx) },
                onIncrement = { actions.onStepCustom(1, usablePx) },
                canDecrement = draft.customMm > RulerMath.MIN_CUSTOM_MM,
                canIncrement = longer > draft.customMm && longer * draft.pxPerMm <= usablePx,
                decrementContentDescription = stringResource(R.string.ruler_length_shorter),
                incrementContentDescription = stringResource(R.string.ruler_length_longer),
            )
        }
        val system = RulerMath.pxPerMmFromDpi(scale.systemDpi)
        StepperRow(
            value = RulerMath.formatDpi(RulerMath.dpiOf(draft.pxPerMm)),
            caption = stringResource(
                R.string.ruler_draft_caption,
                RulerMath.formatDpi(scale.systemDpi),
                system?.let { RulerMath.formatPercent(RulerMath.deviation(draft.pxPerMm, it)) } ?: stringResource(R.string.value_missing),
            ),
            onDecrement = { actions.onNudge(-1, usablePx) },
            onIncrement = { actions.onNudge(1, usablePx) },
            canDecrement = draft.linePx > 1f,
            canIncrement = draft.linePx < usablePx,
            decrementContentDescription = stringResource(R.string.ruler_draft_up),
            incrementContentDescription = stringResource(R.string.ruler_draft_down),
        )
        if (draft.rejected) {
            Text(stringResource(R.string.ruler_calibration_rejected), style = typography.bodyStrong, color = colors.alert)
        }
    }
}

@Composable
private fun referenceLabel(reference: CalibrationReference): String = stringResource(
    when (reference) {
        CalibrationReference.CARD_LONG -> R.string.ruler_reference_card_long
        CalibrationReference.CARD_SHORT -> R.string.ruler_reference_card_short
        CalibrationReference.CUSTOM -> R.string.ruler_reference_custom
    },
)

@Composable
private fun referenceText(scale: RulerScale): String = when (scale.source) {
    ScaleSource.CALIBRATED -> {
        val system = RulerMath.pxPerMmFromDpi(scale.systemDpi)
        stringResource(
            R.string.ruler_reference_calibrated,
            RulerMath.formatDpi(scale.dpi),
            RulerMath.formatDpi(scale.systemDpi),
            system?.let { RulerMath.formatPercent(RulerMath.deviation(scale.pxPerMm, it)) } ?: stringResource(R.string.value_missing),
        )
    }
    ScaleSource.SYSTEM -> stringResource(R.string.ruler_reference_system, RulerMath.formatDpi(scale.systemDpi))
    ScaleSource.FALLBACK -> stringResource(R.string.ruler_reference_fallback, RulerMath.formatDpi(scale.systemDpi))
}

/**
 * 一个刻度数字的排版和字形实际占的范围（相对排版框的左上角）。排版框上下还有行距的空白，
 * 横线从数字上方的空白经过时不该被截断，所以按字形判断。
 */
private class TickLabel(val layout: TextLayoutResult) {
    val ink: Rect = layout.getPathForRange(0, layout.layoutInput.text.length).getBounds()
}

/** 刻度长度：厘米 / 英寸最长，往下逐级变短。 */
private fun tickLength(level: TickLevel): Dp = when (level) {
    TickLevel.MAJOR -> 36.dp
    TickLevel.HALF -> 26.dp
    TickLevel.QUARTER -> 20.dp
    TickLevel.EIGHTH -> 16.dp
    TickLevel.MINOR -> 13.dp
}

/** 零线离直尺区顶边的距离：直尺区是圆角，零线放在圆角下面，刻度从这里开始才完整。 */
private val ZeroInset = 16.dp

/** 直尺区底部留白（同样避开圆角）。 */
private val BottomInset = 12.dp

private val ZeroLineWidth = 2.dp
private val CursorWidth = 4.dp
private val MajorTickWidth = 2.dp
private val MinorTickWidth = 1.5.dp

/** 刻度数字的左边：最长的刻度（36）右边再空 8。 */
private val LabelStart = 44.dp

/** 读数右边距、离横线的距离，读数左边给刻度和数字留的宽度。 */
private val ReadoutEnd = 22.dp
private val ReadoutGap = 18.dp
private val ReadoutStartReserve = 72.dp
private val ChipMargin = 18.dp

/** 直尺区以外占的高度：顶栏 68、上下间距、单位卡约 110、底部按钮 80。 */
private val RulerChrome = 300.dp
private val MinRulerHeight = 300.dp
private val MaxRulerHeight = 720.dp

// ── 预览 ──

private val previewScale = RulerScale(pxPerMm = 420f / RulerMath.MM_PER_INCH, source = ScaleSource.SYSTEM, systemDpi = 420f)

@Composable
private fun RulerPreviewFrame(state: RulerUiState) {
    ToolboxTheme(reducedMotion = true) {
        RulerScreen(
            state = state,
            onBack = {},
            onSelectUnit = {},
            onMoveCursor = {},
            onToggleLock = {},
            calibration = RulerCalibrationActions.Noop,
        )
    }
}

@Preview(name = "毫米", widthDp = 390, heightDp = 844)
@Composable
private fun RulerMmPreview() = RulerPreviewFrame(RulerUiState(cursorMm = 63.5f, scale = previewScale))

@Preview(name = "英寸 · 已锁定 · 已校准", widthDp = 390, heightDp = 844)
@Composable
private fun RulerInchPreview() = RulerPreviewFrame(
    RulerUiState(
        unit = RulerUnit.INCH,
        cursorMm = 50.8f,
        locked = true,
        scale = RulerScale(16.21f, ScaleSource.CALIBRATED, 420f, 16.21f),
    ),
)

@Preview(name = "校准中 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun RulerCalibratingPreview() = RulerPreviewFrame(
    RulerUiState(scale = previewScale, calibration = CalibrationDraft(CalibrationReference.CARD_SHORT, linePx = 53.98f * 16.4f)),
)

@Preview(name = "校准中 · 自定长度 · 结果不可信", widthDp = 390, heightDp = 844)
@Composable
private fun RulerRejectedPreview() = RulerPreviewFrame(
    RulerUiState(
        scale = previewScale,
        calibration = CalibrationDraft(CalibrationReference.CUSTOM, linePx = 300f, customMm = 50f, rejected = true),
    ),
)
