package dev.toolbox.core.permission

import android.Manifest
import dev.toolbox.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyDevicesPermissionTest {

    private val q = 29
    private val r = 30
    private val s = 31
    private val baklava = 36

    @Test
    fun `android 12 and later scan with bluetooth scan only`() {
        assertEquals(listOf(Manifest.permission.BLUETOOTH_SCAN), nearbyDevicesPermissions(s))
        assertEquals(listOf(Manifest.permission.BLUETOOTH_SCAN), nearbyDevicesPermissions(baklava))
        assertFalse(nearbyDevicesNeedLocation(s))
        assertEquals(R.string.permission_nearby_devices, nearbyDevicesLabel(s))
    }

    @Test
    fun `android 10 and 11 scan with precise location and the location switch`() {
        listOf(q, r).forEach { sdk ->
            assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION), nearbyDevicesPermissions(sdk))
            assertTrue(nearbyDevicesNeedLocation(sdk))
            assertEquals(R.string.permission_location_precise, nearbyDevicesLabel(sdk))
        }
    }

    @Test
    fun `nearby devices can be requested and resolves like any single permission`() {
        assertTrue(AppPermission.NEARBY_DEVICES.supportedInThisVersion)
        val p = AppPermission.NEARBY_DEVICES.manifestPermissions.single()
        assertEquals(
            PermissionStatus.Granted,
            PermissionLogic.resolve(AppPermission.NEARBY_DEVICES, mapOf(p to true), false, RequestRecord()),
        )
        assertEquals(
            PermissionStatus.NotRequested,
            PermissionLogic.resolve(AppPermission.NEARBY_DEVICES, mapOf(p to false), false, RequestRecord()),
        )
    }

    @Test
    fun `location permissions always need the location switch, the others never`() {
        assertTrue(AppPermission.LOCATION_PRECISE.requiresLocationOn)
        assertTrue(AppPermission.LOCATION_APPROXIMATE.requiresLocationOn)
        assertFalse(AppPermission.MICROPHONE.requiresLocationOn)
        assertFalse(AppPermission.CAMERA.requiresLocationOn)
    }
}
