package dev.toolbox.feature.noiserng

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.floor
import kotlinx.coroutines.flow.StateFlow

/** 主读数区上的动作。 */
internal class FusionPanelActions(
    /** 手指碰到的位置，掺进「触摸」。 */
    val onTouch: (x: Float, y: Float) -> Unit,
    /** 点了没开的相机或麦克风。 */
    val onEnable: (NoiseSource) -> Unit,
)

/**
 * 主读数区：左上角是结果（算的时候是这一步的名字），中间 16 × 16 格是密钥的 256 位，两边是 14 个来源。
 *
 * 点没开的相机或麦克风就去开；点方格，输入改 1 位，看翻多少格。
 */
@Composable
internal fun FusionPanel(
    state: NoiseRngUiState,
    player: FusionPlayer,
    traces: StateFlow<NoiseTraces>,
    actions: FusionPanelActions,
    modifier: Modifier = Modifier,
) {
    val category = Category.OTHER.color
    val scope = rememberCoroutineScope()
    val result = state.result
    var flips by remember { mutableIntStateOf(0) }
    val busy = state.pending || player.step != null

    val onLane = { lane: Int ->
        val source = NoiseSource.entries.getOrNull(lane)
        when {
            source == NoiseSource.CAMERA && state.camera.present && !state.camera.on -> actions.onEnable(source)
            source == NoiseSource.MIC && state.mic.present && !state.mic.on -> actions.onEnable(source)
            else -> Unit
        }
    }
    val onFlip = {
        val trace = result?.trace
        if (!busy && trace != null) {
            val index = flips++ % trace.flips.size
            player.launchIn(scope) { flip(index) }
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
                .clip(ToolboxTheme.shapes.panel)
                .background(category.container),
        ) {
            FusionCanvas(state, player, traces, onLane, onFlip, actions.onTouch, Modifier.fillMaxSize())
            Headline(state, player, Modifier.padding(start = 22.dp, top = 16.dp, end = 22.dp))
        }
    }
}

