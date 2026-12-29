package dev.toolbox.feature.hearing

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SliderRow
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 听力上限的入口。签名固定，导航图直接调用。 */
@Composable
fun HearingTestRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { HearingViewModel(context, it.hardware.has(Hardware.SPEAKER), options = it.options.of(ToolId.HEARING_TEST)) }
    // 转场走完再订阅：输出路由的监听不在页面展开的中途注册（转场中画初始状态，布局和之后一样）
    val state by vm.state.collectAsStateWhenSettled()
    AudioPageEffects(playing = state.playing, onStop = vm::abort)
    HearingScreen(
        state = state,
        onBack = nav::back,
        onStart = vm::start,
        onAnswer = vm::answer,
        onPreview = vm::togglePreview,
        onSelectPlan = vm::selectPlan,
        onLevel = vm::setLevel,
    )
}

/** 听力上限页面（无状态）。 */
@Composable
fun HearingScreen(
    state: HearingUiState,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onAnswer: (segment: Int?) -> Unit,
    onPreview: () -> Unit,
    onSelectPlan: (HearingPlan) -> Unit,
    onLevel: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开始 / 停止出声各一下；题与题之间输出不停，不会每题都振
    ToggleHaptic(on = state.playing, origin = "hearing")
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_hearing_test),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.hearing_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.supported) null else {
            @Composable { AnswerButtons(state, onStart, onAnswer, onPreview) }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tool_hearing_test),
                what = stringResource(R.string.hearing_info_what),
                principle = stringResource(R.string.hearing_info_principle),
                usage = stringResource(R.string.hearing_info_usage),
            )
        },
    ) {
        if (!state.supported) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.hearing_status_unsupported))
                Text(stringResource(R.string.hearing_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            return@ToolScaffold
        }

        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val hero = state.heroValue
            val heroDescription = hero?.let {
                stringResource(
                    if (state.testing) R.string.hearing_hero_testing_description else R.string.hearing_hero_done_description,
                    it,
                )
            } ?: missing
            // 分开测时单位后面带着是哪只耳朵
            val unit = stringResource(R.string.hearing_unit)
            val ear = when (state.shownEar) {
                Ear.LEFT -> R.string.hearing_ear_left
                Ear.RIGHT -> R.string.hearing_ear_right
                Ear.BOTH, null -> null
            }
            // 停下的原因（拔耳机、来电、换了设备）连同上面的间距一起展开、收起
            FollowedBy(
                value = state.session.interruption?.let(::interruptionText),
                gap = PanelGap,
                above = {
                    Column(Modifier.fillMaxWidth()) {
                        HeroReading(
                            value = hero ?: missing,
                            unit = ear?.let { stringResource(R.string.hearing_unit_ear, unit, stringResource(it)) } ?: unit,
                            style = typography.readingPanel,
                            modifier = Modifier.clearAndSetSemantics { contentDescription = heroDescription },
                        )
                        AnswerChart(
                            search = state.shownSearch,
                            trail = state.shownEar,
                            modifier = Modifier.padding(top = ChartGap).fillMaxWidth().height(ChartHeight),
                        )
                        ResultLines(state)
                    }
                },
            ) {
                Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
            }
        }
        val planTitle = stringResource(R.string.hearing_plan_title)
        // 双耳同时只有一个结果，就是上面的大数字；分开测才在下面列左右两格。放在音量前面，上面多出提示时也不会被底部按钮挡住
        FollowedBy(
            value = state.takeIf { it.resultPlan == HearingPlan.SEPARATE },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                OptionGroup(
                    labels = stringArrayResource(R.array.hearing_plans).toList(),
                    selectedIndex = state.shownPlan.ordinal,
                    onSelect = { onSelectPlan(HearingPlan.entries[it]) },
                    modifier = Modifier.semantics { contentDescription = planTitle },
                    disabledIndices = state.disabledPlans,
                )
            },
        ) { shown -> EarCards(shown.session) }
        ControlCard {
            SliderRow(
                label = stringResource(R.string.hearing_level_title),
                value = state.levelDb,
                range = HearingUiState.MIN_LEVEL_DB..HearingUiState.MAX_LEVEL_DB,
                text = AudioLevel.formatNumber(state.levelDb),
                unit = AudioLevel.UNIT,
                onValue = onLevel,
                // 前后几题要一样响
                enabled = !state.testing,
            )
        }
    }
}

