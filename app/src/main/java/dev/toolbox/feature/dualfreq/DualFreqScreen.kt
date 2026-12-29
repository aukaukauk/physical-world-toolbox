package dev.toolbox.feature.dualfreq

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.satelliteLabel
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PlainHeroReading
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingList
import dev.toolbox.ui.components.ReadingRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.drawPositionMark
import dev.toolbox.ui.components.drawSpacecraft
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 双频实验入口。签名固定，导航图直接调用。 */
@Composable
fun DualFreqRoute(nav: AppNavigator) {
    val vm = appViewModel {
        DualFreqViewModel(
            measurements = it.sources.gnssMeasurements?.readings,
            satellites = it.sources.gnssStatus?.readings,
            elapsedNanos = SystemClock::elapsedRealtimeNanos,
            options = it.options.of(ToolId.DUAL_FREQ),
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    // 实验要放着不碰屏幕半分钟：进行中保持亮屏
    KeepScreenOn(state.measuring)
    DualFreqScreen(
        state = state,
        permission = gate.state,
        actions = DualFreqActions(
            onPermissionAction = gate::performNextAction,
            onBack = nav::back,
            onSelectTab = vm::selectTab,
            onResetIono = vm::resetIono,
            onStartShift = vm::startShift,
            onCancelShift = vm::cancelShift,
            onRawData = { nav.openDataSource(DataSourceId.GNSS_MEASUREMENTS) },
        ),
    )
}

/** 页面的回调。 */
class DualFreqActions(
    val onPermissionAction: () -> Unit = {},
    val onBack: () -> Unit = {},
    val onSelectTab: (DualFreqTab) -> Unit = {},
    val onResetIono: () -> Unit = {},
    val onStartShift: () -> Unit = {},
    val onCancelShift: () -> Unit = {},
    val onRawData: () -> Unit = {},
)

/** 双频实验页面（无状态）。 */
@Composable
fun DualFreqScreen(state: DualFreqUiState, permission: PermissionUiState, actions: DualFreqActions) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 实验进行中马达一振手机就动了：整页不出触感
    QuietHaptics(active = state.measuring, reason = "dualfreq-measuring")
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val ready = permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_dual_freq),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.dualfreq_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.gnssPresent) {
            null
        } else {
            { BottomActions(state, ready, actions) }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.dualfreq_info_title),
                closeContentDescription = stringResource(R.string.dualfreq_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.dualfreq_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.dualfreq_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.dualfreq_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.dualfreq_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.dualfreq_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.dualfreq_limit)),
                ),
            )
        },
    ) {
        if (!state.gnssPresent) {
            InstrumentPanel(containerColor = category.container) {
                Text(stringResource(R.string.dualfreq_no_gnss), style = typography.cardTitle, color = colors.ink)
            }
            return@ToolScaffold
        }

        // 只按种类换，读数变化不触发过渡；权限提示带着当时的权限状态
        val panel = when {
            !ready -> DualPanel.PROMPT
            state.rawUnsupported -> DualPanel.UNSUPPORTED
            else -> DualPanel.READING
        }
        PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
            when (shown) {
                DualPanel.PROMPT -> PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.dualfreq_rationale),
                    onAction = actions.onPermissionAction,
                    containerColor = category.container,
                )
                DualPanel.UNSUPPORTED -> InstrumentPanel(containerColor = category.container) {
                    Text(stringResource(R.string.dualfreq_raw_unsupported), style = typography.cardTitle, color = colors.ink)
                }
                DualPanel.READING -> ReadingPanel(state)
            }
        }
        // 页签在主读数区下面；能用时才有（没权限、不提供原始观测量时两个页签都没有内容）
        if (panel == DualPanel.READING) {
            SegmentedToggle(
                labels = stringArrayResource(R.array.dualfreq_tabs).toList(),
                selectedIndex = state.tab.ordinal,
                onSelect = { actions.onSelectTab(DualFreqTab.entries[it]) },
                // 实验进行中不让切走：看不到倒计时就不知道什么时候该动
                disabledIndices = if (state.measuring) setOf(DualFreqTab.IONO.ordinal) else emptySet(),
            )
        }
        // 切页签：下面的卡片淡出淡入，高度跟着过渡
        val motion = ToolboxTheme.motion
        AnimatedContent(targetState = state.tab, transitionSpec = { motion.contentSwap() }, label = "dualfreq-tab") { tab ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                when (tab) {
                    DualFreqTab.IONO -> IonoSections(state)
                    DualFreqTab.SHIFT -> ShiftSections(state)
                }
            }
        }
    }
}

/** 主读数区放什么。 */
private enum class DualPanel { PROMPT, UNSUPPORTED, READING }

