package dev.toolbox.feature.sky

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
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.stub.StubScaffold
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map

// 占位实现：演示精确位置权限 + 系统定位开关；拿到后显示卫星定位结果。卫星列表（GnssStatusSource）还没实现。
// 正式实现替换本文件，入口签名不变。

data class SkyViewUiState(val fix: LocationFix? = null)

@OptIn(ExperimentalCoroutinesApi::class)
class SkyViewViewModel(sources: DataSources) : ViewModel() {
    private val active = MutableStateFlow(false)

    /** 权限和定位开关都到位后由页面置 true，此时才打开 GNSS。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    val state: StateFlow<SkyViewUiState> = active
        .flatMapLatest { if (it) sources.location.gnssFixes else emptyFlow() }
        .map { SkyViewUiState(it) }
        .stateInScreen(viewModelScope, SkyViewUiState())
}

/** 卫星天空图入口。签名固定，导航图直接调用。 */
@Composable
fun SkyViewRoute(nav: AppNavigator) {
    val vm = appViewModel { SkyViewViewModel(it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    SkyViewScreen(state, gate.state, onPermissionAction = gate::performNextAction, onBack = nav::back)
}

@Composable
fun SkyViewScreen(
    state: SkyViewUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
) {
    StubScaffold(title = stringResource(R.string.tool_sky_view), onBack = onBack) {
        if (!permission.isReady) {
            PermissionPrompt(permission, stringResource(R.string.sky_rationale), onPermissionAction)
            return@StubScaffold
        }
        val fix = state.fix
        Text(
            if (fix == null) {
                stringResource(R.string.sky_waiting)
            } else {
                stringResource(
                    R.string.sky_fix,
                    "%.5f".format(fix.latitude),
                    "%.5f".format(fix.longitude),
                    fix.accuracyMeters?.let { "%.0f".format(it) } ?: stringResource(R.string.value_missing),
                )
            },
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun SkyViewPreview() {
    SkyViewScreen(
        state = SkyViewUiState(),
        permission = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.ApproximateOnly(true)),
        onPermissionAction = {},
        onBack = {},
    )
}
