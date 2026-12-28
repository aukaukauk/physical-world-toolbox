package dev.toolbox.ui.components

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import dev.toolbox.core.source.DisplayFrameClock
import dev.toolbox.core.source.FrameClock
import dev.toolbox.core.source.MIN_FRAME_INTERVAL_NANOS
import dev.toolbox.core.source.NO_FRAME
import kotlinx.coroutines.flow.first
import kotlin.math.exp

/** 跟得多紧：每过这么久，离目标的距离剩三分之一多一点。和列表里的小仪表（`GaugeGlide`）一样。 */
private const val GLIDE_SECONDS = 0.09f

/**
 * 让图形平滑地跟着一直在变的目标走，每一拍靠近一截；走到了就歇着，等下一个目标。
 *
 * 给一秒来几十个目标的图形用（每个音频帧一组频谱柱）。每来一个就重开一段动画的话，新动画的第一帧总是停在起点：
 * 60 Hz 的屏幕上六帧里有五帧不动，柱子一秒只挪十下，屏幕越慢跟得越慢；还要反复取消、新建协程。
 * 这里每一拍都在动，跟得多紧和屏幕的刷新率无关。
 *
 * 和曲线在同一个拍子上刷新（一秒最多 60 次，见 [DisplayFrameClock]），页面上别的读数会跟过来，一起画进同一帧。
 *
 * @param target 现在的目标。
 * @param instant 减少动态效果：一步到位。
 * @param step 往目标靠近几成（0 到 1），返回走完这一步是不是还没到。给 0 只问要不要动。
 */
internal suspend fun <T> glide(
    target: () -> T,
    instant: Boolean,
    frames: FrameClock = DisplayFrameClock,
    step: (target: T, share: Float) -> Boolean,
) {
    while (true) {
        var aimed = Snapshot.withoutReadObservation(target)
        var share = if (instant) 1f else 0f
        var since = System.nanoTime()
        var lastFrame = NO_FRAME
        while (step(aimed, share)) {
            lastFrame = frames.awaitPacedFrame(lastFrame, MIN_FRAME_INTERVAL_NANOS)
            share = if (instant) 1f else glideShare(lastFrame - since)
            since = lastFrame
            aimed = Snapshot.withoutReadObservation(target)
        }
        val reached = aimed
        snapshotFlow(target).first { it != reached }
    }
}

/** 过了 [nanos] 该走完剩下的几成。 */
internal fun glideShare(nanos: Long): Float = 1f - exp(-nanos.coerceAtLeast(0L) / 1e9f / GLIDE_SECONDS)