@Composable
private fun BottomActions(state: DualFreqUiState, ready: Boolean, actions: DualFreqActions) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val measuring = state.measuring
    val iono = state.tab == DualFreqTab.IONO
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = stringResource(
                    when {
                        iono -> R.string.dualfreq_reset
                        measuring -> R.string.dualfreq_cancel
                        else -> R.string.dualfreq_start
                    },
                ),
                onClick = when {
                    iono -> actions.onResetIono
                    measuring -> actions.onCancelShift
                    else -> actions.onStartShift
                },
                modifier = Modifier.fillMaxWidth(),
                active = !iono && measuring,
                activeContainerColor = category.container,
                activeContentColor = colors.ink,
                enabled = ready && when {
                    iono -> state.receiving
                    else -> measuring || state.canStartShift
                },
            )
        },
        secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), actions.onRawData) },
    )
}

/** 主读数区里图形部分画哪一种。 */
private enum class PanelPicture { SIGNAL, STEPS, SHIFT }

/** 主读数区：左上大数字（或者一句话），下面的图占满左右。各种状态一样高。 */
@Composable
private fun ReadingPanel(state: DualFreqUiState) {
    val picture = when {
        state.tab == DualFreqTab.IONO -> PanelPicture.SIGNAL
        state.measuring -> PanelPicture.STEPS
        else -> PanelPicture.SHIFT
    }
    val motion = ToolboxTheme.motion
    InstrumentPanel(
        containerColor = Category.POSITION.color.container,
        contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PanelHeadline(state)
        AnimatedContent(
            // 连同结果一起交给过渡：重新开始测时，淡出的那张图还是原来的结果
            targetState = picture to resultOf(state.shift),
            contentKey = { it.first },
            modifier = Modifier.fillMaxWidth().height(PICTURE_HEIGHT),
            transitionSpec = { motion.contentSwap() },
            label = "dualfreq-picture",
        ) { (shown, result) ->
            when (shown) {
                PanelPicture.SIGNAL -> SignalPicture(shownReference(state))
                PanelPicture.STEPS -> SwapPane(0.dp) { StepsPicture(state.shift) }
                PanelPicture.SHIFT -> ShiftPicture(result)
            }
        }
    }
}

/**
 * 主读数区顶上写什么：[value] 加 [unit]，或者一句话 [sentence]；三者都为 null 就是还没有。
 *
 * @property live 自己出现的结果，读屏要念出来。
 */
private data class Headline(
    val value: String? = null,
    val unit: String? = null,
    val sentence: String? = null,
    val description: String? = null,
    val live: Boolean = false,
) {
    val absent: Boolean get() = value == null && sentence == null
}

/** 只按种类过渡：倒计时每秒变、ΔTEC 跳动都直接换；读数第一次来立刻淡入，等久了还没有才写「—」。 */
@Composable
private fun PanelHeadline(state: DualFreqUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val body = bodyOf(state)
    val headline = headlineOf(body, state)
    val absent = headline.absent
    val long = rememberLongWait(absent)
    val swap = rememberValueSwap<Headline>(
        key = if (absent) long else body,
        value = if (absent && long) Headline(value = stringResource(R.string.value_missing)) else headline,
        waiting = absent,
    )
    val shown = swap.shown
    Box(
        Modifier
            .padding(start = ToolboxDimens.PanelPadding, top = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding)
            .fillMaxWidth()
            // 一句话和大数字占一样高，换来换去下面的图不动
            .heightIn(min = with(LocalDensity.current) { typography.readingHero.fontSize.toDp() })
            .graphicsLayer { alpha = swap.alpha() }
            .then(
                if (shown.description == null) {
                    Modifier
                } else {
                    Modifier.clearAndSetSemantics {
                        contentDescription = shown.description
                        if (shown.live) liveRegion = LiveRegionMode.Polite
                    }
                },
            ),
    ) {
        if (shown.sentence != null) {
            Text(shown.sentence, style = typography.unitLarge, color = colors.ink)
        } else {
            PlainHeroReading(
                value = { shown.value.orEmpty() },
                unit = shown.unit,
                modifier = Modifier,
                style = typography.readingHero,
                color = colors.ink,
                unitStyle = typography.unitLarge,
            )
        }
    }
}

