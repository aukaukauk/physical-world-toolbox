package dev.toolbox.feature.taptest

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
import dev.toolbox.ui.components.ChipTone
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
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** 敲击听诊入口。签名固定，导航图直接调用。 */
@Composable
fun TapTestRoute(nav: AppNavigator) {
    val vm = appViewModel { TapTestViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setPermitted(gate.state.isReady) }
    StopWhenHidden(state.listening, vm::stop)
    // 监听时在等一下敲击：马达那一下可能被当成一下，监听期间整个界面不出触感
    QuietHaptics(active = state.listening, reason = "taptest-listening")
    TapTestScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onToggle = vm::toggle,
        onToggleReference = vm::toggleReference,
        onThresholdDown = vm::decreaseThreshold,
        onThresholdUp = vm::increaseThreshold,
        onRetry = vm::retry,
    )
}

/** 敲击听诊页面（无状态）。 */
@Composable
fun TapTestScreen(
    state: TapUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onToggleReference: () -> Unit,
    onThresholdDown: () -> Unit,
    onThresholdUp: () -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val current = state.current?.result
    ToolScaffold(
        title = stringResource(R.string.tool_tap_test),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.taptest_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.listening) R.string.taptest_stop else R.string.taptest_start),
                        onClick = onToggle,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.listening,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.listening || (permission.isReady && state.available),
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(
                            if (state.currentIsReference) R.string.taptest_clear_reference else R.string.taptest_set_reference,
                        ),
                        onClick = onToggleReference,
                        enabled = state.current != null,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.taptest_info_title),
                closeContentDescription = stringResource(R.string.taptest_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.taptest_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.taptest_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.taptest_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.taptest_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.taptest_status_unsupported))
                Text(stringResource(R.string.taptest_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            return@ToolScaffold
        }
        MicPanelSwitch(
            permission = permission,
            failure = state.failure,
            rationale = stringResource(R.string.taptest_rationale),
            onPermissionAction = onPermissionAction,
            onRetry = onRetry,
            label = "taptest-panel",
        ) { TapPanel(state) }
        // 单位写在说明行，读数只有数字：窄格里不用为单位缩小字号
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.taptest_card_decay),
                current?.let { decayNumber(it) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.taptest_unit_ms),
            )
            ReadingCard(
                stringResource(R.string.taptest_card_centroid),
                current?.let { TapMath.formatHz(it.centroidHz) } ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.taptest_unit_hz),
            )
            ReadingCard(
                stringResource(R.string.taptest_card_similarity),
                state.comparison?.let { stringResource(R.string.taptest_percent, TapMath.formatPercent(it.similarity)) } ?: missing,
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
        PeaksCard(current)
        HistoryCard(state)
        NoteBar(text = stringResource(R.string.taptest_limit_text), label = stringResource(R.string.ui_note_limit))
    }
}

/** 读数卡上的余音：只写毫秒数（单位在说明行）；动态范围不够时「—」，比截取还长时写「> 1500」。 */
@Composable
private fun decayNumber(result: TapResult): String {
    val decay = result.decay20Seconds
    return when {
        decay != null -> TapMath.formatDecayMs(decay)
        result.decayBeyondCapture -> stringResource(R.string.taptest_beyond, TapMath.DECAY_LIMIT_MS.toString())
        else -> stringResource(R.string.value_missing)
    }
}

