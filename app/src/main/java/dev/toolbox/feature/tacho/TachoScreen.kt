package dev.toolbox.feature.tacho

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.actimer.MicPanelSwitch
import dev.toolbox.feature.actimer.PanelNote
import dev.toolbox.feature.actimer.noSignalNoteText
import dev.toolbox.feature.spectrum.SpectrumMath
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
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 声学转速表入口。签名固定，导航图直接调用。 */
@Composable
fun TachoRoute(nav: AppNavigator) {
    val vm = appViewModel { TachoViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setPermitted(gate.state.isReady) }
    TachoScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        actions = TachoActions(
            onToggleHold = vm::toggleHold,
            onSelectKind = vm::selectKind,
            onDecreaseCount = vm::decreaseCount,
            onIncreaseCount = vm::increaseCount,
            onSelectLine = vm::selectLine,
            onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
            onRetry = vm::retry,
        ),
    )
}

/** 页面上的操作。 */
class TachoActions(
    val onToggleHold: () -> Unit = {},
    val onSelectKind: (Int) -> Unit = {},
    val onDecreaseCount: () -> Unit = {},
    val onIncreaseCount: () -> Unit = {},
    val onSelectLine: (Double?) -> Unit = {},
    val onRawData: () -> Unit = {},
    val onRetry: () -> Unit = {},
)

/** 声学转速表页面（无状态）。进来有权限就一直在听，没有开始 / 停止；主按钮是「锁定读数」。 */
@Composable
fun TachoScreen(
    state: TachoUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    actions: TachoActions = TachoActions(),
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val picked = state.picked
    val rpm = state.rpm
    ToolScaffold(
        title = stringResource(R.string.tool_acoustic_tachometer),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.tacho_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.held) R.string.tacho_held else R.string.tacho_hold),
                        onClick = actions.onToggleHold,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.held,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = state.held ||
                            (state.canToggleHold && permission.isReady && state.available && state.failure == null),
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), actions.onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.tacho_info_title),
                closeContentDescription = stringResource(R.string.tacho_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.tacho_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.tacho_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.tacho_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.tacho_info_failure)),
                ),
            )
        },
    ) {
        if (!state.available) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.tacho_status_unsupported))
                Text(stringResource(R.string.tacho_unsupported_text), style = typography.bodyStrong, color = colors.ink)
            }
            return@ToolScaffold
        }
        MicPanelSwitch(
            permission = permission,
            failure = state.failure,
            rationale = stringResource(R.string.tacho_rationale),
            onPermissionAction = onPermissionAction,
            onRetry = actions.onRetry,
            label = "tacho-panel",
        ) { TachoPanel(state) }
        // 单位写在说明行，读数只有数字：窄格里不用为单位缩小字号
        ReadingCardRow {
            ReadingCard(
                stringResource(R.string.tacho_card_line),
                picked?.let { TachoMath.formatHz(it.frequencyHz) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.tacho_unit_hz),
            )
            ReadingCard(
                stringResource(R.string.tacho_card_rps),
                rpm?.let(TachoMath::formatRps) ?: missing,
                size = ReadingCardSize.Small,
            )
            ReadingCard(
                stringResource(R.string.tacho_card_step),
                state.stepRpm?.let { TachoMath.formatRpm(it) } ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.tacho_unit_rpm),
            )
        }
        EventsCard(state, actions)
        LinesCard(state, micOn = permission.isReady && state.failure == null, onSelectLine = actions.onSelectLine)
        NoteBar(text = stringResource(R.string.tacho_limit_text), label = stringResource(R.string.ui_note_limit))
    }
}