@Composable
private fun headlineOf(body: PanelBody, state: DualFreqUiState): Headline {
    val tecu = stringResource(R.string.dualfreq_unit_tecu)
    return when (body) {
        PanelBody.IONO_SINGLE -> sentence(stringResource(R.string.dualfreq_single))
        PanelBody.IONO_WAIT -> Headline()
        PanelBody.IONO_NO_PHASE -> {
            // 没有载波相位：读数是仰角最高那一颗的伪距估计
            val row = codeOnlyReference(state.iono) ?: return Headline()
            val value = DualFreqFormat.plain(row.codeTecu, 0)
            val label = satelliteLabel(row.constellationType, row.svid)
            Headline(value, tecu, description = stringResource(R.string.dualfreq_code_ref_description, label, value))
        }
        PanelBody.IONO_READING -> {
            val row = state.iono.reference?.row
            val delta = row?.deltaTecu ?: return Headline()
            val value = DualFreqFormat.deltaTecu(delta)
            val label = satelliteLabel(row.constellationType, row.svid)
            Headline(value, tecu, description = stringResource(R.string.dualfreq_ref_description, label, value))
        }
        PanelBody.SHIFT_NO_PHASE -> sentence(stringResource(R.string.dualfreq_no_phase))
        PanelBody.SHIFT_IDLE -> when {
            // 刚打开、还没收到观测量：不知道能不能测
            !state.everRunning -> Headline()
            state.canStartShift -> sentence(stringResource(R.string.dualfreq_ready))
            else -> sentence(stringResource(R.string.dualfreq_not_ready, state.shift.continuous, PhaseShift.MIN_SATELLITES))
        }
        PanelBody.SHIFT_COUNTDOWN -> {
            val seconds = state.shift.secondsLeft
            Headline(
                value = seconds.toString(),
                unit = stringResource(R.string.dualfreq_unit_seconds),
                description = stringResource(R.string.dualfreq_countdown_description, stringResource(stepHintOf(state.shift.step)), seconds),
            )
        }
        PanelBody.SHIFT_RESULT -> {
            val result = resultOf(state.shift) ?: return Headline()
            val value = DualFreqFormat.centimeters(result.horizontalMeters)
            Headline(
                value = value,
                unit = stringResource(R.string.dualfreq_unit_cm),
                description = stringResource(R.string.dualfreq_result_description, value),
                live = true,
            )
        }
        PanelBody.SHIFT_FAILED -> {
            val failure = (state.shift.outcome as? ShiftOutcome.Failed)?.reason ?: return Headline()
            sentence(failureText(failure), live = true)
        }
    }
}

private fun sentence(text: String, live: Boolean = false) = Headline(sentence = text, description = text, live = live)

/** 实验中这一步该做什么。 */
@StringRes
private fun stepHintOf(step: ShiftStep): Int = when (step) {
    ShiftStep.MOVING -> R.string.dualfreq_step_move
    ShiftStep.STILL_AFTER -> R.string.dualfreq_step_still_after
    ShiftStep.STILL_BEFORE, ShiftStep.IDLE, ShiftStep.RESULT, ShiftStep.FAILED -> R.string.dualfreq_step_still
}

@Composable
private fun failureText(failure: ShiftFailure): String = when (failure) {
    ShiftFailure.TooFewEpochs -> stringResource(R.string.dualfreq_fail_epochs)
    is ShiftFailure.NotEnoughSatellites -> stringResource(R.string.dualfreq_fail_satellites, failure.count)
    ShiftFailure.BadGeometry -> stringResource(R.string.dualfreq_fail_geometry)
    is ShiftFailure.Inconsistent ->
        stringResource(R.string.dualfreq_fail_residual, DualFreqFormat.centimeters(failure.rmsMeters))
}

/**
 * 示意图：地球、电离层，手机到卫星的两路信号（实线低频点，点线高频点，被推迟得更多）。
 * 卫星的高低按参考卫星 [row] 的仰角画；还没有参考卫星时停在一个平常的角度，有了以后转过去。
 */
