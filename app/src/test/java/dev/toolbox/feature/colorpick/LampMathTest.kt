package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.Rgb
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LampMathTest {

    /** 假的传感器：四路（绿、红、蓝、全光）对红、绿、蓝三种光的响应，外加不经反射就漏进来的光。数字是编的。 */
    private val response = arrayOf(
        floatArrayOf(60f, 520f, 90f),
        floatArrayOf(400f, 110f, 30f),
        floatArrayOf(20f, 60f, 330f),
        floatArrayOf(300f, 330f, 260f),
    )
    private val leakLight = floatArrayOf(0.5f, 0.45f, 0.55f)

    private fun lit(reflect: FloatArray, r: Boolean = true, g: Boolean = true, b: Boolean = true, power: Float = 1f): FloatArray {
        val on = booleanArrayOf(r, g, b)
        return FloatArray(CHANNELS) { c ->
            var sum = 0f
            for (l in 0..2) if (on[l]) sum += response[c][l] * (reflect[l] + leakLight[l])
            sum * power
        }
    }

    private fun round(reflect: FloatArray) = LampRound(
        white = lit(reflect),
        red = lit(reflect, g = false, b = false),
        green = lit(reflect, r = false, b = false),
        blue = lit(reflect, r = false, g = false),
    )

    private val nothing = floatArrayOf(0f, 0f, 0f)
    private val paper = floatArrayOf(1f, 1f, 1f)
    private val calibration = LampCalibration.of(round(nothing), round(paper))!!

    @Test
    fun `one white flash gives back the reflectance of every light`() {
        for (color in listOf(paper, nothing, floatArrayOf(0.8f, 0.1f, 0.05f), floatArrayOf(0.09f, 0.02f, 0.08f))) {
            assertArrayEquals(color, calibration.reflectance(lit(color)), 0.002f)
        }
    }

    @Test
    fun `screen brightness comes from the leak alone and refuses a covered glass`() {
        assertTrue(calibration.brightness(lit(nothing), clear = false)!!.all { abs(it - 1f) < 1e-4f })
        assertTrue(calibration.brightness(lit(nothing, power = 2.4f), clear = false)!!.all { abs(it - 2.4f) < 1e-3f })
        assertNull(calibration.brightness(lit(floatArrayOf(0.4f, 0.1f, 0.1f)), clear = false))
        assertNull(calibration.brightness(FloatArray(CHANNELS), clear = true))
        // 暗屏偏色：知道没盖东西才算数
        val tinted = lit(nothing, power = 0.2f).also { it[2] *= 0.92f }
        assertNull(calibration.brightness(tinted, clear = false))
        assertNotNull(calibration.brightness(tinted, clear = true))
        assertFalse(calibration.tooDim(tinted))
        assertTrue(calibration.tooDim(lit(nothing, power = 0.05f)))
    }

    @Test
    fun `calibration with the paper arriving half way is refused`() {
        val bare = round(nothing)
        val late = round(paper).let { LampRound(FloatArray(CHANNELS) { c -> bare.white[c] * 1.6f }, it.red, it.green, it.blue) }
        assertNull(LampCalibration.of(bare, late))
    }

    @Test
    fun `calibration without paper is refused`() {
        assertNull(LampCalibration.of(round(nothing), round(nothing)))
        assertNull(LampCalibration.of(round(nothing), round(floatArrayOf(0.1f, 0.1f, 0.1f))))
        assertNotNull(LampCalibration.of(round(nothing), round(floatArrayOf(0.7f, 0.7f, 0.7f))))
    }

    @Test
    fun `calibration survives being saved and broken text is ignored`() {
        val back = LampCalibration.decode(calibration.encode())!!
        val color = floatArrayOf(0.3f, 0.6f, 0.2f)
        assertArrayEquals(calibration.reflectance(lit(color)), back.reflectance(lit(color)), 1e-4f)
        for (text in listOf(null, "", "1,2,3,4", calibration.encode().dropLast(3).substringBeforeLast(','), calibration.encode().replaceFirst("5", "x"))) {
            assertNull(text, LampCalibration.decode(text))
        }
    }

    @Test
    fun `linear reflectance becomes sRGB and brighter than paper keeps its hue`() {
        assertEquals(Rgb(255, 255, 255), reflectanceToRgb(floatArrayOf(1f, 1f, 1f)))
        assertEquals(Rgb(0, 0, 0), reflectanceToRgb(floatArrayOf(-0.02f, 0f, 0f)))
        assertEquals(Rgb(188, 188, 188), reflectanceToRgb(floatArrayOf(0.5f, 0.5f, 0.5f)))
        assertEquals(Rgb(255, 188, 0), reflectanceToRgb(floatArrayOf(2f, 1f, 0f)))
    }

    @Test
    fun `raw data in another layout is refused`() {
        val good = floatArrayOf(10f, 20f, 30f, 40f, 1f, 2f, 3f, 4f, 11f, 22f, 33f, 44f, 0f, 0f, 0f, 0f)
        assertArrayEquals(floatArrayOf(11f, 22f, 33f, 44f), rawChannels(good), 0f)
        assertNull(rawChannels(good.copyOf(10)))
        assertNull(rawChannels(good.copyOf().also { it[9] = 90f }))
        assertNull(rawChannels(good.copyOf().also { it[8] = Float.NaN }))
    }

    @Test
    fun `median ignores one stray reading`() {
        val rows = listOf(10f, 11f, 900f).map { v -> FloatArray(CHANNELS) { v } }
        assertArrayEquals(FloatArray(CHANNELS) { 11f }, channelMedian(rows), 0f)
        assertArrayEquals(FloatArray(CHANNELS) { 10.5f }, channelMedian(rows.take(2)), 0f)
    }
}