/** 主读数区：状态、转速大字、谱线换算或提示、频谱柱、坐标；数字静音时下面展开说明。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TachoPanel(state: TachoUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val frame = state.frame
    val status = when (state.status) {
        TachoStatus.NO_SIGNAL -> R.string.tacho_status_no_signal
        TachoStatus.FILLING -> R.string.tacho_status_filling
        TachoStatus.AUTO -> R.string.tacho_status_auto
        TachoStatus.MANUAL -> R.string.tacho_status_manual
        TachoStatus.NONE -> R.string.tacho_status_none
        TachoStatus.LOST -> R.string.tacho_status_lost
        TachoStatus.HELD -> R.string.tacho_status_held
    }
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(stringResource(status), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (frame?.clipping == true) StatusChip(stringResource(R.string.tacho_clipping), tone = ChipTone.Alert)
        }
        val rpm = state.rpm
        val rpmText = rpm?.let(TachoMath::formatRpm) ?: stringResource(R.string.value_missing)
        val description = rpm?.let { stringResource(R.string.tacho_reading_description, rpmText) }
        HeroReading(
            value = rpmText,
            unit = stringResource(R.string.tacho_unit_rpm),
            style = typography.readingPanelCompact,
            modifier = Modifier.semantics(mergeDescendants = true) {
                if (description != null) contentDescription = description
            },
        )
        Text(
            text = panelLine(state),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        val note = if (frame?.noSignal == true) noSignalNoteText() else null
        // 「没有信号」的说明连同上面的间距一起展开、收起
        FollowedBy(value = note, gap = 12.dp, above = { BarsWithAxis(state) }) { PanelNote(it.title, it.detail) }
    }
}

/** 读数区那一行：有读数时是换算式，没有时说为什么。 */
@Composable
private fun panelLine(state: TachoUiState): String {
    val picked = state.picked
    if (picked != null) {
        return stringResource(
            R.string.tacho_line_summary,
            TachoMath.formatHz(picked.frequencyHz),
            TachoMath.formatEvents(state.eventsPerRev),
        )
    }
    return when (state.hint) {
        TachoHint.LOST -> stringResource(R.string.tacho_hint_lost)
        TachoHint.SEARCHING -> stringResource(R.string.tacho_hint_searching)
        TachoHint.NONE -> stringResource(R.string.tacho_hint_none)
        // 原因在下面展开的说明里，这里不再报进度
        TachoHint.NO_SIGNAL -> stringResource(R.string.tacho_hint_no_signal)
        TachoHint.FILLING, null -> stringResource(R.string.tacho_hint_filling, ((state.frame?.fill ?: 0f) * 100).roundToInt())
    }
}

/** 频谱柱和下面两端的刻度。 */
@Composable
private fun BarsWithAxis(state: TachoUiState) {
    val category = Category.SOUND.color
    val typography = ToolboxTheme.typography
    val bands = state.frame?.bandDb
    val highText = SpectrumMath.axisNumber(state.nyquistHz)
    val description = if (bands != null) {
        stringResource(R.string.tacho_bars_description, highText)
    } else {
        stringResource(R.string.tacho_bars_empty)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TachoBars(
            bands = bands,
            pickedBand = state.pickedBand,
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .semantics { contentDescription = description },
        )
        Row(
            Modifier
                .fillMaxWidth()
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            NumericText(stringResource(R.string.tacho_axis_low), style = typography.numericAxis, color = category.onContainerSecondary)
            NumericText(
                stringResource(R.string.tacho_axis_high, highText),
                style = typography.numericAxis,
                color = category.onContainerSecondary,
            )
        }
    }
}

/**
 * 频谱柱：[SpectrumMath.BANDS] 根，对数频率轴，高度按每个频段平均过的电平（[SpectrumMath.fraction]）。
 * 读数跟的谱线所在的那根是白色。没有数据时只画一排矮的浅色柱子。
 */
@Composable
private fun TachoBars(bands: FloatArray?, pickedBand: Int, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    Canvas(modifier) {
        val n = SpectrumMath.BANDS
        val gap = 2.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val minH = 4.dp.toPx()
        val radius = CornerRadius(min(3.dp.toPx(), w / 2f))
        for (b in 0 until n) {
            val x = b * (w + gap)
            val h = if (bands != null) max(minH, SpectrumMath.fraction(bands[b]) * size.height) else minH
            val color: Color = when {
                bands == null -> colors.meterOff
                b == pickedBand -> colors.card
                else -> colors.ink
            }
            drawRoundRect(color, Offset(x, size.height - h), Size(w, h), radius)
        }
    }
}

