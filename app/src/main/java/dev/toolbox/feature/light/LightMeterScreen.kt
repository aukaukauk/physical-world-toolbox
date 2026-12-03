package dev.toolbox.feature.light

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.stub.RawSensorBlock
import dev.toolbox.feature.stub.RawSensorUi
import dev.toolbox.feature.stub.StubScaffold
import dev.toolbox.feature.stub.toRawUi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map

// 占位实现：显示光线传感器的原始读数。正式实现替换本文件（可拆成多个文件），入口签名不变。

data class LightMeterUiState(val raw: RawSensorUi? = null)

class LightMeterViewModel(sources: DataSources) : ViewModel() {
    val state: StateFlow<LightMeterUiState> =
        (sources.sensor(DataSourceId.LIGHT)?.readings ?: emptyFlow())
            .map { LightMeterUiState(it.toRawUi(DataSourceId.LIGHT)) }
            .stateInScreen(viewModelScope, LightMeterUiState())
}

/** 测光表入口。签名固定，导航图直接调用。 */
@Composable
fun LightMeterRoute(nav: AppNavigator) {
    val vm = appViewModel { LightMeterViewModel(it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    LightMeterScreen(state, onBack = nav::back, onRawData = { nav.openDataSource(DataSourceId.LIGHT) })
}

@Composable
fun LightMeterScreen(state: LightMeterUiState, onBack: () -> Unit, onRawData: () -> Unit) {
    StubScaffold(title = stringResource(R.string.tool_light_meter), onBack = onBack) {
        RawSensorBlock(state.raw, DataSourceId.LIGHT)
        Button(onClick = onRawData) { Text(stringResource(R.string.action_raw_data)) }
    }
}

@Preview(showBackground = true)
@Composable
private fun LightMeterPreview() {
    LightMeterScreen(
        LightMeterUiState(RawSensorUi(DataSourceId.LIGHT, listOf(318f), SensorAccuracy.HIGH, null)),
        onBack = {},
        onRawData = {},
    )
}