@Composable
private fun SignalPicture(row: TecRow?) {
    val colors = ToolboxTheme.colors
    // 仰角一秒报一次，每次差零点零几度：到半度才转，不为看不出的差别一直转
    val elevation = animateFloatAsState(
        ((rememberLastNonNull(row?.elevationDeg) ?: DEFAULT_ELEVATION_DEG).toFloat() * 2).roundToInt() / 2f,
        ToolboxTheme.motion.dialTurn(),
        label = "dualfreq-elevation",
    )
    val measurer = rememberTextMeasurer()
    val style = ToolboxTheme.typography.bodyStrong.copy(color = colors.ink)
    val lowText = row?.lowBand ?: stringResource(R.string.dualfreq_band_low)
    val highText = row?.highBand ?: stringResource(R.string.dualfreq_band_high)
    val low = remember(measurer, style, lowText) { measurer.measure(lowText, style) }
    val high = remember(measurer, style, highText) { measurer.measure(highText, style) }
    val path = remember { Path() }
    LiveCanvas(Modifier.fillMaxSize().clearAndSetSemantics { }) {
        val radius = 420.dp.toPx()
        val earth = Offset(size.width / 2, size.height - 34.dp.toPx() + radius)
        val side = 74.dp.toPx()
        val phone = Offset(earth.x - side, earth.y - sqrt(radius * radius - side * side))
        // 太阳翼不出图，也不碰上面的大数字
        val spot = satelliteSpot(elevation.value, right = size.width - 44.dp.toPx() - phone.x, up = phone.y - 26.dp.toPx())
        val satellite = Offset(phone.x + spot.right, phone.y - spot.up)
        val length = hypot(spot.right, spot.up)
        // 垂直于信号、朝左上的方向
        val normal = Offset(-spot.up / length, -spot.right / length)
        val middle = (phone + satellite) / 2f

        fun signal(bend: Float) = path.apply {
            rewind()
            moveTo(satellite.x, satellite.y)
            val control = middle + normal * bend
            quadraticTo(control.x, control.y, phone.x, phone.y)
        }

        drawCircle(colors.card, radius + 62.dp.toPx(), earth, alpha = GLASS_ALPHA, style = Stroke(44.dp.toPx()))
        val width = 3.5.dp.toPx()
        drawPath(
            signal(36.dp.toPx()),
            colors.ink,
            style = Stroke(width, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(1f, 8.dp.toPx()))),
        )
        drawPath(signal(-12.dp.toPx()), colors.ink, style = Stroke(width, cap = StrokeCap.Round))
        drawCircle(colors.inkFill, radius, earth)
        drawPositionMark(colors, phone)
        drawSpacecraft(colors, satellite, tilt = (90f - elevation.value) * SPACECRAFT_TILT)
        drawCentered(high, middle + normal * 36.dp.toPx())
        drawCentered(low, middle - normal * 24.dp.toPx())
    }
}

/** 测位移的结果图：左右是西东、上下是北南，两圈刻度按位移的大小选；还没有结果时只有起点。 */
@Composable
private fun ShiftPicture(result: ShiftOutcome.Success?) {
    val colors = ToolboxTheme.colors
    val measurer = rememberTextMeasurer()
    val style = ToolboxTheme.typography.bodyStrong.copy(color = colors.ink)
    val step = result?.let { ringStepCentimeters(it.horizontalMeters * 100) } ?: DEFAULT_RING_CM
    val innerText = step.toString()
    val outerText = stringResource(R.string.dualfreq_ring_label, step * 2)
    val inner = remember(measurer, style, innerText) { measurer.measure(innerText, style) }
    val outer = remember(measurer, style, outerText) { measurer.measure(outerText, style) }
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics { }) {
        val start = center
        val r = 82.dp.toPx()
        drawCircle(colors.card, r, start, style = Stroke(2.dp.toPx()))
        drawCircle(colors.card, r / 2, start, alpha = 0.6f, style = Stroke(2.dp.toPx()))
        // 刻度数写在位移的另一边，不被连线压住
        val away = if (result != null && result.eastMeters < 0) 1f else -1f
        drawCentered(inner, Offset(start.x + away * (r / 2 + 12.dp.toPx()), start.y))
        drawCentered(outer, Offset(start.x + away * (r + 8.dp.toPx() + outer.size.width / 2f), start.y))
        if (result != null) {
            val perMeter = r / (step * 2) * 100
            val end = Offset(
                start.x + (result.eastMeters * perMeter).toFloat(),
                start.y - (result.northMeters * perMeter).toFloat(),
            )
            drawLine(colors.ink, start, end, 5.dp.toPx(), StrokeCap.Round)
            drawCircle(colors.ink, 6.dp.toPx(), start)
            drawPositionMark(colors, end, scale = 1.2f)
        } else {
            drawCircle(colors.ink, 6.dp.toPx(), start)
        }
    }
}

/**
 * 实验进行中：现在该做什么，和三步各走了多少（条的长短就是各步的时长）。
 * 步骤一变读屏就念出来（实验中关了触感，读屏用户只能靠这个知道什么时候该动）。
 */
