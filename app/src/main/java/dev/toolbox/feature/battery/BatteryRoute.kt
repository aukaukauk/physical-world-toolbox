package dev.toolbox.feature.battery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 充电与电池的入口。签名固定，导航图直接调用。 */
@Composable
fun BatteryRoute(nav: AppNavigator) {
    val vm = recordingViewModel { BatteryToolViewModel(it.sources.battery, records = { it.records }, appScope = it.appScope) }
    val state = vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val toolName = stringResource(R.string.tool_battery)
    val chart = remember { TimeSeriesBuffer(capacity = TRAIL_CAPACITY, lineCount = 1) }
    // 曲线只在有读数时更新（读数流由 state 订阅），这里收集不会额外打开数据源。退到后台接着录时不用管曲线，回来先补上最新的一份
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(vm, chart, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.trail.collect { chart.setFrom(it) } }
    }
    BatteryScreen(
        state = state,
        chart = chart,
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.BATTERY) },
        onResetStats = vm::resetStats,
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

private val POWER_LINE = intArrayOf(0)

/** 同一段采样按序号对齐。即使跳过了几份快照，也只补上尚未画出的尾段。 */
internal fun TimeSeriesBuffer.setFrom(snapshot: PowerTrailSnapshot) {
    if (snapshot.size == 0) {
        clear()
        return
    }
    replaceWindow(
        owner = snapshot.owner,
        firstSample = snapshot.first,
        count = snapshot.size,
        columns = POWER_LINE,
        time = { snapshot.timeAt(it) },
        value = { _, i -> snapshot.wattsAt(i) },
    )
}
