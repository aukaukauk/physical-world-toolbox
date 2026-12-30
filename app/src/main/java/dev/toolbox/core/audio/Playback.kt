package dev.toolbox.core.audio

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * 一个输出只允许一次播放占有设备和生成器。只在打开时等，整个渲染循环不再申请。
 * 驱动卡住时，后来的播放应报告打开失败，不能等满一秒就与旧线程同时驱动同一个生成器。
 */
internal class PlaybackGate {
    private val slot = Semaphore(1, true)

    fun play(timeoutMillis: Long, block: () -> Unit): Boolean {
        val acquired = try {
            slot.tryAcquire(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!acquired) return false
        try {
            block()
        } finally {
            slot.release()
        }
        return true
    }
}

/**
 * AudioTrack 的阻塞写也可能只接受前缀。参数和返回值都按 Float 个数计，双声道要按整帧推进。
 * 只补写未接受的部分。没有进展或驱动报错时向上报告，不能空转或让时钟假装已播放。
 */
internal inline fun writePcm(size: Int, channels: Int, write: (Int, Int) -> Int): Int {
    var offset = 0
    while (offset < size) {
        val count = write(offset, size - offset)
        if (count <= 0) return count
        if (count > size - offset || count % channels != 0) return 0
        offset += count
    }
    return offset
}
