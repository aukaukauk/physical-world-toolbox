package dev.toolbox.feature.irremote

import kotlinx.coroutines.delay

// 红外快门「挂着等时间」的倒计时。

/**
 * 等到 [deadlineMillis]。先立即报一次剩余毫秒，之后每到整秒报一次，到点报 0 后返回。
 * 「整秒」按离截止时刻还剩多少算（剩 2500 → 2000 → 1000 → 0），每次正好少一秒。
 * 时间由调用方给（真实时钟用 `SystemClock::elapsedRealtime`），测试里用虚拟时间。
 */
suspend fun tickUntil(deadlineMillis: Long, nowMillis: () -> Long, onTick: (remainingMillis: Long) -> Unit) {
    while (true) {
        val remaining = deadlineMillis - nowMillis()
        if (remaining <= 0) {
            onTick(0)
            return
        }
        onTick(remaining)
        val slice = remaining % 1000
        delay(if (slice == 0L) 1000L else slice)
    }
}
