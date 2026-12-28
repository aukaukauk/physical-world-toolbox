package dev.toolbox.feature.audiocheck

import android.media.AudioDeviceInfo
import android.media.MicrophoneInfo
import dev.toolbox.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicSpecFormatTest {

    private val unknown = MicSpec.UNKNOWN_FLOAT

    private fun spec(type: Int = AudioDeviceInfo.TYPE_BUILTIN_MIC) = MicSpec.of(
        type = type,
        location = MicrophoneInfo.LOCATION_UNKNOWN,
        directionality = MicrophoneInfo.DIRECTIONALITY_UNKNOWN,
        x = unknown,
        y = unknown,
        z = unknown,
        sensitivity = unknown,
        maxSpl = unknown,
        minSpl = unknown,
        responsePoints = 0,
    )

    @Test
    fun `unknown values become missing`() {
        val mic = spec()
        assertNull(mic.location)
        assertNull(mic.directionality)
        assertNull(mic.sensitivityDbfs)
        assertNull(mic.maxSplDb)
        assertNull(mic.minSplDb)
        assertNull(mic.responsePoints)
        assertNull(MicSpecFormat.location(mic.location))
        assertNull(MicSpecFormat.directionality(mic.directionality))
        assertNull(MicSpecFormat.position(mic.x, mic.y, mic.z))
        assertNull(MicSpecFormat.decibels(mic.sensitivityDbfs))
    }

    @Test
    fun `known values are kept and formatted`() {
        val mic = MicSpec.of(
            type = AudioDeviceInfo.TYPE_BUILTIN_MIC,
            location = MicrophoneInfo.LOCATION_MAINBODY,
            directionality = MicrophoneInfo.DIRECTIONALITY_OMNI,
            x = 0.012f,
            y = 0.15f,
            z = -0.0004f,
            sensitivity = -37f,
            maxSpl = 132.5f,
            minSpl = 28.44f,
            responsePoints = 46,
        )
        assertEquals(R.string.audiocheck_location_mainbody, MicSpecFormat.location(mic.location))
        assertEquals(R.string.audiocheck_dir_omni, MicSpecFormat.directionality(mic.directionality))
        assertEquals("0.012, 0.150, 0.000", MicSpecFormat.position(mic.x, mic.y, mic.z))
        assertEquals("−37.0", MicSpecFormat.decibels(mic.sensitivityDbfs))
        assertEquals("132.5", MicSpecFormat.decibels(mic.maxSplDb))
        assertEquals("28.4", MicSpecFormat.decibels(mic.minSplDb))
        assertEquals(46, mic.responsePoints)
        assertEquals("−0.250, 0.000, 1.000", MicSpecFormat.position(-0.25f, 0f, 1f))
    }

    @Test
    fun `location directionality and type have their own words`() {
        assertEquals(R.string.audiocheck_location_movable, MicSpecFormat.location(MicrophoneInfo.LOCATION_MAINBODY_MOVABLE))
        assertEquals(R.string.audiocheck_location_peripheral, MicSpecFormat.location(MicrophoneInfo.LOCATION_PERIPHERAL))
        assertEquals(R.string.audiocheck_dir_bi, MicSpecFormat.directionality(MicrophoneInfo.DIRECTIONALITY_BI_DIRECTIONAL))
        assertEquals(R.string.audiocheck_dir_cardioid, MicSpecFormat.directionality(MicrophoneInfo.DIRECTIONALITY_CARDIOID))
        assertEquals(R.string.audiocheck_dir_hyper, MicSpecFormat.directionality(MicrophoneInfo.DIRECTIONALITY_HYPER_CARDIOID))
        assertEquals(R.string.audiocheck_dir_super, MicSpecFormat.directionality(MicrophoneInfo.DIRECTIONALITY_SUPER_CARDIOID))
        assertEquals(R.string.audiocheck_type_builtin, MicSpecFormat.type(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertEquals(R.string.audiocheck_type_wired, MicSpecFormat.type(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals(R.string.audiocheck_type_usb, MicSpecFormat.type(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertEquals(R.string.audiocheck_type_bluetooth, MicSpecFormat.type(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals(R.string.audiocheck_type_telephony, MicSpecFormat.type(AudioDeviceInfo.TYPE_TELEPHONY))
        assertEquals(R.string.audiocheck_type_other, MicSpecFormat.type(9_999))
        assertNull(MicSpecFormat.location(42))
    }

    @Test
    fun `built-in microphones are counted, a missing or empty list counts as unknown`() {
        val list = listOf(spec(), spec(), spec(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals(2, MicSpecFormat.builtInCount(list))
        assertEquals(0, MicSpecFormat.builtInCount(listOf(spec(AudioDeviceInfo.TYPE_TELEPHONY))))
        assertNull(MicSpecFormat.builtInCount(emptyList()))
        assertNull(MicSpecFormat.builtInCount(null))
        val hardware = AcousticHardware(list, null, null, null, null, null, lowLatency = false, proAudio = false)
        assertEquals(2, hardware.builtInMicCount)
        assertFalse(hardware.microphonesMissing)
        assertTrue(hardware.copy(microphones = emptyList()).microphonesMissing)
        assertTrue(hardware.copy(microphones = null).microphonesMissing)
    }

    @Test
    fun `system properties parse to flags and positive numbers`() {
        assertEquals(true, MicSpecFormat.parseFlag("true"))
        assertEquals(false, MicSpecFormat.parseFlag("false"))
        assertEquals(true, MicSpecFormat.parseFlag(" TRUE "))
        assertNull(MicSpecFormat.parseFlag(null))
        assertNull(MicSpecFormat.parseFlag("yes"))
        assertEquals(48_000, MicSpecFormat.parsePositiveInt("48000"))
        assertNull(MicSpecFormat.parsePositiveInt("0"))
        assertNull(MicSpecFormat.parsePositiveInt("-1"))
        assertNull(MicSpecFormat.parsePositiveInt("abc"))
        assertNull(MicSpecFormat.parsePositiveInt(null))
    }

    private fun at(x: Float, y: Float, z: Float = 0.005f) = MicSpec.of(
        type = AudioDeviceInfo.TYPE_BUILTIN_MIC,
        location = MicrophoneInfo.LOCATION_MAINBODY,
        directionality = MicrophoneInfo.DIRECTIONALITY_OMNI,
        x = x, y = y, z = z,
        sensitivity = unknown, maxSpl = unknown, minSpl = unknown, responsePoints = 0,
    )

    @Test
    fun `microphone spots follow the coordinates`() {
        assertEquals(MicSide.BOTTOM, MicSpecFormat.spot(at(0.035f, 0.002f), 0.07f, 0.15f)?.side)
        assertEquals(MicSide.MIDDLE, MicSpecFormat.spot(at(0.035f, 0.075f), 0.07f, 0.15f)?.side)
        assertEquals(MicSide.TOP, MicSpecFormat.spot(at(0.035f, 0.149f), 0.07f, 0.15f)?.side)
        // 屏幕比机身小一圈：超出一点夹到边上
        assertEquals(MicSpot(1f, 1f), MicSpecFormat.spot(at(0.074f, 0.158f), 0.07f, 0.15f))
    }

    @Test
    fun `missing or implausible coordinates give no spot`() {
        assertNull(MicSpecFormat.spot(at(unknown, unknown, unknown), 0.07f, 0.15f))
        assertNull(MicSpecFormat.spot(at(0f, 0f, 0f), 0.07f, 0.15f))
        // 按毫米填的
        assertNull(MicSpecFormat.spot(at(35f, 2f), 0.07f, 0.15f))
        assertNull(MicSpecFormat.spot(at(0.035f, 0.002f), 0f, 0f))
    }

    @Test
    fun `only built-in microphones are listed on the page`() {
        val list = listOf(at(0.03f, 0.01f), spec(AudioDeviceInfo.TYPE_USB_DEVICE), at(0.03f, 0.14f))
        assertEquals(listOf(list[0], list[2]), MicSpecFormat.builtIn(list))
        assertEquals(emptyList<MicSpec>(), MicSpecFormat.builtIn(null))
    }
}
