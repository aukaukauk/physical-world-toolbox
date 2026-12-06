package dev.toolbox.feature.attitude

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttitudeUiStateTest {

    @Test
    fun `near vertical needs a reading past the threshold`() {
        // 页面上没有单独的提示，横滚、航向显示「—」全靠这个标志
        assertFalse(AttitudeUiState().nearVertical)
        assertFalse(AttitudeUiState(attitude = Attitude(pitch = 79f, roll = 3f, heading = 120f)).nearVertical)
        assertTrue(AttitudeUiState(attitude = Attitude(pitch = 84.2f, roll = 3f, heading = null)).nearVertical)
        assertTrue(AttitudeUiState(attitude = Attitude(pitch = -84.2f, roll = 3f, heading = null)).nearVertical)
    }
}
