package dev.toolbox.feature.audiocheck

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MicrophoneInfo
import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.core.fixed
import java.util.Locale
import kotlin.math.abs

/**
 * 系统清单里的一颗麦克风。「未知」已经换成 null（[of]）；坐标保留原始的三个分量，是不是未知由 [MicSpecFormat.position] 判断。
 *
 * @property type 设备类型（`AudioDeviceInfo.TYPE_*`）。
 * @property location 位置（`MicrophoneInfo.LOCATION_*`）；未知为 null。
 * @property directionality 指向性（`MicrophoneInfo.DIRECTIONALITY_*`）；未知为 null。
 * @property sensitivityDbfs 1 kHz、94 dB SPL 时的输出电平（dBFS）。
 * @property maxSplDb 最大声压级（dB SPL，1 kHz）。
 * @property minSplDb 最小声压级（本底噪声，dB SPL，1 kHz）。
 * @property responsePoints 厂商给的频响曲线有几个点；没给为 null。
 */
data class MicSpec(
    val type: Int,
    val location: Int?,
    val directionality: Int?,
    val x: Float,
    val y: Float,
    val z: Float,
    val sensitivityDbfs: Float?,
    val maxSplDb: Float?,
    val minSplDb: Float?,
    val responsePoints: Int?,
) {
    companion object {
        /** 系统各「未知」常量的值（灵敏度、声压级、坐标分量都是 −Float.MAX_VALUE）。 */
        const val UNKNOWN_FLOAT = -Float.MAX_VALUE

        /** 由系统给的原始值建一条，「未知」换成 null。纯函数。 */
        fun of(
            type: Int,
            location: Int,
            directionality: Int,
            x: Float,
            y: Float,
            z: Float,
            sensitivity: Float,
            maxSpl: Float,
            minSpl: Float,
            responsePoints: Int,
        ): MicSpec = MicSpec(
            type = type,
            location = location.takeIf { it != MicrophoneInfo.LOCATION_UNKNOWN },
            directionality = directionality.takeIf { it != MicrophoneInfo.DIRECTIONALITY_UNKNOWN },
            x = x,
            y = y,
            z = z,
            sensitivityDbfs = sensitivity.takeIf { it != UNKNOWN_FLOAT && it.isFinite() },
            maxSplDb = maxSpl.takeIf { it != UNKNOWN_FLOAT && it.isFinite() },
            minSplDb = minSpl.takeIf { it != UNKNOWN_FLOAT && it.isFinite() },
            responsePoints = responsePoints.takeIf { it > 0 },
        )
    }
}

/**
 * 系统和厂商对这台手机声学硬件的描述（不打开硬件、不出声）。
 *
 * @property microphones 系统的麦克风清单；接口抛了异常为 null。可能是空表，也可能每一项都是「厂商未提供」。
 * @property micNearUltrasound 系统是否声明麦克风支持近超声；属性读不到为 null。
 * @property speakerNearUltrasound 同上，扬声器。
 * @property unprocessed 是否支持「未处理」音源。
 * @property outputSampleRate 输出的原生采样率（Hz）。
 * @property outputFramesPerBuffer 输出的原生缓冲（帧）。
 */
data class AcousticHardware(
    val microphones: List<MicSpec>?,
    val micNearUltrasound: Boolean?,
    val speakerNearUltrasound: Boolean?,
    val unprocessed: Boolean?,
    val outputSampleRate: Int?,
    val outputFramesPerBuffer: Int?,
    val lowLatency: Boolean,
    val proAudio: Boolean,
) {
    /** 清单读不到或是空表：页面上麦克风那几块换成一行说明。 */
    val microphonesMissing: Boolean get() = microphones.isNullOrEmpty()

    /** 内置麦克风几颗；清单读不到或是空表为 null。 */
    val builtInMicCount: Int? get() = MicSpecFormat.builtInCount(microphones)
}

/**
 * 读系统的声学硬件信息。只有这个类碰 Android 接口；[read] 有跨进程的阻塞调用，放在 IO 线程上调。
 * 麦克风清单的接口文档没写要不要录音权限，所以读不到时页面在拿到权限后再读一次。
 */
class AcousticHardwareReader(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)

    fun read(): AcousticHardware {
        val am = audioManager
        val microphones = am?.let { manager ->
            // 文档写的是 IOException；有没有机型抛别的不确定，一并接住
            runCatching { manager.microphones.map(::toSpec) }.getOrNull()
        }
        val pm = appContext.packageManager
        return AcousticHardware(
            microphones = microphones,
            micNearUltrasound = MicSpecFormat.parseFlag(property(AudioManager.PROPERTY_SUPPORT_MIC_NEAR_ULTRASOUND)),
            speakerNearUltrasound = MicSpecFormat.parseFlag(property(AudioManager.PROPERTY_SUPPORT_SPEAKER_NEAR_ULTRASOUND)),
            unprocessed = MicSpecFormat.parseFlag(property(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)),
            outputSampleRate = MicSpecFormat.parsePositiveInt(property(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)),
            outputFramesPerBuffer = MicSpecFormat.parsePositiveInt(property(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)),
            lowLatency = runCatching { pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_LOW_LATENCY) }.getOrDefault(false),
            proAudio = runCatching { pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_PRO) }.getOrDefault(false),
        )
    }

    /** 媒体音量是不是 0（只读，不改音量）。读不到时当作不是。 */
    fun mediaVolumeIsZero(): Boolean =
        runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 }.getOrDefault(false)

    private fun property(name: String): String? = runCatching { audioManager?.getProperty(name) }.getOrNull()

    private fun toSpec(info: MicrophoneInfo): MicSpec {
        val position = info.position
        return MicSpec.of(
            type = info.type,
            location = info.location,
            directionality = info.directionality,
            x = position.x,
            y = position.y,
            z = position.z,
            sensitivity = info.sensitivity,
            maxSpl = info.maxSpl,
            minSpl = info.minSpl,
            responsePoints = runCatching { info.frequencyResponse.size }.getOrDefault(0),
        )
    }
}