/** 余音：毫秒；动态范围不够时「—」，比截取还长时写「> 1500 ms」。 */
@Composable
private fun decayText(result: TapResult): String {
    val decay = result.decay20Seconds
    return when {
        decay != null -> stringResource(R.string.taptest_ms, TapMath.formatDecayMs(decay))
        result.decayBeyondCapture -> stringResource(R.string.taptest_ms_beyond, TapMath.DECAY_LIMIT_MS.toString())
        else -> stringResource(R.string.value_missing)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TapPanel(state: TapUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val current = state.current?.result
    val status = when (state.status) {
        TapStatus.IDLE -> R.string.taptest_status_idle
        TapStatus.LAST -> R.string.taptest_status_last
        TapStatus.PREPARING -> R.string.taptest_status_preparing
        TapStatus.ARMED -> R.string.taptest_status_armed
        TapStatus.CAPTURING -> R.string.taptest_status_capturing
    }
    val valueText = current?.let { TapMath.formatHz(it.dominantHz) } ?: stringResource(R.string.value_missing)
    val description = stringResource(R.string.taptest_reading_description, valueText)
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(stringResource(status), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (current?.clipped == true) StatusChip(stringResource(R.string.taptest_clipping), tone = ChipTone.Alert)
        }
        // 有参照时多出来的一行比较结论：连同间距一起展开、收起
        val verdict = state.comparison?.verdict?.let { stringResource(verdictText(it)) }
        FollowedBy(
            value = verdict,
            gap = 12.dp,
            above = {
                HeroReading(
                    value = valueText,
                    unit = stringResource(R.string.taptest_unit_hz),
                    style = typography.readingPanelCompact,
                    modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
                )
            },
        ) {
            Text(text = it, style = typography.bodyStrong, color = category.onContainerSecondary)
        }
        val barsDescription = stringResource(if (current != null) R.string.taptest_bars_description else R.string.taptest_bars_empty)
        TapBars(
            current = current?.bandDb,
            reference = state.reference?.result?.bandDb,
            peakBand = current?.peakBand ?: -1,
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
                .semantics { contentDescription = barsDescription },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            NumericText(stringResource(R.string.taptest_axis_low), style = typography.numericAxis, color = category.onContainerSecondary)
            NumericText(stringResource(R.string.taptest_axis_high), style = typography.numericAxis, color = category.onContainerSecondary)
        }
        SwappingPanelNote(panelNote(state), label = "taptest-note")
    }
}

private fun verdictText(verdict: TapVerdict): Int = when (verdict) {
    TapVerdict.SIMILAR -> R.string.taptest_verdict_similar
    TapVerdict.DULLER_LONGER -> R.string.taptest_verdict_duller_longer
    TapVerdict.DULLER -> R.string.taptest_verdict_duller
    TapVerdict.LONGER -> R.string.taptest_verdict_longer
    TapVerdict.BRIGHTER -> R.string.taptest_verdict_brighter
    TapVerdict.SHORTER -> R.string.taptest_verdict_shorter
    TapVerdict.DIFFERENT -> R.string.taptest_verdict_different
}

/** 主读数区下面那段说明。换一种说明时淡出淡入（数字静音这一条要静音持续一会儿才出现，不会来回开合）。 */
@Composable
private fun panelNote(state: TapUiState): PanelNoteText = when (val kind = state.note) {
    TapNote.NO_SIGNAL -> noSignalNoteText()
    TapNote.INTERRUPTED -> PanelNoteText(
        kind,
        stringResource(R.string.taptest_notice_interrupted),
        stringResource(R.string.taptest_notice_interrupted_hint),
    )
    TapNote.OVERLAP -> PanelNoteText(
        kind,
        stringResource(R.string.taptest_notice_overlap),
        stringResource(R.string.taptest_notice_overlap_hint),
    )
    TapNote.CLIPPED -> PanelNoteText(
        kind,
        stringResource(R.string.taptest_notice_clipped),
        stringResource(R.string.taptest_notice_clipped_hint),
    )
    TapNote.FORCE -> {
        val delta = state.comparison?.forceDeltaDb ?: 0.0
        PanelNoteText(
            kind,
            stringResource(
                if (delta > 0) R.string.taptest_notice_heavier else R.string.taptest_notice_lighter,
                TapMath.forceMagnitudeDb(delta),
            ),
            stringResource(R.string.taptest_notice_force_hint),
        )
    }
    TapNote.HINT_IDLE -> PanelNoteText(kind, stringResource(R.string.taptest_hint_idle))
    TapNote.HINT_CALIBRATING -> PanelNoteText(kind, stringResource(R.string.taptest_hint_calibrating))
    TapNote.HINT_ARMED -> PanelNoteText(kind, stringResource(R.string.taptest_hint_armed))
    TapNote.HINT_SET_REFERENCE -> PanelNoteText(kind, stringResource(R.string.taptest_hint_set_reference))
    TapNote.HINT_COMPARE -> PanelNoteText(kind, stringResource(R.string.taptest_hint_compare))
    TapNote.HINT_CAPTURING -> PanelNoteText(kind, stringResource(R.string.taptest_hint_capturing))
}

/**
 * 频谱柱：[TapMath.BANDS] 根，高度是这一下每个频段相对最强频段的电平（[TapMath.barFraction]）。主频所在的那根是白色；
 * 有参照时每根柱子上有一道短横线，是参照那一下的高度；落在柱子里面时用柱子的反色。没有数据时只画一排矮的浅色柱子。
 */
@Composable
private fun TapBars(current: FloatArray?, reference: FloatArray?, peakBand: Int, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    Canvas(modifier) {
        val n = TapMath.BANDS
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val minH = 4.dp.toPx()
        val radius = CornerRadius(min(3.dp.toPx(), w / 2f))
        for (b in 0 until n) {
            val x = b * (w + gap)
            val h = if (current != null) max(minH, TapMath.barFraction(current[b]) * size.height) else minH
            val color: Color = when {
                current == null -> colors.meterOff
                b == peakBand -> colors.card
                else -> colors.ink
            }
            val barTop = size.height - h
            drawRoundRect(color, Offset(x, barTop), Size(w, h), radius)
            if (reference != null) {
                val markH = 3.dp.toPx()
                val y = size.height - max(minH, TapMath.barFraction(reference[b]) * size.height)
                val markTop = (y - markH).coerceAtLeast(0f)
                // 参照比这一下低时短横线落在柱子里面，和柱子同色就看不见，所以换成柱子的反色
                val inside = current != null && markTop + markH / 2f >= barTop
                val markColor = if (inside && b != peakBand) colors.card else colors.ink
                drawRect(markColor, Offset(x, markTop), Size(w, markH))
            }
        }
    }
}

/** 这一下的谱峰：按频率从低到高，每行左边频率，右边相对最强峰的电平和频率倍数。 */
@Composable
private fun PeaksCard(result: TapResult?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(
        title = stringResource(R.string.taptest_peaks_title),
        modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange()),
    ) {
        if (result == null || result.peaks.isEmpty()) {
            Text(stringResource(R.string.taptest_peaks_empty), style = typography.note, color = colors.inkSecondary)
            return@ControlCard
        }
        Column {
            result.peaks.forEach { peak ->
                RowDivider()
                val frequency = stringResource(R.string.taptest_hz, TapMath.formatHz(peak.frequencyHz))
                val value = stringResource(
                    R.string.taptest_peak_value,
                    TapMath.formatRelativeDb(peak.relativeDb),
                    TapMath.formatRatio(peak.ratioToDominant),
                )
                ListRow(left = { NumericText(frequency, style = typography.numericLabel, color = colors.inkSecondary) }) {
                    NumericText(value, style = typography.readingInline, color = colors.ink)
                }
            }
        }
    }
}

