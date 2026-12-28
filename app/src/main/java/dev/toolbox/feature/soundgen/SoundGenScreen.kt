package dev.toolbox.feature.soundgen

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioPageEffects
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.export.Exports
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChoiceTile
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadBar
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.PadPrimary
import dev.toolbox.ui.components.PadSecondary
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SliderRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberNumberPadState
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.haptics.rememberSelectionHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlinx.coroutines.delay

/** 声音发生器入口。签名固定，导航图直接调用。 */
@Composable
fun SoundGenRoute(nav: AppNavigator) {
    val context = LocalContext.current.applicationContext
    val vm = appViewModel { SoundGenViewModel(context, options = it.options.of(ToolId.SOUND_GENERATOR)) }
    val state by vm.state.collectAsStateWhenSettled()
    AudioPageEffects(playing = state.playing, onStop = vm::stop)

    // 扫频的位置：每帧按扬声器此刻放到的帧号算一次。读数变了才重组那一行字，走了几成只在绘制里读
    var sweepNow by remember { mutableStateOf<SweepNow?>(null) }
    var sweepProgress by remember { mutableFloatStateOf(NOT_SWEEPING) }
    LaunchedEffect(vm, state.playing, state.mode) {
        sweepNow = null
        sweepProgress = NOT_SWEEPING
        if (!state.playing || state.mode != SoundMode.SWEEP) return@LaunchedEffect
        while (true) {
            withFrameNanos { t ->
                val at = vm.sweepAt(t)
                sweepProgress = at?.progress ?: NOT_SWEEPING
                val next = at?.let { SweepMath.reading(it.hz) }?.let { SweepNow(it.first, it.second) }
                if (next != sweepNow) sweepNow = next
            }
        }
    }

    // 导出写好了：交给系统分享面板；也可以另存到用户选的位置
    val activity = LocalContext.current
    val shareTitle = stringResource(R.string.soundgen_export_share_title)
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

    SoundGenScreen(
        state = state,
        sweepNow = { sweepNow },
        sweepProgress = { sweepProgress },
        onBack = nav::back,
        actions = SoundGenActions(
            onToggle = vm::toggle,
            onMode = vm::selectMode,
            onHz = vm::setHz,
            onWaveform = vm::selectWaveform,
            onSweepMode = vm::selectSweepMode,
            onSweepSeconds = vm::setSweepSeconds,
            onNoise = vm::selectNoise,
            onLevel = vm::setLevel,
            onExport = vm::onExport,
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
        ),
    )
}

private const val WAV_MIME = "audio/wav"

/** 等导出结果那一条展开完。 */
private const val REVEAL_DELAY_MILLIS = 450L
private const val NOT_SWEEPING = -1f

/** 页面上能做的事。 */
class SoundGenActions(
    val onToggle: () -> Unit = {},
    val onMode: (SoundMode) -> Unit = {},
    val onHz: (Double) -> Unit = {},
    val onWaveform: (Waveform) -> Unit = {},
    val onSweepMode: (SweepMode) -> Unit = {},
    val onSweepSeconds: (Int) -> Unit = {},
    val onNoise: (NoiseKind) -> Unit = {},
    val onLevel: (Int) -> Unit = {},
    val onExport: () -> Unit = {},
    val onShareExport: () -> Unit = {},
    val onSaveExport: () -> Unit = {},
)

/**
 * 声音发生器页面（无状态）：主读数区（频率和波形）、单音 / 扫频 / 噪声、这一档的种类、音高或时长、音量。
 *
 * @param sweepNow 扫频此刻的读数，[sweepProgress] 是这一轮走了几成（没在扫频时为 null 和 −1）。每帧都可能变，所以传读取函数。
 */
