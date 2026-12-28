package dev.toolbox.feature.noiserng

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.semantics.semantics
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
import dev.toolbox.ui.components.pressable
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
 * 主读数区：左上角是结果，中间 16 × 16 格是密钥的 256 位，两边是 14 个来源，底下是计算的四步。
 *
 * 点一个来源，假设它被截获，看猜中的概率变成多少；点方格，输入改 1 位，看翻多少格；点一步，慢放那一步。
 */
@Composable
internal fun FusionPanel(
    state: NoiseRngUiState,
    player: FusionPlayer,
    traces: StateFlow<NoiseTraces>,
    actions: FusionPanelActions,
    modifier: Modifier = Modifier,
    initialCaptured: Set<Int> = emptySet(),
) {
    val category = Category.OTHER.color
    val scope = rememberCoroutineScope()
    val result = state.result
    // 截获推演只对这一次的结果，出了新的就清掉
    var captured by remember(result?.number, state.settings.mode) { mutableStateOf(initialCaptured) }
    var flips by remember { mutableIntStateOf(0) }
    val busy = state.pending || player.step != null

    val onLane = { lane: Int ->
        val source = NoiseSource.entries.getOrNull(lane)
        when {
            source == NoiseSource.CAMERA && state.camera.present && !state.camera.on -> actions.onEnable(source)
            source == NoiseSource.MIC && state.mic.present && !state.mic.on -> actions.onEnable(source)
            busy || result == null || (source != null && source !in result.mixed) -> Unit
            else -> captured = if (lane in captured) captured - lane else captured + lane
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
            FusionCanvas(state, player, traces, captured, onLane, onFlip, actions.onTouch, Modifier.fillMaxSize())
            Headline(state, player, captured, Modifier.padding(start = 22.dp, top = 16.dp, end = 22.dp))
            StepRail(player, enabled = !state.pending && (player.step == null || player.replaying), Modifier.align(Alignment.BottomCenter)) { step ->
                player.launchIn(scope) { replay(step) }
            }
        }
    }
}

