package dev.toolbox.ui

import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.ui.components.TimeSeriesBuffer

/*
 * 数据源历史（core/source/RollingHistory）和图表组件（ui/components/TimeSeriesChart）之间的接点。
 * 组件本身只认 TimeSeriesBuffer，不依赖 core；和 CategoryStyle.kt 一样，两边只在 ui 根包这里相遇。
 */

/**
 * 用快照里任意几个分量整段替换缓冲，只触发一次重画：第 k 条线是第 `axes[k]` 个分量，快照里没有这个分量、
 * 或者线比 [axes] 多时是 NaN；缓冲的线数不够时多出来的丢掉。时间从纳秒换成毫秒。
 *
 * ```
 * buffer.setFrom(snapshot, axes = listOf(0, 1, 2, 3))   // 四元数 x、y、z、w
 * buffer.setFrom(snapshot, axes = listOf(channel))      // 厂商数组的某一个通道
 * ```
 */
fun TimeSeriesBuffer.setFrom(snapshot: HistorySnapshot, axes: List<Int>) = replaceAll(
    count = snapshot.size,
    time = { snapshot.timeAt(it) / 1_000_000 },
    value = { line, i ->
        val axis = axes.getOrElse(line) { -1 }
        if (axis in 0 until snapshot.axes) snapshot.valueAt(i, axis) else Float.NaN
    },
)
