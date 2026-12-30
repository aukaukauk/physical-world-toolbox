package dev.toolbox.feature.sound

import dev.toolbox.core.source.audio.MicAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** 以前存下的校准偏移：读出来以后按音源作用到读数上。 */
class SoundCalibrationTest {

    private val un = MicAudioSource.UNPROCESSED
    private val vr = MicAudioSource.VOICE_RECOGNITION

    @Test
    fun offsetsAreZeroUntilLoaded() {
        val calibration = SoundCalibration { mapOf(un to -12.5f) }
        assertFalse(calibration.loaded.value)
        assertEquals(0f, calibration.offset(un), 0f)
        calibration.load()
        assertTrue(calibration.loaded.value)
        assertEquals(-12.5f, calibration.offset(un), 0f)
        // 另一个音源不受影响：「未处理」打不开、退回「语音识别」时不能用「未处理」的偏移
        assertEquals(0f, calibration.offset(vr), 0f)
    }

    /** 像 ViewModel 一样：每帧之前按这一帧的音源取偏移。 */
    private fun levelOf(source: MicAudioSource, calibration: SoundCalibration): Float {
        val rate = 48_000
        val tone = FloatArray(rate / 2) { (10.0.pow(-40.0 / 20) * sqrt(2.0) * sin(2 * PI * 1000.0 * it / rate)).toFloat() }
        val analyzer = SoundAnalyzer()
        var last: SoundMeasurement? = null
        for (i in tone.indices step rate / 50) {
            analyzer.userCalibrationDb = calibration.offset(source)
            last = analyzer.process(tone.copyOfRange(i, i + rate / 50), rate, source) ?: last
        }
        return last!!.levelDb!!
    }

    @Test
    fun eachFrameUsesItsOwnSourcesOffset() {
        val calibration = SoundCalibration { mapOf(un to -3f) }.apply { load() }
        assertEquals(-40f + 129.99f - 3f, levelOf(un, calibration), 0.05f)
        // 退回「语音识别」：没校准过，只按它自己的标称偏移
        assertEquals(-40f + 112.35f, levelOf(vr, calibration), 0.05f)
    }
}
