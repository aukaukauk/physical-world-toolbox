package dev.toolbox.feature.sound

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
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.stub.StubScaffold
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.runningFold

// 占位实现：演示麦克风权限流程；拿到权限后订阅麦克风数据源（目前还不出数据）。
// 正式实现替换本文件，入口签名不变。

data class SoundLevelUiState(val frames: Int = 0)

@OptIn(ExperimentalCoroutinesApi::class)
class SoundLevelViewModel(sources: DataSources) : ViewModel() {
    private val active = MutableStateFlow(false)

    /** 权限到位后由页面置 true，此时才订阅麦克风。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    val state: StateFlow<SoundLevelUiState> = active
        .flatMapLatest { if (it) sources.microphone?.readings ?: emptyFlow() else emptyFlow() }
        .runningFold(SoundLevelUiState()) { s, _ -> s.copy(frames = s.frames + 1) }
        .stateInScreen(viewModelScope, SoundLevelUiState())
}

/** 声级计入口。签名固定，导航图直接调用。 */
@Composable
fun SoundLevelRoute(nav: AppNavigator) {
    val vm = appViewModel { SoundLevelViewModel(it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    SoundLevelScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
    )
}

@Composable
fun SoundLevelScreen(
    state: SoundLevelUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onRawData: () -> Unit,
) {
    StubScaffold(title = stringResource(R.string.tool_sound_level), onBack = onBack) {
        if (!permission.isReady) {
            PermissionPrompt(permission, stringResource(R.string.sound_rationale), onPermissionAction)
        } else {
            Text(stringResource(R.string.sound_granted, state.frames))
        }
        OutlinedButton(onClick = onRawData) { Text(stringResource(R.string.action_raw_data)) }
    }
}

@Preview(showBackground = true)
@Composable
private fun SoundLevelPreview() {
    SoundLevelScreen(
        state = SoundLevelUiState(),
        permission = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
        onPermissionAction = {},
        onBack = {},
        onRawData = {},
    )
}
