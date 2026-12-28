package dev.toolbox.feature.ruler

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolTopBar
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.abs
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
    BackHandler(enabled = state.draftPxPerMm != null, onBack = vm::cancelCalibration)
    val actions = remember(vm, nav) {
        RulerActions(
            onBack = nav::back,
            onSelectMode = vm::selectMode,
            onMoveEdge = vm::moveEdge,
            onCircle = vm::setCircle,
            onStartCalibration = vm::startCalibration,
            onDraft = vm::setDraft,
            onSave = vm::saveCalibration,
            onCancel = vm::cancelCalibration,
            onReset = vm::resetCalibration,
        )
    }
    RulerScreen(state, actions)
}

/** 直尺页面的动作。 */
class RulerActions(
    val onBack: () -> Unit,
    val onSelectMode: (RulerMode) -> Unit,
    val onMoveEdge: (RulerEdge, mm: Float) -> Unit,
    val onCircle: (mm: Float) -> Unit,
    val onStartCalibration: () -> Unit,
    val onDraft: (pxPerMm: Float) -> Unit,
    val onSave: () -> Unit,
    val onCancel: () -> Unit,
    val onReset: () -> Unit,
)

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

/** 整页尺子上画的是哪一种。 */
private enum class RulerPane { LENGTH, CIRCLE, CARD }

/**
 * 直尺页面（无状态）。
 *
 * 和别的工具页不同：整页都是分类色，刻度一直画到屏幕左右两边，手机边靠着东西就能量，所以不用 `ToolScaffold`
 * （它左右留白，内容可以滚动）。顶栏和底部操作行的位置跟别的工具页一样。
 * 左边一排厘米，右边一排英寸，不用切换单位。拖动时手指不用按在线上：按在哪都行，动的是离得近的那条，不挡住要对的位置。
 */
@Composable
fun RulerScreen(state: RulerUiState, actions: RulerActions, modifier: Modifier = Modifier) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val tint = Category.OTHER.color.container
    val motion = ToolboxTheme.motion
    val calibrating = state.draftPxPerMm != null
    val pane = when {
        calibrating -> RulerPane.CARD
        state.mode == RulerMode.LENGTH -> RulerPane.LENGTH
        else -> RulerPane.CIRCLE
    }
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    Box(modifier.fillMaxSize().background(tint)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))) {
            ToolTopBar(
                title = stringResource(R.string.tool_ruler),
                onBack = if (calibrating) actions.onCancel else actions.onBack,
                backContentDescription = stringResource(R.string.action_back),
                modifier = Modifier
                    .windowInsetsPadding(sides)
                    .padding(start = ToolboxDimens.ScreenPadding, top = ToolboxDimens.ScreenPadding, end = ToolboxDimens.ScreenPadding),
                onInfo = { showInfo = true },
                infoContentDescription = stringResource(R.string.ruler_show_info),
            )
            // 三种画法都没有自己的底色：旧的先淡出，新的再淡入，底下始终是整页的分类色
            AnimatedContent(
                targetState = pane,
                modifier = Modifier.fillMaxWidth().weight(1f),
                transitionSpec = { motion.contentSwap() },
                label = "ruler-pane",
            ) { shown ->
                val leaving = transition.targetState == EnterExitState.PostExit
                Box(if (leaving) Modifier.fillMaxSize().clearAndSetSemantics { } else Modifier.fillMaxSize()) {
                    when (shown) {
                        RulerPane.LENGTH -> LengthPane(state, actions.onMoveEdge)
                        RulerPane.CIRCLE -> CirclePane(state, actions.onCircle)
                        RulerPane.CARD -> CardPane(state.draftPxPerMm, actions.onDraft)
                    }
                }
            }
            AnimatedContent(
                targetState = calibrating,
                modifier = Modifier.fillMaxWidth().windowInsetsPadding(sides).padding(ToolboxDimens.ScreenPadding),
                transitionSpec = { motion.contentSwap() },
                label = "ruler-actions",
            ) { saving ->
                if (saving) CalibrationActions(state.scale, actions) else MeasureActions(state, actions)
            }
        }
        InfoSheet(
            visible = showInfo,
            onDismiss = { showInfo = false },
            accentColor = tint,
            title = stringResource(R.string.ruler_info_title),
            closeContentDescription = stringResource(R.string.ruler_close_info),
            rows = listOf(
                InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.ruler_info_what)),
                InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.ruler_info_range)),
                InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.ruler_info_error)),
                InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.ruler_info_failure)),
            ),
        )
    }
}