@Composable
private fun ColumnScope.StepsPicture(shift: ShiftView) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    // 淡出的时候画最后一步的样子
    val shown = rememberLastNonNull(shift.takeIf { it.running }) ?: shift
    val elapsed = animateFloatAsState(shiftElapsedSeconds(shown).toFloat(), ToolboxTheme.motion.readingSettle(), label = "dualfreq-steps")
    Text(
        stringResource(stepHintOf(shown.step)),
        style = typography.unitLarge,
        color = colors.ink,
        modifier = Modifier
            .padding(horizontal = ToolboxDimens.PanelPadding)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
    Spacer(Modifier.weight(1f))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding, bottom = 28.dp)
            .clearAndSetSemantics { },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ShiftPhases.forEach { phase ->
            Column(
                Modifier.weight(phase.seconds.toFloat()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 每过一秒往前走一截，走的时候每帧重画：只画这一条，不带着整页
                LiveCanvas(Modifier.fillMaxWidth().height(14.dp).clip(ToolboxTheme.shapes.pill), bleed = 0.dp) {
                    val done = ((elapsed.value - phase.startSecond) / phase.seconds).coerceIn(0f, 1f)
                    drawRect(colors.card, alpha = GLASS_ALPHA)
                    drawRect(colors.inkFill, size = Size(size.width * done, size.height))
                }
                Text(
                    stringResource(stepNameOf(phase.step)),
                    style = typography.bodyStrong,
                    color = if (phase.step == shown.step) colors.ink else Category.POSITION.color.onContainerSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@StringRes
private fun stepNameOf(step: ShiftStep): Int = when (step) {
    ShiftStep.MOVING -> R.string.dualfreq_step_name_move
    ShiftStep.STILL_AFTER -> R.string.dualfreq_step_name_still_after
    ShiftStep.STILL_BEFORE, ShiftStep.IDLE, ShiftStep.RESULT, ShiftStep.FAILED -> R.string.dualfreq_step_name_still
}

private fun DrawScope.drawCentered(text: TextLayoutResult, at: Offset) =
    drawText(text, topLeft = Offset(at.x - text.size.width / 2f, at.y - text.size.height / 2f))

private val PICTURE_HEIGHT = 196.dp

/** 还没有参考卫星时，示意图里的卫星有多高。 */
private const val DEFAULT_ELEVATION_DEG = 40.0

/** 视线偏离竖直多少，卫星就跟着歪几成。 */
private const val SPACECRAFT_TILT = 0.6f

/** 叠在分类色上的浅色块（电离层、进度条的底）的不透明度，和地球圆盘一样。 */
private const val GLASS_ALPHA = 0.42f

/** 还没有结果时里面那圈是几厘米。 */
private const val DEFAULT_RING_CM = 5

// ── 电离层页签 ──

@Composable
private fun IonoSections(state: DualFreqUiState) {
    IonoTiles(state)
    // 还没有配成双频的卫星时不显示列表，也不放占位的话
    FollowedBy(
        value = state.iono.takeIf { it.rows.isNotEmpty() },
        gap = ToolboxDimens.SectionGapCompact,
        above = { TecTile(state.iono) },
        below = { SatellitesCard(it) },
    )
}

/** 页面上当参考的那一颗：没有载波相位时是仰角最高、只有伪距估计的。 */
private fun shownReference(state: DualFreqUiState) = state.iono.reference?.row ?: codeOnlyReference(state.iono)?.takeIf { state.ionoCodeOnly }

/** 参考卫星（没有载波相位时是仰角最高、只有伪距估计的那一颗）和它的仰角、L1 延迟、伪距法的噪声；这一刻有几颗双频卫星。 */
@Composable
private fun IonoTiles(state: DualFreqUiState) {
    val reference = state.iono.reference
    val row = shownReference(state)
    ReadingCardRow {
        ReadingTile(
            label = stringResource(R.string.dualfreq_card_reference),
            value = row?.let { satelliteLabel(it.constellationType, it.svid) },
            unit = row?.elevationDeg?.let { stringResource(R.string.dualfreq_elevation, DualFreqFormat.degrees(it)) },
        )
        ReadingTile(
            label = stringResource(R.string.dualfreq_card_l1_delay),
            value = l1DelayMeters(state)?.let(DualFreqFormat::meters),
            unit = stringResource(R.string.dualfreq_unit_m),
        )
    }
    ReadingCardRow {
        ReadingTile(
            label = stringResource(R.string.dualfreq_card_noise),
            value = reference?.row?.noiseTecu?.let { stringResource(R.string.dualfreq_noise_value, DualFreqFormat.noiseTecu(it)) },
            unit = stringResource(R.string.dualfreq_unit_tecu),
        )
        ReadingTile(
            label = stringResource(R.string.dualfreq_card_dual),
            value = state.iono.dualCount.toString().takeIf { state.everRunning },
            unit = null,
        )
    }
}

/**
 * 整行的一块：上面是参考卫星信号路径上的电子总量，下面是最近十分钟：实线载波相位（对齐到伪距的平均水平），点线伪距。
 * 点列在状态里，变了就整段换进缓冲。
 */
@Composable
private fun TecTile(iono: TecSnapshot) {
    val typography = ToolboxTheme.typography
    val points = iono.chart
    val buffer = remember { TimeSeriesBuffer(capacity = CHART_CAPACITY, lineCount = 2) }
    LaunchedEffect(points) {
        buffer.replaceAll(
            points.size,
            { points[it].nanos / 1_000_000L },
            { line, i -> if (line == 0) points[i].phaseTecu else points[i].codeTecu },
        )
    }
    val phaseLine = ChartLines.primary
    val codeLine = ChartLines.comparison
    Column(Modifier.whiteTile().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.dualfreq_total),
                style = typography.cardTitle,
                color = ToolboxTheme.colors.ink,
                modifier = Modifier.weight(1f).alignByBaseline(),
            )
            FadingReading(
                value = iono.reference?.row?.alignedTecu?.let { DualFreqFormat.plain(it, 0) },
                unit = stringResource(R.string.dualfreq_unit_tecu),
                style = typography.readingStat,
                unitStyle = typography.bodyStrong,
                modifier = Modifier.alignByBaseline(),
            )
        }
        TimeSeriesChart(
            data = buffer,
            lines = listOf(phaseLine, codeLine),
            contentDescription = stringResource(R.string.dualfreq_chart_description),
            windowMillis = TecTracker.CHART_WINDOW_NANOS / 1_000_000L,
            range = ChartRange.Auto(minSpan = CHART_MIN_SPAN_TECU),
            // 还没有点时留着同样大的空白，不写占位的话
            emptyText = null,
            height = 96.dp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ChartLegend(stringResource(R.string.dualfreq_chart_phase), line = phaseLine)
            ChartLegend(stringResource(R.string.dualfreq_chart_code), line = codeLine)
        }
    }
}

/** 每颗双频星一行：编号和频段对、仰角、连续多久、周跳次数，右边 ΔTEC。不带标题。 */
@Composable
private fun SatellitesCard(iono: TecSnapshot) {
    val description = stringResource(R.string.dualfreq_sats_description)
    // 滑到一半的行伸到卡片外面的那截裁掉
    Column(Modifier.whiteTile().clipToBounds().semantics { contentDescription = description }.padding(horizontal = 18.dp, vertical = 8.dp)) {
        val rowMotion = rememberRowMotion()
        // 按仰角排序，仰角慢慢变时偶尔两行换位：滑到新位置，不闪
        LookaheadScope {
            val lookahead = this.takeIf { rowMotion }
            Column {
                iono.rows.forEach { row ->
                    key(row.key) { MotionRow(lookahead) { SatelliteRow(row) } }
                }
            }
        }
        ListFooter(iono.rows.size, iono.rowTotal)
    }
}

/** 列不下全部时才写一行。 */
@Composable
private fun ListFooter(shown: Int, total: Int) {
    if (total <= shown) return
    Text(
        stringResource(R.string.dualfreq_sats_footer_capped, shown, total),
        style = ToolboxTheme.typography.label,
        color = ToolboxTheme.colors.inkSecondary,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun SatelliteRow(row: TecRow) {
    val missing = stringResource(R.string.value_missing)
    val title = satelliteLabel(row.constellationType, row.svid) + SEPARATOR +
        stringResource(R.string.dualfreq_sat_bands, row.lowBand, row.highBand)
    val elevation = row.elevationDeg?.let(DualFreqFormat::degrees) ?: missing
    val caption = if (row.deltaTecu != null) {
        stringResource(R.string.dualfreq_sat_caption, elevation, duration(row.arcSeconds), row.slips)
    } else {
        stringResource(R.string.dualfreq_sat_caption_broken, elevation, row.slips)
    }
    val value = row.deltaTecu?.let(DualFreqFormat::deltaTecu) ?: missing
    RowLine(
        title = title,
        caption = caption,
        value = value,
        unit = stringResource(R.string.dualfreq_unit_tecu).takeIf { row.deltaTecu != null },
        description = stringResource(R.string.dualfreq_sat_description, title, caption, value),
    )
}

@Composable
private fun duration(seconds: Long): String {
    val (minutes, rest) = DualFreqFormat.minutesAndSeconds(seconds)
    return if (minutes > 0) {
        stringResource(R.string.dualfreq_duration_minutes, minutes, rest)
    } else {
        stringResource(R.string.dualfreq_duration_seconds, rest)
    }
}

/** 列表里的一行：左两行字、右一个数带单位；整行一个读屏描述。 */
@Composable
private fun RowLine(title: String, caption: String, value: String, unit: String?, description: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clearAndSetSemantics { contentDescription = description }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = typography.bodyStrong, color = colors.ink)
            Text(caption, style = typography.label, color = colors.inkSecondary)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            NumericText(
                value,
                style = typography.readingRow,
                color = colors.ink,
                autoShrink = false,
                modifier = Modifier.alignByBaseline(),
            )
            if (unit != null) Text(unit, style = typography.label, color = colors.ink, modifier = Modifier.alignByBaseline())
        }
    }
}

