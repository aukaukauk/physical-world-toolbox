package dev.toolbox.core.permission

import android.Manifest
import dev.toolbox.core.permission.PermissionStatus.ApproximateOnly
import dev.toolbox.core.permission.PermissionStatus.Denied
import dev.toolbox.core.permission.PermissionStatus.Granted
import dev.toolbox.core.permission.PermissionStatus.NotRequested
import dev.toolbox.core.permission.PermissionStatus.PermanentlyDenied
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionLogicTest {
    @Test
    fun `snapshot preserves resolution and queries rationale only for a permanent denial`() {
        for (permission in AppPermission.entries) {
            val names = (permission.manifestPermissions + listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            )).distinct()
            for (mask in 0 until (1 shl names.size)) {
                val grants = names.mapIndexed { index, name -> name to (mask and (1 shl index) != 0) }.toMap()
                for (n in 0..3) for (bits in 0..3) {
                    val value = bits and 1 != 0
                    val record = RequestRecord(n, bits and 2 != 0)
                    var calls = 0
                    val actual = PermissionLogic.snapshot(permission, grants, record) {
                        calls++
                        value
                    }
                    assertEquals(PermissionLogic.resolve(permission, grants, value, record), actual)
                    assertEquals(if (record.permanentlyDenied) 1 else 0, calls)
                }
            }
        }
    }

    private val mic = Manifest.permission.RECORD_AUDIO
    private val fine = Manifest.permission.ACCESS_FINE_LOCATION
    private val coarse = Manifest.permission.ACCESS_COARSE_LOCATION

    private fun resolve(
        permission: AppPermission,
        granted: Map<String, Boolean>,
        rationale: Boolean = false,
        record: RequestRecord = RequestRecord(),
    ) = PermissionLogic.resolve(permission, granted, rationale, record)

    @Test
    fun `never asked`() {
        assertEquals(NotRequested, resolve(AppPermission.MICROPHONE, mapOf(mic to false)))
    }

    @Test
    fun `granted`() {
        assertEquals(Granted, resolve(AppPermission.MICROPHONE, mapOf(mic to true)))
    }

    @Test
    fun `stock Android - deny once, then deny again`() {
        // 第一次拒绝：对话框弹了，rationale 变 true
        var record = PermissionLogic.afterRequest(RequestRecord(), satisfied = false, shouldShowRationale = true, dialogShown = true)
        assertEquals(Denied, resolve(AppPermission.MICROPHONE, mapOf(mic to false), rationale = true, record = record))
        // 第二次拒绝：rationale 变 false，系统以后不再弹
        record = PermissionLogic.afterRequest(record, satisfied = false, shouldShowRationale = false, dialogShown = true)
        assertEquals(PermanentlyDenied, resolve(AppPermission.MICROPHONE, mapOf(mic to false), record = record))
    }

    @Test
    fun `dismissing the first dialog is not a permanent denial`() {
        val record = PermissionLogic.afterRequest(RequestRecord(), satisfied = false, shouldShowRationale = false, dialogShown = true)
        assertEquals(Denied, resolve(AppPermission.MICROPHONE, mapOf(mic to false), record = record))
    }

    @Test
    fun `no dialog at all means permanently denied`() {
        val record = PermissionLogic.afterRequest(RequestRecord(), satisfied = false, shouldShowRationale = false, dialogShown = false)
        assertEquals(PermanentlyDenied, resolve(AppPermission.MICROPHONE, mapOf(mic to false), record = record))
    }

    @Test
    fun `granting in system settings after a permanent denial`() {
        val record = RequestRecord(requestCount = 2, permanentlyDenied = true)
        assertEquals(Granted, resolve(AppPermission.MICROPHONE, mapOf(mic to true), record = record))
    }

    @Test
    fun `rationale true again clears the permanent flag`() {
        val record = RequestRecord(requestCount = 2, permanentlyDenied = true)
        assertEquals(Denied, resolve(AppPermission.MICROPHONE, mapOf(mic to false), rationale = true, record = record))
    }

    @Test
    fun `grant resets the record`() {
        val record = PermissionLogic.afterRequest(RequestRecord(3, true), satisfied = true, shouldShowRationale = false, dialogShown = true)
        assertEquals(RequestRecord(4, false), record)
    }

    @Test
    fun `precise location - user picks approximate`() {
        val granted = mapOf(fine to false, coarse to true)
        val record = PermissionLogic.afterRequest(RequestRecord(), satisfied = false, shouldShowRationale = true, dialogShown = true)
        assertEquals(ApproximateOnly(canUpgrade = true), resolve(AppPermission.LOCATION_PRECISE, granted, rationale = true, record = record))
        // 再次拒绝升级
        val again = PermissionLogic.afterRequest(record, satisfied = false, shouldShowRationale = false, dialogShown = true)
        assertEquals(ApproximateOnly(canUpgrade = false), resolve(AppPermission.LOCATION_PRECISE, granted, record = again))
    }

    @Test
    fun `precise location granted`() {
        assertEquals(Granted, resolve(AppPermission.LOCATION_PRECISE, mapOf(fine to true, coarse to true)))
    }

    @Test
    fun `approximate location is satisfied by either`() {
        assertEquals(Granted, resolve(AppPermission.LOCATION_APPROXIMATE, mapOf(coarse to true)))
        assertEquals(Granted, resolve(AppPermission.LOCATION_APPROXIMATE, mapOf(coarse to false, fine to true)))
        assertEquals(NotRequested, resolve(AppPermission.LOCATION_APPROXIMATE, mapOf(coarse to false)))
    }

    @Test
    fun `non-runtime permissions are never granted by the gate`() {
        assertEquals(NotRequested, resolve(AppPermission.USB_DEVICE, emptyMap()))
    }

    @Test
    fun `dialog detection - paused and human-scale time`() {
        assertTrue(PermissionLogic.looksLikeDialogShown(1_200, activityPaused = true))
        assertTrue(PermissionLogic.looksLikeDialogShown(400, activityPaused = true))
    }

    @Test
    fun `dialog detection - instant result is never a dialog`() {
        // 永久拒绝时系统也可能启动又立即关掉权限 Activity，页面会 pause，但耗时很短
        assertFalse(PermissionLogic.looksLikeDialogShown(80, activityPaused = true))
        assertFalse(PermissionLogic.looksLikeDialogShown(80, activityPaused = false, rationaleBefore = false, rationaleAfter = true))
        assertFalse(PermissionLogic.looksLikeDialogShown(349, activityPaused = true))
    }

    @Test
    fun `dialog detection - ROM whose dialog does not pause the activity`() {
        // 没 pause、但人读完再点用了好几秒：算弹过
        assertTrue(PermissionLogic.looksLikeDialogShown(5_000, activityPaused = false))
        assertTrue(PermissionLogic.looksLikeDialogShown(1_000, activityPaused = false))
        // 没 pause 又很快：算没弹
        assertFalse(PermissionLogic.looksLikeDialogShown(600, activityPaused = false))
        // rationale 由 false 变 true（原生第一次拒绝）一定弹过，不管 pause 和耗时长短
        assertTrue(PermissionLogic.looksLikeDialogShown(600, activityPaused = false, rationaleBefore = false, rationaleAfter = true))
        // rationale 一直是 true 不说明什么
        assertFalse(PermissionLogic.looksLikeDialogShown(600, activityPaused = false, rationaleBefore = true, rationaleAfter = true))
    }

    @Test
    fun `unpaused ROM - first real denial is not permanent, second one is`() {
        // 小米式：rationale 一直 false、弹窗不让页面 pause，用户看了两秒后拒绝
        val shown = PermissionLogic.looksLikeDialogShown(2_000, activityPaused = false)
        var record = PermissionLogic.afterRequest(RequestRecord(), satisfied = false, shouldShowRationale = false, dialogShown = shown)
        assertEquals(Denied, resolve(AppPermission.MICROPHONE, mapOf(mic to false), record = record))
        // 第二次拒绝后给「去设置」（既有约定不变）
        record = PermissionLogic.afterRequest(record, satisfied = false, shouldShowRationale = false, dialogShown = shown)
        assertEquals(PermanentlyDenied, resolve(AppPermission.MICROPHONE, mapOf(mic to false), record = record))
    }

    @Test
    fun `xiaomi - rationale stays false, second denial goes to settings`() {
        var record = PermissionLogic.afterRequest(RequestRecord(), satisfied = false, shouldShowRationale = false, dialogShown = true)
        assertEquals(Denied, resolve(AppPermission.LOCATION_APPROXIMATE, mapOf(coarse to false, fine to false), record = record))
        record = PermissionLogic.afterRequest(record, satisfied = false, shouldShowRationale = false, dialogShown = true)
        assertEquals(PermanentlyDenied, resolve(AppPermission.LOCATION_APPROXIMATE, mapOf(coarse to false, fine to false), record = record))
    }

    @Test
    fun `next action follows the status`() {
        fun action(status: PermissionStatus, locationOn: Boolean = true) =
            PermissionUiState(AppPermission.LOCATION_PRECISE, status, locationOn).nextAction
        assertEquals(PermissionAction.REQUEST, action(NotRequested))
        assertEquals(PermissionAction.REQUEST, action(Denied))
        assertEquals(PermissionAction.OPEN_APP_SETTINGS, action(PermanentlyDenied))
        assertEquals(PermissionAction.REQUEST, action(ApproximateOnly(true)))
        assertEquals(PermissionAction.OPEN_APP_SETTINGS, action(ApproximateOnly(false)))
        assertEquals(PermissionAction.NONE, action(Granted))
        assertEquals(PermissionAction.OPEN_LOCATION_SETTINGS, action(Granted, locationOn = false))
        assertFalse(PermissionUiState(AppPermission.LOCATION_PRECISE, Granted, false).isReady)
        assertTrue(PermissionUiState(AppPermission.LOCATION_PRECISE, Granted, true).isReady)
    }
}
