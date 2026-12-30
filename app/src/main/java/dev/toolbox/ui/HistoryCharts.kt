package dev.toolbox.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.core.source.HISTORY_CAPACITY
import dev.toolbox.core.source.HistorySnapshot
import dev.toolbox.ui.components.TimeSeriesBuffer
import kotlinx.coroutines.flow.Flow

/*
 * 数据源历史（core/source/RollingHistory）和图表组件（ui/components/TimeSeriesChart、Sparkline）之间的接点。
 * 组件本身只认 TimeSeriesBuffer，不依赖 core；和 CategoryStyle.kt 一样，两边只在 ui 根包这里相遇。
 */

/** 缓冲默认存多少个点：和滚动历史的容量一样（10 秒最多约 2000 个点，按 60 Hz 采样时约 600 个，不随采样率涨）。 */
private const val DEFAULT_CAPACITY = HISTORY_CAPACITY

/** [lineSources] 里表示「这条线画合成值」。 */
private const val MAGNITUDE = -1

/** [lineSources] 里表示「这条线没有数据」。 */
private const val NONE = -2

/**
 * 用一份快照整段替换缓冲内容，只触发一次重画。时间从纳秒换成毫秒。
 *
 * - 不带合成值（[withMagnitude] = false）：第 k 条线是第 k 个分量，快照有几个分量就填几条，
 *   缓冲的线数不够时多出来的分量丢掉，快照分量不够时其余的线是 NaN。
 * - 带合成值：前 min(分量数, 3) 条是各分量，下一条是合成值（[HistorySnapshot.magnitudeAt]，前三个分量，
 *   在原始读数上算好的），正好对上 `ChartLines.threeAxisWithMagnitude`。
 *
 * 要任意挑几个分量（四元数的 w、厂商数组的第 i 个）时用带 `axes` 的重载。
 */
fun TimeSeriesBuffer.setFrom(snapshot: HistorySnapshot, withMagnitude: Boolean = snapshot.axes >= 3) {
    val axisLines = if (withMagnitude) minOf(snapshot.axes, 3) else snapshot.axes
    fill(snapshot) { line ->
        when {
            line < axisLines -> line
            withMagnitude && line == axisLines -> MAGNITUDE
            else -> NONE
        }
    }
}

/**
 * 用快照里任意几个分量整段替换缓冲：第 k 条线是第 `axes[k]` 个分量（快照里没有这个分量时是 NaN）；
 * [withMagnitude] 时紧接着一条合成值。缓冲的线数不够时多出来的丢掉。
 *
 * ```
 * buffer.setFrom(snapshot, axes = listOf(0, 1, 2, 3))   // 四元数 x、y、z、w
 * buffer.setFrom(snapshot, axes = listOf(channel))      // 厂商数组的某一个通道
 * ```
 */
fun TimeSeriesBuffer.setFrom(snapshot: HistorySnapshot, axes: List<Int>, withMagnitude: Boolean = false) {
    fill(snapshot) { line ->
        when {
            line < axes.size -> axes[line].takeIf { it in 0 until snapshot.axes } ?: NONE
            withMagnitude && line == axes.size -> MAGNITUDE
            else -> NONE
        }
    }
}

/** [source] 给出第几条线取哪个分量（或 [MAGNITUDE]、[NONE]）；每条线只算一次。 */
private fun TimeSeriesBuffer.fill(snapshot: HistorySnapshot, source: (line: Int) -> Int) {
    val sources = IntArray(lineCount) { source(it) }
    val owner = snapshot.stream
    if (owner == null) {
        replaceAll(
            count = snapshot.size,
            time = { snapshot.timeAt(it) / 1_000_000 },
            value = { line, i -> snapshot.chartValue(i, sources[line]) },
        )
    } else {
        replaceWindow(
            owner = owner,
            firstSample = snapshot.firstSample,
            count = snapshot.size,
            columns = sources,
            time = { snapshot.timeAt(it) / 1_000_000 },
            value = { line, i -> snapshot.chartValue(i, sources[line]) },
        )
    }
}

private fun HistorySnapshot.chartValue(index: Int, source: Int): Float = when (source) {
    MAGNITUDE -> magnitudeAt(index)
    NONE -> Float.NaN
    else -> valueAt(index, source)
}

/**
 * 页面的标准写法：把 ViewModel 的快照流接到图表上，快照来了只重画图表，不重组页面。
 *
 * 跟着生命周期走：页面至少到 [minActiveState]（默认 STARTED，即可见）时才收集，退到后台就停；
 * 快照流是 ViewModel 的 `stateInScreen(…)` 时，没人收集一秒后数据源随之注销。回到前台重新收集，
 * StateFlow 会先给最新的一份，曲线马上补上。页面不用再自己套 `flowWithLifecycle`。
 *
 * ```
 * val chart = rememberHistoryBuffer(viewModel.history)
 * TimeSeriesChart(chart, ChartLines.threeAxisWithMagnitude, …)
 * DataSourceRow(…, sparkline = { Sparkline(chart, line = 3) })
 * ```
 *
 * @param lineCount 缓冲有几条线，线序见 [setFrom]。单分量的数据源传 `lineCount = 1, withMagnitude = false`。
 * @param capacity 缓冲最多存多少个点。快照每帧最多一份，里面是按格抽稀过的历史（每 10 ms 最多两个点），
 *   10 秒最多约 2000 个（按 60 Hz 采样时约 600 个），和采样率无关；默认和滚动历史的容量一样。迷你曲线只看最后 16 个点。
 */
@Composable
fun rememberHistoryBuffer(
    history: Flow<HistorySnapshot>,
    lineCount: Int = 4,
    withMagnitude: Boolean = true,
    capacity: Int = DEFAULT_CAPACITY,
    minActiveState: Lifecycle.State = Lifecycle.State.STARTED,
): TimeSeriesBuffer {
    val buffer = remember(lineCount, capacity) { TimeSeriesBuffer(capacity, lineCount) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(history, buffer, withMagnitude, lifecycle, minActiveState) {
        lifecycle.repeatOnLifecycle(minActiveState) {
            history.collect { buffer.setFrom(it, withMagnitude) }
        }
    }
    return buffer
}

/**
 * 按分量挑线的 [rememberHistoryBuffer]：第 k 条线是第 `axes[k]` 个分量，[withMagnitude] 时最后多一条合成值。
 * [axes] 变了（例如点格子换了通道）立即用最新的快照重画。生命周期规则同上。
 *
 * ```
 * val chart = rememberHistoryBuffer(viewModel.history, axes = listOf(selectedChannel))
 * ```
 */
@Composable
fun rememberHistoryBuffer(
    history: Flow<HistorySnapshot>,
    axes: List<Int>,
    withMagnitude: Boolean = false,
    capacity: Int = DEFAULT_CAPACITY,
    minActiveState: Lifecycle.State = Lifecycle.State.STARTED,
): TimeSeriesBuffer {
    val lineCount = (axes.size + if (withMagnitude) 1 else 0).coerceAtLeast(1)
    val buffer = remember(lineCount, capacity) { TimeSeriesBuffer(capacity, lineCount) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(history, buffer, axes, withMagnitude, lifecycle, minActiveState) {
        lifecycle.repeatOnLifecycle(minActiveState) {
            history.collect { buffer.setFrom(it, axes, withMagnitude) }
        }
    }
    return buffer
}