// ── 载波相位页签 ──

/**
 * 位移的三个分量和拟合残差；再下面是载波相位连续的卫星数（不够就开始不了）、各颗卫星的台阶。
 * 新一轮实验进行中不再显示上一次的结果。
 */
@Composable
private fun ShiftSections(state: DualFreqUiState) {
    val shift = state.shift
    val result = resultOf(shift)
    val centimeters = stringResource(R.string.dualfreq_unit_cm)
    ReadingCardRow {
        ReadingTile(stringResource(R.string.dualfreq_card_east), result?.eastMeters?.let(DualFreqFormat::signedCentimeters), centimeters)
        ReadingTile(stringResource(R.string.dualfreq_card_north), result?.northMeters?.let(DualFreqFormat::signedCentimeters), centimeters)
    }
    ReadingCardRow {
        ReadingTile(stringResource(R.string.dualfreq_card_up), result?.upMeters?.let(DualFreqFormat::signedCentimeters), centimeters)
        ReadingTile(
            label = stringResource(R.string.dualfreq_card_residual),
            value = result?.rmsMeters?.let(DualFreqFormat::millimeters),
            unit = stringResource(R.string.dualfreq_unit_mm),
        )
    }
    FollowedBy(
        value = shift.outcome?.takeIf { !shift.running && it.rows.isNotEmpty() },
        gap = ToolboxDimens.SectionGapCompact,
        above = {
            ReadingList {
                ReadingRow(
                    label = stringResource(R.string.dualfreq_card_continuous),
                    value = if (state.everRunning) shift.continuous.toString() else "",
                    // 不够时写明要几颗：上面留着上次的结果，按钮点不了，得知道为什么
                    unit = if (state.everRunning && shift.continuous < PhaseShift.MIN_SATELLITES) {
                        stringResource(R.string.dualfreq_unit_satellites_short, PhaseShift.MIN_SATELLITES)
                    } else {
                        null
                    },
                    first = true,
                )
            }
        },
        below = { StepsCard(it) },
    )
}