@Composable
private fun MeasureActions(state: RulerUiState, actions: RulerActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap), verticalAlignment = Alignment.CenterVertically) {
        SegmentedToggle(
            labels = listOf(stringResource(R.string.ruler_mode_length), stringResource(R.string.ruler_mode_circle)),
            selectedIndex = state.mode.ordinal,
            onSelect = { actions.onSelectMode(RulerMode.entries[it]) },
            modifier = Modifier.weight(1f),
        )
        SecondaryActionButton(stringResource(R.string.ruler_calibrate), actions.onStartCalibration, enabled = state.scale != null)
    }
}

/** 校准时的按钮。校准过的可以恢复系统值；放弃这一次用顶栏的返回，没校准过时也有「取消」。 */
@Composable
private fun CalibrationActions(scale: RulerScale?, actions: RulerActions) {
    val calibrated = scale?.source == ScaleSource.CALIBRATED
    ToolActionRow(
        primary = {
            PrimaryActionButton(stringResource(R.string.ruler_save_calibration), actions.onSave, Modifier.fillMaxWidth())
        },
        secondary = {
            SecondaryActionButton(
                text = stringResource(if (calibrated) R.string.ruler_reset_calibration else R.string.ruler_cancel_calibration),
                onClick = if (calibrated) actions.onReset else actions.onCancel,
            )
        },
    )
}

/** 量长度：左右两排刻度，两条横线夹住要量的东西，中间垫一层半透明的白，读数在两条线中间。 */
@Composable
private fun LengthPane(state: RulerUiState, onMoveEdge: (RulerEdge, Float) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val colors = ToolboxTheme.colors
    val density = LocalDensity.current
    val zero = with(density) { ZeroInset.toPx() }
    val area = constraints.maxHeight.toFloat()
    val pxPerMm = state.scale?.pxPerMm
    val maxMm = pxPerMm?.let { RulerMath.maxLengthMm(area - zero - with(density) { BottomInset.toPx() }, it) } ?: 0f
    val topMm = min(state.topMm, maxMm)
    val bottomMm = min(state.bottomMm, maxMm)
    val shownMm = if (pxPerMm != null) bottomMm - topMm else Float.NaN
    val rows = remember(maxMm) { RulerUnit.entries.map { RulerMath.ticks(it, maxMm) } }

    val measurer = rememberTextMeasurer()
    val labelStyle = ToolboxTheme.typography.numericLabel.copy(color = colors.ink)
    // 刻度数字按数字缓存：拖动时每帧都重画，不再逐个量字
    val labels = remember(measurer, labelStyle) { HashMap<Int, TextLayoutResult>() }

    val latest by rememberUpdatedState(Triple(topMm, bottomMm, maxMm))
    val move by rememberUpdatedState(onMoveEdge)
    val description = stringResource(R.string.ruler_length_description)
    val stateText = readingDescription(shownMm)
    val gestures = if (pxPerMm == null) {
        Modifier
    } else {
        Modifier.pointerInput(pxPerMm, zero) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val (top, bottom, _) = latest
                val edge = RulerMath.edgeAt((down.position.y - zero) / pxPerMm, top, bottom)
                val start = if (edge == RulerEdge.TOP) top else bottom
                drag(down.id) { change ->
                    move(edge, (start + (change.position.y - down.position.y) / pxPerMm).coerceIn(0f, latest.third))
                    change.consume()
                }
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .then(gestures)
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = stateText
                if (pxPerMm != null) {
                    progressBarRangeInfo = ProgressBarRangeInfo(shownMm, 0f..(maxMm - topMm).coerceAtLeast(0f))
                    setProgress { v ->
                        move(RulerEdge.BOTTOM, (topMm + v).coerceIn(topMm, maxMm))
                        true
                    }
                }
            },
    ) {
        if (pxPerMm == null) return@Box
        val top = zero + topMm * pxPerMm
        val bottom = zero + bottomMm * pxPerMm
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Glass, Offset(0f, top), Size(size.width, bottom - top))
            rows.forEachIndexed { side, ticks ->
                val left = side == 0
                ticks.forEach { tick ->
                    val y = zero + tick.mm * pxPerMm
                    val length = tickLength(tick.level).toPx()
                    val x = if (left) 0f else size.width
                    drawLine(
                        color = colors.ink.copy(alpha = tickAlpha(tick.level)),
                        start = Offset(x, y),
                        end = Offset(if (left) length else size.width - length, y),
                        strokeWidth = (if (tick.level == TickLevel.MAJOR) MajorTickWidth else MinorTickWidth).toPx(),
                    )
                    tick.label?.let { number ->
                        val text = labels.getOrPut(number) { measurer.measure(number.toString(), labelStyle) }
                        // 横线压过来时数字让开：越近越淡，不和线叠在一起
                        val near = min(abs(y - top), abs(y - bottom)) / 1.dp.toPx()
                        val alpha = ((near - LABEL_HIDDEN_DP) / LABEL_FADE_DP).coerceIn(0f, 1f)
                        if (alpha > 0f) {
                            val inset = LabelInset.toPx()
                            drawText(
                                text,
                                topLeft = Offset(if (left) inset else size.width - inset - text.size.width, y - text.size.height / 2f),
                                alpha = alpha,
                            )
                        }
                    }
                }
            }
            jaw(colors.ink, top)
            jaw(colors.ink, bottom)
        }
        FollowingReadout(top, bottom, area) {
            Readout(shownMm, Modifier.widthIn(max = (this@BoxWithConstraints.maxWidth - ReadoutInset - ReadoutEnd).coerceAtLeast(0.dp)))
        }
    }
}

