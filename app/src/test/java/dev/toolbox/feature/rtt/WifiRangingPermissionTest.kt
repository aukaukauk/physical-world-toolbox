package dev.toolbox.feature.rtt

import android.Manifest
import dev.toolbox.R
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionLogic
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.RequestRecord
import dev.toolbox.core.permission.wifiRangingLabel
import dev.toolbox.core.permission.wifiRangingPermissions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiRangingPermissionTest {

    @Test
    fun `android 10 to 12L ask for precise location only`() {
        for (sdk in 29..32) {
            assertEquals(
                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                wifiRangingPermissions(sdk),
            )
            assertEquals(R.string.permission_location_precise, wifiRangingLabel(sdk))
        }
    }

    @Test
    fun `android 13 and later add nearby wifi devices and keep location`() {
        for (sdk in 33..36) {
            assertEquals(
                listOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.NEARBY_WIFI_DEVICES,
                ),
                wifiRangingPermissions(sdk),
            )
            assertEquals(R.string.permission_wifi_ranging, wifiRangingLabel(sdk))
        }
    }

    @Test
    fun `ranging needs location on and every listed permission`() {
        val p = AppPermission.WIFI_RANGING
        assertTrue(p.supportedInThisVersion)
        assertTrue(p.requiresLocationOn)
        val all = p.manifestPermissions.associateWith { true }
        assertEquals(PermissionStatus.Granted, PermissionLogic.resolve(p, all, false, RequestRecord(1)))
        val missingFine = all + (Manifest.permission.ACCESS_FINE_LOCATION to false)
        assertEquals(PermissionStatus.Denied, PermissionLogic.resolve(p, missingFine, false, RequestRecord(1)))
    }

    @Test
    fun `catalog declares the ranging permission for the tool`() {
        assertEquals(setOf(AppPermission.WIFI_RANGING), ToolCatalog[ToolId.WIFI_RTT].permissions)
        assertTrue(ToolCatalog[ToolId.WIFI_RTT].implemented)
    }
}
