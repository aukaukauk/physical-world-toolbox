package dev.toolbox.core.source

import dev.toolbox.core.measure.Trajectory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * 把 dp 换成像素用的密度，给 [visibleMotion] 估「差多少像素」。取现在手机里偏高的一档：
 * 密度低的手机上实际差得更少，只会多画，不会漏画。
 */
const val MOTION_PX_PER_DP = 3.5f

/** 离上次画出来的位置差到这么多像素才值得再画一次。边缘的深浅变两成，肉眼看不出。 */
internal const val VISIBLE_STEP_PIXELS = 0.2f

/** 一拍（1/60 秒）里挪了这么多像素以上，算是在动，图形按显示帧补齐中间的位置。 */
internal const val MOVING_PIXELS = 0.5f

/**
 * 只把看得出来的动静往下发，给指针、表盘、地平线这类图形用。
 *
 * 手机放着不动时，平滑后的读数仍在几分之一个像素里晃。照着每一份都重画，画面看不出变化，屏幕却一秒要画 60 次。
 *
 * - 这一拍挪了 [MOVING_PIXELS] 以上：在动，把轨迹原样发下去，界面在每个显示帧上求值，和以前一样；
 * - 挪得没这么多，但离上次发下去的位置已经有 [VISIBLE_STEP_PIXELS]：发一份停在这里的，界面画一次就歇着；
 * - 都没有：不发。画出来的位置和真正的位置永远差不到 [VISIBLE_STEP_PIXELS]。
 *
 * 文字不要接在它后面：文字自己比内容，没变就不刷新；接在后面，图形没动时最后一位会少跳。
 *
 * @param pixels 两个值画出来差多少像素，按图上动得最多的那一处算（表盘的边缘），宁可估大。一边有值一边没有时给无穷大。
 */
fun <T> Flow<SmoothedFrame<Trajectory<T>>>.visibleMotion(pixels: (T, T) -> Float): Flow<Trajectory<T>> {
    val upstream = this
    return flow {
        // 每个收集者一份状态。previous 是上一拍的位置，shown 是发下去以后画在屏幕上的位置
        var started = false
        var moving = false
        var previous: T? = null
        var shown: T? = null
        upstream.collect { frame ->
            val now = frame.state.at(frame.nanos)
            @Suppress("UNCHECKED_CAST")
            val step = if (started) pixels(previous as T, now) else Float.POSITIVE_INFINITY
            previous = now
            if (started && step >= MOVING_PIXELS) {
                moving = true
                shown = now
                emit(frame.state)
                return@collect
            }
            // 刚慢下来：手里那份轨迹还会自己往最后一条读数走，换成停在这里的
            @Suppress("UNCHECKED_CAST")
            if (!started || moving || pixels(shown as T, now) >= VISIBLE_STEP_PIXELS) {
                started = true
                moving = false
                shown = now
                emit(Trajectory.constant(now))
            }
        }
    }
}
