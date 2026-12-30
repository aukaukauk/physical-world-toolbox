package dev.toolbox.feature.noiserng

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import dev.toolbox.ui.theme.ToolboxMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

/** 先后放的几段：采集、压缩、混入，最后格子翻成结果（取余就在这一下里）。 */
enum class FusionStep { GATHER, COMPRESS, MIX, SHOW }

/**
 * 计算过程放到哪儿了，和格子上现在画的是哪一次的结果。[time] 从 0 到 4，每一段占 1；停在 4 就是结果。只管动画，不管算。
 *
 * 同一时刻只放一段：[launchIn] 开新的一段前，先等旧的停下。
 *
 * 参数 `time` 和 `step` 是一开始停在哪儿，预览用。
 */
@Stable
class FusionPlayer(
    private val motion: ToolboxMotion,
    time: Float = REST,
    step: FusionStep? = null,
) {
    private val clock = Animatable(time)
    private val level = Animatable(1f)
    private var job: Job? = null

    /** 在绘制阶段读。 */
    val time: Float get() = clock.value

    /** 格子和字有多浓，换结果时先淡掉再出来。在绘制阶段读。 */
    val strength: Float get() = level.value

    /** 正在放的那一步；停着为 null。 */
    var step: FusionStep? by mutableStateOf(step)
        private set

    /** 格子上画的是哪一次的结果。新结果算好了也要等旧的淡完才换，不会闪一下。 */
    var shown: DrawResult? by mutableStateOf(null)
        private set

    /** 页面刚打开，直接画上 [result]。 */
    fun start(result: DrawResult?) {
        shown = result
    }

    /** 停掉正在放的，再放 [block]。 */
    fun launchIn(scope: CoroutineScope, block: suspend FusionPlayer.() -> Unit) {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            block()
        }
    }

    /** 按下「生成」，画着的淡掉，等引擎采数据。上一次还没放完就按下也可以。 */
    suspend fun gather() {
        clear()
        if (level.value < 1f) level.animateTo(1f, motion.valueIn())
    }

    /** 不管停在哪儿，都平平地淡到采集时的空格子。 */
    private suspend fun clear() {
        if (step == null && level.value == 1f) {
            step = FusionStep.GATHER
            clock.snapTo(0f)
        } else if (step != FusionStep.GATHER) {
            level.animateTo(0f, motion.valueOut())
            step = FusionStep.GATHER
            clock.snapTo(1f)
        }
        val left = 1 - clock.value
        if (left > 0f) clock.animateTo(1f, motion.walkthrough((left * CLEAR_MILLIS).toInt()))
    }

    /** 数据采完了：从压缩一路放到 [result]。中途被停掉时停在原地，由接着放的那一段收拾。 */
    suspend fun play(result: DrawResult) {
        // 采得太快，上次的可能还没淡完
        gather()
        shown = result
        for (s in FusionStep.entries.drop(1)) {
            step = s
            clock.snapTo(s.ordinal.toFloat())
            clock.animateTo(s.ordinal + 1f, motion.walkthrough(DURATIONS[s.ordinal - 1]))
        }
        step = null
    }

    /** 不放过程，换成 [result]：现在画着的淡掉，再淡入。 */
    suspend fun rest(result: DrawResult?) {
        if (step == null && shown === result && strength == 1f) return
        level.animateTo(0f, motion.valueOut())
        step = null
        shown = result
        clock.snapTo(REST)
        level.animateTo(1f, motion.valueIn())
    }

    companion object {
        const val REST = 4f
        private const val CLEAR_MILLIS = 300

        /** 从压缩起，每一段放多久。 */
        private val DURATIONS = intArrayOf(1_100, 450, 700)

        /** 出结果以后噪声格最多还要流这么久：压缩、异或两段，加上开始放之前的零头。 */
        val FLOW_NANOS = (DURATIONS[0] + DURATIONS[1] + 500) * 1_000_000L
    }
}

/**
 * 每个源旁边往方格里流的那几个噪声格。流动时每进来一格取一位真的数据，流过去的路上不变色；停下时走完这一格，不停在半路。
 * 只在主线程上用。
 */
@Stable
class NoiseFlow {
    private val cells = Array(LANES) { arrayOfNulls<Boolean>(CELLS) }
    private val offset = FloatArray(LANES)
    private val taken = IntArray(LANES)

    /** 画面读它，格子动了就重画。 */
    var frame by mutableIntStateOf(0)
        private set

    /** 流了多少秒。跟着 [frame] 变，不是状态。 */
    var seconds = 0f
        private set

    /** 都停在整格上，没有露半格的。 */
    val settled: Boolean get() = offset.all { it == 0f }

    /** 走一帧。[rate] 是第几个源每秒进来几格，0 是不再进新的，把这一格走完。 */
    fun advance(seconds: Float, traces: NoiseTraces, rate: (Int) -> Float) {
        for (i in 0 until LANES) {
            val r = rate(i)
            if (r <= 0f && offset[i] == 0f) continue
            offset[i] += (if (r > 0f) r else SETTLE_CELLS) * seconds
            while (offset[i] >= 1f) {
                offset[i] = if (r > 0f) offset[i] - 1f else 0f
                push(i, traces)
            }
        }
        this.seconds += seconds
        frame++
    }

    /** 还空着的先填满，免得页面刚打开（或者关了动画）时什么都没有。 */
    fun fill(traces: NoiseTraces) {
        var changed = false
        for (i in 0 until LANES) {
            if (cells[i][0] != null || (traces.bits.getOrNull(i)?.isEmpty() ?: true)) continue
            repeat(CELLS) { push(i, traces) }
            changed = true
        }
        if (changed) frame++
    }

    private fun push(i: Int, traces: NoiseTraces) {
        val bits = traces.bits.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: return
        for (k in CELLS - 1 downTo 1) cells[i][k] = cells[i][k - 1]
        cells[i][0] = bits[taken[i]++ % bits.size]
    }

    fun offset(i: Int): Float = offset[i]

    /** 第 [i] 个源的第 [k] 格，0 是刚进来的；还没有数据是 null。 */
    fun cell(i: Int, k: Int): Boolean? = cells[i][k]

    companion object {
        /** 13 个数据源，加上系统随机数。 */
        val LANES = NoiseSource.entries.size + 1
        val SYSTEM = NoiseSource.entries.size

        /** 看得见 3 格，流动时两头各露半格。 */
        const val CELLS = 5
        private const val MAX_FRAME_SECONDS = 0.05f

        /** 停下来时最后一格每秒走几格。 */
        private const val SETTLE_CELLS = 12f

        /** 每帧往前走，直到协程取消；不 [flowing] 时只把没走完的那一格走完。 */
        suspend fun run(flow: NoiseFlow, traces: () -> NoiseTraces, flowing: Boolean, rate: (Int) -> Float) {
            if (!flowing && flow.settled) return
            var last = withFrameNanos { it }
            while (flowing || !flow.settled) {
                withFrameNanos { now ->
                    val seconds = ((now - last) / 1e9f).coerceIn(0f, MAX_FRAME_SECONDS)
                    last = now
                    flow.advance(seconds, traces(), rate)
                }
            }
        }
    }
}
