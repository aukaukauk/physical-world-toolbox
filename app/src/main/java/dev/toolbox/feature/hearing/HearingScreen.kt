package dev.toolbox.feature.hearing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 听力上限的入口。签名固定，导航图直接调用。 */
@Composable
fun HearingTestRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { HearingViewModel(context, it.hardware.has(Hardware.SPEAKER)) }
    // 转场走完再订阅：输出路由的监听不在页面展开的中途注册（转场中画初始状态，布局和之后一样）
    val state by vm.state.collectAsStateWhenSettled()
    AudioPageEffects(playing = state.playing, onStop = vm::abort)
    HearingScreen(
        state = state,
        onBack = nav::back,
        onStart = vm::start,
        onAnswer = vm::answer,
        onPreview = vm::togglePreview,
        onEnd = vm::abort,
        onSelectPlan = vm::selectPlan,
        onStepLevel = vm::stepLevel,
    )
}

/** 听力上限页面（无状态）。 */
@Composable
fun HearingScreen(
    state: HearingUiState,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onAnswer: (heard: Boolean) -> Unit,
    onPreview: () -> Unit,
    onEnd: () -> Unit,
    onSelectPlan: (HearingPlan) -> Unit,
    onStepLevel: (up: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开始 / 停止出声各一下；一问一答之间声音不停，不会每问都振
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
            @Composable {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(
                                when (state.primary) {
                                    HearingPrimary.START -> R.string.hearing_start
                                    HearingPrimary.HEARD -> R.string.hearing_heard
                                    HearingPrimary.RETRY -> R.string.hearing_retry
                                },
                            ),
                            onClick = {
                                when (state.primary) {
                                    HearingPrimary.START, HearingPrimary.RETRY -> onStart()
                                    HearingPrimary.HEARD -> onAnswer(true)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                    secondary = state.secondary?.let { secondary ->
                        @Composable {
                            SecondaryActionButton(
                                text = stringResource(
                                    when (secondary) {
                                        HearingSecondary.PREVIEW -> R.string.hearing_preview
                                        HearingSecondary.STOP_PREVIEW -> R.string.hearing_stop_preview
                                        HearingSecondary.NOT_HEARD -> R.string.hearing_not_heard
                                    },
                                ),
                                onClick = {
                                    when (secondary) {
                                        HearingSecondary.PREVIEW, HearingSecondary.STOP_PREVIEW -> onPreview()
                                        HearingSecondary.NOT_HEARD -> onAnswer(false)
                                    }
                                },
                            )
                        }
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.hearing_info_title),
                closeContentDescription = stringResource(R.string.hearing_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.hearing_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.hearing_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.hearing_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.hearing_info_failure)),
                ),
            )
        },
    ) {
        if (!state.supported) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.hearing_status_unsupported))
                Text(stringResource(R.string.hearing_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.hearing_reference), label = stringResource(R.string.ui_note_reference))
            return@ToolScaffold
        }

        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                StatusChip(statusText(state))
                Spacer(Modifier.weight(1f))
                if (state.testing) SmallPillButton(text = stringResource(R.string.hearing_end), onClick = onEnd)
            }
            val hero = state.heroValue
            val heroDescription = hero?.let {
                stringResource(
                    if (state.testing) R.string.hearing_hero_testing_description else R.string.hearing_hero_done_description,
                    it,
                )
            } ?: missing
            HeroReading(
                value = hero ?: missing,
                unit = stringResource(R.string.hearing_unit),
                style = typography.readingPanel,
                modifier = Modifier.clearAndSetSemantics { contentDescription = heroDescription },
            )
            // 停下的原因（拔耳机、来电、换了设备）连同上面的间距一起展开、收起
            FollowedBy(
                value = state.session.interruption?.let(::interruptionText),
                gap = PanelGap,
                above = { LineText(state) },
            ) {
                Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
            }
        }
        ControlCard(title = stringResource(R.string.hearing_plan_title)) {
            OptionGroup(
                labels = stringArrayResource(R.array.hearing_plans).toList(),
                selectedIndex = state.shownPlan.ordinal,
                onSelect = { onSelectPlan(HearingPlan.entries[it]) },
                disabledIndices = state.disabledPlans,
            )
        }
        ControlCard(title = stringResource(R.string.hearing_level_title)) {
            StepperRow(
                value = AudioLevel.formatDb(state.levelDb),
                caption = stringResource(R.string.hearing_level_caption),
                onDecrement = { onStepLevel(false) },
                onIncrement = { onStepLevel(true) },
                canDecrement = state.canLevelDown,
                canIncrement = state.canLevelUp,
                decrementContentDescription = stringResource(R.string.hearing_level_lower),
                incrementContentDescription = stringResource(R.string.hearing_level_higher),
            )
        }
        // 输出提醒跟着输出路由（用户插拔耳机）出现、消失，连同上面的间距一起展开、收起
        FollowedBy(
            value = state.routeNote,
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                ReadingCardRow {
                    if (state.resultPlan == HearingPlan.SEPARATE) {
                        ReadingCard(
                            stringResource(R.string.hearing_card_left),
                            outcomeText(state.session.left, missing),
                            size = ReadingCardSize.Small,
                        )
                        ReadingCard(
                            stringResource(R.string.hearing_card_right),
                            outcomeText(state.session.right, missing),
                            size = ReadingCardSize.Small,
                        )
                    } else {
                        ReadingCard(
                            stringResource(R.string.hearing_card_both),
                            outcomeText(state.session.both, missing),
                            size = ReadingCardSize.Small,
                        )
                        ReadingCard(
                            stringResource(R.string.hearing_card_asked),
                            state.session.search?.asked?.takeIf { it > 0 }
                                ?.let { stringResource(R.string.hearing_asked_count, it) } ?: missing,
                            size = ReadingCardSize.Small,
                        )
                    }
                    ReadingCard(
                        stringResource(R.string.hearing_card_output),
                        stringResource(state.route.label),
                        size = ReadingCardSize.Small,
                        numeric = false,
                    )
                }
            },
        ) {
            NoteBar(
                text = stringResource(
                    when (it) {
                        HearingRouteNote.SPEAKER -> R.string.hearing_warn_speaker
                        HearingRouteNote.BLUETOOTH -> R.string.hearing_warn_bluetooth
                    },
                ),
                label = stringResource(R.string.ui_note_caution),
            )
        }
        NoteBar(text = stringResource(R.string.hearing_reference), label = stringResource(R.string.ui_note_reference))
        NoteBar(
            text = stringResource(R.string.hearing_caution),
            label = stringResource(R.string.ui_note_caution),
            tone = NoteTone.Caution,
        )
    }
}

