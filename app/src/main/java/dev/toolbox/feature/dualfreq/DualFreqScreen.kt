package dev.toolbox.feature.dualfreq

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.satelliteLabel
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChartCard
import dev.toolbox.ui.components.ChartLegend
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 双频实验入口。签名固定，导航图直接调用。 */
@Composable
fun DualFreqRoute(nav: AppNavigator) {
    val vm = appViewModel {
        DualFreqViewModel(
            measurements = it.sources.gnssMeasurements?.readings,
            satellites = it.sources.gnssStatus?.readings,
            elapsedNanos = SystemClock::elapsedRealtimeNanos,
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
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.dualfreq_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.dualfreq_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.dualfreq_info_failure)),
                ),
            )
        },
    ) {
        if (!state.gnssPresent) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.dualfreq_status_unsupported))
                Text(stringResource(R.string.dualfreq_no_gnss), style = typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.dualfreq_iono_limit), label = stringResource(R.string.ui_note_limit))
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
                DualPanel.UNSUPPORTED -> InstrumentPanel(
                    containerColor = category.container,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StatusChip(stringResource(R.string.dualfreq_status_unsupported))
                    Text(stringResource(R.string.dualfreq_raw_unsupported), style = typography.bodyStrong, color = colors.ink)
                }
                DualPanel.READING -> ReadingPanel(state, actions.onSelectTab)
            }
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

/** 主读数区：状态标签、页签、当前页签的主读数。 */
@Composable
private fun ReadingPanel(state: DualFreqUiState, onSelectTab: (DualFreqTab) -> Unit) {
    val category = Category.POSITION.color
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // 标签不随下面的过渡换掉，读屏从这里播报：实验中把当前步骤（放稳 → 平移 → 放稳）放进它的说明，
        // 步骤一变就念出来（实验中关了触感，读屏用户只能靠这个知道什么时候该动）
        val stepHint = if (state.measuring) stringResource(stepHintOf(state)) else null
        val chipDescription = stepHint?.let { stringResource(R.string.dualfreq_chip_measuring_description, it) }
        StatusChip(
            stringResource(chipText(state)),
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                if (chipDescription != null) contentDescription = chipDescription
            },
        )
        SegmentedToggle(
            labels = stringArrayResource(R.array.dualfreq_tabs).toList(),
            selectedIndex = state.tab.ordinal,
            onSelect = { onSelectTab(DualFreqTab.entries[it]) },
            // 实验进行中不让切走：看不到倒计时就不知道什么时候该动
            disabledIndices = if (state.measuring) setOf(DualFreqTab.IONO.ordinal) else emptySet(),
        )
        val motion = ToolboxTheme.motion
        val body = bodyOf(state)
        AnimatedContent(
            targetState = body to state.shift.step,
            transitionSpec = { motion.contentSwap() },
            contentKey = { it },
            label = "dualfreq-body",
        ) { (shown, _) ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { PanelContent(shown, state) }
        }
    }
}

@StringRes
private fun chipText(state: DualFreqUiState): Int = when (chipOf(state)) {
    PanelChip.UNSUPPORTED -> R.string.dualfreq_status_unsupported
    PanelChip.STARTING -> R.string.dualfreq_chip_starting
    PanelChip.WAITING -> R.string.dualfreq_chip_waiting
    PanelChip.CODE_ONLY -> R.string.dualfreq_chip_code_only
    PanelChip.TRACKING -> R.string.dualfreq_chip_tracking
    PanelChip.MEASURING -> R.string.dualfreq_chip_measuring
    PanelChip.RESULT -> R.string.dualfreq_chip_result
    PanelChip.FAILED -> R.string.dualfreq_chip_failed
    PanelChip.READY -> R.string.dualfreq_chip_ready
}

