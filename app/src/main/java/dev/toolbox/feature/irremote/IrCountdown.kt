package dev.toolbox.feature.irremote

import kotlinx.coroutines.delay
import java.util.Locale

// 红外的几个工具共用：「挂着等时间」的倒计时和时钟写法。

/**
 * 等到 [deadlineMillis]。先立即报一次剩余毫秒，之后每到整秒报一次，到点报 0 后返回。
 * 「整秒」按离截止时刻还剩多少算（剩 2500 → 2000 → 1000 → 0），界面上的秒数向上取整后每次正好减一。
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

/** 界面上显示的剩余秒数：向上取整，还剩 0.2 秒时显示 1，到点才是 0。 */
fun countdownSeconds(remainingMillis: Long): Long = (remainingMillis.coerceAtLeast(0L) + 999) / 1000

/** 「0:05」「2:25」「1:02:05」：分钟不补零；有小时时分钟补两位；秒总是两位。 */
fun formatClock(totalSeconds: Long): String {
    val s = totalSeconds.coerceAtLeast(0L)
    val hours = s / 3600
    val minutes = s % 3600 / 60
    val seconds = s % 60
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}
