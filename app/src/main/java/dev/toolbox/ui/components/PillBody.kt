package dev.toolbox.ui.components

import dev.toolbox.ui.theme.ToolboxSprings
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * 选中块当成一个有惯性的小物体来算：头被弹簧拉向目标（或者跟着手指），尾巴再追着头跑。位置以格为单位（见 [SegmentTrack]）。
 *
 * - 走得越快尾巴落得越远，画出来就是被拖长一截，停下来缩回去；落位时头会走过一点再回来。
 * - 走过首尾两格的那一段不越出底槽，而是顶着边压扁，再弹开（[squash]）。
 * - 主线程卡了一下时，只当作过了 [MAX_FRAME_SECONDS]：接着往前走，不会跳一段。
 *
 * 纯计算，不碰界面，有单元测试。
 */
internal class PillBody(start: Float) {
    var head = start
        private set
    var velocity = 0f
        private set
    private var tail = start
    private var tailVelocity = 0f

    /** 头要去的地方。 */
    var target = start

    /** 手指拖着时为 true：头直接跟着 [target]，不经过弹簧。 */
    private var held = false

    /** 不是按在选中块上拖起来的：头先离手指这么远，很快追上去。 */
    private var grip = 0f
    private var gripVelocity = 0f

    /** 头和尾差多少格，往右走时为正。 */
    val lag: Float get() = head - tail

    val resting: Boolean
        get() = !held && abs(head - target) < STILL && abs(velocity) < STILL_SPEED && abs(lag) < STILL && abs(tailVelocity) < STILL_SPEED

    /** 不用再算下一帧：停稳了，或者手指按着不动、尾巴也跟上了。 */
    val idle: Boolean
        get() = resting || (held && abs(grip) < STILL && abs(gripVelocity) < STILL_SPEED && abs(lag) < STILL && abs(tailVelocity) < STILL_SPEED)

    /** 直接放到 [position]，不动。 */
    fun place(position: Float) {
        head = position
        tail = position
        target = position
        velocity = 0f
        tailVelocity = 0f
        grip = 0f
        gripVelocity = 0f
        held = false
    }

    /** 开始拖，手指对着 [position]。 */
    fun hold(position: Float) {
        held = true
        grip = head - position
        gripVelocity = velocity
        target = position
    }

    fun dragTo(position: Float) {
        target = position
        head = position + grip
    }

    /** 换个目标，速度接着现在的。 */
    fun flyTo(index: Float) {
        held = false
        target = index
    }

    /** 松手，带着每秒 [speed] 格的速度飞向 [index]。 */
    fun release(index: Float, speed: Float) {
        held = false
        target = index
        velocity = speed.coerceIn(-MAX_SPEED, MAX_SPEED)
    }

    /** 过了 [seconds]。分成小步算，掉帧时也稳。 */
    fun step(seconds: Float) {
        var left = seconds.coerceIn(0f, MAX_FRAME_SECONDS)
        while (left > 1e-6f) {
            val dt = minOf(left, STEP_SECONDS)
            left -= dt
            if (held) {
                gripVelocity += (-GRIP_STIFFNESS * grip - 2f * sqrt(GRIP_STIFFNESS) * gripVelocity) * dt
                grip += gripVelocity * dt
                head = target + grip
            } else {
                val k = ToolboxSprings.PillStiffness
                velocity += (k * (target - head) - 2f * ToolboxSprings.PillDamping * sqrt(k) * velocity) * dt
                head += velocity * dt
            }
            tailVelocity += (TAIL_STIFFNESS * (head - tail) - 2f * sqrt(TAIL_STIFFNESS) * tailVelocity) * dt
            tail += tailVelocity * dt
        }
        if (resting) place(target)
    }

    companion object {
        /** 尾巴追头的弹簧：越软拖得越长。不回弹。 */
        private const val TAIL_STIFFNESS = 1100f
        private const val GRIP_STIFFNESS = 1400f
        private const val STEP_SECONDS = 0.004f
        private const val MAX_FRAME_SECONDS = 0.024f
        private const val STILL = 0.001f
        private const val STILL_SPEED = 0.02f

        /** 每秒最多飞几格：再快也看不清，还会在头上弹好几下。 */
        private const val MAX_SPEED = 12f

        /** 拖过头时每多拉一格选中块走多少：越拉越紧。 */
        fun rubber(over: Float): Float = sign(over) * MAX_OVERPULL * (1f - exp(-abs(over) * 0.55f / MAX_OVERPULL))

        /** 最多拖长多少格。 */
        private const val MAX_STRETCH = 0.16f
        private const val MAX_OVERPULL = 0.3f
        private const val MAX_SQUASH = 0.16f

        /** 头尾差 [lag] 格时画长多少格：小的时候照实，大了渐渐到顶。 */
        fun stretch(lag: Float): Float = MAX_STRETCH * (1f - exp(-abs(lag) * 0.6f / MAX_STRETCH))

        /** 头超出首尾 [over] 格时压扁多少（占自己宽度的比例）。 */
        fun squash(over: Float): Float = MAX_SQUASH * (1f - exp(-abs(over) / MAX_SQUASH))
    }
}
