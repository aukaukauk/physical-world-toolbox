package dev.toolbox.core.permission

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 权限提示：放在工具页主读数区的位置，一句说明加一个按钮。
 * 按钮文字跟着闸门的下一步动作走（允许 / 去设置 / 打开定位）；进入页面时不会自己弹系统对话框，
 * 用户点了按钮才弹。
 *
 * @param rationale 用途说明，由页面提供（例如「声级计需要麦克风来测量声音」）。
 * @param containerColor 底色。工具页传所属分类色（`category.color.container`），和主读数区一致；
 *   不传时是白色卡片。文字一律是 ink，在七个分类色和白底上都 ≥ 4.5:1。
 */
@Composable
fun PermissionPrompt(
    state: PermissionUiState,
    rationale: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Unspecified,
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
    InstrumentPanel(
        containerColor = containerColor.takeOrElse { ToolboxTheme.colors.card },
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = message,
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (button != null) {
            PrimaryActionButton(text = button, onClick = onAction, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 直接接在 [PermissionGate] 上的版本。 */
@Composable
fun PermissionPrompt(
    gate: PermissionGate,
    rationale: String,
    modifier: Modifier = Modifier,
    containerColor: Color = Color.Unspecified,
) {
    PermissionPrompt(gate.state, rationale, onAction = gate::performNextAction, modifier = modifier, containerColor = containerColor)
}

@Preview(name = "权限提示", widthDp = 360, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun PermissionPromptPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            PermissionPrompt(
                state = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
                rationale = "声级计需要麦克风来测量声音。只在这一页打开时采集，不录音、不保存。",
                onAction = {},
                containerColor = ToolboxTheme.categories.sound.container,
            )
            PermissionPrompt(
                state = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.PermanentlyDenied),
                rationale = "",
                onAction = {},
            )
            PermissionPrompt(
                state = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted, locationEnabled = false),
                rationale = "",
                onAction = {},
                containerColor = ToolboxTheme.categories.position.container,
            )
        }
    }
}