/**
 * 跟着两条线走的读数：夹得下时在两条线中间，夹不下时挪到外面（[RulerMath.readoutSpot]）。
 * 换地方时滑过去：把旧位置和新位置的差当成偏移，再收到 0，拖动不停也不会跳。
 */
@Composable
private fun FollowingReadout(top: Float, bottom: Float, area: Float, content: @Composable () -> Unit) {
    val motion = ToolboxTheme.motion
    val gap = with(LocalDensity.current) { ReadoutGap.toPx() }
    var height by remember { mutableIntStateOf(0) }
    val target = RulerMath.readoutSpot(top, bottom, height.toFloat(), gap, area)
    var spot by remember { mutableStateOf<ReadoutSpot?>(null) }
    val shift = remember { Animatable(0f) }
    val place by rememberUpdatedState { s: ReadoutSpot -> RulerMath.readoutTop(s, top, bottom, height.toFloat(), gap) }
    LaunchedEffect(target, height > 0) {
        if (height == 0) return@LaunchedEffect
        val from = spot
        if (from != null && from != target) shift.snapTo(shift.value + place(from) - place(target))
        spot = target
        if (shift.value != 0f) shift.animateTo(0f, motion.control())
    }
    Box(
        Modifier
            .offset {
                val y = place(spot ?: target) + shift.value
                IntOffset(ReadoutInset.roundToPx(), y.roundToInt().coerceIn(0, (area.toInt() - height).coerceAtLeast(0)))
            }
            .onSizeChanged { height = it.height },
    ) { content() }
}

/** 量直径：读数在上面，下面一个圆，按住往外拖变大、往里拖变小。圆下边的把手只是告诉人能拖，按哪都行。 */
@Composable
private fun CirclePane(state: RulerUiState, onCircle: (Float) -> Unit) {
    val colors = ToolboxTheme.colors
    val density = LocalDensity.current
    val pxPerMm = state.scale?.pxPerMm
    Column(Modifier.fillMaxSize()) {
        var maxMm by remember { mutableFloatStateOf(Float.POSITIVE_INFINITY) }
        val shownMm = if (pxPerMm != null) min(state.circleMm, maxMm) else Float.NaN
        Readout(
            shownMm,
            Modifier
                .clearAndSetSemantics { }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(start = CircleReadoutInset, top = ToolboxDimens.SectionGapCompact, end = ToolboxDimens.ScreenPadding),
        )
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            if (pxPerMm == null) return@BoxWithConstraints
            val knobPx = with(density) { KnobRadius.toPx() }
            val margin = with(density) { ToolboxDimens.ScreenPadding.toPx() }
            val center = Offset(constraints.maxWidth / 2f, (constraints.maxHeight - knobPx) / 2f)
            val largest = (min(center.x - margin, center.y) * 2f / pxPerMm).coerceAtLeast(RulerMath.MIN_CIRCLE_MM)
            LaunchedEffect(largest) { maxMm = largest }
            val diameter = min(state.circleMm, largest)
            val latest by rememberUpdatedState(diameter)
            val resize by rememberUpdatedState(onCircle)
            val description = stringResource(R.string.ruler_circle_description)
            val stateText = readingDescription(diameter)
            Canvas(
                Modifier
                    .fillMaxSize()
                    .clearAndSetSemantics {
                        contentDescription = description
                        stateDescription = stateText
                        progressBarRangeInfo = ProgressBarRangeInfo(diameter, RulerMath.MIN_CIRCLE_MM..largest)
                        setProgress { v ->
                            resize(v.coerceIn(RulerMath.MIN_CIRCLE_MM, largest))
                            true
                        }
                    }
                    .pointerInput(pxPerMm, center, largest) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            val start = latest
                            val from = (down.position - center).getDistance()
                            drag(down.id) { change ->
                                val moved = (change.position - center).getDistance() - from
                                resize((start + moved * 2f / pxPerMm).coerceIn(RulerMath.MIN_CIRCLE_MM, largest))
                                change.consume()
                            }
                        }
                    },
            ) {
                val radius = diameter * pxPerMm / 2f
                val line = LineWidth.toPx()
                val guide = 1.5.dp.toPx()
                drawCircle(Glass, radius, center)
                drawLine(colors.guide, Offset(center.x - radius, center.y), Offset(center.x + radius, center.y), guide)
                drawLine(colors.guide, Offset(center.x, center.y - radius), Offset(center.x, center.y + radius), guide)
                drawCircle(colors.ink, radius, center, style = Stroke(line))
                drawCircle(colors.ink, KnobRadius.toPx(), Offset(center.x, center.y + radius))
            }
        }
    }
}

