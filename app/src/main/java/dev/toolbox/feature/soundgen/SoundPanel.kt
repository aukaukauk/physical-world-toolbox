package dev.toolbox.feature.soundgen

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import dev.toolbox.ui.components.DragHeading
import dev.toolbox.ui.components.EditableHeroReading
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LineMesh
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumberEntry
import dev.toolbox.ui.components.NumberPadState
import dev.toolbox.ui.components.ShownReading
import dev.toolbox.ui.components.rememberFlingAlong
import dev.toolbox.ui.components.rememberLiveReading
import dev.toolbox.ui.components.rememberStructure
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

/**
 * 扫频的读数：没在放时写起点 20 Hz；开始、停下时淡出淡入，扫的时候直接换。
 *
 * 数字每秒变几十次，由写数字的控件自己读；这里只有开始、停下和换单位时才重组。
 * 单位要等重组才换，在那之前不收新单位的数字，免得有一帧写成「1.0 Hz」。
 */
@Composable
private fun SweepReading(sweepNow: () -> SweepNow?) {
    val unit = rememberStructure(sweepNow) { sweepNow()?.unit }.value
    val number = rememberLiveReading(null) { sweepNow()?.takeIf { it.unit == unit }?.value }
    val swap = rememberValueSwap(unit != null, if (unit != null) ShownReading(number.text, unit) else SweepStart)
    HeroReading(
        value = swap.shown.text,
        unit = swap.shown.unit,
        style = ToolboxTheme.typography.readingPanelCompact,
        modifier = Modifier.graphicsLayer { alpha = swap.alpha() },
    )
}

private val SweepStart = SweepMath.reading(SweepMath.SWEEP_LOW_HZ).let { (value, unit) -> ShownReading({ value }, unit) }

/**
 * 波形示意（[SoundPicture]），ink 色 3 dp 线，读屏跳过。
 *
 * - 单音、噪声在放的时候慢慢往左走（循环动画，「减少动态效果」时静止），停下时停在原处，再开始从原处接着走。
 * - 扫频在放的时候，扫过的一段是深的，没扫到的是淡的；停下时整条变回深的。
 * - 换波形、换档时从旧的形状变到新的；换到噪声时顶边往上长，占满整块。
 *
 * 位移、扫频的位置只在绘制阶段读，变了只重画这一块。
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
    // 每个点的高低，每次画的时候重填
    val levels = remember { FloatArray(STEPS + 1) }
    val mesh = remember { LineMesh() }
    val strokePx = with(LocalDensity.current) { 3.dp.toPx() }
    // 读数占的高度：数字一行（行高 1）加间距
    val readingHeight = with(LocalDensity.current) { ToolboxTheme.typography.readingPanelCompact.fontSize.toPx() + 14.dp.toPx() }
    LiveCanvas(modifier.clearAndSetSemantics { }) {
        val top = readingHeight * (1 - full) + strokePx
        val amplitude = (size.height - strokePx - top) / 2
        if (amplitude <= 0f) return@LiveCanvas
        val mid = top + amplitude
        val shift = (startShift + (progress?.value ?: 0f) * SoundPicture.SHIFT_CYCLE) % SoundPicture.SHIFT_CYCLE
        lastShift[0] = shift
        levels.fill(0f)
        for (k in weights.indices) {
            val weight = weights[k].value
            if (weight == 0f) continue
            val shape = SoundPicture.entries[k]
            for (i in 0..STEPS) levels[i] += weight * shape.level(i.toDouble() / STEPS, shift).toFloat()
        }
        // 左右往外多留一个线宽，两头的圆头不被切掉
        val end = size.width + strokePx
        if (sweeping == 0f) {
            drawWave(mesh, levels, mid, amplitude, ink, strokePx, -strokePx, end)
        } else {
            sweepProgress().let { if (it >= 0f) lastSweep[0] = it }
            val cut = if (lastSweep[0] >= 1f) end else size.width * lastSweep[0]
            val ahead = ink.copy(alpha = ink.alpha * (1f - (1f - AHEAD_ALPHA) * sweeping))
            drawWave(mesh, levels, mid, amplitude, ahead, strokePx, cut, end)
            drawWave(mesh, levels, mid, amplitude, ink, strokePx, -strokePx, cut)
        }
    }
}

/** 按 [levels]（[STEPS] 等分，−1..1）画波形，只画横坐标在 [left]..[right] 之间的一段。 */
private fun DrawScope.drawWave(
    mesh: LineMesh,
    levels: FloatArray,
    mid: Float,
    amplitude: Float,
    color: Color,
    width: Float,
    left: Float,
    right: Float,
) = mesh.draw(this, color, width, left, right) {
    for (i in levels.indices) {
        val px = size.width * (i.toDouble() / STEPS).toFloat()
        val py = mid - amplitude * levels[i]
        if (i == 0) moveTo(px, py) else lineTo(px, py)
    }
}

private const val STEPS = 600
private const val LOOP_MILLIS = 1_500 * SoundPicture.SHIFT_CYCLE

/** 还没扫到的那段有多淡。 */
private const val AHEAD_ALPHA = 0.26f

/**
 * 音名刻度：一格一个半音，左右拖或甩，中间的针指着现在的频率，松手停在整半音上。长线是没有升降号的音，下面写着音名。
 * 直接输入的频率不在整半音上时，针就停在两格之间。位置只在绘制阶段读，拖的时候不重组，只重画刻度这一条。
 */
@Composable
internal fun NoteRuler(hz: Double, onHz: (Double) -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val density = LocalDensity.current
    val gapPx = with(density) { TickGap.toPx() }
    val report by rememberUpdatedState(onHz)
    val target = ToneMath.semitones(hz).toFloat()
    val shownHz by rememberUpdatedState(hz)
    var position by remember { mutableFloatStateOf(target) }
    val heading = remember(density) { DragHeading(density) }
    val drag = rememberScrollableState { delta ->
        heading.move(Offset(delta, 0f))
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
            animate(position, target, animationSpec = motion.layoutChange()) { value, _ -> position = value }
        }
    }
    val description = stringResource(R.string.soundgen_ruler)
    val note = ToneMath.nearestNote(hz)?.label.orEmpty()
    LiveCanvas(
        modifier
            .fillMaxWidth()
            .height(RulerHeight)
            .scrollable(drag, Orientation.Horizontal, flingBehavior = rememberFlingAlong(heading))
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = note
                progressBarRangeInfo = ProgressBarRangeInfo(target, LOWEST..HIGHEST)
                setProgress { to ->
                    report(ToneMath.noteHz(to.coerceIn(LOWEST, HIGHEST).roundToInt()))
                    true
                }
            },
        // 两头的音名有一半在外面
        bleed = 24.dp,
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
