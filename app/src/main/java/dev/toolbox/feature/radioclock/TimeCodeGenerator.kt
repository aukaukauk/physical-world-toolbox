package dev.toolbox.feature.radioclock

import dev.toolbox.core.audio.AudioGenerator
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 授时信号：一个满幅的音（正弦或方波，峰值 1），按 [schedule] 的掩码每 100 ms 一格开或关。
 *
 * - [anchorMillis] 是第 0 帧从扬声器出来的那一刻的 UTC 毫秒；为 NaN 时只出静音（声音时钟还没对上）。
 *   第 n 帧的时刻是 `anchor + n · 1000 / sampleRate`，由它查出这一秒的掩码和这一格该开还是关。
 * - 开关的边沿是 [EDGE_SECONDS] 的线性斜坡：整数格计数，到顶、到底正好落在 1 和 0 上。
 * - 载波相位单独累加，改 [anchorMillis]、换 [schedule] 都不会让它跳。
 * - [schedule] 和 [anchorMillis] 可以从任何线程改，[render] 开头各读一次。换时间时先换表、再写锚点：
 *   中间最多一个缓冲查到表外而静音。
 *
 * 一次播放用一个新的生成器，不跨播放复用（帧号每次从 0 起）。
 */
class TimeCodeGenerator(
    private val sampleRate: Int,
    audioHz: Double,
    private val square: Boolean,
    schedule: TimeCodeSchedule,
) : AudioGenerator {

    @Volatile
    var anchorMillis: Double = Double.NaN

    @Volatile
    var schedule: TimeCodeSchedule = schedule

    private val step = audioHz / sampleRate
    private val edgeFrames = (sampleRate * EDGE_SECONDS).roundToInt().coerceAtLeast(1)
    private var phase = 0.0
    private var level = 0

    override fun render(out: FloatArray, frames: Int, startFrame: Long) {
        val anchor = anchorMillis
        val table = schedule
        for (i in 0 until frames) {
            val target = if (anchor.isNaN()) {
                0
            } else {
                // 先乘后除：格子边界在整帧上时（锚点取整百毫秒）算出来正好是整数，不会落到前一格
                val t = anchor + (startFrame + i) * 1000.0 / sampleRate
                val sec = floor(t / 1000.0).toLong()
                val slot = ((t - sec * 1000.0) / 100.0).toInt().coerceIn(0, 9)
                if (table.maskAt(sec) shr slot and 1 == 1) 0 else edgeFrames
            }
            level = when {
                level < target -> level + 1
                level > target -> level - 1
                else -> level
            }
            val carrier = if (square) {
                if (phase < 0.5) 1f else -1f
            } else {
                sin(2 * PI * phase).toFloat()
            }
            out[i] = if (level == 0) 0f else carrier * level / edgeFrames
            phase += step
            if (phase >= 1.0) phase -= 1.0
        }
    }

    companion object {
        /** 开关的边沿多长。 */
        const val EDGE_SECONDS = 0.002
    }
}
