package dev.toolbox.feature.satpass

import android.content.Context
import androidx.core.content.edit

/** 存下来的根数：原文（已经截到上限）、选中的那颗的编号、上次下载成功的时刻（没下载过为 null）。 */
internal data class StoredElements(val text: String, val selected: Int?, val downloadedAt: Long?)

/** 记住下载、粘贴、导入的根数：一天之内再打开不用重新下载，没有网络时也能接着用。 */
internal interface TleStore {
    /** 没存过时为 null。会读磁盘，不要在主线程上调。 */
    fun load(): StoredElements?

    fun save(text: String, selected: Int?, downloadedAt: Long?)

    fun saveSelection(selected: Int)
}

/** 存在本工具自己的 SharedPreferences 里。几十颗星的原文只有几十 KB。 */
internal class PreferencesTleStore(context: Context) : TleStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后的写入不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun load(): StoredElements? {
        val text = prefs.getString(KEY_TEXT, null) ?: return null
        val selected = if (prefs.contains(KEY_SELECTED)) prefs.getInt(KEY_SELECTED, 0) else null
        val downloadedAt = if (prefs.contains(KEY_DOWNLOADED)) prefs.getLong(KEY_DOWNLOADED, 0L) else null
        return StoredElements(text, selected, downloadedAt)
    }

    // apply()：内存里立刻生效，写盘在后台
    override fun save(text: String, selected: Int?, downloadedAt: Long?) = prefs.edit {
        putString(KEY_TEXT, text)
        if (selected != null) putInt(KEY_SELECTED, selected) else remove(KEY_SELECTED)
        if (downloadedAt != null) putLong(KEY_DOWNLOADED, downloadedAt) else remove(KEY_DOWNLOADED)
    }

    override fun saveSelection(selected: Int) = prefs.edit { putInt(KEY_SELECTED, selected) }

    private companion object {
        const val PREFS_NAME = "satpass"
        const val KEY_TEXT = "elements"
        const val KEY_SELECTED = "selected"
        const val KEY_DOWNLOADED = "downloaded_at"
    }
}
