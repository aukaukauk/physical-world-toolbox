package dev.toolbox.feature.noiserng

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.ceil
import kotlinx.coroutines.flow.StateFlow

/** 主读数区上的动作。 */
internal class FusionPanelActions(
    /** 手指碰到的位置，掺进「触摸」。 */
    val onTouch: (x: Float, y: Float) -> Unit,
    /** 点了没开的相机或麦克风。 */
    val onEnable: (NoiseSource) -> Unit,
    /** 点了结果。 */
    val onCopy: (DrawResult) -> Unit,
)

/**
 * 主读数区：中间 16 × 16 格，算的时候是密钥的 256 位，算完翻成结果；两边是 14 个来源。
 *
 * 点结果就复制；点没开的相机或麦克风就去开。
 */
@Composable
internal fun FusionPanel(
    state: NoiseRngUiState,
    player: FusionPlayer,
    traces: StateFlow<NoiseTraces>,
    actions: FusionPanelActions,
    modifier: Modifier = Modifier,
) {
    val touch by rememberUpdatedState(actions.onTouch)
    val onLane = { lane: Int ->
        val source = NoiseSource.entries.getOrNull(lane)
        when {
            source == NoiseSource.CAMERA && state.camera.present && !state.camera.on -> actions.onEnable(source)
            source == NoiseSource.MIC && state.mic.present && !state.mic.on -> actions.onEnable(source)
            else -> Unit
        }
    }
    // 位置是照 1 倍字号排的：字太大会压到方格，放大到这里为止
    val density = LocalDensity.current
    val capped = remember(density) { Density(density.density, density.fontScale.coerceAtMost(MAX_FONT_SCALE)) }
    CompositionLocalProvider(LocalDensity provides capped) {
        Box(
            modifier
                .fillMaxWidth()
                .height(PanelHeight)
                // 只看手指落在哪儿，不拦下面的点击和滚动
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        touch(down.position.x, down.position.y)
                    }
                },
        ) {
            val palette = rememberFusionPalette()
            // 底色和圆角也由它画，所以在最下面
            Lanes(state, player, traces, palette, onLane, Modifier.fillMaxSize())
            ResultGrid(
                state, player, palette, actions.onCopy,
                Modifier.align(Alignment.TopCenter).padding(top = FusionGeometry.GRID_TOP.dp).size(FusionGeometry.GRID.dp),
            )
        }
    }
}

/**
 * 两边的来源，连同主读数区的底色和圆角。算的那几秒格子每帧都在走，按圆角裁切的话每一帧都要重做一张蒙版，
 * 所以画成方的，再用页面底色盖住四个角（[SmoothCornerCovers]）。
 */
@Composable
private fun Lanes(
    state: NoiseRngUiState,
    player: FusionPlayer,
    traces: StateFlow<NoiseTraces>,
    palette: FusionPalette,
    onLane: (Int) -> Unit,
    modifier: Modifier,
) {
    val flow = remember { NoiseFlow().apply { fill(traces.value) } }
    LaunchedEffect(flow, traces) { traces.collect { flow.fill(it) } }

    val sources by rememberUpdatedState(state.sources)
    // 平时后台也在给下一次攒数据，但不画：结果都出来了还在动，像是没算完
    if (!ToolboxTheme.motion.reduced && player.step in FlowingSteps) {
        LaunchedEffect(flow, traces) {
            NoiseFlow.run(flow, { traces.value }) { lane ->
                val source = sources.getOrNull(lane)
                when {
                    player.step == FusionStep.COMPRESS -> if (lane == pouringSource(player.time)) FAST_CELLS else 0f
                    player.step == FusionStep.MIX -> if (source == null) FAST_CELLS else 0f
                    source?.active != true -> 0f
                    player.step == FusionStep.GATHER -> GATHER_CELLS
                    else -> 0f
                }
            }
        }
    }

    val names = stringArrayResource(R.array.noiserng_lanes)
    val measurer = rememberTextMeasurer(cacheSize = names.size * 2)
    val label = ToolboxTheme.typography.label
    val lanes = remember(state.sources, names, measurer, label) {
        names.mapIndexed { i, name ->
            val source = state.sources.getOrNull(i)
            val strong = source == null || source.source.counts
            LaneLook(
                label = measurer.measure(name, label.copy(fontWeight = if (strong) FontWeight.ExtraBold else label.fontWeight), softWrap = false, maxLines = 1),
                strong = strong,
                active = source?.active ?: true,
            )
        }
    }

    val description = stringResource(R.string.noiserng_description_lanes)
    val laneActions = laneActions(state, onLane)
    val currentLane by rememberUpdatedState(onLane)
    val container = Category.OTHER.color.container
    val panel = ToolboxTheme.shapes.panel
    val outside = ToolboxTheme.colors.background
    val corners = remember { SmoothCornerCovers() }
    LiveCanvas(
        modifier
            .pointerInput(Unit) {
                detectTapGestures { at -> FusionGeometry(size.width.toFloat(), density).laneAt(at)?.let { currentLane(it) } }
            }
            .clearAndSetSemantics {
                contentDescription = description
                customActions = laneActions
            },
        bleed = 0.dp,
    ) {
        clipRect {
            drawRect(container)
            drawLanes(FusionGeometry(size.width, density), palette, player, flow, lanes)
        }
        corners.draw(this, panel, outside)
    }
}

