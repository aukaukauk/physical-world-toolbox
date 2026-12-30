package dev.toolbox.feature.level

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.toolbox.core.measure.Trajectory
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.hypot

/**
 * 气泡画在哪、正往哪边跑。单位是 350 边长仪表区里的长度，y 向下为正。
 * [visible] 为 false：没有读数或屏幕朝下。
 */
internal data class BubblePose(val x: Float, val y: Float, val vx: Float, val vy: Float, val visible: Boolean) {

    /** 顺着运动方向拉长多少（0 = 正圆），越快越长，最多 [MAX_STRETCH]。 */
    val stretch: Float
        get() = if (vx == 0f && vy == 0f) 0f else MAX_STRETCH * (1f - exp(-hypot(vx, vy) / STRETCH_SPEED))

    /** 和 [other] 画出来看不出差别：位置差不到半个像素，拉长的程度也几乎一样。 */
    fun looksLike(other: BubblePose): Boolean =
        visible == other.visible && abs(x - other.x) < SAME_PLACE && abs(y - other.y) < SAME_PLACE &&
            abs(stretch - other.stretch) < SAME_STRETCH

    companion object {
        val Hidden = BubblePose(0f, 0f, 0f, 0f, false)
        private const val SAME_PLACE = 0.15f
        private const val SAME_STRETCH = 0.002f
        const val MAX_STRETCH = 0.08f
        private const val STRETCH_SPEED = 700f

        /** 停在 [bubble] 指的位置上。 */
        fun at(bubble: LevelBubble): BubblePose {
            if (!bubble.visible) return Hidden
            val (x, y) = bubble.offset()
            return BubblePose(x, y, 0f, 0f, true)
        }
    }
}

/**
 * 气泡的惯性：像真的气泡一样被弹簧拉向读数的位置，倾斜时跟着走，停手时轻轻过头一点再停住。
 *
 * 弹簧同时跟着目标的速度走（[VELOCITY_LEAD]），匀速倾斜时只慢约 12 ms，看不出拖在手后面；突然停下时过头约 4%，
 * 约 0.3 秒停稳。只影响气泡画在哪：下面的度数和「已水平」都按读数本身算。不依赖 Android，单元测试覆盖。
 */
internal class BubbleMotion {
    private var x = 0.0
    private var y = 0.0
    private var vx = 0.0
    private var vy = 0.0
    private var targetX = 0.0
    private var targetY = 0.0
    private var targetVx = 0.0
    private var targetVy = 0.0
    private var lastNanos = 0L
    private var running = false
    private var upright = false

    /** 页面看不见了，还没有回来。 */
    private var away = false

    /** 回来以后来第一份读数的时刻，和最近一份来的时刻。 */
    private var backNanos = Long.MIN_VALUE / 2
    private var arrivedNanos = Long.MIN_VALUE / 2

    /** 气泡停在读数的位置上、不动了：离得不到三分之一个像素，剩下的速度也冲不出这么远。 */
    val atRest: Boolean
        get() = !running ||
            (abs(x - targetX) < REST_DISTANCE && abs(y - targetY) < REST_DISTANCE && hypot(vx, vy) < REST_SPEED)

    /** 页面看不见了：回来时直接停在读数上，不从原来的地方飞过去。 */
    fun forget() {
        running = false
        away = true
    }

    /**
     * [nanos] 时来了一份新的读数。
     *
     * 回到页面时先拿到的是离开前的旧读数，一来就是一两份；真读数要等传感器重新打开，隔一会儿才来。只在回来的那一帧停过去的话，
     * 用掉的是旧读数，真读数来了照样飞过去，所以头一秒里隔了一会儿才来的，也直接停过去。
     */
    fun arrive(nanos: Long) {
        if (away) {
            away = false
            backNanos = nanos
        }
        if (nanos - backNanos < JUST_BACK_NANOS && nanos - arrivedNanos > REOPEN_NANOS) running = false
        arrivedNanos = nanos
    }

    /**
     * 走到 [nanos] 这一帧，读数指在 [bubble]。第一帧、看不见以后重新出现、跑到一半隔了很久才来下一帧时直接停在读数上。
     *
     * 停稳以后界面不再按帧走，下一步隔多久都当成只过了一帧：落点突然换了（置零、换放法），照样由弹簧拉过去。
     */
    fun step(nanos: Long, bubble: LevelBubble): BubblePose {
        if (!bubble.visible) {
            running = false
            return BubblePose.Hidden
        }
        val (nextX, nextY) = bubble.offset()
        val gap = (nanos - lastNanos) / 1e9
        val dt = if (atRest) minOf(gap, FRAME_SECONDS) else gap
        if (!running || dt > MAX_FRAME_SECONDS) {
            running = true
            upright = bubble.isUpright
            lastNanos = nanos
            x = nextX.toDouble()
            y = nextY.toDouble()
            targetX = x
            targetY = y
            vx = 0.0
            vy = 0.0
            targetVx = 0.0
            targetVy = 0.0
        } else if (dt > 0) {
            lastNanos = nanos
            if (bubble.isUpright != upright) {
                // 平放和立着的落点不一样，换的那一下是跳过去的，不算手的速度，只让弹簧拉过去
                upright = bubble.isUpright
                targetX = nextX.toDouble()
                targetY = nextY.toDouble()
            }
            move(dt, nextX.toDouble(), nextY.toDouble())
            if (atRest) park()
        }
        return BubblePose(x.toFloat(), y.toFloat(), vx.toFloat(), vy.toFloat(), true)
    }

