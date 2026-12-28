package dev.toolbox.feature.audiocheck

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SoundCheckCodecTest {

    private val result = ResponseResult(
        bands = listOf(
            BandLevel(220.0, 246.94, -12.345678901234567, 31.5, valid = true),
            BandLevel(246.94, 277.18, null, Double.NEGATIVE_INFINITY, valid = false),
            BandLevel(277.18, 311.13, 0.0, Double.POSITIVE_INFINITY, valid = true),
        ),
        upperLimitHz = 18_500.0,
        nearUltrasoundDb = null,
        highDb = -6.25,
        clipped = false,
        gated = true,
    )

    @Test
    fun `a result survives the round trip`() {
        assertEquals(result, SoundCheckCodec.decode(SoundCheckCodec.encode(result)))
        val empty = result.copy(bands = emptyList(), upperLimitHz = null, highDb = null, clipped = true, gated = false)
        assertEquals(empty, SoundCheckCodec.decode(SoundCheckCodec.encode(empty)))
    }

    @Test
    fun `damaged or unknown text is dropped as a whole`() {
        val text = SoundCheckCodec.encode(result)
        assertNull(SoundCheckCodec.decode(""))
        assertNull(SoundCheckCodec.decode(text.substringBeforeLast('\n')))
        assertNull(SoundCheckCodec.decode(text.dropLast(2)))
        assertNull(SoundCheckCodec.decode("2" + text.drop(1)))
        assertNull(SoundCheckCodec.decode(text.replace("31.5", "x")))
    }
}