@Composable
private fun FusionCanvas(
    state: NoiseRngUiState,
    player: FusionPlayer,
    traces: StateFlow<NoiseTraces>,
    onLane: (Int) -> Unit,
    onFlip: () -> Unit,
    onTouch: (Float, Float) -> Unit,
    modifier: Modifier,
) {
    val palette = rememberFusionPalette()
    val flow = remember { NoiseFlow().apply { fill(traces.value) } }
    LaunchedEffect(flow, traces) { traces.collect { flow.fill(it) } }

    val sources by rememberUpdatedState(state.sources)
    val gathering = player.step == FusionStep.GATHER
    val flowing = !ToolboxTheme.motion.reduced &&
        (player.step in FlowingSteps || state.sources.any { it.filling })
    if (flowing) {
        LaunchedEffect(flow, traces) {
            NoiseFlow.run(flow, { traces.value }) { lane ->
                val source = sources.getOrNull(lane)
                when {
                    player.step == FusionStep.COMPRESS -> if (lane == pouringSource(player.time)) FAST_CELLS else 0f
                    player.step == FusionStep.MIX -> if (source == null) FAST_CELLS else 0f
                    source?.active != true -> 0f
                    player.step == FusionStep.GATHER -> GATHER_CELLS
                    player.step == null && source.filling -> IDLE_CELLS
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

    val description = stringResource(R.string.noiserng_description_grid)
    val laneActions = laneActions(state, onLane)
    val flipLabel = stringResource(R.string.noiserng_action_flip)
    val flipAction = if (state.result?.trace == null || state.pending || gathering) {
        emptyList()
    } else {
        listOf(CustomAccessibilityAction(flipLabel) { onFlip(); true })
    }
    val currentLane by rememberUpdatedState(onLane)
    val currentFlip by rememberUpdatedState(onFlip)
    val currentTouch by rememberUpdatedState(onTouch)
    Canvas(
        modifier
            .pointerInput(Unit) {
                detectTapGestures { at ->
                    currentTouch(at.x, at.y)
                    val geometry = FusionGeometry(size.width.toFloat(), density)
                    when {
                        geometry.onGrid(at) -> currentFlip()
                        else -> geometry.laneAt(at)?.let { currentLane(it) }
                    }
                }
            }
            .clearAndSetSemantics {
                contentDescription = description
                customActions = laneActions + flipAction
            },
    ) {
        drawFusion(
            geometry = FusionGeometry(size.width, density),
            palette = palette,
            player = player,
            flow = flow,
            lanes = lanes,
            trace = state.result?.trace,
            secret = state.settings.mode.secret && (state.result != null || player.step != null),
        )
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

/** 左上角：平时是结果；算的时候是这一步的名字，取余时是读到这一行为止的余数；改 1 位输入时是翻了几格。 */
@Composable
private fun Headline(state: NoiseRngUiState, player: FusionPlayer, modifier: Modifier) {
    val result = state.result
    val step = player.step
    val heads = stringResource(R.string.noiserng_heads)
    val tails = stringResource(R.string.noiserng_tails)
    val missing = stringResource(R.string.value_missing)
    fun text(values: List<Long>?): String = if (values == null || result == null) missing else resultText(result.request, values, heads, tails)

    val trace = result?.trace
    val steps = remember(result) { if (result != null && trace != null) NoiseDraws.steps(result.request, trace.key) else null }
    // 只在换行时重组
    val row by remember(player) { derivedStateOf { floor((player.time - 3) * NoiseDraws.ROWS).toInt().coerceIn(0, NoiseDraws.ROWS - 1) } }
    val flipped = player.flip?.let { trace?.flips?.getOrNull(it)?.ones }
    val reading = if (step == FusionStep.REDUCE) steps else null
    val stepName = step?.let { stringArrayResource(R.array.noiserng_steps)[it.ordinal] }
    val word = when {
        flipped != null -> stringResource(R.string.noiserng_flipped, flipped)
        reading != null -> null
        else -> stepName
    }
    // 算的过程只念这一步的名字，停下来再念结果
    val spoken = when {
        stepName != null -> stepName
        word != null -> word
        result == null -> stringResource(R.string.noiserng_description_none)
        else -> stringResource(R.string.noiserng_description_result, result.number, text(result.values))
    }
    Box(
        modifier.fillMaxWidth().height(HeadlineHeight).clearAndSetSemantics {
            contentDescription = spoken
            if (step == null) liveRegion = LiveRegionMode.Polite
        },
        contentAlignment = Alignment.CenterStart,
    ) {
        if (word != null) {
            NumericText(word, style = ToolboxTheme.typography.displayTitle, color = ToolboxTheme.colors.ink)
        } else {
            val shown = text(if (reading != null) reading[row] else result?.values)
            ResultText(shown, result?.request, Modifier.graphicsLayer { alpha = if (reading != null) DIM_ALPHA else 1f })
        }
    }
}

@Composable
private fun ResultText(text: String, request: DrawRequest?, modifier: Modifier) {
    val typography = ToolboxTheme.typography
    val ink = ToolboxTheme.colors.ink
    val unbounded = modifier.wrapContentHeight(unbounded = true)
    when {
        request == DrawRequest.Coin -> Text(text, unbounded, style = typography.displayTitle, color = ink, maxLines = 1)
        request is DrawRequest.Password ->
            NumericText(text, unbounded, style = typography.readingCardLarge, color = ink)
        request is DrawRequest.Hex || (request is DrawRequest.Integer && request.count > 1) -> Text(
            text,
            modifier.fillMaxSize().wrapContentHeight(),
            style = typography.readingCardLarge.copy(lineHeight = 1.15.em),
            color = ink,
            autoSize = remember { TextAutoSize.StepBased(LongMinSize, LongMaxSize, 1.sp) },
        )
        else -> NumericText(text, unbounded, style = typography.readingStepperLarge, color = ink)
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

private val PanelHeight = 328.dp
private val HeadlineHeight = 72.dp
private val LongMinSize = 12.sp
private val LongMaxSize = 30.sp

private const val MAX_FONT_SCALE = 1.12f
private const val DIM_ALPHA = 0.45f

/** 噪声格每秒走几格：正在倒进去的最快，页面刚打开自己攒着的最慢。 */
private const val FAST_CELLS = 17f
private const val GATHER_CELLS = 10f
private const val IDLE_CELLS = 5f