/** 出结果以后：每颗非参考星测到的台阶（右边），下面一行是按解出的位移算回去的值和两者之差。不带标题。 */
@Composable
private fun StepsCard(outcome: ShiftOutcome) {
    val description = stringResource(R.string.dualfreq_steps_description)
    Column(Modifier.whiteTile().semantics { contentDescription = description }.padding(horizontal = 18.dp, vertical = 8.dp)) {
        val shown = visibleSteps(outcome.rows)
        shown.forEach { row ->
            key(row.key) {
                val label = labelOf(row.key)
                val measured = DualFreqFormat.signedCentimeters(row.measuredMeters)
                val caption = stringResource(
                    R.string.dualfreq_step_caption,
                    DualFreqFormat.signedCentimeters(row.predictedMeters),
                    DualFreqFormat.signedCentimeters(row.differenceMeters),
                )
                RowLine(
                    title = label,
                    caption = caption,
                    value = measured,
                    unit = stringResource(R.string.dualfreq_unit_cm),
                    description = stringResource(R.string.dualfreq_step_description, label, measured, caption),
                )
            }
        }
        ListFooter(shown.size, outcome.rows.size)
    }
}

/** [satelliteKey] → 「G12」。 */
private fun labelOf(key: Int): String = satelliteLabel(key / 1000, key % 1000)

/** 拼接用的分隔符（同蓝牙扫描页，直接写在代码里）。 */
private const val SEPARATOR = " · "

/** 十分钟、每秒一点，留些余量。 */
private const val CHART_CAPACITY = 720

/** 纵轴至少跨这么多 TECU，载波相位那条平线不会被放大成噪声。 */
private const val CHART_MIN_SPAN_TECU = 4f

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

private fun previewRow(type: Int, svid: Int, el: Double, delta: Double?, arc: Long, slips: Int, low: String, high: String) = TecRow(
    constellationType = type,
    svid = svid,
    lowBand = low,
    highBand = high,
    elevationDeg = el,
    codeTecu = 31.0,
    deltaTecu = delta,
    alignedTecu = delta?.let { 28.4 + it },
    noiseTecu = if (arc >= 30) 11.6 else null,
    arcSeconds = arc,
    slips = slips,
)

private val previewRows = listOf(
    previewRow(1, 12, 63.0, 0.42, 250, 0, "L1", "L5"),
    previewRow(6, 11, 48.0, -0.18, 412, 1, "E1", "E5a"),
    previewRow(5, 23, 35.0, 0.07, 96, 2, "B1C", "B2a"),
    previewRow(1, 5, 21.0, null, 0, 3, "L1", "L5"),
)

private val previewChart: List<TecPoint> = List(300) { i ->
    val t = i * 1_000_000_000L
    val truth = 28.0 + i * 0.002
    val wobble = ((i * 7919) % 23 - 11) * 1.1
    TecPoint(t, (truth + wobble).toFloat(), if (i >= 30) truth.toFloat() else Float.NaN)
}