/**
 * 校准：画一张和银行卡同比例的卡片框，把真卡放上去，上下拖到一样大，就知道每毫米多少像素。
 * 长边放不下的小屏幕上，框的下边在屏幕外，对左右两条边就行。
 */
@Composable
private fun CardPane(draftPxPerMm: Float?, onDraft: (Float) -> Unit) {
    // 保存或取消以后草稿马上没了，淡出的过程中照旧画最后一次的大小
    val last = remember { floatArrayOf(0f) }
    if (draftPxPerMm != null) last[0] = draftPxPerMm
    val pxPerMm = last[0]
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val latest by rememberUpdatedState(pxPerMm)
    val resize by rememberUpdatedState(onDraft)
    val description = stringResource(R.string.ruler_card_description)
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val start = latest
                    drag(down.id) { change ->
                        resize(start + (change.position.y - down.position.y) / RulerMath.CARD_LONG_MM)
                        change.consume()
                    }
                }
            }
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.TopCenter,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val top = ZeroInset.toPx()
            val card = Size(RulerMath.CARD_SHORT_MM * pxPerMm, RulerMath.CARD_LONG_MM * pxPerMm)
            val left = (size.width - card.width) / 2f
            val corner = CornerRadius(RulerMath.CARD_CORNER_MM * pxPerMm)
            // 线画在框外面：真卡的边正好落在线的内沿
            val line = LineWidth.toPx()
            val outer = Size(card.width + line, card.height + line)
            val visible = min(size.height, top + card.height)
            drawRoundRect(Glass, Offset(left, top), card, corner)
            drawRoundRect(colors.ink, Offset(left - line / 2f, top - line / 2f), outer, corner, Stroke(line))
            grip(colors.ink, min(visible + line / 2f, size.height - GripHeight.toPx()))
        }
        Column(
            modifier = Modifier
                .padding(top = this.maxHeight * 0.3f, start = CardTextInset, end = CardTextInset),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.ruler_card_title), style = typography.cardTitle, color = colors.ink, textAlign = TextAlign.Center)
            Text(
                stringResource(R.string.ruler_card_text),
                style = typography.body,
                color = Category.OTHER.color.onContainerSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 读数：毫米是大字，下面一行小的英寸。 */
@Composable
private fun Readout(mm: Float, modifier: Modifier = Modifier) {
    val typography = ToolboxTheme.typography
    Column(modifier) {
        HeroReading(
            value = if (mm.isFinite()) RulerMath.formatLength(mm, RulerUnit.MM) else stringResource(R.string.value_missing),
            unit = stringResource(R.string.ruler_unit_mm),
            style = typography.readingPanelCompact,
        )
        if (mm.isFinite()) {
            NumericText(
                stringResource(R.string.ruler_inches, RulerMath.formatLength(mm, RulerUnit.INCH)),
                style = typography.readingRow,
                color = Category.OTHER.color.onContainerSecondary,
                // 和大字的字形左边对齐
                modifier = Modifier.padding(start = 3.dp),
            )
        }
    }
}

@Composable
private fun readingDescription(mm: Float): String =
    if (mm.isFinite()) {
        stringResource(R.string.ruler_reading_state, RulerMath.formatLength(mm, RulerUnit.MM), RulerMath.formatLength(mm, RulerUnit.INCH))
    } else {
        stringResource(R.string.value_missing)
    }

/** 一条横线，中间一个把手。 */
private fun DrawScope.jaw(ink: Color, y: Float) {
    drawLine(ink, Offset(0f, y), Offset(size.width, y), LineWidth.toPx())
    grip(ink, y)
}

private fun DrawScope.grip(ink: Color, y: Float) {
    val grip = Size(GripWidth.toPx(), GripHeight.toPx())
    drawRoundRect(ink, Offset((size.width - grip.width) / 2f, y - grip.height / 2f), grip, CornerRadius(grip.height / 2f))
}

private fun tickLength(level: TickLevel) = when (level) {
    TickLevel.MAJOR -> 26.dp
    TickLevel.HALF -> 18.dp
    TickLevel.QUARTER -> 14.dp
    TickLevel.EIGHTH -> 10.dp
    TickLevel.MINOR -> 8.dp
}

private fun tickAlpha(level: TickLevel): Float = when (level) {
    TickLevel.MAJOR -> 1f
    TickLevel.HALF -> 0.8f
    else -> 0.5f
}

/** 夹住的那一段、圆和卡片框里垫的半透明白。 */
private val Glass = Color.White.copy(alpha = 0.38f)

/** 零刻度离直尺区顶边：给「0」留半个字高。 */
private val ZeroInset = 16.dp
private val BottomInset = 4.dp

private val LineWidth = 2.5.dp
private val MajorTickWidth = 2.5.dp
private val MinorTickWidth = 1.5.dp

/** 刻度数字离屏幕边：最长的刻度 26 再空 7。 */
private val LabelInset = 33.dp

/** 横线离数字中心这么近时数字完全不画，再远这么多才完全显示（dp）。 */
private const val LABEL_HIDDEN_DP = 8f
private const val LABEL_FADE_DP = 6f

private val GripWidth = 48.dp
private val GripHeight = 14.dp

/** 读数的左边、右边给两排刻度留的宽度，和离横线的距离。 */
private val ReadoutInset = 84.dp
private val ReadoutEnd = 60.dp
private val ReadoutGap = 16.dp

private val CircleReadoutInset = 24.dp

/** 圆下边的把手，直径 26。 */
private val KnobRadius = 13.dp

private val CardTextInset = 72.dp

// ── 预览 ──

private val previewScale = RulerScale(pxPerMm = 420f / RulerMath.MM_PER_INCH, source = ScaleSource.SYSTEM)

@Composable
private fun RulerPreviewFrame(state: RulerUiState) {
    ToolboxTheme(reducedMotion = true) {
        RulerScreen(state, RulerActions({}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}))
    }
}