@Composable
private fun PanelContent(body: PanelBody, state: DualFreqUiState) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    when (body) {
        PanelBody.IONO_SINGLE -> Text(stringResource(R.string.dualfreq_single), style = typography.bodyStrong, color = colors.ink)
        PanelBody.IONO_WAIT -> {
            HeroReading(value = missing, unit = stringResource(R.string.dualfreq_unit_tecu), style = typography.readingPanel)
            val count = state.iono.dualCount
            Text(
                text = if (count == 0) {
                    stringResource(R.string.dualfreq_iono_waiting_none)
                } else {
                    stringResource(R.string.dualfreq_iono_waiting_arcs, count)
                },
                style = typography.bodyStrong,
                color = category.onContainerSecondary,
            )
        }
        PanelBody.IONO_NO_PHASE -> {
            val row = codeOnlyReference(state.iono)
            val value = row?.let { DualFreqFormat.plain(it.codeTecu, 0) } ?: missing
            val label = row?.let { satelliteLabel(it.constellationType, it.svid) }.orEmpty()
            val description = stringResource(R.string.dualfreq_code_ref_description, label, value)
            HeroReading(
                value = value,
                unit = stringResource(R.string.dualfreq_unit_tecu),
                style = typography.readingPanel,
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            )
            if (row != null) {
                Text(
                    text = stringResource(
                        R.string.dualfreq_code_ref_line,
                        label,
                        row.elevationDeg?.let(DualFreqFormat::degrees) ?: missing,
                    ),
                    style = typography.bodyStrong,
                    color = category.onContainerSecondary,
                )
            }
            Text(stringResource(R.string.dualfreq_iono_no_phase), style = typography.bodyStrong, color = colors.ink)
        }
        PanelBody.IONO_READING -> {
            // 过渡退场时参考星可能已经没了：这时画「—」
            val row = state.iono.reference?.row
            val value = row?.deltaTecu?.let(DualFreqFormat::deltaTecu) ?: missing
            val label = row?.let { satelliteLabel(it.constellationType, it.svid) }.orEmpty()
            val description = stringResource(R.string.dualfreq_ref_description, label, value)
            HeroReading(
                value = value,
                unit = stringResource(R.string.dualfreq_unit_tecu),
                style = typography.readingPanel,
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            )
            if (row != null) {
                Text(
                    text = stringResource(
                        R.string.dualfreq_ref_line,
                        label,
                        row.elevationDeg?.let(DualFreqFormat::degrees) ?: missing,
                        duration(row.arcSeconds),
                    ),
                    style = typography.bodyStrong,
                    color = category.onContainerSecondary,
                )
            }
        }
        PanelBody.SHIFT_NO_PHASE -> Text(stringResource(R.string.dualfreq_no_phase), style = typography.bodyStrong, color = colors.ink)
        PanelBody.SHIFT_IDLE -> {
            Text(stringResource(R.string.dualfreq_shift_idle), style = typography.bodyStrong, color = colors.ink)
            Text(
                stringResource(R.string.dualfreq_shift_continuous, state.shift.continuous),
                style = typography.bodyStrong,
                color = category.onContainerSecondary,
            )
        }
        PanelBody.SHIFT_COUNTDOWN -> {
            val hint = stringResource(stepHintOf(state))
            val seconds = state.shift.secondsLeft
            val description = stringResource(R.string.dualfreq_countdown_description, hint, seconds)
            HeroReading(
                value = seconds.toString(),
                unit = stringResource(R.string.dualfreq_unit_seconds),
                style = typography.readingPanel,
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            )
            Text(hint, style = typography.bodyStrong, color = colors.ink)
        }
        PanelBody.SHIFT_RESULT -> {
            val result = state.shift.outcome as? ShiftOutcome.Success
            val value = result?.let { DualFreqFormat.centimeters(it.horizontalMeters) } ?: missing
            val description = stringResource(R.string.dualfreq_result_description, value)
            HeroReading(
                value = value,
                unit = stringResource(R.string.dualfreq_unit_cm),
                style = typography.readingPanel,
                modifier = Modifier.clearAndSetSemantics { contentDescription = description },
            )
            if (result != null) {
                Text(
                    stringResource(
                        R.string.dualfreq_result_line,
                        DualFreqFormat.signedCentimeters(result.eastMeters),
                        DualFreqFormat.signedCentimeters(result.northMeters),
                        DualFreqFormat.signedCentimeters(result.upMeters),
                        result.satellites,
                        DualFreqFormat.millimeters(result.rmsMeters),
                    ),
                    style = typography.bodyStrong,
                    color = category.onContainerSecondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            // 能直接重来时不多说；按钮是灰的就说为什么
            if (retryHintOf(state) != RetryHint.RETRY) RetryLine(state)
        }
        PanelBody.SHIFT_FAILED -> {
            val failure = (state.shift.outcome as? ShiftOutcome.Failed)?.reason
            if (failure != null) {
                Text(
                    failureText(failure),
                    style = typography.cardTitle,
                    color = colors.ink,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            RetryLine(state)
        }
    }
}

/** 实验中这一步该做什么：平移那几秒是「现在平移」，其余是「放稳」。 */
@StringRes
private fun stepHintOf(state: DualFreqUiState): Int =
    if (state.shift.step == ShiftStep.MOVING) R.string.dualfreq_step_move else R.string.dualfreq_step_still

/** 出结果、没测成以后的那句：能不能重来，不能的话为什么。 */
@Composable
private fun RetryLine(state: DualFreqUiState) {
    val text = when (retryHintOf(state)) {
        RetryHint.NO_PHASE -> stringResource(R.string.dualfreq_no_phase)
        RetryHint.FEW_SATELLITES -> stringResource(R.string.dualfreq_shift_continuous, state.shift.continuous)
        RetryHint.RETRY -> stringResource(R.string.dualfreq_fail_retry)
    }
    Text(text, style = ToolboxTheme.typography.bodyStrong, color = Category.POSITION.color.onContainerSecondary)
}

@Composable
private fun failureText(failure: ShiftFailure): String = when (failure) {
    ShiftFailure.TooFewEpochs -> stringResource(R.string.dualfreq_fail_epochs)
    is ShiftFailure.NotEnoughSatellites -> stringResource(R.string.dualfreq_fail_satellites, failure.count)
    ShiftFailure.BadGeometry -> stringResource(R.string.dualfreq_fail_geometry)
    is ShiftFailure.Inconsistent ->
        stringResource(R.string.dualfreq_fail_residual, DualFreqFormat.centimeters(failure.rmsMeters))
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

// ── 电离层页签 ──

@Composable
private fun IonoSections(state: DualFreqUiState) {
    IonoCards(state)
    IonoChart(state.iono.chart)
    SatellitesCard(state.iono)
    NoteBar(text = stringResource(R.string.dualfreq_iono_limit), label = stringResource(R.string.ui_note_limit))
}

/** 双频卫星颗数、参考星的 L1 延迟、伪距法的噪声。 */
@Composable
private fun IonoCards(state: DualFreqUiState) {
    val missing = stringResource(R.string.value_missing)
    val reference = state.iono.reference
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.dualfreq_card_dual),
            value = if (state.everRunning) state.iono.dualCount.toString() else missing,
            dark = true,
            size = ReadingCardSize.Small,
        )
        ReadingCard(
            label = stringResource(R.string.dualfreq_card_l1_delay),
            value = l1DelayMeters(state)?.let { stringResource(R.string.dualfreq_meters_value, DualFreqFormat.meters(it)) } ?: missing,
            size = ReadingCardSize.Small,
            caption = stringResource(R.string.dualfreq_card_l1_caption),
        )
        ReadingCard(
            label = stringResource(R.string.dualfreq_card_noise),
            value = reference?.row?.noiseTecu?.let { stringResource(R.string.dualfreq_noise_value, DualFreqFormat.noiseTecu(it)) }
                ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 参考卫星最近十分钟：实线载波相位（对齐到伪距的平均水平），点线伪距。点列在状态里，变了就整段换进缓冲。 */
@Composable
private fun IonoChart(points: List<TecPoint>) {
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
    ChartCard(
        title = stringResource(R.string.dualfreq_chart_title),
        legend = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ChartLegend(stringResource(R.string.dualfreq_chart_phase), line = phaseLine)
                ChartLegend(stringResource(R.string.dualfreq_chart_code), line = codeLine)
            }
        },
    ) {
        TimeSeriesChart(
            data = buffer,
            lines = listOf(phaseLine, codeLine),
            contentDescription = stringResource(R.string.dualfreq_chart_description),
            windowMillis = TecTracker.CHART_WINDOW_NANOS / 1_000_000L,
            range = ChartRange.Auto(minSpan = CHART_MIN_SPAN_TECU),
            emptyText = stringResource(R.string.ui_chart_no_data),
        )
    }
}

/** 每颗双频星一行：编号和频段对、仰角、连续多久、周跳次数，右边 ΔTEC。 */
@Composable
private fun SatellitesCard(iono: TecSnapshot) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.dualfreq_sats_title)) {
        if (iono.rows.isEmpty()) {
            Text(stringResource(R.string.dualfreq_sats_empty), style = typography.note, color = colors.inkSecondary)
            return@ControlCard
        }
        val rowMotion = rememberRowMotion()
        // 按仰角排序，仰角慢慢变时偶尔两行换位：滑到新位置，不闪
        LookaheadScope {
            val lookahead = this.takeIf { rowMotion }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                iono.rows.forEach { row ->
                    key(row.key) { MotionRow(lookahead) { SatelliteRow(row) } }
                }
            }
        }
        val footer = if (iono.rowTotal > iono.rows.size) {
            stringResource(R.string.dualfreq_sats_footer_capped, iono.rows.size, iono.rowTotal)
        } else {
            stringResource(R.string.dualfreq_sats_footer, iono.rowTotal)
        }
        Text(footer, style = typography.label, color = colors.inkSecondary)
    }
}

