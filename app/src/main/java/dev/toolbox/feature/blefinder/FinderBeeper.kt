package dev.toolbox.feature.blefinder

import dev.toolbox.core.audio.AudioGenerator
import dev.toolbox.feature.metronome.MetronomeMath
import java.util.concurrent.atomic.AtomicInteger

/**
 * 寻物的提示声：平时是静音，每 [trigger] 一次就从下一段缓冲的开头放一声「嗒」（和节拍器同一种短促的点击）。
 *
 * 什么时候响由 ViewModel 里的循环决定，这里只管放。这和 [AudioGenerator] 「节拍按采样位置排」的约定不同，
 * 是故意的：间隔每秒才变一次，十几毫秒的抖动听不出来；换来的是声音和振动由同一个循环触发、天然同步。
 * 一声还没放完又触发时从头再放。单声道。
 */
class FinderBeeper(sampleRate: Int) : AudioGenerator {

    private val click: FloatArray = MetronomeMath.click(CLICK_HZ, CLICK_AMPLITUDE, sampleRate)

    /** 别的线程置 1，音频线程在下一段开头取走。 */
    private val pending = AtomicInteger(0)

    /** 正在放的这一声放到了第几帧；没在放为 −1。只在音频线程上读写（换线程时由线程启动保证可见）。 */
    @Volatile
    private var position = -1

    /** 一声有多少帧。 */
    val clickFrames: Int get() = click.size

    /** 下一段缓冲开头放一声。任何线程都可以调。 */
    fun trigger() {
        pending.set(1)
    }

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        var p = if (pending.getAndSet(0) == 1) 0 else position
        // 还没播完的提示声只可能占开头的一段，其余整片填静音。
        val n = if (p < 0) 0 else minOf(frames, click.size - p)
        if (n > 0) {
            click.copyInto(out, 0, p, p + n)
            p += n
        }
        out.fill(0f, n, frames)
        position = if (p in click.indices) p else -1
    }

    private companion object {
        /** 比节拍器的强拍高一点，在环境声里好分辨。 */
        const val CLICK_HZ = 1320.0
        const val CLICK_AMPLITUDE = 0.8
    }
}