/** 麦克风在机身正面的位置：从左往右、从下往上都是 0..1。 */
data class MicSpot(val x: Float, val y: Float) {
    val side: MicSide
        get() = when {
            y >= 2f / 3 -> MicSide.TOP
            y <= 1f / 3 -> MicSide.BOTTOM
            else -> MicSide.MIDDLE
        }
}

enum class MicSide(@StringRes val label: Int) {
    TOP(R.string.audiocheck_side_top),
    MIDDLE(R.string.audiocheck_side_middle),
    BOTTOM(R.string.audiocheck_side_bottom),
}

/** 麦克风信息的文字：枚举换成文案资源，数字格式化。null 表示「厂商未提供」。纯函数，单元测试覆盖。 */
object MicSpecFormat {
    private const val MINUS = '−'

    /** 页面上最多列几颗。 */
    const val MAX_LISTED = 8

    /** 系统属性「true」/「false」；别的值或没有为 null。 */
    fun parseFlag(value: String?): Boolean? = when (value?.trim()?.lowercase(Locale.ROOT)) {
        "true" -> true
        "false" -> false
        else -> null
    }

    /** 系统属性里的正整数；读不到或不是正数为 null。 */
    fun parsePositiveInt(value: String?): Int? = value?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    /** 内置麦克风几颗；清单读不到或是空表为 null。 */
    fun builtInCount(microphones: List<MicSpec>?): Int? =
        microphones?.takeIf { it.isNotEmpty() }?.count { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    @StringRes
    fun location(location: Int?): Int? = when (location) {
        MicrophoneInfo.LOCATION_MAINBODY -> R.string.audiocheck_location_mainbody
        MicrophoneInfo.LOCATION_MAINBODY_MOVABLE -> R.string.audiocheck_location_movable
        MicrophoneInfo.LOCATION_PERIPHERAL -> R.string.audiocheck_location_peripheral
        else -> null
    }

    @StringRes
    fun directionality(directionality: Int?): Int? = when (directionality) {
        MicrophoneInfo.DIRECTIONALITY_OMNI -> R.string.audiocheck_dir_omni
        MicrophoneInfo.DIRECTIONALITY_BI_DIRECTIONAL -> R.string.audiocheck_dir_bi
        MicrophoneInfo.DIRECTIONALITY_CARDIOID -> R.string.audiocheck_dir_cardioid
        MicrophoneInfo.DIRECTIONALITY_HYPER_CARDIOID -> R.string.audiocheck_dir_hyper
        MicrophoneInfo.DIRECTIONALITY_SUPER_CARDIOID -> R.string.audiocheck_dir_super
        else -> null
    }

    /** 设备类型；认不出的归「其他」。 */
    @StringRes
    fun type(type: Int): Int = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> R.string.audiocheck_type_builtin
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> R.string.audiocheck_type_wired
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY ->
            R.string.audiocheck_type_usb
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, TYPE_BLE_HEADSET -> R.string.audiocheck_type_bluetooth
        AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> R.string.audiocheck_type_line
        AudioDeviceInfo.TYPE_TELEPHONY -> R.string.audiocheck_type_telephony
        else -> R.string.audiocheck_type_other
    }

    /** 机身自带的麦克风，最多 [MAX_LISTED] 颗。 */
    fun builtIn(microphones: List<MicSpec>?): List<MicSpec> =
        microphones.orEmpty().filter { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }.take(MAX_LISTED)

    /**
     * 麦克风在机身正面的位置，机身大小用屏幕的 [width] × [height]（米）近似。
     * 没给坐标、三个分量全是 0（厂商没填）、或者落在机身外面很远（单位填错）时为 null。
     */
    fun spot(mic: MicSpec, width: Float, height: Float): MicSpot? {
        if (position(mic.x, mic.y, mic.z) == null || width <= 0f || height <= 0f) return null
        if (mic.x == MicSpec.UNKNOWN_FLOAT || mic.y == MicSpec.UNKNOWN_FLOAT) return null
        if (mic.x == 0f && mic.y == 0f && mic.z == 0f) return null
        val x = mic.x / width
        val y = mic.y / height
        if (x !in SPOT_RANGE || y !in SPOT_RANGE) return null
        return MicSpot(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
    }

    /** 屏幕比机身小一圈，超出一点还算在机身上。 */
    private val SPOT_RANGE = -0.2f..1.25f

    /** 坐标（米）：「0.012, 0.150, 0.004」；三个分量都是「未知」值时为 null。 */
    fun position(x: Float, y: Float, z: Float): String? {
        if (x == MicSpec.UNKNOWN_FLOAT && y == MicSpec.UNKNOWN_FLOAT && z == MicSpec.UNKNOWN_FLOAT) return null
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return null
        return listOf(x, y, z).joinToString(", ") { signed(it.toDouble(), 3) }
    }

    /** 一位小数，负号 U+2212；null 原样。 */
    fun decibels(value: Float?): String? = value?.let { signed(it.toDouble(), 1) }

    private fun signed(value: Double, decimals: Int): String {
        val text = fixed(abs(value), decimals)
        val zero = text.all { it == '0' || it == '.' }
        return if (value < 0 && !zero) "$MINUS$text" else text
    }

    // API 31 才有常量名，值是固定的
    private const val TYPE_BLE_HEADSET = 26
}
