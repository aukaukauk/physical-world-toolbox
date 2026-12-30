package dev.toolbox.feature.noiserng

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseRngReducerTest {
    private val everything = NoiseSource.entries.toSet()
    private val on = SwitchControl(present = true, wanted = true, permitted = true)

    private fun result(number: Int, request: DrawRequest, values: List<Long>) =
        DrawResult(number, request, values, trusted = emptySet(), mixed = emptySet(), trace = FusionTrace(listOf(Bits256.ZERO), Bits256.ZERO))

    private fun reduce(
        settings: NoiseSettings = NoiseSettings(),
        draws: DrawState = DrawState.EMPTY,
        camera: SwitchControl = on,
        mic: SwitchControl = on,
    ) = NoiseRngReducer.reduce(NoiseSnapshot(everything, everything), settings, draws, camera, mic, copied = false)

    @Test
    fun `camera and microphone go quiet when they are off or cannot open`() {
        fun active(state: NoiseRngUiState, s: NoiseSource) = state.sources.single { it.source == s }.active
        assertTrue(active(reduce(), NoiseSource.CAMERA))
        assertFalse(active(reduce(camera = on.copy(permitted = false)), NoiseSource.CAMERA))
        assertFalse(active(reduce(mic = on.copy(wanted = false)), NoiseSource.MIC))
        assertFalse(active(reduce(mic = on.copy(failed = true)), NoiseSource.MIC))
        assertTrue(active(reduce(camera = on.copy(wanted = false)), NoiseSource.GYROSCOPE))
    }

    @Test
    fun `the panel shows the latest result of the current mode`() {
        val coin = result(2, DrawRequest.Coin, listOf(1))
        val number = result(1, DrawRequest.Integer(1, 100), listOf(47))
        val draws = DrawState(listOf(coin, number), null)
        val state = reduce(draws = draws)
        assertEquals(number, state.result)
        assertEquals(2, state.drawCount)
        assertEquals(coin, reduce(NoiseSettings(mode = NoiseMode.COIN), draws).result)
        assertNull(reduce(NoiseSettings(mode = NoiseMode.HEX), draws).result)
    }

    @Test
    fun `moving one end past the other drags it along`() {
        val s = NoiseSettings(min = 1, max = 100)
        assertEquals(NoiseSettings(min = 200, max = 200), s.withMin(200))
        assertEquals(NoiseSettings(min = -3, max = -3), s.withMax(-3))
        assertEquals(NoiseParams.INT_LIMIT, s.withMax(Int.MAX_VALUE).max)
    }

    @Test
    fun `count follows a range that got smaller`() {
        val s = NoiseSettings(min = 1, max = 100, count = 8).withMax(3)
        assertEquals(3, s.effectiveCount)
        assertEquals(DrawRequest.Integer(1, 3, 3), s.request)
        // 范围放大以后还是原来选的个数
        assertEquals(8, s.withMax(50).effectiveCount)
    }

    @Test
    fun `copied text is plain ascii`() {
        assertEquals("-3, 5", NoiseRngReducer.copyText(result(1, DrawRequest.Integer(-5, 5, 2), listOf(-3, 5))))
        assertEquals("ff00", NoiseRngReducer.copyText(result(1, DrawRequest.Hex(8), listOf(255, 0))))
        assertEquals("210", NoiseRngReducer.copyText(result(1, DrawRequest.Password(6, PasswordCharset.DIGITS), listOf(2, 1, 0))))
        assertNull(NoiseRngReducer.copyText(result(1, DrawRequest.Coin, listOf(1))))
    }
}
