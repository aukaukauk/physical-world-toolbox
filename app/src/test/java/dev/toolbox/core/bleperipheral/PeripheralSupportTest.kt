package dev.toolbox.core.bleperipheral

import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeripheralSupportTest {

    @Test
    fun `a runtime permission is ready only when the gate grants it`() {
        val permission = AppPermission.MICROPHONE
        assertTrue(permission.manifestPermissions.isNotEmpty())
        assertFalse(peripheralPermissionReady(PermissionUiState(permission, PermissionStatus.NotRequested)))
        assertFalse(peripheralPermissionReady(PermissionUiState(permission, PermissionStatus.PermanentlyDenied)))
        assertTrue(peripheralPermissionReady(PermissionUiState(permission, PermissionStatus.Granted)))
    }

    @Test
    fun `an empty permission list is ready without asking`() {
        // Android 11 及以下发广播没有运行时权限：闸门对空表判「没授权」，这里照样放行
        val noRuntime = AppPermission.entries.first { it.manifestPermissions.isEmpty() }
        assertTrue(peripheralPermissionReady(PermissionUiState(noRuntime, PermissionStatus.NotRequested)))
    }
}
