package dev.toolbox.feature.battery

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 充电与电池的入口。签名固定，导航图直接调用。 */
@Composable
fun BatteryRoute(nav: AppNavigator) {
    val vm = appViewModel { BatteryToolViewModel(it.sources.battery) }
    val state by vm.state.collectAsStateWhenSettled()
    val chart = remember { TimeSeriesBuffer(capacity = TRAIL_CAPACITY, lineCount = 1) }
    // 曲线只在有读数时更新（读数流由 state 订阅），这里收集不会额外打开数据源
    LaunchedEffect(vm, chart) { vm.trail.collect { chart.setFrom(it) } }
    BatteryScreen(
        state = state,
        chart = chart,
        onBack = nav::back,
        onRecord = vm::onRecord,
        onRawData = { nav.openDataSource(DataSourceId.BATTERY) },
        onResetStats = vm::resetStats,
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