/** 读屏点不中画出来的来源：没开的相机、麦克风各给一个动作。 */
@Composable
private fun laneActions(state: NoiseRngUiState, onLane: (Int) -> Unit): List<CustomAccessibilityAction> {
    val names = stringArrayResource(R.array.noiserng_lane_descriptions)
    return names.mapIndexedNotNull { i, name ->
        val switch = when (NoiseSource.entries.getOrNull(i)) {
            NoiseSource.CAMERA -> state.camera
            NoiseSource.MIC -> state.mic
            else -> null
        }
        if (switch == null || !switch.present || switch.on) return@mapIndexedNotNull null
        CustomAccessibilityAction(stringResource(R.string.noiserng_action_enable, name)) { onLane(i); true }
    }
}

/** 中间的方格：算的过程和结果都在这里，停下来后整块可以点，点了复制。 */
@Composable
private fun ResultGrid(state: NoiseRngUiState, player: FusionPlayer, palette: FusionPalette, onCopy: (DrawResult) -> Unit, modifier: Modifier) {
    val result = state.result
    val step = player.step
    val dots = remember(result) { result?.let { ResultDots.of(it.request, it.values) } }
    val written = if (result != null && dots == null) rememberWrittenResult(result) else null
    val stepName = step?.let { stringArrayResource(R.array.noiserng_steps).getOrNull(it.ordinal) }
    // 算的过程只念这一步的名字，停下来再念结果
    val spoken = when {
        stepName != null -> stepName
        result == null -> stringResource(R.string.noiserng_description_none)
        else -> stringResource(
            R.string.noiserng_description_result,
            result.number,
            resultText(result.request, result.values, stringResource(R.string.noiserng_heads), stringResource(R.string.noiserng_tails)),
        )
    }
    val copyable = result != null && result.request != DrawRequest.Coin && !state.pending && step == null
    val copyLabel = stringResource(R.string.noiserng_action_copy)
    Box(
        modifier.then(if (copyable) Modifier.pressable(onClickLabel = copyLabel) { onCopy(result) } else Modifier),
    ) {
        Box(
            Modifier.fillMaxSize().clearAndSetSemantics {
                contentDescription = spoken
                if (step == null) liveRegion = LiveRegionMode.Polite
            },
            contentAlignment = Alignment.Center,
        ) {
            val secret = state.settings.mode.secret && (result != null || step != null)
            val pen = remember { CellPen() }
            LiveCanvas(Modifier.fillMaxSize()) {
                drawCells(palette, player, result?.trace, secret, dots, written?.rows ?: 0, pen)
            }
            if (written != null) {
                // 行是自己排好的，不用 NumericText
                Text(
                    written.text,
                    Modifier.graphicsLayer { alpha = textAlpha(player) },
                    style = written.style,
                    color = ToolboxTheme.colors.ink,
                    softWrap = false,
                )
            }
        }
    }
}

/** 写成字的结果：排好行的 [text]，用 [style] 画，方格要让出中间 [rows] 行。 */
private class WrittenResult(val text: String, val style: TextStyle, val rows: Int)

@Composable
private fun rememberWrittenResult(result: DrawResult): WrittenResult {
    val measurer = rememberTextMeasurer()
    val base = ToolboxTheme.typography.readingCardLarge
    val density = LocalDensity.current
    return remember(result, measurer, base, density) {
        val single = result.request is DrawRequest.Integer && result.values.size == 1
        val largest = if (single) SingleMaxSize else ManyMaxSize
        val side = with(density) { FusionGeometry.GRID.dp.toPx() }
        val gap = with(density) { WindowGap.toPx() }
        fun style(size: Int) = base.copy(fontSize = size.sp, lineHeight = 1.2.em, textAlign = TextAlign.Center)
        val texts = ResultLines.candidates(result.request, result.values)
        val sizes = texts.map { text ->
            (largest downTo MinSize).firstOrNull { size ->
                val box = measurer.measure(text, style(size), softWrap = false).size
                box.width <= side && box.height + gap <= side * MAX_WINDOW
            } ?: MinSize
        }
        val best = ResultLines.pick(sizes, ReadableSize)
        val height = measurer.measure(texts[best], style(sizes[best]), softWrap = false).size.height
        // 上下对称，所以是偶数行
        val rows = ceil((height + gap) / (side / ResultDots.SIDE) / 2).toInt() * 2
        WrittenResult(texts[best], style(sizes[best]), rows)
    }
}

/** 主读数区里的写法。 */
internal fun resultText(request: DrawRequest, values: List<Long>, heads: String, tails: String): String = when (request) {
    DrawRequest.Coin -> if (values.single() == 1L) heads else tails
    is DrawRequest.Integer -> NoiseFormat.integers(values)
    is DrawRequest.Password -> NoiseFormat.password(request.charset, values)
    is DrawRequest.Hex -> NoiseFormat.hexGroups(values)
}

private val FlowingSteps = setOf(FusionStep.GATHER, FusionStep.COMPRESS, FusionStep.MIX)

private val PanelHeight = (FusionGeometry.GRID + 2 * FusionGeometry.GRID_TOP).dp

/** 写成字的结果用多大的字（sp）：能到 [ReadableSize] 就少排几行。 */
private const val SingleMaxSize = 48
private const val ManyMaxSize = 28
private const val ReadableSize = 20
private const val MinSize = 10

/** 字和上下的格子一共空多少，窗口最多占方格多高。 */
private val WindowGap = 6.dp
private const val MAX_WINDOW = 0.75f

private const val MAX_FONT_SCALE = 1.12f

/** 噪声格每秒走几格：正在倒进去的比采集时快。 */
private const val FAST_CELLS = 17f
private const val GATHER_CELLS = 10f
