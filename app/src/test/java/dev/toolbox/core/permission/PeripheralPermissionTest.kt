package dev.toolbox.core.permission

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeripheralPermissionTest {

    private val r = 30
    private val s = 31
    private val baklava = 36

    @Test
    fun `acting as a peripheral needs advertise and connect from android 12 and nothing before`() {
        val expected = listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        assertTrue(bluetoothPeripheralPermissions(r).isEmpty())
        assertEquals(expected, bluetoothPeripheralPermissions(s))
        assertEquals(expected, bluetoothPeripheralPermissions(baklava))
    }

    @Test
    fun `acting as a peripheral does not need the location switch`() {
        assertFalse(AppPermission.BLUETOOTH_PERIPHERAL.requiresLocationOn)
    }
}