@Composable
fun SoundGenScreen(
    state: SoundGenUiState,
    sweepNow: () -> SweepNow?,
    sweepProgress: () -> Float,
    onBack: () -> Unit,
    actions: SoundGenActions,
    modifier: Modifier = Modifier,
    pad: NumberPadState = rememberNumberPadState(),
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 开始 / 停止发声各一下，按状态出
    ToggleHaptic(on = state.playing, origin = "soundgen")
    val category = Category.SOUND.color
    ToolScaffold(
        title = stringResource(R.string.tool_sound_generator),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.soundgen_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            val writing = state.export as? WavExportState.Writing
            NumberPadBar(
                state = pad,
                primary = PadPrimary(
                    text = stringResource(if (state.playing) R.string.soundgen_stop else R.string.soundgen_play),
                    onClick = actions.onToggle,
                    active = state.playing,
                    activeContainerColor = category.container,
                    activeContentColor = ToolboxTheme.colors.ink,
                ),
                secondary = PadSecondary(
                    text = if (writing != null) {
                        stringResource(R.string.soundgen_export_cancel, (writing.progress * 100).toInt())
                    } else {
                        stringResource(R.string.soundgen_export)
                    },
                    onClick = actions.onExport,
                ),
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.soundgen_info_title),
                closeContentDescription = stringResource(R.string.soundgen_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.soundgen_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.soundgen_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.soundgen_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.soundgen_info_failure)),
                ),
            )
        },
    ) {
        SoundPanel(
            state = state,
            sweepNow = sweepNow,
            sweepProgress = sweepProgress,
            pad = pad,
            onHz = actions.onHz,
        )
        SegmentedToggle(
            labels = stringArrayResource(R.array.soundgen_modes).toList(),
            selectedIndex = state.mode.ordinal,
            onSelect = {
                // 正在输入频率时换档：键盘收起，按没改算
                if (pad.isOpen) pad.close()
                actions.onMode(SoundMode.entries[it])
            },
        )
        KindTiles(state.settings, actions)
        // 导出完成或失败才有这一条（文件名和「分享」「保存到…」，或失败原因）：连同上面的间距一起展开、收起。
        // 写文件的进度在底部按钮上
        FollowedBy(
            value = state.export.takeIf { it is WavExportState.Done || it is WavExportState.Failed },
            gap = ToolboxDimens.SectionGapCompact,
            above = { AdjustCard(state.settings, pad, actions) },
        ) { export ->
            // 这一条在最底下，展开完滚上来，不被底部按钮挡住；「已保存」那句话多出一行时再滚一次
            val reveal = remember { BringIntoViewRequester() }
            LaunchedEffect(export) {
                delay(REVEAL_DELAY_MILLIS)
                reveal.bringIntoView()
            }
            // 换成另一种结果（写好了、没写成、已保存）时文字有过渡
            PanelSwap(target = export, modifier = Modifier.bringIntoViewRequester(reveal), key = { (it as? WavExportState.Done)?.notice ?: it::class }) { shown ->
                ExportResult(shown, actions.onShareExport, actions.onSaveExport)
            }
        }
    }
}

/** 这一档里选哪一种：单音的波形、扫频的走法、噪声的种类。换档时旧的一排淡出、新的一排淡入。 */
@Composable
private fun KindTiles(settings: SoundSettings, actions: SoundGenActions) {
    val motion = ToolboxTheme.motion
    AnimatedContent(targetState = settings.mode, transitionSpec = { motion.contentSwap() }, label = "soundgen-kinds") { mode ->
        when (mode) {
            SoundMode.TONE -> GlyphTiles(
                labels = stringArrayResource(R.array.soundgen_waveforms).toList(),
                selectedIndex = settings.waveform.ordinal,
                onSelect = { actions.onWaveform(Waveform.entries[it]) },
            ) { index, color -> curveGlyph(color) { ToneMath.shape(Waveform.entries[index], it * 1.5) } }
            SoundMode.SWEEP -> GlyphTiles(
                labels = stringArrayResource(R.array.soundgen_sweep_modes).toList(),
                selectedIndex = settings.sweep.mode.ordinal,
                onSelect = { actions.onSweepMode(SweepMode.entries[it]) },
            ) { index, color ->
                // 频率怎么随时间长：对数是弯的，线性是直的
                curveGlyph(color) { x -> 2 * (if (SweepMode.entries[index] == SweepMode.LOG) x * x * x else x) - 1 }
            }
            SoundMode.NOISE -> GlyphTiles(
                labels = stringArrayResource(R.array.soundgen_noises).toList(),
                selectedIndex = settings.noise.ordinal,
                onSelect = { actions.onNoise(NoiseKind.entries[it]) },
            ) { index, color -> slopeGlyph(color, NoiseSlopes[index]) }
        }
    }
}

/** 噪声小图里每根柱子比前一根矮多少（占图高）：白噪是平的，布朗噪降得最快。 */
private val NoiseSlopes = floatArrayOf(0f, 0.1f, 0.17f)

