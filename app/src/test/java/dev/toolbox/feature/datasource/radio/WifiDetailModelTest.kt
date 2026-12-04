package dev.toolbox.feature.datasource.radio

import dev.toolbox.R
import dev.toolbox.core.source.wifi.WifiChannelWidth
import dev.toolbox.core.source.wifi.WifiGeneration
import dev.toolbox.core.source.wifi.WifiLink
import dev.toolbox.core.source.wifi.WifiReading
import dev.toolbox.core.source.wifi.WifiSecurity
import dev.toolbox.feature.datasource.ChartSpan
import dev.toolbox.feature.datasource.InfoValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiDetailModelTest {

    private val connected = WifiReading(
        link = WifiLink.CONNECTED,
        rssiDbm = -58,
        frequencyMhz = 5180,
        linkSpeedMbps = 866,
        generation = WifiGeneration.WIFI_6,
        security = WifiSecurity.WPA3_SAE,
        channelWidth = WifiChannelWidth.MHZ_80,
        timestampNanos = 0L,
    )

    // ── 页面状态 ──

    @Test
    fun `status follows presence and link`() {
        assertEquals(WifiStatus.ABSENT, wifiStatus(false, connected))
        assertEquals(WifiStatus.WAITING, wifiStatus(true, null))
        assertEquals(WifiStatus.OFF, wifiStatus(true, WifiReading(WifiLink.OFF, timestampNanos = 0L)))
        assertEquals(WifiStatus.DISCONNECTED, wifiStatus(true, WifiReading(WifiLink.DISCONNECTED, timestampNanos = 0L)))
        assertEquals(WifiStatus.CONNECTED, wifiStatus(true, connected))
    }

    @Test
    fun `only connected or waiting pages show readings`() {
        assertTrue(WifiDetailUiState(reading = connected).readable)
        assertTrue(WifiDetailUiState(reading = null).readable)
        assertFalse(WifiDetailUiState(reading = WifiReading(WifiLink.OFF, timestampNanos = 0L)).readable)
        assertFalse(WifiDetailUiState(present = false).readable)
    }

    // ── 读数和键值格 ──

    @Test
    fun `hero is the rssi with a real minus sign`() {
        assertEquals("−58", wifiHero(connected))
        assertNull(wifiHero(connected.copy(rssiDbm = null)))
        assertNull(wifiHero(null))
        assertNull(wifiHero(WifiReading(WifiLink.DISCONNECTED, timestampNanos = 0L)))
    }

    @Test
    fun `fields follow the design order`() {
        val fields = wifiFields(connected)
        assertEquals(
            listOf(
                R.string.datasource_wifi_frequency,
                R.string.datasource_wifi_channel,
                R.string.datasource_wifi_width,
                R.string.datasource_wifi_link_speed,
                R.string.datasource_wifi_generation,
                R.string.datasource_wifi_security,
            ),
            fields.map { it.label },
        )
        assertEquals(
            listOf(
                InfoValue.Quantity("5180", R.string.datasource_wifi_mhz),
                InfoValue.Text("36"),
                InfoValue.Quantity("80", R.string.datasource_wifi_mhz),
                InfoValue.Quantity("866", R.string.datasource_wifi_mbps),
                InfoValue.Res(R.string.datasource_wifi_gen_6),
                InfoValue.Res(R.string.datasource_wifi_sec_wpa3_sae),
            ),
            fields.map { it.value },
        )
    }

    @Test
    fun `missing values are dashes, not zeros`() {
        // 没有精确位置权限时没有带宽；Android 10 没有代际、加密方式
        val partial = connected.copy(channelWidth = null, generation = null, security = null, linkSpeedMbps = null)
        val values = wifiFields(partial).associate { it.label to it.value }
        assertEquals(InfoValue.Missing, values[R.string.datasource_wifi_width])
        assertEquals(InfoValue.Missing, values[R.string.datasource_wifi_generation])
        assertEquals(InfoValue.Missing, values[R.string.datasource_wifi_security])
        assertEquals(InfoValue.Missing, values[R.string.datasource_wifi_link_speed])
        assertEquals(InfoValue.Text("36"), values[R.string.datasource_wifi_channel])

        assertTrue(wifiFields(null).all { it.value == InfoValue.Missing })
        assertTrue(wifiFields(WifiReading(WifiLink.OFF, timestampNanos = 0L)).all { it.value == InfoValue.Missing })
        // 不在信道格点上的频率：信道写「—」
        assertEquals(InfoValue.Missing, wifiFields(connected.copy(frequencyMhz = 5182))[1].value)
    }

    @Test
    fun `every generation and security type has a label`() {
        assertEquals(R.string.datasource_wifi_gen_6e, generationLabel(WifiGeneration.WIFI_6E))
        assertEquals(WifiGeneration.entries.size, WifiGeneration.entries.map(::generationLabel).toSet().size)
        assertEquals(R.string.datasource_wifi_sec_open, securityLabel(WifiSecurity.OPEN))
        assertEquals(WifiSecurity.entries.size, WifiSecurity.entries.map(::securityLabel).toSet().size)
    }

    // ── 纵轴 ──

    @Test
    fun `chart span keeps the design range and only widens in 5 dB steps`() {
        assertEquals(WIFI_SPAN, signalSpan(WIFI_SPAN, null))
        assertEquals(WIFI_SPAN, signalSpan(WIFI_SPAN, -70f to -50f))
        assertEquals(ChartSpan(-95f, -25f), signalSpan(WIFI_SPAN, -40f to -28f))
        assertEquals(ChartSpan(-100f, -30f), signalSpan(WIFI_SPAN, -97f to -60f))
        assertEquals(ChartSpan(-130f, -70f), signalSpan(CELL_SPAN, -126f to -100f))
        assertEquals(ChartSpan(-125f, -60f), signalSpan(CELL_SPAN, -100f to -64f))
        assertEquals(WIFI_SPAN, signalSpan(WIFI_SPAN, Float.NaN to -50f))
    }

    @Test
    fun `signal numbers use the real minus sign`() {
        assertEquals("−97", signalNumber(-97))
        assertEquals("0", signalNumber(0))
        assertEquals("14", signalNumber(14))
    }
}