    /** 停稳了：正好停在读数上，剩下的一点点速度不要了。 */
    private fun park() {
        x = targetX
        y = targetY
        vx = 0.0
        vy = 0.0
    }

    private fun move(dt: Double, nextX: Double, nextY: Double) {
        val blend = 1 - exp(-dt / TARGET_SPEED_SECONDS)
        targetVx += ((nextX - targetX) / dt - targetVx) * blend
        targetVy += ((nextY - targetY) / dt - targetVy) * blend
        val steps = ceil(dt / MAX_STEP_SECONDS).toInt().coerceAtLeast(1)
        val h = dt / steps
        for (i in 1..steps) {
            val f = i.toDouble() / steps
            vx += acceleration(targetX + (nextX - targetX) * f - x, vx, targetVx) * h
            vy += acceleration(targetY + (nextY - targetY) * f - y, vy, targetVy) * h
            x += vx * h
            y += vy * h
        }
        targetX = nextX
        targetY = nextY
        // 贴边：冲过头也不出仪表区
        val r = hypot(x, y)
        if (r > RIM) {
            x *= RIM / r
            y *= RIM / r
        }
    }

    private fun acceleration(offset: Double, v: Double, targetV: Double) =
        STIFFNESS * STIFFNESS * offset + 2 * DAMPING * STIFFNESS * (VELOCITY_LEAD * targetV - v)

    private companion object {
        /** 弹簧的角频率（rad/s）和阻尼比。 */
        const val STIFFNESS = 22.0
        const val DAMPING = 0.55

        /** 阻尼跟着目标速度的几成走：0 是普通弹簧（会拖），1 时完全不拖但过头太多。 */
        const val VELOCITY_LEAD = 0.75

        /** 目标速度按这么长的时间常数平滑，读数的小抖动不会推着气泡跑。 */
        const val TARGET_SPEED_SECONDS = 0.03
        const val MAX_STEP_SECONDS = 0.004
        const val MAX_FRAME_SECONDS = 0.1
        const val FRAME_SECONDS = 1.0 / 60

        /** 见 [arrive]：多久之内算刚回来，隔多久算是等来的。 */
        const val JUST_BACK_NANOS = 1_000_000_000L
        const val REOPEN_NANOS = 25_000_000L

        /** 气泡中心最远能到哪：比读数贴边时的位置多一点点。 */
        const val RIM = LevelMath.BUBBLE_MAX_RADIUS + 5.0
        const val REST_DISTANCE = 0.1
        const val REST_SPEED = 2.5
    }
}

/**
 * 每个显示帧走一步 [BubbleMotion]，返回的 State 在绘制阶段读，只重绘不重组。读数和气泡都停稳后不再按帧醒来：
 * 手机放着不动时读数仍在零点几个像素里晃，离画着的位置差不出来的，连一步都不走。
 * 「减少动态效果」打开时没有惯性，气泡直接画在读数上。
 */
@Composable
internal fun rememberBubblePose(trajectory: () -> Trajectory<LevelBubble>?): State<BubblePose> {
    val pose = remember { mutableStateOf(BubblePose.Hidden) }
    val motion = remember { BubbleMotion() }
    val latest by rememberUpdatedState(trajectory)
    val reduced = ToolboxTheme.motion.reduced
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { motion.forget() }
    LaunchedEffect(reduced) {
        var active: Trajectory<LevelBubble>? = null
        var frames: Job? = null
        snapshotFlow { latest() }.collect { current ->
            active = current
            if (current == null) {
                frames?.cancel()
                frames = null
                pose.value = BubblePose.Hidden
                return@collect
            }
            if (reduced) {
                pose.value = BubblePose.at(current.at(System.nanoTime()))
                return@collect
            }
            val now = System.nanoTime()
            motion.arrive(now)
            // 都和上次画出来的比，慢慢挪也不会漏掉。
            if (motion.atRest && current.isSettled(now) && BubblePose.at(current.at(now)).looksLike(pose.value)) {
                frames?.cancel()
                frames = null
                return@collect
            }
            // 连续输入只更换下一帧要用的轨迹。等帧中的任务不用随着每份读数取消、再启动。
            if (frames?.isActive != true) frames = launch(start = CoroutineStart.UNDISPATCHED) {
                while (true) {
                    val t = withFrameNanos { it }
                    val track = active ?: break
                    val next = motion.step(t, track.at(t))
                    if (!next.looksLike(pose.value)) pose.value = next
                    if (track.isSettled(t) && motion.atRest) break
                }
            }
        }
    }
    return pose
}
