package dev.toolbox.feature.soundgen

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.audio.message
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.EditableHeroReading
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberLoopProgress
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** 扫频此刻的读数。只在文字变了的时候换，页面跟着少重组。 */
data class SweepNow(val value: String, val unit: String)

/**
 * 主读数区：上面是频率，下面是波形。高度固定，换档时不变高；噪声没有频率，波形占满。
 *
 * @param sweepNow 扫频此刻的读数，没在扫频时为 null。
 * @param sweepProgress 这一轮扫到几成，没在扫频时为 −1；每帧都变，只在绘制阶段读。
 */
@Composable
internal fun SoundPanel(
    state: SoundGenUiState,
    sweepNow: () -> SweepNow?,
    sweepProgress: () -> Float,
    pad: NumberPadState,
    onHz: (Double) -> Unit,
) {
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    InstrumentPanel(Category.SOUND.color.container) {
        // 停下的原因（耳机拔出等）连同上面的间距一起展开、收起
        FollowedBy(
            value = state.stopReason?.message,
            gap = 12.dp,
            above = {
                Box(Modifier.fillMaxWidth().height(PanelHeight)) {
                    WavePicture(state, sweepProgress, Modifier.fillMaxSize())
                    AnimatedContent(
                        targetState = state.mode,
                        transitionSpec = { motion.contentSwap() },
                        label = "soundgen-reading",
                    ) { mode ->
                        when (mode) {
                            // 点一下频率直接输入：最多一位小数，按「完成」时夹到 20–20000 Hz
                            SoundMode.TONE -> EditableHeroReading(
                                value = ToneMath.formatHz(state.settings.hz),
                                unit = stringResource(R.string.soundgen_hz),
                                entry = pad.entryFor(HZ_FIELD),
                                onEdit = {
                                    pad.open(HZ_FIELD, NumberEntry(ToneMath.formatHz(state.settings.hz), maxDecimals = 1)) { typed ->
                                        ToneMath.parseHz(typed.text)?.let(onHz)
                                    }
                                },
                                description = stringResource(R.string.soundgen_entry_field),
                                style = typography.readingPanelCompact,
                            )
                            SoundMode.SWEEP -> SweepReading(sweepNow)
                            SoundMode.NOISE -> Spacer(Modifier.fillMaxWidth())
                        }
                    }
                }
            },
        ) {
            Text(stringResource(it), style = typography.bodyStrong, color = ToolboxTheme.colors.ink)
        }
    }
}

private val PanelHeight = 202.dp
private const val HZ_FIELD = "hz"

/** 扫频的读数：没在放时写起点 20 Hz；开始、停下时淡出淡入，扫的时候直接换。 */
@Composable
private fun SweepReading(sweepNow: () -> SweepNow?) {
    val now = sweepNow()
    val swap = rememberValueSwap(now != null, now ?: SweepStart)
    HeroReading(
        value = swap.shown.value,
        unit = swap.shown.unit,
        style = ToolboxTheme.typography.readingPanelCompact,
        modifier = Modifier.graphicsLayer { alpha = swap.alpha() },
    )
}

private val SweepStart = SweepMath.reading(SweepMath.SWEEP_LOW_HZ).let { SweepNow(it.first, it.second) }

/**
 * 波形示意（[SoundPicture]），ink 色 3 dp 线，读屏跳过。
 *
 * - 单音、噪声在放的时候慢慢往左走（循环动画，「减少动态效果」时静止），停下时停在原处，再开始从原处接着走。
 * - 扫频在放的时候，扫过的一段是深的，没扫到的是淡的；停下时整条变回深的。
 * - 换波形、换档时从旧的形状变到新的；换到噪声时顶边往上长，占满整块。
 *
 * 位移、扫频的位置只在绘制阶段读。
 */
