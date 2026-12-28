package dev.toolbox.feature.flash

import dev.toolbox.core.camera.TorchFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlashUiStateTest {

    private val lamp = FlashUiState(hasFlash = true, source = FlashSource.LAMP)
    private val screen = FlashUiState(source = FlashSource.SCREEN, refreshHz = 120.0)

    @Test
    fun frequencyIsLimitedByTheLightSource() {
        // 闪光灯还没测过：按 15 Hz
        assertEquals(15.0, lamp.withHz(40.0).hz, 1e-9)
        assertEquals(8.3, lamp.copy(flashCapHz = 8.3).withHz(12.0).hz, 1e-9)
        assertEquals(40.0, screen.withHz(40.0).hz, 1e-9)
        assertEquals(60.0, screen.withHz(90.0).hz, 1e-9)
        assertEquals(30.0, screen.copy(refreshHz = 60.0).withHz(40.0).hz, 1e-9)
        assertEquals(StrobeMath.MIN_HZ, screen.withHz(0.0).hz, 1e-9)
        // 1450 次/分
        assertEquals(1450, StrobeMath.rpm(screen.withHz(1450 / 60.0).hz))
    }

    @Test
    fun asksBeforeStrobingAndBeforeFlashingTheWholeScreen() {
        assertTrue(lamp.needsConfirm)
        assertTrue(screen.needsConfirm)
        assertTrue(screen.copy(mode = FlashMode.MORSE).needsConfirm)
        assertFalse(lamp.copy(mode = FlashMode.MORSE).needsConfirm)
        assertFalse(lamp.copy(confirmed = true).needsConfirm)
        assertFalse(screen.copy(skipConfirm = true).needsConfirm)
    }

    @Test
    fun lampTroubleIsHiddenWhenUsingTheScreen() {
        assertEquals(TorchFailure.IN_USE, lamp.copy(available = false).trouble)
        assertEquals(TorchFailure.DISABLED, lamp.copy(failure = TorchFailure.DISABLED).trouble)
        assertNull(lamp.trouble)
        assertNull(screen.copy(available = false, failure = TorchFailure.IN_USE).trouble)
    }

    @Test
    fun morseNeedsSomethingToSend() {
        assertTrue(lamp.copy(mode = FlashMode.MORSE).canStart)
        assertFalse(lamp.copy(mode = FlashMode.MORSE, text = "").canStart)
        assertTrue(lamp.copy(text = "").canStart)
    }
}