/** 主读数下面的说明：一行主句，完成时可能再跟两耳差得多、到了测试上限两句提醒。结果出来时读屏念一遍。 */
@Composable
private fun LineText(state: HearingUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val category = Category.SOUND.color
    val missing = stringResource(R.string.value_missing)
    val main = when (val line = state.line) {
        HearingLine.Ready -> stringResource(R.string.hearing_line_ready)
        HearingLine.Asking -> stringResource(R.string.hearing_line_asking)
        HearingLine.BelowFloor -> stringResource(R.string.hearing_line_below)
        is HearingLine.Ears -> stringResource(
            R.string.hearing_line_ears,
            outcomeText(line.left, missing),
            outcomeText(line.right, missing),
        )
        is HearingLine.Both -> stringResource(R.string.hearing_line_both, outcomeText(line.outcome, missing))
    }
    Column(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(main, style = typography.bodyStrong, color = colors.ink)
        if (state.spreadWarning) {
            Text(stringResource(R.string.hearing_line_spread), style = typography.bodyStrong, color = category.onContainerSecondary)
        }
        if (state.ceilingNote) {
            Text(stringResource(R.string.hearing_line_ceiling), style = typography.bodyStrong, color = category.onContainerSecondary)
        }
    }
}

@Composable
private fun statusText(state: HearingUiState): String = when (state.phase) {
    HearingPhase.IDLE -> stringResource(R.string.hearing_status_ready)
    HearingPhase.DONE -> stringResource(R.string.hearing_status_done)
    HearingPhase.TESTING -> stringResource(
        R.string.hearing_status_testing,
        stringResource(
            when (state.session.ear) {
                Ear.LEFT -> R.string.hearing_ear_left
                Ear.RIGHT -> R.string.hearing_ear_right
                Ear.BOTH, null -> R.string.hearing_ear_both
            },
        ),
    )
}

/** 一个结果在读数卡和说明行里的样子：「16.0 kHz」「≥ 19.75 kHz」「< 8.0 kHz」，还没有时「—」。 */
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
        HearingScreen(state, {}, {}, {}, {}, {}, {}, {})
    }
}

private val TwoEarsDone = HearingSession(
    phase = HearingPhase.DONE,
    plan = HearingPlan.SEPARATE,
    search = HearingSearch(probeHz = 15_500, lowHz = 15_500, highHz = 16_000, asked = 6, missedAny = true),
    left = HearingOutcome.Limit(16_000, 16_500, reachedCeiling = false),
    right = HearingOutcome.Limit(13_500, 14_000, reachedCeiling = false),
)

@Preview(name = "听力 · 准备 · 有线耳机", widthDp = 390, heightDp = 1100)
@Composable
private fun HearingReadyPreview() = HearingPreview(HearingUiState(route = OutputRoute.WIRED))

@Preview(name = "听力 · 测试中 · 左耳", widthDp = 390, heightDp = 1100)
@Composable
private fun HearingTestingPreview() = HearingPreview(
    HearingUiState(
        session = HearingSession(
            phase = HearingPhase.TESTING,
            plan = HearingPlan.SEPARATE,
            ear = Ear.LEFT,
            search = HearingSearch(probeHz = 14_000, lowHz = 8_000, highHz = 20_000, asked = 1),
            testRoute = OutputRoute.WIRED,
        ),
        route = OutputRoute.WIRED,
        outputActive = true,
    ),
)

@Preview(name = "听力 · 完成 · 两耳差得多", widthDp = 390, heightDp = 1100)
@Composable
private fun HearingDonePreview() = HearingPreview(HearingUiState(session = TwoEarsDone, route = OutputRoute.WIRED))

@Preview(name = "听力 · 8 kHz 都没听到", widthDp = 390, heightDp = 1100)
@Composable
private fun HearingBelowFloorPreview() = HearingPreview(
    HearingUiState(
        session = HearingSession(
            phase = HearingPhase.DONE,
            plan = HearingPlan.BOTH,
            search = HearingSearch(asked = 1, outcome = HearingOutcome.BelowFloor),
            both = HearingOutcome.BelowFloor,
        ),
        route = OutputRoute.WIRED,
        plan = HearingPlan.BOTH,
    ),
)

@Preview(name = "听力 · 扬声器 · 到了上限", widthDp = 390, heightDp = 1100)
@Composable
private fun HearingSpeakerPreview() = HearingPreview(
    HearingUiState(
        session = HearingSession(
            phase = HearingPhase.DONE,
            plan = HearingPlan.BOTH,
            search = HearingSearch(probeHz = 19_750, lowHz = 19_750, highHz = 20_000, asked = 6),
            both = HearingOutcome.Limit(19_750, 20_000, reachedCeiling = true),
        ),
        route = OutputRoute.SPEAKER,
    ),
)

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