@Composable
private fun SatelliteRow(row: TecRow) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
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
    RowLine(title, caption, value, stringResource(R.string.dualfreq_sat_description, title, caption, value))
}

/** 卡片里的一行：左两行字、右一个数，上面一道分隔条；整行一个读屏描述。 */
@Composable
private fun RowLine(title: String, caption: String, value: String, description: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val divider = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .clearAndSetSemantics { contentDescription = description }
            .padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, style = typography.bodyStrong, color = colors.ink)
            Text(caption, style = typography.label, color = colors.inkSecondary)
        }
        NumericText(
            value,
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            autoShrink = false,
            modifier = Modifier.widthIn(min = 56.dp),
        )
    }
}

// ── 载波相位页签 ──

@Composable
private fun ShiftSections(state: DualFreqUiState) {
    val outcome = state.shift.outcome
    if (!state.shift.running && outcome != null && outcome.rows.isNotEmpty()) StepsCard(outcome)
    NoteBar(text = stringResource(R.string.dualfreq_phase_limit), label = stringResource(R.string.ui_note_limit))
}

/** 出结果以后：每颗非参考星测到的台阶、按解出的位移算回去的值、两者之差。 */
@Composable
private fun StepsCard(outcome: ShiftOutcome) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val referenceKey = when (outcome) {
        is ShiftOutcome.Success -> outcome.referenceKey
        is ShiftOutcome.Failed -> outcome.referenceKey
    }
    ControlCard(title = stringResource(R.string.dualfreq_steps_title)) {
        Text(stringResource(R.string.dualfreq_steps_note), style = typography.note, color = colors.inkSecondary)
        val shown = visibleSteps(outcome.rows)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            shown.forEach { row ->
                key(row.key) {
                    val label = labelOf(row.key)
                    val caption = stringResource(
                        R.string.dualfreq_step_caption,
                        DualFreqFormat.signedCentimeters(row.measuredMeters),
                        DualFreqFormat.signedCentimeters(row.predictedMeters),
                        DualFreqFormat.signedCentimeters(row.differenceMeters),
                    )
                    RowLine(
                        label,
                        caption,
                        DualFreqFormat.signedCentimeters(row.measuredMeters),
                        stringResource(R.string.dualfreq_step_description, label, caption),
                    )
                }
            }
        }
        if (outcome.rows.size > shown.size) {
            Text(
                stringResource(R.string.dualfreq_sats_footer_capped, shown.size, outcome.rows.size),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
        if (referenceKey != null) {
            Text(
                stringResource(R.string.dualfreq_steps_reference, labelOf(referenceKey)),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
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

@Preview(name = "双频实验 · 电离层跟踪中", widthDp = 390, heightDp = 1800)
@Composable
private fun DualFreqIonoPreview() = DualFreqPreview(trackingState)

@Preview(name = "双频实验 · 电离层等待", widthDp = 390, heightDp = 1300)
@Composable
private fun DualFreqIonoWaitingPreview() = DualFreqPreview(
    DualFreqUiState(receiving = true, rawStatus = GnssRawStatus.RUNNING, everRunning = true, iono = TecSnapshot(dualCount = 3)),
)

@Preview(name = "双频实验 · 电离层 不给载波相位", widthDp = 390, heightDp = 1300)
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

@Preview(name = "双频实验 · 单频手机", widthDp = 390, heightDp = 1300)
@Composable
private fun DualFreqSinglePreview() = DualFreqPreview(
    DualFreqUiState(receiving = true, rawStatus = GnssRawStatus.RUNNING, everRunning = true, singleFrequency = true),
)

@Preview(name = "双频实验 · 不提供原始观测量", widthDp = 390, heightDp = 1000)
@Composable
private fun DualFreqRawUnsupportedPreview() = DualFreqPreview(
    DualFreqUiState(receiving = true, rawStatus = GnssRawStatus.NOT_SUPPORTED),
)

@Preview(name = "双频实验 · 没权限", widthDp = 390, heightDp = 1000)
@Composable
private fun DualFreqPermissionPreview() = DualFreqPreview(
    DualFreqUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "双频实验 · 本机没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun DualFreqNoGnssPreview() = DualFreqPreview(DualFreqUiState(gnssPresent = false))

@Preview(name = "双频实验 · 位移 待开始", widthDp = 390, heightDp = 1000)
@Composable
private fun DualFreqShiftIdlePreview() = DualFreqPreview(trackingState.copy(tab = DualFreqTab.SHIFT))

@Preview(name = "双频实验 · 位移 不给载波相位", widthDp = 390, heightDp = 1000)
@Composable
private fun DualFreqShiftNoPhasePreview() = DualFreqPreview(
    trackingState.copy(tab = DualFreqTab.SHIFT, noPhase = true, shift = ShiftView()),
)

@Preview(name = "双频实验 · 位移 放稳", widthDp = 390, heightDp = 1000)
@Composable
private fun DualFreqShiftStillPreview() = DualFreqPreview(
    trackingState.copy(tab = DualFreqTab.SHIFT, shift = ShiftView(ShiftStep.STILL_BEFORE, 14, 7)),
)

@Preview(name = "双频实验 · 位移 平移", widthDp = 390, heightDp = 1000)
@Composable
private fun DualFreqShiftMovingPreview() = DualFreqPreview(
    trackingState.copy(tab = DualFreqTab.SHIFT, shift = ShiftView(ShiftStep.MOVING, 3, 7)),
)

@Preview(name = "双频实验 · 位移 再放稳", widthDp = 390, heightDp = 1000)
@Composable
private fun DualFreqShiftStillAfterPreview() = DualFreqPreview(
    trackingState.copy(tab = DualFreqTab.SHIFT, shift = ShiftView(ShiftStep.STILL_AFTER, 8, 7)),
)

@Preview(name = "双频实验 · 位移 结果", widthDp = 390, heightDp = 1500)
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

@Preview(name = "双频实验 · 位移 没测成", widthDp = 390, heightDp = 1500)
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

@Preview(name = "双频实验 · 360 dp 大字", widthDp = 360, heightDp = 2200, fontScale = 1.3f)
@Composable
private fun DualFreqLargeFontPreview() = DualFreqPreview(trackingState)
