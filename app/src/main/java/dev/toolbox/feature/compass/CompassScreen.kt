package dev.toolbox.feature.compass

import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.stub.RawSensorBlock
import dev.toolbox.feature.stub.RawSensorUi
import dev.toolbox.feature.stub.StubScaffold
import dev.toolbox.feature.stub.toRawUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// 占位实现：旋转向量和磁力计的原始读数；「真北」演示按需申请大致位置并拿一次位置。
// 正式实现替换本文件，入口签名不变。

data class CompassUiState(
    val rotation: RawSensorUi? = null,
    val magnetic: RawSensorUi? = null,
    /** 用户点过「真北」。 */
    val trueNorthRequested: Boolean = false,
    val locating: Boolean = false,
    val location: LocationFix? = null,
)

class CompassViewModel(private val sources: DataSources) : ViewModel() {
    private val local = MutableStateFlow(CompassUiState())

    private fun raw(id: DataSourceId) =
        (sources.sensor(id)?.readings ?: emptyFlow()).map<_, RawSensorUi?> { it.toRawUi(id) }.onStart { emit(null) }

    val state: StateFlow<CompassUiState> =
        combine(raw(DataSourceId.ROTATION_VECTOR), raw(DataSourceId.MAGNETIC_FIELD), local) { r, m, l ->
            l.copy(rotation = r, magnetic = m)
        }.stateInScreen(viewModelScope, CompassUiState())

    fun requestTrueNorth() = local.update { it.copy(trueNorthRequested = true) }

    /** 权限到位后调用：拿一次大致位置。 */
    fun onLocationPermissionReady() {
        if (local.value.location != null || local.value.locating) return
        local.update { it.copy(locating = true) }
        viewModelScope.launch {
            val fix = sources.location.currentApproximate()
            local.update { it.copy(locating = false, location = fix) }
        }
    }
}

/** 指南针入口。签名固定，导航图直接调用。 */
@Composable
fun CompassRoute(nav: AppNavigator) {
    val vm = appViewModel { CompassViewModel(it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.LOCATION_APPROXIMATE)
    LaunchedEffect(state.trueNorthRequested, gate.state.isReady) {
        if (state.trueNorthRequested && gate.state.isReady) vm.onLocationPermissionReady()
    }
    CompassScreen(
        state = state,
        permission = gate.state,
        onTrueNorth = {
            vm.requestTrueNorth()
            if (!gate.state.isReady) gate.performNextAction()
        },
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onRawData = { nav.openDataSource(DataSourceId.MAGNETIC_FIELD) },
        onSkyView = { nav.openTool(ToolId.SKY_VIEW) },
    )
}

@Composable
fun CompassScreen(
    state: CompassUiState,
    permission: PermissionUiState,
    onTrueNorth: () -> Unit,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onRawData: () -> Unit,
    onSkyView: () -> Unit,
) {
    StubScaffold(title = stringResource(R.string.tool_compass), onBack = onBack) {
        RawSensorBlock(state.rotation, DataSourceId.ROTATION_VECTOR)
        RawSensorBlock(state.magnetic, DataSourceId.MAGNETIC_FIELD)
        HorizontalDivider()
        if (state.trueNorthRequested && !permission.isReady) {
            PermissionPrompt(permission, stringResource(R.string.compass_location_rationale), onPermissionAction)
        } else if (state.trueNorthRequested) {
            val loc = state.location
            Text(
                when {
                    state.locating -> stringResource(R.string.compass_locating)
                    loc == null -> stringResource(R.string.compass_no_location)
                    else -> stringResource(
                        R.string.compass_location,
                        "%.4f".format(loc.latitude),
                        "%.4f".format(loc.longitude),
                        loc.provider,
                    )
                },
            )
        } else {
            Button(onClick = onTrueNorth) { Text(stringResource(R.string.compass_true_north)) }
        }
        OutlinedButton(onClick = onRawData) { Text(stringResource(R.string.action_raw_data)) }
        OutlinedButton(onClick = onSkyView) { Text(stringResource(R.string.tool_sky_view)) }
    }
}

@Preview(showBackground = true)
@Composable
private fun CompassPreview() {
    CompassScreen(
        state = CompassUiState(trueNorthRequested = true),
        permission = PermissionUiState(AppPermission.LOCATION_APPROXIMATE, PermissionStatus.Denied),
        onTrueNorth = {},
        onPermissionAction = {},
        onBack = {},
        onRawData = {},
        onSkyView = {},
    )
}