@Composable
private fun WavePicture(state: SoundGenUiState, sweepProgress: () -> Float, modifier: Modifier) {
    val ink = ToolboxTheme.colors.ink
    val motion = ToolboxTheme.motion
    val picture = SoundPicture.of(state.settings)
    val progress = if (state.playing) rememberLoopProgress(LOOP_MILLIS) else null
    // 上一次画到的位移：停下、再开始都从这里接着，不跳回开头。只在绘制阶段写，不是状态
    val lastShift = remember { DoubleArray(1) }
    val startShift = remember(state.playing) { lastShift[0] }
    // 每种形状占多少，加起来总是 1
    val weights = SoundPicture.entries.map {
        animateFloatAsState(if (it == picture) 1f else 0f, motion.stateChange(), label = "soundgen-picture")
    }
    val full by animateFloatAsState(if (state.mode == SoundMode.NOISE) 1f else 0f, motion.layoutChange(), label = "soundgen-full")
    val sweeping by animateFloatAsState(
        if (state.playing && state.mode == SoundMode.SWEEP) 1f else 0f, motion.stateChange(), label = "soundgen-sweeping",
    )
    val lastSweep = remember { FloatArray(1) }
    val path = remember { Path() }
    // 线型每帧都一样，按像素宽记住，不在绘制里每帧新建
    val strokePx = with(LocalDensity.current) { 3.dp.toPx() }
    val line = remember(strokePx) { Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    // 读数占的高度：数字一行（行高 1）加间距
    val readingHeight = with(LocalDensity.current) { ToolboxTheme.typography.readingPanelCompact.fontSize.toPx() + 14.dp.toPx() }
    Canvas(modifier.clearAndSetSemantics { }) {
        val top = readingHeight * (1 - full) + line.width
        val amplitude = (size.height - line.width - top) / 2
        if (amplitude <= 0f) return@Canvas
        val mid = top + amplitude
        val shift = (startShift + (progress?.value ?: 0f) * SoundPicture.SHIFT_CYCLE) % SoundPicture.SHIFT_CYCLE
        lastShift[0] = shift
        path.reset()
        for (i in 0..STEPS) {
            val x = i.toDouble() / STEPS
            var level = 0f
            for (k in weights.indices) {
                val weight = weights[k].value
                if (weight != 0f) level += weight * SoundPicture.entries[k].level(x, shift).toFloat()
            }
            val px = size.width * x.toFloat()
            val y = mid - amplitude * level
            if (i == 0) path.moveTo(px, y) else path.lineTo(px, y)
        }
        if (sweeping == 0f) {
            drawPath(path, ink, style = line)
        } else {
            sweepProgress().let { if (it >= 0f) lastSweep[0] = it }
            // 裁切往外多留一个线宽，两头的圆头不被切掉
            val cut = if (lastSweep[0] >= 1f) size.width + line.width else size.width * lastSweep[0]
            clipRect(left = cut, top = 0f, right = size.width + line.width, bottom = size.height) {
                drawPath(path, ink, alpha = 1f - (1f - AHEAD_ALPHA) * sweeping, style = line)
            }
            clipRect(left = -line.width, top = 0f, right = cut, bottom = size.height) { drawPath(path, ink, style = line) }
        }
    }
}

private const val STEPS = 600
private const val LOOP_MILLIS = 1_500 * SoundPicture.SHIFT_CYCLE

/** 还没扫到的那段有多淡。 */
private const val AHEAD_ALPHA = 0.26f

/**
 * 音名刻度：一格一个半音，左右拖或甩，中间的针指着现在的频率，松手停在整半音上。长线是没有升降号的音，下面写着音名。
 * 直接输入的频率不在整半音上时，针就停在两格之间。位置只在绘制阶段读，拖的时候不重组。
 */
@Composable
internal fun NoteRuler(hz: Double, onHz: (Double) -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val gapPx = with(LocalDensity.current) { TickGap.toPx() }
    val report by rememberUpdatedState(onHz)
    val target = ToneMath.semitones(hz).toFloat()
    val shownHz by rememberUpdatedState(hz)
    var position by remember { mutableFloatStateOf(target) }
    val drag = rememberScrollableState { delta ->
        val before = position
        // 往右拖，露出左边更低的音
        position = (before - delta / gapPx).coerceIn(LOWEST, HIGHEST)
        val next = ToneMath.noteHz(position.roundToInt())
        if (next != shownHz) report(next)
        (before - position) * gapPx
    }
    // 松手以后，或者频率从别处改了（直接输入）：滑到现在的频率
    LaunchedEffect(target, drag.isScrollInProgress) {
        if (!drag.isScrollInProgress && position != target) {
            animate(position, target, animationSpec = motion.sheetSettle()) { value, _ -> position = value }
        }
    }
    val description = stringResource(R.string.soundgen_ruler)
    val note = ToneMath.nearestNote(hz)?.label.orEmpty()
    Canvas(
        modifier
            .fillMaxWidth()
            .height(RulerHeight)
            .scrollable(drag, Orientation.Horizontal)
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = note
                progressBarRangeInfo = ProgressBarRangeInfo(target, LOWEST..HIGHEST)
                setProgress { to ->
                    report(ToneMath.noteHz(to.coerceIn(LOWEST, HIGHEST).roundToInt()))
                    true
                }
            },
    ) {
        val half = size.width / 2 / gapPx
        val first = ceil(maxOf(position - half, LOWEST)).toInt()
        val last = floor(minOf(position + half, HIGHEST)).toInt()
        val labelTop = LabelTop.toPx()
        for (n in first..last) {
            val away = abs(n - position)
            val x = center.x + (n - position) * gapPx
            val name = ToneMath.noteName(n)
            val natural = name.length == 1
            // 越往两边越淡
            val fade = 1f - (away / (half + 1f)).let { it * it }
            drawLine(
                color = colors.ink.copy(alpha = fade * if (natural) 0.75f else 0.3f),
                start = Offset(x, TickTop.toPx()),
                end = Offset(x, (if (natural) TickLong else TickShort).toPx()),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round,
            )
            if (natural) {
                // 中间的位置留给现在的音名，挨着它的淡掉
                val clear = ((away - 1f) / 0.8f).coerceIn(0f, 1f)
                if (clear > 0f) {
                    val text = if (name == "C") name + ToneMath.octave(n) else name
                    val label = measurer.measure(text, typography.numericAxis, softWrap = false, maxLines = 1)
                    drawText(label, colors.inkSecondary, Offset(x - label.size.width / 2f, labelTop + 6.dp.toPx()), alpha = fade * clear)
                }
            }
        }
        drawLine(colors.inkFill, Offset(center.x, 3.dp.toPx()), Offset(center.x, (TickLong + 5.dp).toPx()), 6.dp.toPx(), StrokeCap.Round)
        val near = position.roundToInt()
        val current = measurer.measure(ToneMath.noteName(near) + ToneMath.octave(near), typography.readingRow, softWrap = false, maxLines = 1)
        drawText(current, colors.ink, Offset(center.x - current.size.width / 2f, labelTop))
    }
}

private const val LOWEST = ToneMath.LOWEST_NOTE.toFloat()
private const val HIGHEST = ToneMath.HIGHEST_NOTE.toFloat()
private val RulerHeight = 84.dp
private val TickGap = 20.dp
private val TickTop = 8.dp
private val TickShort = 28.dp
private val TickLong = 40.dp
private val LabelTop = 50.dp
