package dev.toolbox.feature.pairrange

import dev.toolbox.core.audio.AudioGenerator

/**
 * 在指定的帧号上发一声 [chirp]，其余时间出静音。
 *
 * 计算线程用 [schedule] 排定下一声从哪一帧开始；音频线程在 [render] 开头读一次请求，第一次见到时
 * 如果那一帧还没渲染就接受，已经渲染过了就丢掉并记一次 [late]——绝不发半截。丢掉的帧号记在 [dropped]，
 * 计算线程据此知道排出去的那一声没放出来。
 * 协议排出的帧号严格递增、两声至少隔几百毫秒，所以比数值就知道是不是新请求，新请求直接顶掉上一声。
 * [renderedUpTo] 告诉计算线程音频线程已经写到哪一帧，排帧号时要留出余量。
 */
class ReplyGenerator(private val chirp: FloatArray) : AudioGenerator {

    @Volatile
    private var requested = -1L

    /** 只在音频线程上读写：上一次见到的请求、正在放的那一声的起始帧。 */
    private var seen = -1L
    private var active = -1L

    /** 来不及放、被丢掉的请求数（只有音频线程写）。 */
    @Volatile
    var late: Int = 0
        private set

    /** 最近一次被丢掉的请求的帧号；还没丢过为 -1（只有音频线程写）。 */
    @Volatile
    var dropped: Long = -1L
        private set

    /** 已经渲染到第几帧（不含）。 */
    @Volatile
    var renderedUpTo: Long = 0L
        private set

    /** 让下一声从第 [frame] 帧开始。 */
    fun schedule(frame: Long) {
        requested = frame
    }

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        out.fill(0f, 0, frames)
        val r = requested
        if (r != seen) {
            seen = r
            if (r >= startFrame) {
                active = r
            } else {
                dropped = r
                late++
            }
        }
        val begin = active
        val end = startFrame + frames
        if (begin >= 0 && begin < end && begin + chirp.size > startFrame) {
            val from = maxOf(startFrame, begin)
            val to = minOf(end, begin + chirp.size)
            for (f in from until to) out[(f - startFrame).toInt()] = chirp[(f - begin).toInt()]
        }
        renderedUpTo = end
    }
}
