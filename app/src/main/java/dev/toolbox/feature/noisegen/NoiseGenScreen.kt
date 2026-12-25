package dev.toolbox.feature.noisegen

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.export.Exports
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadBar
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PadPrimary
import dev.toolbox.ui.components.PadSecondary
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberNumberPadState
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 扫频此刻放到哪：频率文字和落在第几根柱子。只在变了的时候换，页面跟着少重组。 */
data class SweepNow(val text: String, val bar: Int)

/** 噪声 / 扫频入口。签名固定，导航图直接调用。 */
@Composable
fun NoiseGenRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { NoiseGenViewModel(context) }
    // 转场走完再订阅：输出路由的监听不在页面展开的中途注册（转场中画初始状态，布局和之后一样）
    val state by vm.state.collectAsStateWhenSettled()
    AudioPageEffects(playing = state.playing, onStop = vm::stop)

    // 扫频的当前频率：每帧按扬声器此刻放到的帧号算一次，变了才更新。
    // 只在右上角那行文字和柱状图的绘制里读，整页不跟着每帧重组
    var sweepNow by remember { mutableStateOf<SweepNow?>(null) }
    LaunchedEffect(vm, state.playing, state.kind) {
        sweepNow = null
        if (!state.playing || state.kind != NoiseKind.SWEEP) return@LaunchedEffect
        while (true) {
            withFrameNanos { t ->
                val next = vm.sweepHzAt(t)?.let { SweepNow(NoiseMath.formatHz(it), NoiseMath.barIndex(it)) }
                if (next != sweepNow) sweepNow = next
            }
        }
    }

    // 导出写好了：交给系统分享面板；也可以另存到用户选的位置
    val activity = LocalContext.current
    val shareTitle = stringResource(R.string.noisegen_export_share_title)
    LaunchedEffect(vm) {
        vm.shareRequests.collect { file ->
            try {
                activity.startActivity(Intent.createChooser(Exports.shareIntent(activity, file, WAV_MIME), shareTitle))
            } catch (_: ActivityNotFoundException) {
                vm.onShareFailed()
            } catch (_: IllegalArgumentException) {
                vm.onShareFailed()
            }
        }
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(WAV_MIME)) { uri ->
        if (uri != null) vm.saveTo(activity.contentResolver, uri)
    }

    NoiseGenScreen(
        state = state,
        sweepNow = { sweepNow },
        onBack = nav::back,
        onToggle = vm::toggle,
        onExport = vm::onExport,
        onSelectKind = vm::selectKind,
        onSelectSweepMode = vm::selectSweepMode,
        onStepSweep = vm::stepSweepSeconds,
        onStepLevel = vm::stepLevel,
        onEnterLevel = vm::enterLevel,
        onShareExport = vm::shareAgain,
        onSaveExport = {
            vm.exportedFileName()?.let { name ->
                try {
                    saveLauncher.launch(name)
                } catch (_: ActivityNotFoundException) {
                    vm.onShareFailed()
                }
            }
        },
    )
}

private const val WAV_MIME = "audio/wav"

/**
 * 噪声 / 扫频页面（无状态）。
 *
 * @param sweepNow 扫频此刻的位置（不在扫频时为 null）。扫频时每帧都可能变，所以传读取函数：
 * 只有右上角的频率文字重组、柱状图重画，页面其余部分不跟着重组。
 */
