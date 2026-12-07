package dev.toolbox.feature.colorpick

import android.content.Context
import androidx.core.content.edit
import dev.toolbox.core.camera.Rgb

/** 记住取色历史，离开页面、退出应用后还在。 */
interface ColorHistoryStore {
    /** 最新的在前。会读磁盘，不要在主线程上调。 */
    fun load(): List<Rgb>

    fun save(history: List<Rgb>)
}

/** 存在本工具自己的 SharedPreferences 里，一个字符串（写法见 [ColorPickMath.encodeHistory]）。 */
class PreferencesColorHistoryStore(context: Context) : ColorHistoryStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后 save() 不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun load(): List<Rgb> = ColorPickMath.decodeHistory(prefs.getString(KEY_HISTORY, null))

    // apply()：内存里立刻生效，写盘在后台
    override fun save(history: List<Rgb>) = prefs.edit { putString(KEY_HISTORY, ColorPickMath.encodeHistory(history)) }

    private companion object {
        const val PREFS_NAME = "color_picker"
        const val KEY_HISTORY = "history"
    }
}
