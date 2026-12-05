package dev.toolbox.feature.bounce

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.actimer.MicPanelSwitch
import dev.toolbox.feature.actimer.PanelNoteText
import dev.toolbox.feature.actimer.StopWhenHidden
import dev.toolbox.feature.actimer.SwappingPanelNote
import dev.toolbox.feature.actimer.ThresholdCard
import dev.toolbox.feature.actimer.noSignalNoteText
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.sqrt

/** 弹跳球入口。签名固定，导航图直接调用。 */
@Composable
fun BounceRoute(nav: AppNavigator) {
    val vm = appViewModel { BounceViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setPermitted(gate.state.isReady) }
    StopWhenHidden(state.listening, vm::stop)
    // 监听时在等球落地的声音：马达那一下可能被当成一次落地，监听期间整个界面不出触感
    QuietHaptics(active = state.listening, reason = "bounce-listening")
    BounceScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggle,
        onThresholdDown = vm::decreaseThreshold,
        onThresholdUp = vm::increaseThreshold,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onRetry = vm::retry,
    )
}

/** 弹跳球页面（无状态）。 */
@Composable
fun BounceScreen(
    state: BounceUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onThresholdDown: () -> Unit,
    onThresholdUp: () -> Unit,
    onRawData: () -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val result = state.result
    ToolScaffold(
        title = stringResource(R.string.tool_bouncing_ball),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.bounce_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.listening) R.string.bounce_stop else R.string.bounce_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.listening,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.listening || (permission.isReady && state.available),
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
                title = stringResource(R.string.bounce_info_title),
                closeContentDescription = stringResource(R.string.bounce_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.bounce_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.bounce_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.bounce_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.bounce_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.bounce_status_unsupported))
                Text(stringResource(R.string.bounce_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            return@ToolScaffold
        }
        MicPanelSwitch(
            permission = permission,
            failure = state.failure,
            rationale = stringResource(R.string.bounce_rationale),
            onPermissionAction = onPermissionAction,
            onRetry = onRetry,
            label = "bounce-panel",
        ) { BouncePanel(state) }
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.bounce_card_drop),
                result?.dropHeightMeters?.let { centimeters(it) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.bounce_card_first),
                result?.firstApexMeters?.let { centimeters(it) } ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.bounce_card_energy),
                result?.energyKept?.let { stringResource(R.string.bounce_percent, BounceMath.formatPercent(it)) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ThresholdCard(
            thresholdDb = state.thresholdDb,
            levelDb = state.levelAboveAmbientDb,
            triggerDb = state.triggerAboveAmbientDb,
            onDown = onThresholdDown,
            onUp = onThresholdUp,
        )
        BounceTable(result)
        NoteBar(text = stringResource(R.string.bounce_caution_text), label = stringResource(R.string.ui_note_caution))
        NoteBar(text = stringResource(R.string.bounce_formula_text), label = stringResource(R.string.ui_note_formula))
        NoteBar(text = stringResource(R.string.bounce_limit_text), label = stringResource(R.string.ui_note_limit))
    }
}

@Composable
private fun centimeters(meters: Double): String = stringResource(R.string.bounce_cm, BounceMath.formatHeight(meters))

@Composable
private fun BouncePanel(state: BounceUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val status = when (state.status) {
        BounceStatus.IDLE -> stringResource(R.string.bounce_status_idle)
        BounceStatus.LAST -> stringResource(R.string.bounce_status_last)
        BounceStatus.PREPARING -> stringResource(R.string.bounce_status_preparing)
        BounceStatus.WAITING -> stringResource(R.string.bounce_status_waiting)
        BounceStatus.TRACKING -> stringResource(R.string.bounce_status_tracking, state.snapshot?.impacts ?: 0)
    }
    val valueText = state.displayRestitution?.let { BounceMath.formatRestitution(it) } ?: stringResource(R.string.value_missing)
    val description = stringResource(R.string.bounce_reading_description, valueText)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        // 出结果后多出来的一行（从多高落下 / 为什么算不了恢复系数）：连同间距一起展开、收起
        val result = state.result
        val summary = if (state.listening || result == null) {
            null
        } else {
            val drop = result.dropHeightMeters
            if (drop != null) {
                stringResource(R.string.bounce_summary, centimeters(drop), result.impactCount)
            } else {
                stringResource(R.string.bounce_only_two)
            }
        }
        FollowedBy(
            value = summary,
            gap = 12.dp,
            above = {
                HeroReading(
                    value = valueText,
                    unit = null,
                    style = typography.readingPanel,
                    modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
                )
            },
        ) {
            Text(text = it, style = typography.bodyStrong, color = category.onContainerSecondary)
        }
        SwappingPanelNote(panelNote(state), label = "bounce-note")
    }
}

