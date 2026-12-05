package dev.toolbox.feature.trackers

import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.feature.blescan.translate.AppleKind
import dev.toolbox.feature.blescan.translate.TrackerNetwork
import dev.toolbox.feature.blescan.translate.TrackerSighting
import dev.toolbox.feature.blescan.translate.TrackerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackersUiStateTest {

    private val row = TrackerRow("A", "3A:9F", TrackerSighting(TrackerNetwork.APPLE_FIND_MY, TrackerState.SEPARATED), -60, 30)

    @Test
    fun `chip follows the switch first and then the scan state`() {
        assertEquals(TrackersChip.STARTING, TrackersUiState().chip)
        assertEquals(TrackersChip.SCANNING, TrackersUiState(scan = BleScanState.SCANNING).chip)
        assertEquals(TrackersChip.WAITING, TrackersUiState(scan = BleScanState.WAITING).chip)
        assertEquals(TrackersChip.FAILED, TrackersUiState(scan = BleScanState.FAILED).chip)
        assertEquals(TrackersChip.BLOCKED, TrackersUiState(scan = BleScanState.BLUETOOTH_OFF).chip)
        assertEquals(TrackersChip.STOPPED, TrackersUiState(running = false, scan = BleScanState.SCANNING).chip)
    }

    @Test
    fun `empty reason of the first card`() {
        assertEquals(TrackersEmpty.STARTING, TrackersUiState().separatedEmpty)
        assertEquals(TrackersEmpty.NONE, TrackersUiState(scan = BleScanState.SCANNING).separatedEmpty)
        assertEquals(TrackersEmpty.WAITING, TrackersUiState(scan = BleScanState.WAITING).separatedEmpty)
        assertEquals(TrackersEmpty.FAILED, TrackersUiState(scan = BleScanState.FAILED).separatedEmpty)
        assertEquals(TrackersEmpty.STOPPED, TrackersUiState(running = false).separatedEmpty)
        assertNull(TrackersUiState(scan = BleScanState.WAITING, separated = listOf(row)).separatedEmpty)
    }

    @Test
    fun `waiting or failed is still said when the first card has rows`() {
        assertEquals(TrackersEmpty.WAITING, TrackersUiState(scan = BleScanState.WAITING, separated = listOf(row)).separatedNotice)
        assertEquals(TrackersEmpty.FAILED, TrackersUiState(scan = BleScanState.FAILED, separated = listOf(row)).separatedNotice)
        assertNull(TrackersUiState(scan = BleScanState.SCANNING, separated = listOf(row)).separatedNotice)
        assertNull(TrackersUiState(running = false, scan = BleScanState.WAITING, separated = listOf(row)).separatedNotice)
        // 没有行时由空状态那一句说
        assertNull(TrackersUiState(scan = BleScanState.WAITING).separatedNotice)
        // 这时数量和信号都不是现在的
        assertFalse(TrackersUiState(scan = BleScanState.WAITING, separated = listOf(row)).showsCount)
    }

    @Test
    fun `switch can be pressed unless the system blocks a running scan`() {
        assertTrue(TrackersUiState(scan = BleScanState.SCANNING).canToggle)
        assertTrue(TrackersUiState(scan = BleScanState.WAITING).canToggle)
        assertFalse(TrackersUiState(scan = BleScanState.BLUETOOTH_OFF).canToggle)
        assertFalse(TrackersUiState(scan = BleScanState.LOCATION_OFF).canToggle)
        assertFalse(TrackersUiState(scan = BleScanState.NO_PERMISSION).canToggle)
        // 停下以后总能继续
        assertTrue(TrackersUiState(running = false, scan = BleScanState.BLUETOOTH_OFF).canToggle)
        assertFalse(TrackersUiState(present = false).canToggle)
    }

    @Test
    fun `count is shown while scanning or frozen after stopping`() {
        assertTrue(TrackersUiState(scan = BleScanState.SCANNING).showsCount)
        assertTrue(TrackersUiState(running = false, scan = BleScanState.WAITING).showsCount)
        assertFalse(TrackersUiState().showsCount)
        assertFalse(TrackersUiState(scan = BleScanState.FAILED).showsCount)
    }

    @Test
    fun `separated count excludes offline apple devices`() {
        assertTrue(countsAsSeparated(TrackerSighting(TrackerNetwork.APPLE_FIND_MY, TrackerState.SEPARATED, AppleKind.AIRTAG)))
        assertTrue(countsAsSeparated(TrackerSighting(TrackerNetwork.DULT, TrackerState.SEPARATED)))
        assertFalse(countsAsSeparated(TrackerSighting(TrackerNetwork.APPLE_FIND_MY, TrackerState.SEPARATED, AppleKind.DEVICE)))
        assertFalse(countsAsSeparated(TrackerSighting(TrackerNetwork.GOOGLE_FIND_HUB, TrackerState.UNKNOWN)))
        assertFalse(countsAsSeparated(TrackerSighting(TrackerNetwork.SAMSUNG_SMARTTAG, TrackerState.NEAR_OWNER)))
    }
}
