package dev.toolbox.core.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import dev.toolbox.R
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart

/** 声音从哪里出来。工具页「输出」一格显示它的名称。 */
enum class OutputRoute(@StringRes val label: Int) {
    /** 手机自带的扬声器。 */
    SPEAKER(R.string.audio_route_speaker),

    /** 听筒（打电话时贴耳朵的那个）。媒体声音一般不走这里。 */
    EARPIECE(R.string.audio_route_earpiece),

    /** 有线耳机、USB 耳机、USB 声卡。 */
    WIRED(R.string.audio_route_wired),

    /** 蓝牙耳机、音箱、助听器：有几十到几百毫秒的延迟，编码会压缩高频。 */
    BLUETOOTH(R.string.audio_route_bluetooth),

    /** HDMI、投屏、车机等其他设备。 */
    OTHER(R.string.audio_route_other),
    ;

    /** 声音离开了手机（耳机、蓝牙、外接设备）。 */
    val external: Boolean get() = this == WIRED || this == BLUETOOTH || this == OTHER

    companion object {
        /** 系统的设备类型 → 输出位置。纯函数，单元测试覆盖。 */
        fun fromDeviceType(type: Int): OutputRoute = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, TYPE_BUILTIN_SPEAKER_SAFE -> SPEAKER
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> EARPIECE
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE,
            -> WIRED
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_HEARING_AID,
            TYPE_BLE_HEADSET, TYPE_BLE_SPEAKER, TYPE_BLE_BROADCAST,
            -> BLUETOOTH
            else -> OTHER
        }

        /**
         * 不知道实际走哪条路时，按已连接的输出设备猜：蓝牙 > 有线 > 扬声器（系统给媒体声音选路的大致优先级）。
         * 纯函数，单元测试覆盖。
         */
        fun guess(deviceTypes: Collection<Int>): OutputRoute {
            val routes = deviceTypes.map(::fromDeviceType)
            return when {
                BLUETOOTH in routes -> BLUETOOTH
                WIRED in routes -> WIRED
                else -> SPEAKER
            }
        }

        // API 30 / 31 / 33 才有常量名，值是固定的
        private const val TYPE_BUILTIN_SPEAKER_SAFE = 24
        private const val TYPE_BLE_HEADSET = 26
        private const val TYPE_BLE_SPEAKER = 27
        private const val TYPE_BLE_BROADCAST = 30
    }
}

/**
 * 媒体声音现在会从哪里出来：插拔耳机、连上蓝牙时更新。不需要权限，不出声。
 *
 * Android 13 起问系统「媒体声音的设备」（`getAudioDevicesForAttributes`），更早的系统按已连接的设备猜（[OutputRoute.guess]）。
 * 正在播放时以 [AudioOutputState.Playing.route]（`AudioTrack` 实际的路由）为准。
 *
 * 问一次要等音频服务回话，放在后台线程上：页面刚打开就要问，不能让主线程等着。
 */
fun observeOutputRoute(context: Context): Flow<OutputRoute> = callbackFlow<AudioManager?> {
    val audioManager = context.getSystemService(AudioManager::class.java)
    // 这里只说「该问一次了」，下面才问；连着来几次（一登记系统就会报一遍已有的设备）只问最后一次
    val callback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            trySend(audioManager)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            trySend(audioManager)
        }
    }
    trySend(audioManager)
    audioManager?.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
    awaitClose { audioManager?.unregisterAudioDeviceCallback(callback) }
}
    .conflate()
    .map { if (it == null) OutputRoute.SPEAKER else currentRoute(it) }
    .flowOn(Dispatchers.IO)
    .distinctUntilChanged()

/**
 * 同 [observeOutputRoute]，问到之前先给上次的结果（第一次是扬声器），界面状态不用等它。
 *
 * 回到页面时会重新问一遍，中间隔着一次音频服务回话。这段时间按扬声器算的话，连着耳机时提示条会收起又弹出来。
 */
fun outputRouteOrLast(context: Context): Flow<OutputRoute> {
    val last = AtomicReference(OutputRoute.SPEAKER)
    return observeOutputRoute(context).onEach { last.set(it) }.onStart { emit(last.get()) }
}

private fun currentRoute(audioManager: AudioManager): OutputRoute {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val devices = runCatching { audioManager.getAudioDevicesForAttributes(attributes) }.getOrNull()
        devices?.firstOrNull()?.let { return OutputRoute.fromDeviceType(it.type) }
    }
    return guessRoute(audioManager)
}

/** 问不到声音实际走哪时，按连着的输出设备猜。 */
internal fun guessRoute(audioManager: AudioManager?): OutputRoute {
    val outputs = runCatching { audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull().orEmpty()
    return OutputRoute.guess(outputs.map { it.type })
}