private val trackingState = DualFreqUiState(
    receiving = true,
    rawStatus = GnssRawStatus.RUNNING,
    everRunning = true,
    iono = TecSnapshot(
        dualCount = 4,
        reference = TecReference(previewRows[0], 4.1),
        rows = previewRows,
        rowTotal = 4,
        chart = previewChart,
    ),
    shift = ShiftView(continuous = 7),
)

private val previewSteps = listOf(
    StepRow(6011, -0.032, -0.030),
    StepRow(5023, 0.041, 0.043),
    StepRow(1005, -0.074, -0.071),
    StepRow(1019, 0.012, 0.015),
    StepRow(1025, -0.055, -0.058),
    StepRow(6004, 0.020, 0.018),
)

@Composable
private fun DualFreqPreview(state: DualFreqUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        DualFreqScreen(state, permission, DualFreqActions())
    }
}

@Preview(name = "双频实验 · 电离层跟踪中", widthDp = 390, heightDp = 1100)
@Composable
private fun DualFreqIonoPreview() = DualFreqPreview(trackingState)

@Preview(name = "双频实验 · 电离层等待", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqIonoWaitingPreview() = DualFreqPreview(
    DualFreqUiState(receiving = true, rawStatus = GnssRawStatus.RUNNING, everRunning = true, iono = TecSnapshot(dualCount = 3)),
)

@Preview(name = "双频实验 · 电离层 不给载波相位", widthDp = 390, heightDp = 1000)
@Composable
private fun DualFreqIonoNoPhasePreview() = DualFreqPreview(
    DualFreqUiState(
        receiving = true,
        rawStatus = GnssRawStatus.RUNNING,
        everRunning = true,
        noPhase = true,
        iono = TecSnapshot(
            dualCount = 3,
            rows = previewRows.take(3).map { it.copy(deltaTecu = null, alignedTecu = null, noiseTecu = null, arcSeconds = 0) },
            rowTotal = 3,
        ),
    ),
)

@Preview(name = "双频实验 · 单频手机", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqSinglePreview() = DualFreqPreview(
    DualFreqUiState(receiving = true, rawStatus = GnssRawStatus.RUNNING, everRunning = true, singleFrequency = true),
)

@Preview(name = "双频实验 · 不提供原始观测量", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqRawUnsupportedPreview() = DualFreqPreview(
    DualFreqUiState(receiving = true, rawStatus = GnssRawStatus.NOT_SUPPORTED),
)

@Preview(name = "双频实验 · 没权限", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqPermissionPreview() = DualFreqPreview(
    DualFreqUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "双频实验 · 本机没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqNoGnssPreview() = DualFreqPreview(DualFreqUiState(gnssPresent = false))

@Preview(name = "双频实验 · 位移 待开始", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqShiftIdlePreview() = DualFreqPreview(trackingState.copy(tab = DualFreqTab.SHIFT))

@Preview(name = "双频实验 · 位移 卫星不够", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqShiftNotReadyPreview() = DualFreqPreview(trackingState.copy(tab = DualFreqTab.SHIFT, shift = ShiftView(continuous = 3)))

@Preview(name = "双频实验 · 位移 放稳", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqShiftStillPreview() = DualFreqPreview(
    trackingState.copy(tab = DualFreqTab.SHIFT, shift = ShiftView(ShiftStep.STILL_BEFORE, 12, 7)),
)

@Preview(name = "双频实验 · 位移 不给载波相位", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqShiftNoPhasePreview() = DualFreqPreview(
    trackingState.copy(tab = DualFreqTab.SHIFT, noPhase = true, shift = ShiftView()),
)

@Preview(name = "双频实验 · 位移 平移", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqShiftMovingPreview() = DualFreqPreview(
    trackingState.copy(tab = DualFreqTab.SHIFT, shift = ShiftView(ShiftStep.MOVING, 3, 7)),
)

@Preview(name = "双频实验 · 位移 结果", widthDp = 390, heightDp = 1200)
@Composable
private fun DualFreqShiftResultPreview() = DualFreqPreview(
    trackingState.copy(
        tab = DualFreqTab.SHIFT,
        shift = ShiftView(
            ShiftStep.RESULT,
            continuous = 7,
            outcome = ShiftOutcome.Success(0.096, 0.004, -0.003, 0.004, 7, 1012, previewSteps),
        ),
    ),
)

@Preview(name = "双频实验 · 位移 没测成", widthDp = 390, heightDp = 1200)
@Composable
private fun DualFreqShiftFailedPreview() = DualFreqPreview(
    trackingState.copy(
        tab = DualFreqTab.SHIFT,
        shift = ShiftView(
            ShiftStep.FAILED,
            continuous = 6,
            outcome = ShiftOutcome.Failed(ShiftFailure.Inconsistent(0.034), 1012, previewSteps),
        ),
    ),
)

@Preview(name = "双频实验 · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun DualFreqLargeFontPreview() = DualFreqPreview(trackingState)