/** 主读数区下面那段说明。换一种说明时淡出淡入（数字静音这一条要静音持续一会儿才出现，不会来回开合）。 */
@Composable
private fun panelNote(state: BounceUiState): PanelNoteText = when (val kind = state.note) {
    BounceNote.NO_SIGNAL -> noSignalNoteText()
    BounceNote.INTERRUPTED -> PanelNoteText(
        kind,
        stringResource(R.string.bounce_notice_interrupted),
        stringResource(R.string.bounce_notice_interrupted_hint),
    )
    BounceNote.SINGLE -> PanelNoteText(
        kind,
        stringResource(R.string.bounce_notice_single),
        stringResource(R.string.bounce_notice_single_hint),
    )
    BounceNote.TRUNCATED -> PanelNoteText(
        kind,
        stringResource(R.string.bounce_warn_truncated, state.result?.impactCount ?: 0),
        // 开头也去掉了一声时，两条一起说
        if (state.result?.droppedLeading == true) stringResource(R.string.bounce_warn_leading) else null,
    )
    BounceNote.LEADING -> PanelNoteText(kind, stringResource(R.string.bounce_warn_leading))
    BounceNote.HINT_IDLE -> PanelNoteText(kind, stringResource(R.string.bounce_hint_idle))
    BounceNote.HINT_CALIBRATING -> PanelNoteText(kind, stringResource(R.string.bounce_hint_calibrating))
    BounceNote.HINT_WAITING -> PanelNoteText(kind, stringResource(R.string.bounce_hint_waiting))
    BounceNote.HINT_TRACKING -> PanelNoteText(kind, stringResource(R.string.bounce_hint_tracking))
}

/** 每次弹跳：按先后，最多显示 [TABLE_ROWS] 行。 */
@Composable
private fun BounceTable(result: BounceResult?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    // 出结果、开始新的一次时卡片高度平滑过渡（只动卡片的高度，不做逐行动画）
    ControlCard(
        title = stringResource(R.string.bounce_table_title),
        modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange()),
    ) {
        if (result == null) {
            Text(stringResource(R.string.bounce_table_empty), style = typography.note, color = colors.inkSecondary)
            return@ControlCard
        }
        Column {
            result.bounces.take(TABLE_ROWS).forEach { bounce ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(colors.background),
                )
                val number = stringResource(R.string.bounce_table_number, bounce.index + 1, BounceMath.formatFlight(bounce.flightSeconds))
                val height = BounceMath.formatHeight(bounce.apexMeters)
                val value = bounce.restitution?.let {
                    stringResource(R.string.bounce_table_value, height, BounceMath.formatRestitution(it))
                } ?: stringResource(R.string.bounce_cm, height)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 36.dp)
                        .semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NumericText(number, style = typography.numericLabel, color = colors.inkSecondary)
                    NumericText(value, style = typography.readingInline, color = colors.ink)
                }
            }
        }
        if (result.bounces.size > TABLE_ROWS) {
            Text(
                stringResource(R.string.bounce_table_more, result.bounces.size - TABLE_ROWS),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
    }
}

private const val TABLE_ROWS = 8

// ---- 预览 ----

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

/** 预览用的落地时刻：恢复系数 [e] 的球从 [dropMeters] 落下，数 [impacts] 次。 */
private fun sampleTimes(e: Double = 0.82, dropMeters: Double = 0.9, impacts: Int = 9): DoubleArray {
    var flight = 2 * e * sqrt(2 * BounceMath.G * dropMeters) / BounceMath.G
    var t = 0.0
    return DoubleArray(impacts) { i ->
        if (i > 0) {
            t += flight
            flight *= e
        }
        t
    }
}

private val sampleResult: BounceResult? = BounceMath.analyze(sampleTimes())

@Composable
private fun BouncePreview(state: BounceUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        BounceScreen(state, permission, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "弹跳球 · 结果", widthDp = 390, heightDp = 844)
@Composable
private fun BounceResultPreview() = BouncePreview(BounceUiState(result = sampleResult))

@Preview(name = "弹跳球 · 数的过程中", widthDp = 390, heightDp = 844)
@Composable
private fun BounceTrackingPreview() = BouncePreview(
    BounceUiState(
        listening = true,
        snapshot = BounceSnapshot(
            BouncePhase.TRACKING, impacts = 4, liveRestitution = 0.81, levelDbfs = -50f, ambientDbfs = -62f, triggerDbfs = -42f,
        ),
    ),
)

@Preview(name = "弹跳球 · 等第一次落地", widthDp = 390, heightDp = 844)
@Composable
private fun BounceWaitingPreview() = BouncePreview(
    BounceUiState(
        listening = true,
        snapshot = BounceSnapshot(BouncePhase.WAITING, levelDbfs = -58f, ambientDbfs = -62f, triggerDbfs = -42f),
    ),
)

@Preview(name = "弹跳球 · 只听到两次", widthDp = 390, heightDp = 844)
@Composable
private fun BounceTwoPreview() = BouncePreview(BounceUiState(result = BounceMath.analyze(doubleArrayOf(0.0, 0.62))))

@Preview(name = "弹跳球 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun BounceNoSignalPreview() = BouncePreview(
    BounceUiState(listening = true, snapshot = BounceSnapshot(BouncePhase.CALIBRATING, noSignal = true)),
)

@Preview(name = "弹跳球 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun BounceFailedPreview() = BouncePreview(BounceUiState(listening = true, failure = MicFailure.OPEN_FAILED))

@Preview(name = "弹跳球 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun BouncePermissionPreview() = BouncePreview(
    BounceUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)

@Preview(name = "弹跳球 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun BounceUnsupportedPreview() = BouncePreview(BounceUiState(available = false))

@Preview(name = "弹跳球 · 360dp 大字体", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun BounceNarrowPreview() = BouncePreview(
    BounceUiState(result = BounceMath.analyze(sampleTimes(e = 0.9, dropMeters = 2.0, impacts = 14))?.copy(truncated = true, droppedLeading = true)),
)
