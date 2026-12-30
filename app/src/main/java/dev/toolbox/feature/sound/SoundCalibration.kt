package dev.toolbox.feature.sound

import android.content.Context
import dev.toolbox.core.source.audio.MicAudioSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 用户校准偏移的存储：每个音源一个数（dB）。两个音源的灵敏度不同（标称差约 17.6 dB），
 * 一个音源校准出来的偏移不能用到另一个上：例如「未处理」打不开、退回「语音识别」时，要用「语音识别」自己的偏移。
 */
fun interface SoundCalibrationStore {
    /** 读出全部音源的偏移；没存过的音源不在表里（等于 0）。可能读磁盘，不要在主线程上调。 */
    fun load(): Map<MicAudioSource, Float>
}

/** 存在本机的 SharedPreferences 里，清除 app 数据时一起清掉。现在没有改偏移的入口，只读以前存下的。 */
class PreferencesCalibrationStore(context: Context) : SoundCalibrationStore {
    private val appContext = context.applicationContext

    override fun load(): Map<MicAudioSource, Float> {
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return MicAudioSource.entries.associateWith { prefs.getFloat("offset_db.${it.name}", 0f) }.filterValues { it != 0f }
    }

    private companion object {
        const val PREFS_NAME = "sound_calibration"
    }
}

/**
 * 校准偏移，按音源分别记。
 *
 * [load] 之前偏移都当 0；页面等 [loaded] 之后才开始测量，所以读数不会先跳一下未校准的值。
 */
class SoundCalibration(private val store: SoundCalibrationStore) {
    @Volatile
    private var offsets: Map<MicAudioSource, Float> = emptyMap()
    private val loadedFlow = MutableStateFlow(false)

    /** 存的偏移已经读出来了。 */
    val loaded: StateFlow<Boolean> = loadedFlow.asStateFlow()

    /** 从 [store] 读出存的偏移（可能读磁盘，在后台线程上调）。 */
    fun load() {
        offsets = store.load()
        loadedFlow.value = true
    }

    /** [source] 的用户偏移（dB），没校准为 0。 */
    fun offset(source: MicAudioSource): Float = offsets[source] ?: 0f
}