/** 最近几下：最新的在前，最多显示 [HISTORY_ROWS] 行；被设为参照的那一下带「参照」标签。 */
@Composable
private fun HistoryCard(state: TapUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val history = state.history
    // 多一条记录时卡片高度平滑过渡（只动卡片的高度，不做逐行动画）
    ControlCard(
        title = stringResource(R.string.taptest_history_title),
        modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange()),
    ) {
        if (history.isEmpty()) {
            Text(stringResource(R.string.taptest_history_empty), style = typography.note, color = colors.inkSecondary)
            return@ControlCard
        }
        Column {
            history.take(HISTORY_ROWS).forEach { record ->
                RowDivider()
                val r = record.result
                val hz = TapMath.formatHz(r.dominantHz)
                val decay = decayText(r)
                val similarity = state.compareWithReference(record)?.similarity
                val value = if (similarity != null) {
                    stringResource(R.string.taptest_history_value_similarity, hz, decay, TapMath.formatPercent(similarity))
                } else {
                    stringResource(R.string.taptest_history_value, hz, decay)
                }
                val isReference = record.number == state.reference?.number
                ListRow(
                    left = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            NumericText(
                                stringResource(R.string.taptest_history_number, record.number),
                                style = typography.numericLabel,
                                color = colors.inkSecondary,
                            )
                            if (isReference) Tag(stringResource(R.string.taptest_tag_reference), compact = true)
                        }
                    },
                ) {
                    NumericText(value, style = typography.readingInline, color = colors.ink)
                }
            }
        }
        if (history.size > HISTORY_ROWS) {
            Text(
                stringResource(R.string.taptest_history_more, history.size - HISTORY_ROWS),
                style = typography.label,
                color = colors.inkSecondary,
            )
        }
    }
}