/** 每转响几次：种类、个数、一行说明。换种类时个数夹进新范围（在 ViewModel 里）。 */
@Composable
private fun EventsCard(state: TachoUiState, actions: TachoActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.tacho_events_title)) {
        OptionGroup(
            labels = stringArrayResource(R.array.tacho_kinds).toList(),
            selectedIndex = state.kind.ordinal,
            onSelect = actions.onSelectKind,
        )
        StepperRow(
            value = state.count.toString(),
            caption = stringResource(
                if (state.kind == TachoKind.BLADES) R.string.tacho_count_blades else R.string.tacho_count_cylinders,
            ),
            onDecrement = actions.onDecreaseCount,
            onIncrement = actions.onIncreaseCount,
            canDecrement = state.count > state.kind.minCount,
            canIncrement = state.count < state.kind.maxCount,
        )
        Text(stringResource(R.string.tacho_events_hint), style = typography.label, color = colors.inkSecondary)
    }
}

/**
 * 候选谱线：最多 [TachoMath.MAX_LINES] 行，按频率从低到高；点一行读数就跟着它，再点一次回到自动。
 * 手动选线时标题右边有「回到自动选线」，选定的那条不在表里时也能回去。锁定时都不能点。
 *
 * @param micOn 有麦克风权限、麦克风没出错；否则表空着的原因是麦克风没开。
 */
@Composable
private fun LinesCard(state: TachoUiState, micOn: Boolean, onSelectLine: (Double?) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val lines = state.lines
    ControlCard(
        title = stringResource(R.string.tacho_lines_title),
        trailing = if (state.manual) {
            {
                SmallPillButton(
                    text = stringResource(R.string.tacho_line_unselect),
                    onClick = { onSelectLine(null) },
                    enabled = !state.held,
                    containerColor = colors.track,
                )
            }
        } else {
            null
        },
        modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange()),
    ) {
        if (lines.isEmpty()) {
            val empty = when {
                !micOn -> R.string.tacho_lines_mic_off
                state.frame?.noSignal == true -> R.string.tacho_lines_no_signal
                state.frame?.ready == true -> R.string.tacho_lines_empty
                else -> R.string.tacho_lines_filling
            }
            Text(stringResource(empty), style = typography.note, color = colors.inkSecondary)
        } else {
            Column {
                lines.forEachIndexed { i, line ->
                    if (i > 0) RowDivider()
                    LineRow(state, line, enabled = !state.held, onSelect = onSelectLine)
                }
            }
        }
        Text(stringResource(R.string.tacho_lines_hint), style = typography.label, color = colors.inkSecondary)
    }
}

