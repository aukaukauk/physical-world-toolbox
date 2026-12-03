package dev.toolbox.feature.level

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

// 占位实现：显示重力传感器（没有时退回加速度计）的原始读数。正式实现替换本文件，入口签名不变。

data class LevelUiState(val source: DataSourceId, val raw: RawSensorUi? = null)

class LevelViewModel(sources: DataSources) : ViewModel() {
    private val sourceId =
        if (sources.sensor(DataSourceId.GRAVITY) != null) DataSourceId.GRAVITY else DataSourceId.ACCELEROMETER

    val state: StateFlow<LevelUiState> =
        (sources.sensor(sourceId)?.readings ?: emptyFlow())
            .map { LevelUiState(sourceId, it.toRawUi(sourceId)) }
            .stateInScreen(viewModelScope, LevelUiState(sourceId))
}

/** 水平仪入口。签名固定，导航图直接调用。 */
@Composable
fun LevelRoute(nav: AppNavigator) {
    val vm = appViewModel { LevelViewModel(it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    LevelScreen(state, onBack = nav::back, onRawData = { nav.openDataSource(state.source) })
}

@Composable
fun LevelScreen(state: LevelUiState, onBack: () -> Unit, onRawData: () -> Unit) {
    StubScaffold(title = stringResource(R.string.tool_level), onBack = onBack) {
        RawSensorBlock(state.raw, state.source)
        Button(onClick = onRawData) { Text(stringResource(R.string.action_raw_data)) }
    }
}

@Preview(showBackground = true)
@Composable
private fun LevelPreview() {
    LevelScreen(
        LevelUiState(
            DataSourceId.GRAVITY,
            RawSensorUi(DataSourceId.GRAVITY, listOf(0.1f, 0.2f, 9.8f), SensorAccuracy.HIGH, 50f),
        ),
        onBack = {},
        onRawData = {},
    )
}
