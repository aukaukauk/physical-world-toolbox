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
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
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

/** 主读数区：只有当前页签的主读数（或者一句「用不了」的原因、没测成的原因）。 */
@Composable
private fun ReadingPanel(state: DualFreqUiState) {
    val category = Category.POSITION.color
    InstrumentPanel(containerColor = category.container) {
        val motion = ToolboxTheme.motion
        // 只按种类换：倒计时每秒变、放稳和平移之间换步骤都不触发过渡
        AnimatedContent(
            targetState = bodyOf(state),
            transitionSpec = { motion.contentSwap() },
            label = "dualfreq-body",
        ) { shown ->
            PanelContent(shown, state)
        }
    }
}

@Composable
private fun PanelContent(body: PanelBody, state: DualFreqUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    when (body) {
        PanelBody.IONO_SINGLE -> Text(stringResource(R.string.dualfreq_single), style = typography.cardTitle, color = colors.ink)
        PanelBody.IONO_WAIT -> HeroReading(
            value = missing,
            unit = stringResource(R.string.dualfreq_unit_tecu),
            style = typography.readingPanel,
        )
        PanelBody.IONO_NO_PHASE -> {
            // 没有载波相位：读数是仰角最高那一颗的伪距估计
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
        }
        PanelBody.SHIFT_NO_PHASE -> Text(stringResource(R.string.dualfreq_no_phase), style = typography.cardTitle, color = colors.ink)
        PanelBody.SHIFT_IDLE -> HeroReading(
            value = missing,
            unit = stringResource(R.string.dualfreq_unit_cm),
            style = typography.readingPanel,
        )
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
        }
        PanelBody.SHIFT_RESULT -> {
            val result = state.shift.outcome as? ShiftOutcome.Success
            val value = result?.let { DualFreqFormat.centimeters(it.horizontalMeters) } ?: missing
            val description = stringResource(R.string.dualfreq_result_description, value)
            HeroReading(
                value = value,
                unit = stringResource(R.string.dualfreq_unit_cm),
                style = typography.readingPanel,
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = description
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        PanelBody.SHIFT_FAILED -> {
            val failure = (state.shift.outcome as? ShiftOutcome.Failed)?.reason
            Text(
                failure?.let { failureText(it) } ?: missing,
                style = typography.cardTitle,
                color = colors.ink,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

/** 实验中这一步该做什么：平移那几秒是「现在平移」，其余是「放稳」。只念给读屏听。 */
@StringRes
private fun stepHintOf(state: DualFreqUiState): Int =
    if (state.shift.step == ShiftStep.MOVING) R.string.dualfreq_step_move else R.string.dualfreq_step_still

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
    // 还没有配成双频的卫星时不显示列表，也不放占位的话
    if (state.iono.rows.isNotEmpty()) SatellitesCard(state.iono)
}

/** 参考卫星（没有载波相位时是仰角最高、只有伪距估计的那一颗）和它的仰角、L1 延迟、伪距法的噪声。 */
@Composable
private fun IonoCards(state: DualFreqUiState) {
    val missing = stringResource(R.string.value_missing)
    val reference = state.iono.reference
    val row = reference?.row ?: codeOnlyReference(state.iono)?.takeIf { state.ionoCodeOnly }
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.dualfreq_card_reference),
            value = row?.let { satelliteLabel(it.constellationType, it.svid) } ?: missing,
            size = ReadingCardSize.Small,
            caption = row?.elevationDeg?.let { stringResource(R.string.dualfreq_elevation_caption, DualFreqFormat.degrees(it)) },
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

/**
 * 参考卫星最近十分钟：实线载波相位（对齐到伪距的平均水平），点线伪距。不带标题，两条线各是什么写在曲线下面。
 * 点列在状态里，变了就整段换进缓冲。
 */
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
    ControlCard {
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
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(description = stringResource(R.string.dualfreq_sats_description)) {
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
        // 列不下全部时才写一行
        if (iono.rowTotal > iono.rows.size) {
            Text(
                stringResource(R.string.dualfreq_sats_footer_capped, iono.rows.size, iono.rowTotal),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
    }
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
    ShiftCards(state)
    val outcome = state.shift.outcome
    if (!state.shift.running && outcome != null && outcome.rows.isNotEmpty()) StepsCard(outcome)
}

/**
 * 位移的三个分量；下面一排是现在到哪一步、载波相位连续的卫星数（不够就开始不了）、拟合残差。
 * 没有结果的格子是「—」，两排始终都在，页面不随步骤变高变矮。
 */
@Composable
private fun ShiftCards(state: DualFreqUiState) {
    val missing = stringResource(R.string.value_missing)
    val shift = state.shift
    // 新一轮实验进行中不再显示上一次的结果
    val result = (shift.outcome as? ShiftOutcome.Success)?.takeIf { shift.step == ShiftStep.RESULT }
    ReadingCardRow {
        ComponentCard(R.string.dualfreq_card_east, result?.eastMeters)
        ComponentCard(R.string.dualfreq_card_north, result?.northMeters)
        ComponentCard(R.string.dualfreq_card_up, result?.upMeters)
    }
    ReadingCardRow {
        // 步骤一变读屏就念出来（实验中关了触感，读屏用户只能靠这个知道什么时候该动）
        val stepName = when (shift.step) {
            ShiftStep.STILL_BEFORE -> R.string.dualfreq_step_name_still
            ShiftStep.MOVING -> R.string.dualfreq_step_name_move
            ShiftStep.STILL_AFTER -> R.string.dualfreq_step_name_still_after
            ShiftStep.IDLE, ShiftStep.RESULT, ShiftStep.FAILED -> null
        }
        val stepDescription = if (shift.running) {
            stringResource(R.string.dualfreq_step_live_description, stringResource(stepHintOf(state)))
        } else {
            stringResource(R.string.dualfreq_step_idle_description)
        }
        ReadingCard(
            label = stringResource(R.string.dualfreq_card_step),
            value = stepName?.let { stringResource(it) } ?: missing,
            modifier = Modifier.clearAndSetSemantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = stepDescription
            },
            size = ReadingCardSize.Small,
            numeric = stepName == null,
            caption = stepName?.let { stringResource(R.string.dualfreq_step_progress, shift.step.ordinal) },
        )
        ReadingCard(
            label = stringResource(R.string.dualfreq_card_continuous),
            value = if (state.everRunning) shift.continuous.toString() else missing,
            size = ReadingCardSize.Small,
            caption = stringResource(R.string.dualfreq_continuous_caption, PhaseShift.MIN_SATELLITES),
        )
        ReadingCard(
            label = stringResource(R.string.dualfreq_card_residual),
            value = result?.let { stringResource(R.string.dualfreq_mm_value, DualFreqFormat.millimeters(it.rmsMeters)) } ?: missing,
            size = ReadingCardSize.Small,
        )
    }
}

/** 位移的一个分量，带正负号的厘米数；没有结果时是「—」。 */
@Composable
private fun ComponentCard(@StringRes label: Int, meters: Double?) {
    ReadingCard(
        label = stringResource(label),
        value = meters?.let { stringResource(R.string.dualfreq_cm_value, DualFreqFormat.signedCentimeters(it)) }
            ?: stringResource(R.string.value_missing),
        size = ReadingCardSize.Small,
    )
}

/** 出结果以后：每颗非参考星测到的台阶（右边），下面一行是按解出的位移算回去的值和两者之差。不带标题。 */
@Composable
private fun StepsCard(outcome: ShiftOutcome) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(description = stringResource(R.string.dualfreq_steps_description)) {
        val shown = visibleSteps(outcome.rows)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                        label,
                        caption,
                        measured,
                        stringResource(R.string.dualfreq_step_description, label, measured, caption),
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
