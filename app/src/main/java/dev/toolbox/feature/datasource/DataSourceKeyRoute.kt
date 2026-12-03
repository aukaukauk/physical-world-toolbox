package dev.toolbox.feature.datasource

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.stateInScreen
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.sample

/**
 * 数据源页入口（导航图调用这一个）。签名固定。
 *
 * 枚举里的数据源走 v0.0.1 的详情页 [DataSourceRoute]；系统传感器列表里的其余传感器
 * 暂时是一个只列原始数组的占位页（[RawSensorPlaceholder]），由做数据源页改版的人替换。
 */
@Composable
fun DataSourceRoute(key: SourceKey, nav: AppNavigator) {
    when (key) {
        is SourceKey.Builtin -> DataSourceRoute(source = key.id, nav = nav)
        is SourceKey.Sensor -> RawSensorPlaceholder(key, nav)
    }
}

/** 占位：名称、读不到时的原因、`values[i]` 原样列出。 */
@Composable
private fun RawSensorPlaceholder(key: SourceKey.Sensor, nav: AppNavigator) {
    val vm = appViewModel(key = key.encode()) { RawSensorViewModel(key, it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    ToolScaffold(
        title = key.name,
        onBack = nav::back,
        backContentDescription = stringResource(R.string.action_back),
    ) {
        val style = ToolboxTheme.typography.bodyStrong
        val color = ToolboxTheme.colors.ink
        Text(stringResource(R.string.datasource_raw_chip), style = style, color = ToolboxTheme.colors.inkSecondary)
        when {
            !state.present -> Text(stringResource(R.string.datasource_absent), style = style, color = color)
            state.status is SensorStatus.Unavailable ->
                Text(stringResource((state.status as SensorStatus.Unavailable).reason.label), style = style, color = color)
        }
        state.reading?.values?.forEachIndexed { i, v ->
            Text("values[$i]  $v", style = style, color = color)
        }
    }
}

private data class RawSensorUi(
    val present: Boolean,
    val status: SensorStatus = SensorStatus.Idle,
    val reading: SensorReading? = null,
)

@OptIn(FlowPreview::class)
private class RawSensorViewModel(key: SourceKey.Sensor, sources: DataSources) : ViewModel() {
    private val source = sources.sensor(key)

    val state: StateFlow<RawSensorUi> = if (source == null) {
        flowOf(RawSensorUi(present = false))
    } else {
        combine(
            source.readings
                .sample(DATASOURCE_REFRESH_MILLIS)
                .map<SensorReading, SensorReading?> { it }
                .onStart { emit(null) },
            source.status,
        ) { reading, status -> RawSensorUi(present = true, status = status, reading = reading) }
    }.stateInScreen(viewModelScope, RawSensorUi(present = source != null))
}