/** 白卡片里两行之间的分隔：2 dp 的底色条。 */
@Composable
private fun RowDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(ToolboxTheme.colors.background),
    )
}

/** 白卡片里的一行：左右两端对齐，读屏当作一整句。 */
@Composable
private fun ListRow(left: @Composable () -> Unit, right: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        left()
        right()
    }
}

private const val HISTORY_ROWS = 6

// ---- 预览 ----

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

/** 预览用的一下敲击：几个衰减正弦叠起来（频率、幅度、时间常数），交给真的分析器算。 */
private fun sampleTap(vararg modes: Triple<Double, Double, Double>, rate: Int = 48_000): TapResult? {
    val analyzer = TapAnalyzer(rate)
    val noise = Random(3)
    val signal = FloatArray(rate / 2) { n ->
        val t = (n - analyzer.preSamples).toDouble() / rate
        var x = (noise.nextDouble() - 0.5) * 3e-4
        if (t >= 0) for ((f, a, tau) in modes) x += a * sin(2 * PI * f * t) * exp(-t / tau)
        x.toFloat()
    }
    return analyzer.analyze(signal, signal.size, 1e-8)
}

// 预览用到时才算：顶层属性的初值在类初始化时就算，那样页面第一次打开时会在主线程上白跑两遍分析
private val sampleReference: TapResult? by lazy { sampleTap(Triple(1284.0, 0.3, 0.03), Triple(3150.0, 0.1, 0.012)) }
private val sampleCurrent: TapResult? by lazy { sampleTap(Triple(760.0, 0.3, 0.06), Triple(2050.0, 0.12, 0.02)) }

private fun sampleSession(): TapSession {
    var s = TapSession()
    val ref = sampleReference ?: return s
    val cur = sampleCurrent ?: return s
    s = s.after(TapSnapshot(TapPhase.ARMED, result = ref)).toggleReference()
    s = s.after(TapSnapshot(TapPhase.ARMED, result = ref))
    s = s.after(TapSnapshot(TapPhase.ARMED, result = cur))
    return s
}

@Composable
private fun TapPreview(state: TapUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        TapTestScreen(state, permission, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "敲击听诊 · 和参照比", widthDp = 390, heightDp = 1400)
@Composable
private fun TapComparePreview() = TapPreview(
    TapUiState(
        listening = true,
        snapshot = TapSnapshot(TapPhase.ARMED, levelDbfs = -58f, ambientDbfs = -62f, triggerDbfs = -42f),
        session = sampleSession(),
    ),
)

@Preview(name = "敲击听诊 · 上一下", widthDp = 390, heightDp = 1200)
@Composable
private fun TapLastPreview() = TapPreview(
    TapUiState(session = sampleReference?.let { TapSession().after(TapSnapshot(TapPhase.ARMED, result = it)) } ?: TapSession()),
)

@Preview(name = "敲击听诊 · 等你敲一下", widthDp = 390, heightDp = 844)
@Composable
private fun TapWaitingPreview() = TapPreview(
    TapUiState(
        listening = true,
        snapshot = TapSnapshot(TapPhase.ARMED, levelDbfs = -58f, ambientDbfs = -62f, triggerDbfs = -42f),
    ),
)

@Preview(name = "敲击听诊 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun TapNoSignalPreview() = TapPreview(
    TapUiState(listening = true, snapshot = TapSnapshot(TapPhase.CALIBRATING, noSignal = true)),
)

@Preview(name = "敲击听诊 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun TapFailedPreview() = TapPreview(TapUiState(listening = true, failure = MicFailure.OPEN_FAILED))

@Preview(name = "敲击听诊 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun TapPermissionPreview() = TapPreview(
    TapUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)

@Preview(name = "敲击听诊 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun TapUnsupportedPreview() = TapPreview(TapUiState(available = false))

@Preview(name = "敲击听诊 · 360dp 大字体", widthDp = 360, heightDp = 1600, fontScale = 1.5f)
@Composable
private fun TapNarrowPreview() = TapPreview(TapUiState(listening = true, session = sampleSession().copy(notice = TapNotice.OVERLAP)))
