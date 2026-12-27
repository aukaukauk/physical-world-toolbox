package dev.toolbox.feature.blescan.sim

import android.content.Context
import androidx.core.content.edit

/** 记住自定义的服务，离开页面、退出应用后还在。[load] 会读磁盘，不要在主线程上调。 */
interface SimStore {
    /** 从来没存过时为 null。 */
    fun load(): List<SimCharacteristic>?

    fun save(items: List<SimCharacteristic>)
}

/** 存在本工具自己的 SharedPreferences 里，写法见 [SimCodec]。 */
class PreferencesSimStore(context: Context) : SimStore {
    private val appContext = context.applicationContext
    private val prefs by lazy { appContext.getSharedPreferences("ble_sim", Context.MODE_PRIVATE) }

    override fun load(): List<SimCharacteristic>? = prefs.getString(KEY, null)?.let(SimCodec::decode)

    override fun save(items: List<SimCharacteristic>) = prefs.edit { putString(KEY, SimCodec.encode(items)) }

    private companion object {
        const val KEY = "custom"
    }
}
