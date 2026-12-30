package dev.toolbox.feature.textboard

import android.content.Context
import androidx.core.content.edit

/** 记住常用语和展示用的配色，离开页面、退出应用后还在。读的两个会读磁盘，不要在主线程上调。 */
interface TextBoardStore {
    /** 最新的在前。从来没存过时为 null（用自带的几句），删光了是空列表。 */
    fun loadPhrases(): List<String>?

    fun savePhrases(phrases: List<String>)

    /** 上次选的配色（[BoardPalette] 的名字）；没选过时为 null。 */
    fun loadPalette(): String?

    fun savePalette(name: String)
}

/** 存在本工具自己的 SharedPreferences 里；常用语是一个字符串（写法见 [PhraseCodec]）。 */
class PreferencesTextBoardStore(context: Context) : TextBoardStore {
    private val appContext = context.applicationContext

    // 第一次用到时才打开文件：读在后台线程上调，之后存的时候不再等磁盘
    private val prefs by lazy { appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun loadPhrases(): List<String>? = prefs.getString(KEY_PHRASES, null)?.let(PhraseCodec::decode)

    // apply()：内存里立刻生效，写盘在后台
    override fun savePhrases(phrases: List<String>) = prefs.edit { putString(KEY_PHRASES, PhraseCodec.encode(phrases)) }

    override fun loadPalette(): String? = prefs.getString(KEY_PALETTE, null)

    override fun savePalette(name: String) = prefs.edit { putString(KEY_PALETTE, name) }

    private companion object {
        const val PREFS_NAME = "text_board"
        const val KEY_PHRASES = "phrases"
        const val KEY_PALETTE = "palette"
    }
}

/** 常用语列表和一个字符串互转：一句一行，句子里的换行写成 `\n`，反斜杠写成 `\\`。纯函数，单元测试覆盖。 */
internal object PhraseCodec {
    fun encode(phrases: List<String>): String {
        if (phrases.isEmpty()) return ""
        if (phrases.size == 1 && !needsEscape(phrases[0])) return phrases[0]
        return buildString(phrases.sumOf { it.length } + phrases.size - 1) {
            for ((i, line) in phrases.withIndex()) {
                if (i > 0) append('\n')
                if (!needsEscape(line)) {
                    append(line)
                    continue
                }
                for (ch in line) when (ch) {
                    '\n' -> append("\\n")
                    '\\' -> append("\\\\")
                    else -> append(ch)
                }
            }
        }
    }

    private fun needsEscape(line: String) = '\\' in line || '\n' in line

    /** 每行只保留最终字符串，空行跳过。旧数据里行末的单个反斜杠照原样读出。 */
    fun decode(text: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var slash = text.indexOf('\\')
        while (start < text.length) {
            val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            val line = if (slash in start until end) {
                slash = text.indexOf('\\', end + 1)
                unescape(text, start, end)
            } else {
                text.substring(start, end)
            }
            if (line.isNotBlank()) out.add(line)
            start = end + 1
        }
        return out
    }

    private fun unescape(text: String, start: Int, end: Int): String = buildString(end - start) {
        var i = start
        while (i < end) {
            val c = text[i++]
            if (c == '\\' && i < end) {
                val next = text[i++]
                append(if (next == 'n') '\n' else next)
            } else {
                append(c)
            }
        }
    }
}
