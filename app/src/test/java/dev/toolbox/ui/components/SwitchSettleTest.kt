package dev.toolbox.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 拖着开关的圆钮松手：慢慢放下看位置，甩一下看方向。 */
class SwitchSettleTest {
    @Test
    fun `a slow release lands on the nearer side`() {
        assertFalse(SwitchSettle.target(0.49f, 0f))
        assertTrue(SwitchSettle.target(0.5f, 0f))
        assertFalse(SwitchSettle.target(0.3f, 2f))
        assertTrue(SwitchSettle.target(0.8f, -2f))
    }

    @Test
    fun `a flick goes the way it was flicked`() {
        assertTrue(SwitchSettle.target(0.1f, 9f))
        assertFalse(SwitchSettle.target(0.9f, -9f))
    }
}