/**
 * 底部的按钮。测试中是「第一段」「第二段」和白色的「不知道」，放到哪一段哪个变成分类色；其余时候是开始和试听。
 * 「第一段」就是「开始测试」、「不知道」就是「试听」那个按钮，开始、测完时原地换文字和宽度，「第二段」从旁边滑进滑出。
 */
@Composable
private fun AnswerButtons(state: HearingUiState, onStart: () -> Unit, onAnswer: (Int?) -> Unit, onPreview: () -> Unit) {
    val container = Category.SOUND.color.container
    val ink = ToolboxTheme.colors.ink
    val secondary = state.secondary
    ToolActionRow(
        primary = {
            ToolActionRow(
                equal = true,
                primary = {
                    PrimaryActionButton(
                        text = stringResource(
                            when (state.primary) {
                                HearingPrimary.START -> R.string.hearing_start
                                HearingPrimary.FIRST -> R.string.hearing_first
                                HearingPrimary.RETRY -> R.string.hearing_retry
                            },
                        ),
                        onClick = { if (state.primary == HearingPrimary.FIRST) onAnswer(0) else onStart() },
                        active = state.segment == 0,
                        activeContainerColor = container,
                        activeContentColor = ink,
                        textKey = state.primary,
                    )
                },
                secondary = if (!state.testing) null else {
                    @Composable {
                        PrimaryActionButton(
                            text = stringResource(R.string.hearing_second),
                            onClick = { onAnswer(1) },
                            active = state.segment == 1,
                            activeContainerColor = container,
                            activeContentColor = ink,
                            textKey = Unit,
                        )
                    }
                },
            )
        },
        secondary = if (secondary == null) null else {
            @Composable {
                SecondaryActionButton(
                    text = stringResource(
                        when (secondary) {
                            HearingSecondary.PREVIEW -> R.string.hearing_preview
                            HearingSecondary.STOP_PREVIEW -> R.string.hearing_stop_preview
                            HearingSecondary.UNSURE -> R.string.hearing_unsure
                        },
                    ),
                    onClick = { if (secondary == HearingSecondary.UNSURE) onAnswer(null) else onPreview() },
                )
            }
        },
    )
}

/**
 * 答过的题：横着是第几题，竖着是频率。实心是答对，空心是答错或不知道，最后一个大点是正在放的这一题；测完时画一条虚线，是结果。
 * 新的一题从上一个点滑出来。横轴按最多会问的题数留好，中途不缩放。
 *
 * @param trail 是哪只耳朵的题；换了就是另一条线，直接画完，不从上一条滑过去。
 */