@Preview(name = "长度", widthDp = 390, heightDp = 844)
@Composable
private fun RulerLengthPreview() = RulerPreviewFrame(RulerUiState(topMm = 15f, bottomMm = 78.5f, scale = previewScale))

@Preview(name = "长度 · 量到最长", widthDp = 390, heightDp = 844)
@Composable
private fun RulerLongestPreview() = RulerPreviewFrame(RulerUiState(topMm = 0f, bottomMm = 500f, scale = previewScale))

@Preview(name = "长度 · 很短，读数在外面", widthDp = 390, heightDp = 844)
@Composable
private fun RulerShortPreview() = RulerPreviewFrame(RulerUiState(topMm = 40f, bottomMm = 46f, scale = previewScale))

@Preview(name = "圆", widthDp = 390, heightDp = 844)
@Composable
private fun RulerCirclePreview() = RulerPreviewFrame(RulerUiState(RulerMode.CIRCLE, scale = previewScale))

@Preview(name = "圆 · 最大", widthDp = 390, heightDp = 844)
@Composable
private fun RulerLargestCirclePreview() = RulerPreviewFrame(RulerUiState(RulerMode.CIRCLE, circleMm = 500f, scale = previewScale))

@Preview(name = "校准", widthDp = 390, heightDp = 844)
@Composable
private fun RulerCalibratingPreview() = RulerPreviewFrame(RulerUiState(scale = previewScale, draftPxPerMm = 16.4f))

@Preview(name = "校准 · 校准过 · 小屏放不下", widthDp = 360, heightDp = 600)
@Composable
private fun RulerCalibratingSmallPreview() = RulerPreviewFrame(
    RulerUiState(scale = RulerScale(16.2f, ScaleSource.CALIBRATED), draftPxPerMm = 16.2f),
)

@Preview(name = "还没读到屏幕信息", widthDp = 390, heightDp = 844)
@Composable
private fun RulerWaitingPreview() = RulerPreviewFrame(RulerUiState())

@Preview(name = "长度 · 360 dp 大字", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun RulerLargeFontPreview() = RulerPreviewFrame(RulerUiState(topMm = 5f, bottomMm = 95f, scale = previewScale))