/** 一条候选谱线：左边频率和小标签，右边按当前每转次数换算的转速。整行一句读屏描述。点了交给 [onSelect] 该跟哪条。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineRow(state: TachoUiState, line: SpectralLine, enabled: Boolean, onSelect: (Double?) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val hz = TachoMath.formatHz(line.frequencyHz)
    val rpm = TachoMath.formatRpm(TachoMath.rpm(line.frequencyHz, state.eventsPerRev))
    val picked = state.isPicked(line)
    val tags = buildList {
        if (picked) add(stringResource(if (state.manual) R.string.tacho_tag_selected else R.string.tacho_tag_auto))
        if (line.harmonics > 0) add(stringResource(R.string.tacho_tag_harmonics, line.harmonics))
        if (line.nearMains) add(stringResource(R.string.tacho_tag_mains))
    }
    val description = (listOf(stringResource(R.string.tacho_line_description, hz, rpm)) + tags).joinToString(" · ")
    val selection = state.selectionFor(line)
    val clickLabel = stringResource(if (selection == null) R.string.tacho_line_unselect else R.string.tacho_line_select)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(enabled = enabled, onClickLabel = clickLabel, onClick = { onSelect(selection) })
            .semantics { contentDescription = description }
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            NumericText(
                stringResource(R.string.tacho_hz, hz),
                style = typography.numericLabel,
                color = if (picked) colors.ink else colors.inkSecondary,
            )
            tags.forEach { Tag(it, compact = true) }
        }
        NumericText(
            stringResource(R.string.tacho_rpm, rpm),
            style = typography.readingInline,
            color = colors.ink,
            modifier = Modifier.clearAndSetSemantics {},
        )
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

// ---- 预览 ----

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

private val sampleLines = listOf(
    SpectralLine(100.0, 18.0, harmonics = 0, score = 18.0, nearMains = true),
    SpectralLine(105.2, 24.0, harmonics = 2, score = 30.0, nearMains = false),
    SpectralLine(210.4, 16.0, harmonics = 0, score = 16.0, nearMains = false),
    SpectralLine(315.6, 12.0, harmonics = 0, score = 12.0, nearMains = false),
)

/** 预览用的频谱：底噪平缓下降，105 Hz 那几根高起来。 */
private fun sampleFrame(lines: List<SpectralLine> = sampleLines, ready: Boolean = true, noSignal: Boolean = false) = TachoFrame(
    lines = if (ready) lines else emptyList(),
    ready = ready,
    bandDb = if (noSignal) null else FloatArray(SpectrumMath.BANDS) { b -> 48f - b * 0.7f + if (b in 6..9) 18f else 0f },
    binHz = 48_000.0 / TachoAnalyzer.FFT_SIZE,
    nyquistHz = 24_000f,
    noSignal = noSignal,
    clipping = false,
    fill = when {
        ready -> 1f
        noSignal -> 0f
        else -> 0.4f
    },
)

@Composable
private fun TachoPreview(state: TachoUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        TachoScreen(state, permission, {}, {})
    }
}

@Preview(name = "声学转速表 · 自动选线", widthDp = 390, heightDp = 1500)
@Composable
private fun TachoAutoPreview() = TachoPreview(
    TachoUiState(kind = TachoKind.BLADES, count = 7, frame = sampleFrame(), picked = sampleLines[1]),
)

@Preview(name = "声学转速表 · 已选定 · 已锁定", widthDp = 390, heightDp = 1500)
@Composable
private fun TachoHeldPreview() = TachoPreview(
    TachoUiState(
        kind = TachoKind.FOUR_STROKE,
        count = 4,
        held = true,
        frame = sampleFrame(),
        picked = sampleLines[2],
        manual = true,
    ),
)

@Preview(name = "声学转速表 · 正在听", widthDp = 390, heightDp = 844)
@Composable
private fun TachoFillingPreview() = TachoPreview(TachoUiState(frame = sampleFrame(ready = false)))

@Preview(name = "声学转速表 · 选定的谱线不见了", widthDp = 390, heightDp = 844)
@Composable
private fun TachoLostPreview() = TachoPreview(
    TachoUiState(frame = sampleFrame(lines = sampleLines.take(1)), manual = true, lost = true),
)

@Preview(name = "声学转速表 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun TachoNoSignalPreview() = TachoPreview(TachoUiState(frame = sampleFrame(ready = false, noSignal = true)))

@Preview(name = "声学转速表 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun TachoFailedPreview() = TachoPreview(TachoUiState(failure = MicFailure.OPEN_FAILED))

@Preview(name = "声学转速表 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun TachoPermissionPreview() = TachoPreview(
    TachoUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)

@Preview(name = "声学转速表 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun TachoUnsupportedPreview() = TachoPreview(TachoUiState(available = false))

@Preview(name = "声学转速表 · 360dp 大字体", widthDp = 360, heightDp = 1800, fontScale = 1.5f)
@Composable
private fun TachoNarrowPreview() = TachoPreview(
    TachoUiState(kind = TachoKind.BLADES, count = 12, frame = sampleFrame(), picked = sampleLines[1], manual = true),
)