@Composable
private fun AnswerChart(search: HearingSearch?, trail: Ear?, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val category = Category.SOUND.color
    val axisStyle = ToolboxTheme.typography.numericAxis
    val measurer = rememberTextMeasurer()
    val marks = AxisMarks.map { it to stringResource(R.string.hearing_axis, it / 1000) }
    val description = when {
        search == null -> stringResource(R.string.hearing_chart_empty)
        else -> stringResource(R.string.hearing_chart_description, search.answers.size, search.answers.count { it.reply == HearingReply.CORRECT })
    }
    val count = search?.let { it.answers.size + if (it.finished) 0 else 1 } ?: 0
    val drawn = remember(trail) { Animatable(count.toFloat()) }
    LaunchedEffect(drawn, count) { drawn.animateTo(count.toFloat(), motion.stateChange()) }
    val result = (search?.outcome as? HearingOutcome.Limit)?.hz
    Canvas(modifier.semantics { contentDescription = description }) {
        val inset = CurrentRadius.toPx()
        fun y(hz: Int): Float {
            val f = (hz - HearingSearch.FLOOR_HZ).toFloat() / (HearingSearch.CEIL_HZ - HearingSearch.FLOOR_HZ)
            return size.height - inset - f * (size.height - 2 * inset)
        }
        val plotRight = size.width - AxisWidth.toPx()
        for ((hz, text) in marks) {
            drawLine(colors.ink, Offset(0f, y(hz)), Offset(plotRight, y(hz)), 1.dp.toPx(), alpha = 0.12f)
            val label = measurer.measure(text, axisStyle, softWrap = false, maxLines = 1)
            drawText(label, category.onContainerSecondary, Offset(size.width - label.size.width, y(hz) - label.size.height / 2f))
        }
        if (search == null) return@Canvas
        if (result != null) {
            drawLine(
                colors.ink,
                Offset(0f, y(result)),
                Offset(plotRight, y(result)),
                1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
                alpha = 0.6f,
            )
        }
        val step = (plotRight - 2 * inset) / (HearingSearch.MAX_QUESTIONS - 1)
        fun at(i: Int) = Offset(inset + i * step, y(search.answers.getOrNull(i)?.hz ?: search.probeHz))
        // 第 i 个点滑出来多少：前面的都到位了，最后一个在路上
        fun shown(i: Int): Offset? {
            val f = drawn.value - i
            return when {
                i == 0 || f >= 1f -> at(i)
                f > 0f -> lerp(at(i - 1), at(i), f)
                else -> null
            }
        }
        for (i in 1 until count) {
            drawLine(colors.ink, at(i - 1), shown(i) ?: break, 2.dp.toPx(), cap = StrokeCap.Round, alpha = 0.35f)
        }
        for (i in 0 until count) {
            val center = shown(i) ?: break
            val answer = search.answers.getOrNull(i)
            when {
                answer == null -> {
                    drawCircle(colors.ink, CurrentRadius.toPx(), center)
                    drawCircle(colors.card, CurrentHole.toPx(), center)
                }
                answer.reply == HearingReply.CORRECT -> drawCircle(colors.ink, DotRadius.toPx(), center)
                else -> {
                    val ring = 2.dp.toPx()
                    drawCircle(category.container, DotRadius.toPx(), center)
                    drawCircle(colors.ink, DotRadius.toPx() - ring / 2, center, style = Stroke(ring))
                }
            }
        }
    }
}

private val AxisMarks = listOf(8_000, 12_000, 16_000, 20_000)
private val AxisWidth = 40.dp
private val DotRadius = 4.5.dp
private val CurrentRadius = 9.dp
private val CurrentHole = 4.dp
private val ChartGap = 20.dp
private val ChartHeight = 156.dp

/** 分开测的结果：左耳、右耳两格。 */
@Composable
private fun EarCards(session: HearingSession) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(stringResource(R.string.hearing_ear_left), outcomeText(session.left, missing), size = ReadingCardSize.Small)
        ReadingCard(stringResource(R.string.hearing_ear_right), outcomeText(session.right, missing), size = ReadingCardSize.Small)
    }
}

/**
 * 结果下面的话，只在结果需要解释时才有：8 kHz 都没听到、两耳差得多、到了测试上限。没有时不占地方，出现、消失时展开、收起。
 * 结果出来时读屏念一遍。
 */
@Composable
private fun ResultLines(state: HearingUiState) {
    val lines = listOfNotNull(
        R.string.hearing_line_below.takeIf { state.belowFloor },
        R.string.hearing_line_spread.takeIf { state.spreadWarning },
        R.string.hearing_line_ceiling.takeIf { state.ceilingNote },
    )
    val shown = rememberLastNonNull(lines.takeIf { it.isNotEmpty() }).orEmpty()
    ExpandingBelow(visible = lines.isNotEmpty(), gap = PanelGap) {
        Column(
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            shown.forEach { Text(stringResource(it), style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink) }
        }
    }
}

/** 一个结果在读数卡里的样子：「16.0 kHz」「≥ 20.0 kHz」「< 8.0 kHz」，还没有时「—」。 */
@Composable
private fun outcomeText(outcome: HearingOutcome?, missing: String): String = when (outcome) {
    null -> missing
    HearingOutcome.BelowFloor -> stringResource(R.string.hearing_below_floor)
    is HearingOutcome.Limit -> stringResource(R.string.hearing_khz, HearingFormat.outcome(outcome) ?: missing)
}