/** 一排带小图的方块。 */
@Composable
private fun GlyphTiles(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    glyph: DrawScope.(index: Int, color: Color) -> Unit,
) {
    val haptic = rememberSelectionHaptic(selectedIndex, "soundgen-tiles")
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
        labels.forEachIndexed { index, label ->
            ChoiceTile(
                selected = index == selectedIndex,
                onClick = {
                    haptic.noteTap(index, selectedIndex)
                    onSelect(index)
                },
                height = 68.dp,
                modifier = Modifier.weight(1f),
            ) { color ->
                Canvas(Modifier.size(28.dp)) { glyph(index, color) }
                Text(label, style = ToolboxTheme.typography.label, color = color, maxLines = 1, softWrap = false)
            }
        }
    }
}

/** 一条曲线：[f] 的横坐标 0..1，结果 −1..1。 */
private fun DrawScope.curveGlyph(color: Color, f: (Double) -> Double) {
    val stroke = 2.5.dp.toPx()
    val path = Path()
    val steps = 120
    for (i in 0..steps) {
        val t = i.toDouble() / steps
        val x = stroke / 2 + (size.width - stroke) * t.toFloat()
        val y = center.y - size.height * 0.3f * f(t).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, color, style = Stroke(stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** 五根柱子，从左到右一根比一根矮 [slope]。 */
private fun DrawScope.slopeGlyph(color: Color, slope: Float) {
    val w = size.width / 9
    for (i in 0 until 5) {
        val h = size.height * (0.72f - slope * i).coerceAtLeast(0.12f)
        drawRoundRect(color, Offset(i * 2 * w, size.height * 0.86f - h), Size(w, h), CornerRadius(w / 2))
    }
}

/** 音名刻度（单音）或时长（扫频），下面是音量；噪声只有音量。音量一直在，换档时上面那一行淡出淡入、收起展开。 */
@Composable
private fun AdjustCard(settings: SoundSettings, pad: NumberPadState, actions: SoundGenActions) {
    val motion = ToolboxTheme.motion
    ControlCard {
        Column(Modifier.fillMaxWidth()) {
            val upper = settings.mode.takeIf { it != SoundMode.NOISE }
            val shown = rememberLastNonNull(upper)
            AnimatedVisibility(visible = upper != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
                AnimatedContent(targetState = shown, transitionSpec = { motion.contentSwap() }, label = "soundgen-adjust") { mode ->
                    if (mode == SoundMode.SWEEP) {
                        SliderRow(
                            label = stringResource(R.string.soundgen_duration),
                            value = settings.sweep.seconds,
                            range = SweepMath.MIN_SECONDS..SweepMath.MAX_SECONDS,
                            text = settings.sweep.seconds.toString(),
                            unit = stringResource(R.string.soundgen_seconds),
                            onValue = actions.onSweepSeconds,
                        )
                    } else {
                        NoteRuler(
                            hz = settings.hz,
                            onHz = {
                                if (pad.isOpen) pad.close()
                                actions.onHz(it)
                            },
                        )
                    }
                }
            }
            SliderRow(
                label = stringResource(R.string.soundgen_volume),
                value = settings.levelDb,
                range = AudioLevel.MIN_DB..AudioLevel.MAX_DB,
                text = AudioLevel.formatNumber(settings.levelDb),
                unit = AudioLevel.UNIT,
                onValue = actions.onLevel,
            )
        }
    }
}

/** 导出的结果：写完是文件名、大小和「分享」「保存到…」，失败写明原因。 */
@Composable
private fun ExportResult(export: WavExportState, onShare: () -> Unit, onSave: () -> Unit) {
    val text = when (export) {
        is WavExportState.Done -> stringResource(R.string.soundgen_export_done, export.fileName, keepTogether(RecordFormat.bytes(export.bytes))) +
            when (export.notice) {
                ExportNotice.SAVED -> stringResource(R.string.soundgen_export_saved)
                ExportNotice.SAVE_FAILED -> stringResource(R.string.soundgen_export_save_failed)
                ExportNotice.SHARE_FAILED -> stringResource(R.string.soundgen_export_share_failed)
                null -> ""
            }
        is WavExportState.Failed -> when (export.reason) {
            ExportFailure.NO_SPACE -> stringResource(R.string.soundgen_export_no_space, keepTogether(RecordFormat.bytes(export.neededBytes)))
            ExportFailure.WRITE_FAILED -> stringResource(R.string.soundgen_export_write_failed)
        }
        // 没导出过、正在写：这一条不出现
        WavExportState.Idle, is WavExportState.Writing -> ""
    }
    val actions: (@Composable ColumnScope.() -> Unit)? = if (export is WavExportState.Done) {
        {
            Row(horizontalArrangement = Arrangement.spacedBy(ToolboxDimens.GridGap)) {
                // 这一条是白底：用深色按钮，白色的次要按钮在这里看不出边界
                PrimaryActionButton(stringResource(R.string.soundgen_export_share), onShare, Modifier.weight(1f))
                PrimaryActionButton(stringResource(R.string.soundgen_export_save), onSave, Modifier.weight(1f))
            }
        }
    } else {
        null
    }
    NoteBar(text = text, label = stringResource(R.string.soundgen_export_label), content = actions)
}

/** 「5.8 MB」里的空格换成不换行空格，折行时数字和单位不拆开。 */
private fun keepTogether(value: String): String = value.replace(' ', '\u00A0')

// ── 预览 ──

@Composable
private fun SoundGenPreview(state: SoundGenUiState, now: SweepNow? = null, progress: Float = NOT_SWEEPING, pad: NumberPadState = NumberPadState()) {
    ToolboxTheme(reducedMotion = true) {
        SoundGenScreen(state, { now }, { progress }, {}, SoundGenActions(), pad = pad)
    }
}

private val sweepSettings = SoundSettings(mode = SoundMode.SWEEP)
private val noiseSettings = SoundSettings(mode = SoundMode.NOISE, noise = NoiseKind.PINK)

@Preview(name = "声音发生器 · 单音", widthDp = 390, heightDp = 844)
@Composable
private fun SoundTonePreview() = SoundGenPreview(SoundGenUiState())

@Preview(name = "声音发生器 · 方波播放中", widthDp = 390, heightDp = 844)
@Composable
private fun SoundSquarePreview() = SoundGenPreview(SoundGenUiState(SoundSettings(hz = 1_000.0, waveform = Waveform.SQUARE), playing = true))

@Preview(name = "声音发生器 · 最高的音", widthDp = 390, heightDp = 844)
@Composable
private fun SoundHighestPreview() = SoundGenPreview(SoundGenUiState(SoundSettings(hz = 20_000.0, levelDb = 0)))

@Preview(name = "声音发生器 · 正在输入频率", widthDp = 390, heightDp = 844)
@Composable
private fun SoundEntryPreview() = SoundGenPreview(
    SoundGenUiState(),
    pad = NumberPadState().apply { open("hz", NumberEntry("1234", maxDecimals = 1)) {} },
)

@Preview(name = "声音发生器 · 扫频，没在放", widthDp = 390, heightDp = 844)
@Composable
private fun SoundSweepIdlePreview() = SoundGenPreview(SoundGenUiState(sweepSettings))

@Preview(name = "声音发生器 · 扫频中", widthDp = 390, heightDp = 844)
@Composable
private fun SoundSweepPreview() = SoundGenPreview(SoundGenUiState(sweepSettings, playing = true), SweepNow("1.2", "kHz"), 0.59f)

@Preview(name = "声音发生器 · 线性扫频中", widthDp = 390, heightDp = 844)
@Composable
private fun SoundLinearSweepPreview() = SoundGenPreview(
    SoundGenUiState(sweepSettings.copy(sweep = SweepSettings(SweepMode.LINEAR, 60)), playing = true), SweepNow("5.0", "kHz"), 0.25f,
)

@Preview(name = "声音发生器 · 噪声", widthDp = 390, heightDp = 844)
@Composable
private fun SoundNoisePreview() = SoundGenPreview(SoundGenUiState(noiseSettings))

@Preview(name = "声音发生器 · 耳机拔出，导出完成", widthDp = 390, heightDp = 844)
@Composable
private fun SoundExportedPreview() = SoundGenPreview(
    SoundGenUiState(
        noiseSettings.copy(noise = NoiseKind.BROWN),
        stopReason = StopReason.BECOMING_NOISY,
        export = WavExportState.Done("布朗噪 60 秒 -12dBFS.wav", 5_760_044),
    ),
)

@Preview(name = "声音发生器 · 窄屏大字", widthDp = 360, heightDp = 900, fontScale = 1.3f)
@Composable
private fun SoundNarrowPreview() = SoundGenPreview(SoundGenUiState(SoundSettings(hz = 12_345.6)))