@Composable
private fun FusionCanvas(
    state: NoiseRngUiState,
    player: FusionPlayer,
    traces: StateFlow<NoiseTraces>,
    captured: Set<Int>,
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
                    lane in captured -> 0f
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
    val lanes = remember(state.sources, captured, names, measurer, label) {
        names.mapIndexed { i, name ->
            val source = state.sources.getOrNull(i)
            val strong = source == null || source.source.counts
            LaneLook(
                label = measurer.measure(name, label.copy(fontWeight = if (strong) FontWeight.ExtraBold else label.fontWeight), softWrap = false, maxLines = 1),
                strong = strong,
                active = source?.active ?: true,
                captured = i in captured,
            )
        }
    }

    val description = stringResource(R.string.noiserng_description_grid)
    val laneActions = laneActions(state, captured, onLane)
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

/** 读屏点不中画出来的来源：每个给一个动作。 */
@Composable
private fun laneActions(state: NoiseRngUiState, captured: Set<Int>, onLane: (Int) -> Unit): List<CustomAccessibilityAction> {
    val names = stringArrayResource(R.array.noiserng_lane_descriptions)
    val mixed = state.result?.mixed
    return names.mapIndexedNotNull { i, name ->
        val source = NoiseSource.entries.getOrNull(i)
        val switch = when (source) {
            NoiseSource.CAMERA -> state.camera
            NoiseSource.MIC -> state.mic
            else -> null
        }
        val label = when {
            switch != null && switch.present && !switch.on -> stringResource(R.string.noiserng_action_enable, name)
            mixed == null || (source != null && source !in mixed) -> null
            i in captured -> stringResource(R.string.noiserng_action_release, name)
            else -> stringResource(R.string.noiserng_action_capture, name)
        }
        label?.let { CustomAccessibilityAction(it) { onLane(i); true } }
    }
}

/** 左上角：平时是结果和它的范围；算的时候是这一步的名字，取余时是读到这一行为止的余数。 */
@Composable
private fun Headline(state: NoiseRngUiState, player: FusionPlayer, captured: Set<Int>, modifier: Modifier) {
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
    val flipped = remember(result, player.flip) {
        player.flip?.let { i -> trace?.let { NoiseDraws.decode(result.request, (it.key xor it.flips[i]).toBigInteger()) } }
    }
    val word = step?.takeIf { it != FusionStep.REDUCE || steps == null }
    val dim = step != null || flipped != null
    val shown = when {
        step != null && word == null -> text(steps?.get(row))
        flipped != null -> text(flipped)
        else -> text(result?.values)
    }
    val note = noteText(state, player, captured, flipped = flipped != null)
    val spoken = if (result == null) {
        stringResource(R.string.noiserng_description_none, note)
    } else {
        stringResource(R.string.noiserng_description_result, result.number, text(result.values), note)
    }
    Column(
        modifier.clearAndSetSemantics {
            // 算的过程不念，停下来再念结果
            contentDescription = if (step == null) spoken else note
            if (step == null) liveRegion = LiveRegionMode.Polite
        },
    ) {
        Box(Modifier.fillMaxWidth().height(HeadlineHeight), contentAlignment = Alignment.CenterStart) {
            if (word != null) {
                Text(
                    stringArrayResource(R.array.noiserng_steps)[word.ordinal],
                    style = ToolboxTheme.typography.displayTitle,
                    color = ToolboxTheme.colors.ink,
                    maxLines = 1,
                )
            } else {
                ResultText(shown, result?.request, Modifier.graphicsLayer { alpha = if (dim) DIM_ALPHA else 1f })
            }
        }
        NumericText(
            note,
            style = ToolboxTheme.typography.readingInline,
            color = Category.OTHER.color.onContainerSecondary,
            modifier = Modifier.padding(start = 1.dp).height(NoteHeight).wrapContentHeight(),
        )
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

/** 结果下面那一行。 */
@Composable
private fun noteText(state: NoiseRngUiState, player: FusionPlayer, captured: Set<Int>, flipped: Boolean): String {
    val result = state.result
    val request = result?.request ?: state.settings.request
    val step = player.step
    if (step != null && player.replaying) {
        return stringResource(
            when (step) {
                FusionStep.GATHER -> R.string.noiserng_claim_gather
                FusionStep.COMPRESS -> R.string.noiserng_claim_compress
                FusionStep.MIX -> R.string.noiserng_claim_mix
                FusionStep.REDUCE -> R.string.noiserng_claim_reduce
            },
        )
    }
    return when (step) {
        FusionStep.GATHER -> stringResource(R.string.noiserng_doing_gather)
        FusionStep.COMPRESS -> stringResource(R.string.noiserng_doing_compress)
        FusionStep.MIX -> stringResource(R.string.noiserng_doing_mix)
        FusionStep.REDUCE -> {
            val n = request.outcomes
            if (request.mode.secret || !NoiseFormat.fits(n)) {
                stringResource(R.string.noiserng_doing_reduce_many)
            } else {
                stringResource(R.string.noiserng_doing_reduce, n.toString())
            }
        }
        null -> when {
            flipped -> stringResource(R.string.noiserng_note_flip, player.flip?.let { result?.trace?.flips?.get(it)?.ones } ?: 0)
            result != null && captured.isNotEmpty() -> boundText(result, captured)
            result?.systemOnly == true -> stringResource(R.string.noiserng_note_system_only)
            else -> when (request) {
                DrawRequest.Coin -> stringResource(R.string.noiserng_note_coin)
                is DrawRequest.Integer -> NoiseFormat.range(request.min, request.max)
                is DrawRequest.Password -> stringResource(R.string.noiserng_note_password, request.length)
                is DrawRequest.Hex -> stringResource(R.string.noiserng_note_hex, request.bytes)
            }
        }
    }
}

/** 截获了 [captured] 以后，对手猜中的概率上界。措辞和证明里的结论一致。 */
@Composable
private fun boundText(result: DrawResult, captured: Set<Int>): String {
    val sources = NoiseSource.entries.filterTo(HashSet()) { it.ordinal in captured }
    val chance = NoiseFormat.chance(result.request.outcomes)
    return when (FusionBound.of(result.trusted, sources, NoiseFlow.SYSTEM in captured)) {
        FusionBound.SYSTEM -> stringResource(R.string.noiserng_bound_system, chance)
        FusionBound.SENSORS -> stringResource(R.string.noiserng_bound_sensors, chance)
        FusionBound.NONE -> stringResource(R.string.noiserng_bound_none)
    }
}

/** 主读数区里的写法。 */
internal fun resultText(request: DrawRequest, values: List<Long>, heads: String, tails: String): String = when (request) {
    DrawRequest.Coin -> if (values.single() == 1L) heads else tails
    is DrawRequest.Integer -> NoiseFormat.integers(values)
    is DrawRequest.Password -> NoiseFormat.password(request.charset, values)
    is DrawRequest.Hex -> NoiseFormat.hexGroups(values)
}

/** 四步：正在放的那一步变深；点一下慢放。第一步是假设，后三步证明过。 */
@Composable
private fun StepRail(player: FusionPlayer, enabled: Boolean, modifier: Modifier, onStep: (FusionStep) -> Unit) {
    val names = stringArrayResource(R.array.noiserng_steps)
    Row(
        modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp).height(RailHeight),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FusionStep.entries.forEach { step ->
            RailCell(
                name = names[step.ordinal],
                proved = step != FusionStep.GATHER,
                active = player.step == step,
                enabled = enabled,
                onClick = { onStep(step) },
            )
        }
    }
}

@Composable
private fun RowScope.RailCell(name: String, proved: Boolean, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val palette = rememberFusionPalette()
    val typography = ToolboxTheme.typography
    val color = if (active) Color.White else palette.deep
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .pressable(enabled = enabled, onClickLabel = stringResource(R.string.noiserng_step_replay), onClick = onClick)
            .clip(ToolboxTheme.shapes.swatch)
            .background(if (active) palette.bit else Color.White.copy(alpha = RAIL_ALPHA))
            .semantics(mergeDescendants = true) { },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(name, style = typography.pillButton.copy(lineHeight = 17.sp), color = color, maxLines = 1)
        Text(
            stringResource(if (proved) R.string.noiserng_step_proved else R.string.noiserng_step_assumed),
            style = typography.labelSmall.copy(lineHeight = 14.sp),
            color = color,
            maxLines = 1,
        )
    }
}

private val FlowingSteps = setOf(FusionStep.GATHER, FusionStep.COMPRESS, FusionStep.MIX)

private val PanelHeight = 404.dp
private val HeadlineHeight = 72.dp
private val NoteHeight = 24.dp
private val RailHeight = 48.dp
private val LongMinSize = 12.sp
private val LongMaxSize = 30.sp

private const val MAX_FONT_SCALE = 1.12f
private const val DIM_ALPHA = 0.45f
private const val RAIL_ALPHA = 0.38f

/** 噪声格每秒走几格：正在倒进去的最快，页面刚打开自己攒着的最慢。 */
private const val FAST_CELLS = 17f
private const val GATHER_CELLS = 10f
private const val IDLE_CELLS = 5f
