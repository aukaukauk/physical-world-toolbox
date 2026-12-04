package dev.toolbox.feature.battery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 充电与电池的入口。签名固定，导航图直接调用。 */
@Composable
fun BatteryRoute(nav: AppNavigator) {
    val vm = appViewModel { BatteryToolViewModel(it.sources.battery, records = { it.records }, appScope = it.appScope) }
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、打开原始数据页、切到后台：停止并保存
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_battery)
    val chart = remember { TimeSeriesBuffer(capacity = TRAIL_CAPACITY, lineCount = 1) }
    // 曲线只在有读数时更新（读数流由 state 订阅），这里收集不会额外打开数据源
    LaunchedEffect(vm, chart) { vm.trail.collect { chart.setFrom(it) } }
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

/** 整段换成快照里的功率曲线；只重画图表。 */
internal fun TimeSeriesBuffer.setFrom(snapshot: PowerTrailSnapshot) {
    if (snapshot.size == 0) {
        clear()
        return
    }
    replaceAll(
        count = snapshot.size,
        time = { snapshot.timesMillis[it] },
        value = { _, i -> snapshot.watts[i] },
    )
}
