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
        var first = 0
        while (first < frames) {
            val end: Int
            val target: Int
            if (anchor.isNaN()) {
                end = frames
                target = 0
            } else {
                val t = time(anchor, startFrame + first)
                val sec = floor(t / 1000.0).toLong()
                val slot = ((t - sec * 1000.0) / 100.0).toInt().coerceIn(0, 9)
                target = if (table.maskAt(sec) shr slot and 1 == 1) 0 else edgeFrames
                // 通常一个缓冲在同一格里。跨界才按原来的逐帧时钟找第一个属于下一格的采样。
                end = nextSlot(anchor, startFrame, first, frames, sec * 1000.0 + (slot + 1) * 100.0)
            }
            var p = phase
            var i = first
            while (i < end && level != target) {
                if (level < target) level++ else level--
                val carrier = if (!square) sin(2 * PI * p).toFloat() else if (p < 0.5) 1f else -1f
                out[i++] = if (level == 0) 0f else carrier * level / edgeFrames
                p += step
                if (p >= 1.0) p -= 1.0
            }
            // 斜坡之外电平不变。静音也逐帧推进相位，避免开声时产生相位误差。
            if (level == 0) {
                out.fill(0f, i, end)
                while (i++ < end) {
                    p += step
                    if (p >= 1.0) p -= 1.0
                }
            } else if (square) {
                while (i < end) {
                    out[i++] = if (p < 0.5) 1f else -1f
                    p += step
                    if (p >= 1.0) p -= 1.0
                }
            } else {
                while (i < end) {
                    out[i++] = sin(2 * PI * p).toFloat() * level / edgeFrames
                    p += step
                    if (p >= 1.0) p -= 1.0
                }
            }
            phase = p
            first = end
        }
    }

    // 保持乘除顺序，避免格子边界正好落在某一帧时出现偏移。
    private fun time(anchor: Double, frame: Long): Double = anchor + frame * 1000.0 / sampleRate

    private fun nextSlot(anchor: Double, frame: Long, first: Int, frames: Int, limit: Double): Int {
        if (time(anchor, frame + frames - 1) < limit) return frames
        var low = first + 1
        var high = frames - 1
        while (low < high) {
            val mid = (low + high) ushr 1
            if (time(anchor, frame + mid) < limit) low = mid + 1 else high = mid
        }
        return low
    }

    companion object {
        /** 开关的边沿多长。 */
        const val EDGE_SECONDS = 0.002
    }
}
