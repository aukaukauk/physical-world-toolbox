package dev.toolbox.feature.search

import android.content.Context
import androidx.core.content.edit

/** 记住搜过的词，离开页面、退出应用后还在。 */
interface SearchHistoryStore {
    /** 最近的在前。会读磁盘，不要在主线程上调。 */
    fun load(): List<String>

    fun save(history: List<String>)
}

/** 存在搜索页自己的 SharedPreferences 里，一行一个词（输入框是单行的，词里没有换行）。 */
class PreferencesSearchHistoryStore(context: Context) : SearchHistoryStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：load() 在后台线程上调，之后 save() 不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences("search", Context.MODE_PRIVATE) }

    override fun load(): List<String> = prefs.getString(KEY_HISTORY, null).orEmpty().lines().filter(String::isNotBlank)

    // apply()：内存里立刻生效，写盘在后台
    override fun save(history: List<String>) = prefs.edit { putString(KEY_HISTORY, history.joinToString("\n")) }

    private companion object {
        const val KEY_HISTORY = "history"
    }
}

/** 最多记这么多个词。 */
const val SEARCH_HISTORY_MAX = 12

/** 把 [query] 记到最前面；以前搜过的（不分大小写）挪上来，不重复记。空白的不记。 */
fun List<String>.withSearched(query: String): List<String> {
    val word = query.trim()
    if (word.isEmpty()) return this
    return (listOf(word) + filterNot { it.equals(word, ignoreCase = true) }).take(SEARCH_HISTORY_MAX)
}