@Composable
fun NoiseGenScreen(
    state: NoiseGenUiState,
    sweepNow: () -> SweepNow?,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onExport: () -> Unit,
    onSelectKind: (NoiseKind) -> Unit,
    onSelectSweepMode: (SweepMode) -> Unit,
    onStepSweep: (up: Boolean) -> Unit,
    onStepLevel: (up: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onShareExport: () -> Unit = {},
    onSaveExport: () -> Unit = {},
    onEnterLevel: (Int) -> Unit = {},
    pad: NumberPadState = rememberNumberPadState(),
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开始 / 停止发声各一下，按状态出
    ToggleHaptic(on = state.playing, origin = "noisegen")
    val category = Category.SOUND.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val kinds = stringArrayResource(R.array.noisegen_kinds)
    val modes = stringArrayResource(R.array.noisegen_sweep_modes)
    ToolScaffold(
        title = stringResource(R.string.tool_noise_generator),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.noisegen_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            val writing = state.export as? WavExportState.Writing
            NumberPadBar(
                state = pad,
                primary = PadPrimary(
                    text = stringResource(if (state.playing) R.string.noisegen_stop else R.string.noisegen_play),
                    onClick = onToggle,
                    active = state.playing,
                    activeContainerColor = category.container,
                    activeContentColor = colors.ink,
                ),
                secondary = PadSecondary(
                    text = if (writing != null) {
                        stringResource(R.string.noisegen_export_cancel, (writing.progress * 100).toInt())
                    } else {
                        stringResource(R.string.noisegen_export)
                    },
                    onClick = onExport,
                ),
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.noisegen_info_title),
                closeContentDescription = stringResource(R.string.noisegen_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.noisegen_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.noisegen_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.noisegen_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.noisegen_info_failure)),
                ),
            )
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 左边「接近满幅」只在电平调到很响时出现；不出现时也占着高度（看不见），主读数区不跳
                val loud = rememberPresence(state.loud)
                StatusChip(
                    stringResource(R.string.noisegen_tag_loud),
                    modifier = Modifier
                        .graphicsLayer { alpha = loud.value }
                        .then(if (state.loud) Modifier else Modifier.clearAndSetSemantics { }),
                )
                Spacer(Modifier.weight(1f))
                SweepReadout(sweepNow)
            }
            SpectrumBars(kind = state.kind, highlight = { sweepNow()?.bar ?: -1 })
            // 停下的原因（耳机拔出等）连同上面的间距一起展开、收起
            FollowedBy(
                value = state.stopReason?.message,
                gap = PanelGap,
                above = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        listOf(R.string.noisegen_axis_20, R.string.noisegen_axis_200, R.string.noisegen_axis_2k, R.string.noisegen_axis_20k)
                            .forEach { NumericText(stringResource(it), style = typography.numericAxis, color = category.onContainerSecondary) }
                    }
                },
            ) {
                Text(stringResource(it), style = typography.bodyStrong, color = colors.ink)
            }
        }
        // 选了扫频才有扫频卡片：连同上面的间距一起展开、收起
        FollowedBy(
            value = Unit.takeIf { state.kind == NoiseKind.SWEEP },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                ControlCard(title = stringResource(R.string.noisegen_kind_title)) {
                    // 按文字宽度排：等宽四格里「布朗噪」会折成两行
                    ScrollingOptionGroup(
                        labels = kinds.toList(),
                        selectedIndex = state.kind.ordinal,
                        onSelect = { onSelectKind(NoiseKind.entries[it]) },
                    )
                }
            },
        ) {
            ControlCard(title = stringResource(R.string.noisegen_sweep_title)) {
                OptionGroup(
                    labels = modes.toList(),
                    selectedIndex = state.settings.sweep.mode.ordinal,
                    onSelect = { onSelectSweepMode(SweepMode.entries[it]) },
                )
                StepperRow(
                    value = NoiseMath.formatSeconds(state.settings.sweep.seconds),
                    caption = null,
                    onDecrement = { onStepSweep(false) },
                    onIncrement = { onStepSweep(true) },
                    canDecrement = state.canShorten,
                    canIncrement = state.canLengthen,
                    decrementContentDescription = stringResource(R.string.noisegen_sweep_shorter),
                    incrementContentDescription = stringResource(R.string.noisegen_sweep_longer),
                )
            }
        }
        // 导出完成或失败才有这一条（文件名和「分享」「保存到…」，或失败原因）：连同上面的间距一起展开、收起。
        // 写文件的进度在底部按钮上
        FollowedBy(
            value = state.export.takeIf { it is WavExportState.Done || it is WavExportState.Failed },
            gap = ToolboxDimens.SectionGapCompact,
            above = {
                ControlCard(title = stringResource(R.string.noisegen_level_title)) {
                    StepperRow(
                        value = AudioLevel.formatDb(state.settings.levelDb),
                        caption = null,
                        onDecrement = { onStepLevel(false) },
                        onIncrement = { onStepLevel(true) },
                        canDecrement = state.canLevelDown,
                        canIncrement = state.canLevelUp,
                        decrementContentDescription = stringResource(R.string.noisegen_level_lower),
                        incrementContentDescription = stringResource(R.string.noisegen_level_higher),
                        entry = pad.entryFor(LEVEL_FIELD),
                        entryUnit = AudioLevel.UNIT,
                        onValueClick = {
                            pad.open(LEVEL_FIELD, levelEntry(state.settings.levelDb)) { typed ->
                                typed.value?.let { onEnterLevel(AudioLevel.clampDb(it)) }
                            }
                        },
                    )
                }
            },
        ) { export ->
            // 换成另一种结果（写好了、没写成、已保存）时文字有过渡
            PanelSwap(target = export, key = { (it as? WavExportState.Done)?.notice ?: it::class }) { shown ->
                ExportResult(shown, onShareExport, onSaveExport)
            }
        }
    }
}