/** 中途停下的原因；页面自己停的为 null。 */
private fun interruptionText(interruption: HearingInterruption): Int? = when (interruption) {
    is HearingInterruption.Output -> interruption.reason.message
    HearingInterruption.RouteChanged -> R.string.hearing_route_changed
}

/** 主读数区里各块之间的间距。 */
private val PanelGap = 12.dp

// ── 预览 ──

@Composable
private fun HearingPreview(state: HearingUiState) {
    ToolboxTheme(reducedMotion = true) {
        HearingScreen(state, {}, {}, {}, {}, {}, {})
    }
}

/** 一个能听到 [limitHz] 的人答的题，听不见就说不知道；[count] 为 null 时答到结束。 */
private fun previewSearch(limitHz: Int, count: Int? = null): HearingSearch {
    var s = HearingSearch()
    while (!s.finished && (count == null || s.answers.size < count)) {
        s = s.answer(if (s.probeHz <= limitHz) HearingReply.CORRECT else HearingReply.UNSURE)
    }
    return s
}

private fun previewDone(left: Int, right: Int): HearingSession {
    val l = previewSearch(left)
    val r = previewSearch(right)
    return HearingSession(HearingPhase.DONE, HearingPlan.SEPARATE, search = r, leftSearch = l, left = l.outcome, right = r.outcome)
}

private fun previewTesting(segment: Int?) = HearingUiState(
    session = HearingSession(
        phase = HearingPhase.TESTING,
        plan = HearingPlan.SEPARATE,
        ear = Ear.LEFT,
        search = previewSearch(15_300, count = 7),
        testRoute = OutputRoute.WIRED,
    ),
    route = OutputRoute.WIRED,
    outputActive = true,
    segment = segment,
)

@Preview(name = "听力 · 准备 · 有线耳机", widthDp = 390, heightDp = 844)
@Composable
private fun HearingReadyPreview() = HearingPreview(HearingUiState(route = OutputRoute.WIRED))

@Preview(name = "听力 · 测试中 · 左耳", widthDp = 390, heightDp = 844)
@Composable
private fun HearingTestingPreview() = HearingPreview(previewTesting(segment = 0))

@Preview(name = "听力 · 完成 · 两耳差得多", widthDp = 390, heightDp = 1000)
@Composable
private fun HearingDonePreview() = HearingPreview(HearingUiState(session = previewDone(15_300, 12_800), route = OutputRoute.WIRED))

@Preview(name = "听力 · 完成", widthDp = 390, heightDp = 844)
@Composable
private fun HearingEvenPreview() = HearingPreview(HearingUiState(session = previewDone(15_300, 14_800), route = OutputRoute.WIRED))

@Preview(name = "听力 · 8 kHz 都没听到", widthDp = 390, heightDp = 1000)
@Composable
private fun HearingBelowFloorPreview() = HearingPreview(
    HearingUiState(
        session = HearingSession(HearingPhase.DONE, HearingPlan.BOTH, search = previewSearch(5_000), both = HearingOutcome.BelowFloor),
        route = OutputRoute.WIRED,
        plan = HearingPlan.BOTH,
    ),
)

@Preview(name = "听力 · 扬声器 · 到了上限", widthDp = 390, heightDp = 1000)
@Composable
private fun HearingSpeakerPreview() {
    val search = previewSearch(30_000)
    HearingPreview(
        HearingUiState(
            session = HearingSession(HearingPhase.DONE, HearingPlan.BOTH, search = search, both = search.outcome),
            route = OutputRoute.SPEAKER,
        ),
    )
}

@Preview(name = "听力 · 被打断 · 360 dp 大字", widthDp = 360, heightDp = 1200, fontScale = 1.3f)
@Composable
private fun HearingNarrowPreview() = HearingPreview(
    HearingUiState(
        session = HearingSession(interruption = HearingInterruption.Output(StopReason.BECOMING_NOISY)),
        route = OutputRoute.BLUETOOTH,
    ),
)

@Preview(name = "听力 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun HearingUnsupportedPreview() = HearingPreview(HearingUiState(supported = false))
