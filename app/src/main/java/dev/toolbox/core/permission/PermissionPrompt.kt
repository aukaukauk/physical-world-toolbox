package dev.toolbox.core.permission

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R

/**
 * 占位的权限提示：一句用途说明 + 一个按钮。以后由设计系统里的组件替换样式，逻辑不变。
 *
 * @param rationale 用途说明，由页面提供（例如「声级计需要麦克风来测量声音」）。
 */
@Composable
fun PermissionPrompt(
    state: PermissionUiState,
    rationale: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val permissionName = stringResource(state.permission.label)
    val message = when (val s = state.status) {
        PermissionStatus.NotRequested -> rationale
        PermissionStatus.Denied -> stringResource(R.string.permission_denied, rationale)
        PermissionStatus.PermanentlyDenied -> stringResource(R.string.permission_permanently_denied, permissionName)
        is PermissionStatus.ApproximateOnly ->
            if (s.canUpgrade) {
                stringResource(R.string.permission_approximate_only)
            } else {
                stringResource(R.string.permission_approximate_only_settings)
            }
        PermissionStatus.Granted ->
            if (state.locationEnabled) "" else stringResource(R.string.permission_location_off)
    }
    val button = when (state.nextAction) {
        PermissionAction.REQUEST -> stringResource(R.string.permission_action_allow)
        PermissionAction.OPEN_APP_SETTINGS -> stringResource(R.string.permission_action_settings)
        PermissionAction.OPEN_LOCATION_SETTINGS -> stringResource(R.string.permission_action_location_settings)
        PermissionAction.NONE -> null
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge)
        if (button != null) {
            Button(onClick = onAction) { Text(button) }
        }
    }
}

/** 直接接在 [PermissionGate] 上的版本。 */
@Composable
fun PermissionPrompt(gate: PermissionGate, rationale: String, modifier: Modifier = Modifier) {
    PermissionPrompt(gate.state, rationale, onAction = gate::performNextAction, modifier = modifier)
}

@Preview(showBackground = true)
@Composable
private fun PermissionPromptPreview() {
    PermissionPrompt(
        state = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.PermanentlyDenied),
        rationale = "声级计需要麦克风来测量声音",
        onAction = {},
    )
}