/** 扫频此刻的频率：开始扫时淡入，停了写着最后的频率淡出；扫的时候直接换。 */
@Composable
private fun SweepReadout(sweepNow: () -> SweepNow?) {
    val now = sweepNow()
    val swap = rememberValueSwap(now != null, now?.text.orEmpty())
    NumericText(
        text = swap.shown,
        style = ToolboxTheme.typography.numericLabel,
        color = Category.SOUND.color.onContainerSecondary,
        modifier = Modifier.graphicsLayer { alpha = swap.alpha() },
    )
}

/** 主读数区里各块之间的间距。 */
private val PanelGap = 12.dp

/**
 * 32 根柱子：噪声画的是设计的频谱形状（[NoiseMath.barHeights]，不是实测）；扫频时只有当前频率那一根是高的。
 * 换类型时从旧的形状变到新的；高亮的柱子开始扫时升起，停了在原处落下。装饰图形，读屏跳过（类型在下面的选择里）。
 *
 * @param highlight 扫频时高亮的柱子，没有时为 −1（读取函数，在绘制阶段读：扫频每帧换柱子只重画，不重组）。
 */
@Composable
private fun SpectrumBars(kind: NoiseKind, highlight: () -> Int) {
    val ink = ToolboxTheme.colors.ink
    val off = ToolboxTheme.colors.meterOff
    val motion = ToolboxTheme.motion
    val shapes = remember { NoiseKind.entries.map { NoiseMath.barHeights(it) } }
    // 每种类型占多少，加起来总是 1
    val weights = NoiseKind.entries.map {
        animateFloatAsState(if (it == kind) 1f else 0f, motion.stateChange(), label = "noisegen-kind")
    }
    val sweeping by remember(highlight) { derivedStateOf { highlight() >= 0 } }
    val glow = rememberPresence(sweeping)
    // 最后高亮的柱子；只在绘制阶段读写，不是状态
    val lastBar = remember { intArrayOf(-1) }
    val path = remember { Path() }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(160.dp)
            .clearAndSetSemantics { },
    ) {
        val n = NoiseMath.BARS
        val gap = 3.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val top = CornerRadius(3.dp.toPx())
        val bottom = CornerRadius(2.dp.toPx())
        val minH = 4.dp.toPx()
        val current = highlight()
        if (current >= 0) lastBar[0] = current
        val base = lerp(ink, off, weights[NoiseKind.SWEEP.ordinal].value)
        for (i in 0 until n) {
            var fraction = 0f
            for (k in shapes.indices) fraction += weights[k].value * shapes[k][i]
            val lit = if (i == lastBar[0]) glow.value else 0f
            fraction += (SWEEP_PEAK - fraction) * lit
            val h = (fraction * size.height).coerceIn(minH, size.height)
            val x = i * (w + gap)
            path.reset()
            path.addRoundRect(
                RoundRect(
                    left = x, top = size.height - h, right = x + w, bottom = size.height,
                    topLeftCornerRadius = top, topRightCornerRadius = top,
                    bottomRightCornerRadius = bottom, bottomLeftCornerRadius = bottom,
                ),
            )
            drawPath(path, lerp(base, ink, lit))
        }
    }
}

private const val SWEEP_PEAK = 0.95f

