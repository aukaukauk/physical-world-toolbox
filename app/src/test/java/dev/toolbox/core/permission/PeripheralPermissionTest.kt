package dev.toolbox.core.permission

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeripheralPermissionTest {

    private val r = 30
    private val s = 31
    private val vanilla = 35
    private val baklava = 36

    @Test
    fun `advertising needs bluetooth advertise from android 12 and nothing before`() {
        assertTrue(bluetoothAdvertisePermissions(r).isEmpty())
        assertEquals(listOf(Manifest.permission.BLUETOOTH_ADVERTISE), bluetoothAdvertisePermissions(s))
        assertEquals(listOf(Manifest.permission.BLUETOOTH_ADVERTISE), bluetoothAdvertisePermissions(baklava))
    }

    @Test
    fun `acting as a peripheral needs advertise and connect from android 12 and nothing before`() {
        val expected = listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        assertTrue(bluetoothPeripheralPermissions(r).isEmpty())
        assertEquals(expected, bluetoothPeripheralPermissions(s))
        assertEquals(expected, bluetoothPeripheralPermissions(baklava))
    }

    @Test
    fun `channel sounding needs four nearby permissions from android 16 and nothing before`() {
        assertTrue(bleCsRangingPermissions(r).isEmpty())
        assertTrue(bleCsRangingPermissions(s).isEmpty())
        assertTrue(bleCsRangingPermissions(vanilla).isEmpty())
        assertEquals(
            listOf(
                Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.RANGING,
            ),
            bleCsRangingPermissions(baklava),
        )
    }

    @Test
    fun `none of the peripheral permissions need the location switch`() {
        assertFalse(AppPermission.BLUETOOTH_ADVERTISE.requiresLocationOn)
        assertFalse(AppPermission.BLUETOOTH_PERIPHERAL.requiresLocationOn)
        assertFalse(AppPermission.BLE_CS_RANGING.requiresLocationOn)
    }
}
