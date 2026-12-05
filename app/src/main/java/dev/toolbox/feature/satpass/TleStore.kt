package dev.toolbox.feature.satpass

import android.content.Context
import androidx.core.content.edit

/** 存下来的根数：原文（已经截到上限）和选中的那颗的编号。 */
internal data class StoredElements(val text: String, val selected: Int?)

/** 记住用户粘贴 / 导入的根数，下次打开页面不用再粘一遍。 */
internal interface TleStore {
    /** 没存过时为 null。会读磁盘，不要在主线程上调。 */
    fun load(): StoredElements?

    fun save(text: String, selected: Int?)

    fun saveSelection(selected: Int)

    fun clear()
}

/** 存在本工具自己的 SharedPreferences 里。几十颗星的原文只有几十 KB。 */
internal class PreferencesTleStore(context: Context) : TleStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后的写入不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun load(): StoredElements? {
        val text = prefs.getString(KEY_TEXT, null) ?: return null
        val selected = if (prefs.contains(KEY_SELECTED)) prefs.getInt(KEY_SELECTED, 0) else null
        return StoredElements(text, selected)
    }

    // apply()：内存里立刻生效，写盘在后台
    override fun save(text: String, selected: Int?) = prefs.edit {
        putString(KEY_TEXT, text)
        if (selected != null) putInt(KEY_SELECTED, selected) else remove(KEY_SELECTED)
    }

    override fun saveSelection(selected: Int) = prefs.edit { putInt(KEY_SELECTED, selected) }

    override fun clear() = prefs.edit { clear() }

    private companion object {
        const val PREFS_NAME = "satpass"
        const val KEY_TEXT = "elements"
        const val KEY_SELECTED = "selected"
    }
}