/** 导出的结果：写完是文件名、大小和「分享」「保存到…」，失败写明原因。 */
@Composable
private fun ExportResult(export: WavExportState, onShare: () -> Unit, onSave: () -> Unit) {
    val text = when (export) {
        is WavExportState.Done -> stringResource(R.string.noisegen_export_done, export.fileName, keepTogether(RecordFormat.bytes(export.bytes))) +
            when (export.notice) {
                ExportNotice.SAVED -> stringResource(R.string.noisegen_export_saved)
                ExportNotice.SAVE_FAILED -> stringResource(R.string.noisegen_export_save_failed)
                ExportNotice.SHARE_FAILED -> stringResource(R.string.noisegen_export_share_failed)
                null -> ""
            }
        is WavExportState.Failed -> when (export.reason) {
            ExportFailure.NO_SPACE -> stringResource(R.string.noisegen_export_no_space, keepTogether(RecordFormat.bytes(export.neededBytes)))
            ExportFailure.WRITE_FAILED -> stringResource(R.string.noisegen_export_write_failed)
        }
        // 没导出过、正在写：这一条不出现
        WavExportState.Idle, is WavExportState.Writing -> ""
    }
    val actions: (@Composable ColumnScope.() -> Unit)? = if (export is WavExportState.Done) {
        {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                // 这一条是白底：用深色按钮，白色的次要按钮在这里看不出边界
                PrimaryActionButton(stringResource(R.string.noisegen_export_share), onShare, Modifier.weight(1f))
                PrimaryActionButton(stringResource(R.string.noisegen_export_save), onSave, Modifier.weight(1f))
            }
        }
    } else {
        null
    }
    NoteBar(text = text, label = stringResource(R.string.noisegen_export_label), content = actions)
}

/** 「5.8 MB」里的空格换成不换行空格，折行时数字和单位不拆开。 */
private fun keepTogether(value: String): String = value.replace(' ', '\u00A0')

// ── 预览 ──

private const val LEVEL_FIELD = "level"

/** 电平从现在的值开始输入：整数，固定为负（输「20」就是 −20 dB）。 */
private fun levelEntry(db: Int): NumberEntry =
    NumberEntry.of(db.toString(), AudioLevel.MIN_DB.toDouble(), AudioLevel.MAX_DB.toDouble(), maxLength = 2)

@Composable
private fun NoisePreview(state: NoiseGenUiState, sweepNow: SweepNow? = null, pad: NumberPadState = NumberPadState()) {
    ToolboxTheme(reducedMotion = true) {
        NoiseGenScreen(state, { sweepNow }, {}, {}, {}, {}, {}, {}, {}, pad = pad)
    }
}

@Preview(name = "噪声 · 白噪", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseWhitePreview() = NoisePreview(NoiseGenUiState())

@Preview(name = "噪声 · 粉噪 · 播放中", widthDp = 390, heightDp = 844)
@Composable
private fun NoisePinkPreview() = NoisePreview(NoiseGenUiState(NoiseSettings(kind = NoiseKind.PINK), playing = true))

@Preview(name = "噪声 · 扫频 · 播放中", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseSweepPreview() = NoisePreview(
    NoiseGenUiState(NoiseSettings(kind = NoiseKind.SWEEP, levelDb = -3), playing = true),
    sweepNow = SweepNow(NoiseMath.formatHz(1234.0), NoiseMath.barIndex(1234.0)),
)

@Preview(name = "噪声 · 布朗噪 · 360 dp 大字 · 正在导出", widthDp = 360, heightDp = 800, fontScale = 1.3f)
@Composable
private fun NoiseNarrowPreview() = NoisePreview(
    NoiseGenUiState(NoiseSettings(kind = NoiseKind.BROWN), export = WavExportState.Writing(0.37f)),
)

@Preview(name = "噪声 · 粉噪 · 导出完成", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseExportedPreview() = NoisePreview(
    NoiseGenUiState(
        NoiseSettings(kind = NoiseKind.PINK),
        export = WavExportState.Done("粉噪 60 秒 -12dBFS_20261204_1530.wav", 5_760_044),
    ),
)

@Preview(name = "噪声 · 正在输入电平", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseLevelEntryPreview() = NoisePreview(
    NoiseGenUiState(),
    pad = NumberPadState(LEVEL_FIELD, levelEntry(-12).digit(6)),
)
