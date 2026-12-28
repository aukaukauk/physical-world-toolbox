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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 计算的四步，顺序就是页面底下那一排。 */
enum class FusionStep { GATHER, COMPRESS, MIX, REDUCE }

/**
 * 计算过程放到哪儿了。[time] 从 0 到 4，每一步占 1；停在 4 就是结果。只管动画，不管算。
 *
 * 同一时刻只放一段：[launchIn] 开新的一段前，先等旧的收完尾。
 *
 * 参数 `time` 到 `flipProgress` 是一开始停在哪儿，预览用。
 */
@Stable
class FusionPlayer(
    private val motion: ToolboxMotion,
    time: Float = REST,
    step: FusionStep? = null,
    flip: Int? = null,
    flipProgress: Float = 0f,
) {
    private val clock = Animatable(time)
    private var job: Job? = null

    /** 在绘制阶段读。 */
    val time: Float get() = clock.value

    /** 正在放的那一步；停着为 null。 */
    var step: FusionStep? by mutableStateOf(step)
        private set

    /** 点了某一步在重放，不是在出新结果。 */
    var replaying: Boolean by mutableStateOf(false)
        private set

    /** 改 1 位输入的演示：用第几个位置，没在演示是 null。 */
    var flip: Int? by mutableStateOf(flip)
        private set
    private val flipClock = Animatable(flipProgress)

    /** 演示翻到多少了：0 是原来的密钥，1 是改过的。 */
    val flipProgress: Float get() = flipClock.value

    /** 停掉正在放的，再放 [block]。 */
    fun launchIn(scope: CoroutineScope, block: suspend FusionPlayer.() -> Unit) {
        val previous = job
        job = scope.launch {
            previous?.cancelAndJoin()
            block()
        }
    }

    /** 按下「生成」，等引擎采数据。 */
    suspend fun gather() {
        flip = null
        step = FusionStep.GATHER
        clock.snapTo(0f)
    }

    /** 数据采完了：从压缩一路放到结果。 */
    suspend fun play() {
        flip = null
        try {
            for (s in FusionStep.entries.drop(1)) {
                step = s
                clock.snapTo(s.ordinal.toFloat())
                clock.animateTo(s.ordinal + 1f, motion.walkthrough(DURATIONS[s.ordinal]))
            }
        } finally {
            step = null
        }
        clock.snapTo(REST)
    }

    /** 点了某一步：慢慢再放一遍，停一会儿，回到结果。 */
    suspend fun replay(s: FusionStep) {
        flip = null
        replaying = true
        try {
            step = s
            clock.snapTo(s.ordinal.toFloat())
            clock.animateTo(s.ordinal + 1f, motion.walkthrough(DURATIONS[s.ordinal] * SLOW))
            delay(HOLD_MILLIS)
        } finally {
            step = null
            replaying = false
        }
        clock.snapTo(REST)
    }

    /** 直接看结果。 */
    suspend fun rest() {
        step = null
        flip = null
        clock.snapTo(REST)
    }

    /** 改 1 位输入，看翻多少格，再翻回来。 */
    suspend fun flip(index: Int) {
        try {
            flipClock.snapTo(0f)
            flip = index
            flipClock.animateTo(1f, motion.walkthrough(FLIP_MILLIS))
            delay(FLIP_HOLD_MILLIS)
            flipClock.animateTo(0f, motion.walkthrough(FLIP_MILLIS))
        } finally {
            flip = null
        }
    }

    companion object {
        const val REST = 4f
        private val DURATIONS = intArrayOf(900, 1_500, 650, 1_100)
        private const val SLOW = 2
        private const val HOLD_MILLIS = 1_500L
        private const val FLIP_MILLIS = 650
        private const val FLIP_HOLD_MILLIS = 2_200L
    }
}

/**
 * 每个源旁边往方格里流的那几个噪声格。流动时每进来一格取一位真的数据，流过去的路上不变色；停着就停在原地。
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

    /** 走一帧。[rate] 是第几个源每秒进来几格，0 是不动。 */
    fun advance(seconds: Float, traces: NoiseTraces, rate: (Int) -> Float) {
        for (i in 0 until LANES) {
            val r = rate(i)
            if (r <= 0f) continue
            offset[i] += r * seconds
            while (offset[i] >= 1f) {
                offset[i] -= 1f
                push(i, traces)
            }
        }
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

        /** 每帧往前走，直到协程取消。 */
        suspend fun run(flow: NoiseFlow, traces: () -> NoiseTraces, rate: (Int) -> Float) {
            var last = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    val seconds = ((now - last) / 1e9f).coerceIn(0f, MAX_FRAME_SECONDS)
                    last = now
                    flow.advance(seconds, traces(), rate)
                }
            }
        }
    }
}
