package dev.toolbox.feature.datasource

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.feature.stub.RawSensorBlock
import dev.toolbox.feature.stub.RawSensorUi
import dev.toolbox.feature.stub.StubScaffold

/** 数据源详情页入口。签名固定，导航图直接调用。 */
@Composable
fun DataSourceRoute(source: DataSourceId, nav: AppNavigator) {
    val vm = appViewModel(key = source.name) { DataSourceViewModel(source, it.sources, it.catalog) }
    val state by vm.state.collectAsStateWithLifecycle()
    // 只有麦克风页需要权限；其余页面不创建闸门
    val permission = state.permission
    val permissionState = if (permission != null) {
        val gate = rememberPermissionGate(permission)
        LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
        gate.state to gate::performNextAction
    } else {
        null
    }
    DataSourceScreen(
        state = state,
        permission = permissionState?.first,
        onPermissionAction = permissionState?.second ?: {},
        onBack = nav::back,
        onTool = nav::openTool,
    )
}

@Composable
fun DataSourceScreen(
    state: DataSourceUiState,
    permission: PermissionUiState?,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
) {
    StubScaffold(title = stringResource(state.source.title), onBack = onBack) {
        if (!state.present) {
            Text(stringResource(R.string.stub_source_absent))
            return@StubScaffold
        }
        if (permission != null && !permission.isReady) {
            PermissionPrompt(permission, stringResource(R.string.datasource_microphone_rationale), onPermissionAction)
        } else if (state.source == DataSourceId.MICROPHONE) {
            Text(stringResource(R.string.datasource_microphone_frames, state.audioFrames))
        } else {
            RawSensorBlock(state.raw, state.source)
            state.magnitude?.let {
                Text(stringResource(R.string.datasource_magnitude, "%.3f".format(it)))
            }
        }
        state.source.reference?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }

        HorizontalDivider()
        val info = state.info
        if (info is SensorHardwareInfo) {
            Text(stringResource(R.string.datasource_info_name, info.name))
            Text(stringResource(R.string.datasource_info_vendor, info.vendor))
            Text(stringResource(R.string.datasource_info_range, info.maximumRange.toString()))
            Text(stringResource(R.string.datasource_info_resolution, info.resolution.toString()))
        }

        HorizontalDivider()
        Text(stringResource(R.string.datasource_used_by), style = MaterialTheme.typography.titleMedium)
        state.tools.forEach { tool ->
            Text(
                stringResource(tool.name),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = tool.implemented) { onTool(tool.id) }
                    .padding(vertical = 10.dp),
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun DataSourceScreenPreview() {
    DataSourceScreen(
        state = DataSourceUiState(
            source = DataSourceId.MAGNETIC_FIELD,
            present = true,
            info = null,
            permission = null,
            raw = RawSensorUi(DataSourceId.MAGNETIC_FIELD, listOf(20f, 30f, -40f), SensorAccuracy.HIGH, 50f),
            magnitude = 53.9f,
        ),
        permission = null,
        onPermissionAction = {},
        onBack = {},
        onTool = {},
    )
}

@Preview(showBackground = true)
@Composable
private fun DataSourceMicrophonePreview() {
    DataSourceScreen(
        state = DataSourceUiState(DataSourceId.MICROPHONE, present = true, info = null, permission = null),
        permission = PermissionUiState(dev.toolbox.core.permission.AppPermission.MICROPHONE, PermissionStatus.NotRequested),
        onPermissionAction = {},
        onBack = {},
        onTool = {},
    )
}
