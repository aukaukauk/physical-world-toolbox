package dev.toolbox.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.ui.components.TimeSeriesBuffer
import kotlinx.coroutines.flow.Flow

/*
 * 数据源历史（core/source/RollingHistory）和图表组件（ui/components/TimeSeriesChart、Sparkline）之间的接点。
 * 组件本身只认 TimeSeriesBuffer，不依赖 core；和 CategoryStyle.kt 一样，两边只在 ui 根包这里相遇。
 */

/**
 * 用一份快照整段替换缓冲内容，只触发一次重画。线的顺序：前 min(axes, 3) 条是各分量，[withMagnitude] 时
 * 下一条是合成值（[HistorySnapshot.magnitudeAt]），正好对上 `ChartLines.threeAxisWithMagnitude`。
 * 缓冲的线数不够时多出来的丢掉。时间从纳秒换成毫秒。
 */
fun TimeSeriesBuffer.setFrom(snapshot: HistorySnapshot, withMagnitude: Boolean = snapshot.axes >= 3) {
    val axisLines = minOf(snapshot.axes, 3)
    replaceAll(
        count = snapshot.size,
        time = { snapshot.timeAt(it) / 1_000_000 },
        value = { line, i ->
            when {
                line < axisLines -> snapshot.valueAt(i, line)
                withMagnitude && line == axisLines -> snapshot.magnitudeAt(i)
                else -> Float.NaN
            }
        },
    )
}

/**
 * 页面的标准写法：把 ViewModel 的快照流接到图表上，快照来了只重画图表，不重组页面。
 *
 * ```
 * val chart = rememberHistoryBuffer(viewModel.history)
 * TimeSeriesChart(chart, ChartLines.threeAxisWithMagnitude, …)
 * DataSourceRow(…, sparkline = { Sparkline(chart, line = 3) })
 * ```
 *
 * @param capacity 缓冲最多存多少个点。快照约 30 Hz 发一次但里面是原始采样，10 秒窗口按 200 Hz 算要 2000 个；
 *   图表按像素抽稀，存多了不影响画的速度。迷你曲线只看最后 16 个点。
 */
@Composable
fun rememberHistoryBuffer(
    history: Flow<HistorySnapshot>,
    lineCount: Int = 4,
    withMagnitude: Boolean = true,
    capacity: Int = 4096,
): TimeSeriesBuffer {
    val buffer = remember(lineCount, capacity) { TimeSeriesBuffer(capacity, lineCount) }
    LaunchedEffect(history, buffer, withMagnitude) {
        history.collect { buffer.setFrom(it, withMagnitude) }
    }
    return buffer
}
