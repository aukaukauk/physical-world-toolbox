package dev.toolbox.feature.irlibrary

import java.util.Locale

// 码库的索引：导入了哪些遥控器、各自的宏。存成和 .ir 一样的「键: 值」行，值里没有换行，所以不用转义。

/** 最多保存多少个遥控器。 */
const val MAX_REMOTES = 30

/** 遥控器标题最多多少个字符。 */
const val MAX_TITLE = 40

private const val INDEX_FILETYPE = "Toolbox IR library index"
private const val INDEX_VERSION = 1

/**
 * 一个导入的遥控器。原文另存成文件，打开时重新解析，这里只记列表上要显示的东西。
 *
 * @property id 原文文件名里用的编号。
 * @property fileName 导入时文件的显示名（取不到时为空）。
 * @property count 键数。
 * @property protocol 用得最多的协议名；原始码占多数时为 null。
 */
data class RemoteEntry(
    val id: String,
    val title: String,
    val fileName: String,
    val count: Int,
    val protocol: String?,
)

/** 宏的一步：第几个信号、连发几次、发完等多久。 */
data class MacroStep(val signalIndex: Int, val times: Int, val gapMillis: Long)

/** 一个宏，只用同一个遥控器里的键。 */
data class Macro(val name: String, val remoteId: String, val steps: List<MacroStep>)

data class LibraryIndex(
    val remotes: List<RemoteEntry> = emptyList(),
    val macros: List<Macro> = emptyList(),
) {
    fun remote(id: String): RemoteEntry? = remotes.firstOrNull { it.id == id }

    /** 一个遥控器的宏，按保存的先后。 */
    fun macrosFor(remoteId: String): List<Macro> = macros.filter { it.remoteId == remoteId }

    fun withRemote(entry: RemoteEntry): LibraryIndex = copy(remotes = remotes + entry)

    /** 删掉一个遥控器，它的宏一起删。 */
    fun withoutRemote(id: String): LibraryIndex =
        copy(remotes = remotes.filter { it.id != id }, macros = macros.filter { it.remoteId != id })

    fun withMacro(macro: Macro): LibraryIndex = copy(macros = macros + macro)

    /** 删掉 [remoteId] 的第 [position] 个宏（按 [macrosFor] 的顺序）。 */
    fun withoutMacro(remoteId: String, position: Int): LibraryIndex {
        val target = macrosFor(remoteId).getOrNull(position) ?: return this
        val at = macros.indexOfFirst { it === target }
        return copy(macros = macros.filterIndexed { i, _ -> i != at })
    }
}

/** 值里不能有换行：换成空格。 */
private fun oneLine(value: String): String = value.replace('\r', ' ').replace('\n', ' ').trim()

fun encodeIndex(index: LibraryIndex): String = buildString {
    append("Filetype: ").append(INDEX_FILETYPE).append('\n')
    append("Version: ").append(INDEX_VERSION).append('\n')
    for (r in index.remotes) {
        append("remote: ").append(oneLine(r.id)).append('\n')
        append("title: ").append(oneLine(r.title)).append('\n')
        append("file: ").append(oneLine(r.fileName)).append('\n')
        append("count: ").append(r.count).append('\n')
        r.protocol?.let { append("protocol: ").append(oneLine(it)).append('\n') }
    }
    for (m in index.macros) {
        append("macro: ").append(oneLine(m.name)).append('\n')
        append("macro_remote: ").append(oneLine(m.remoteId)).append('\n')
        for (s in m.steps) {
            append("step: ").append(s.signalIndex).append(' ').append(s.times).append(' ').append(s.gapMillis).append('\n')
        }
    }
}

/**
 * 解码要宽容：不认识的键忽略；缺字段的遥控器、指向不存在遥控器的宏、越界的步骤丢掉，其余照常读出来。
 * 每个遥控器最多 [MAX_MACROS_PER_REMOTE] 个宏、每个宏最多 [MAX_MACRO_STEPS] 步，多的丢掉。
 */
fun decodeIndex(text: String): LibraryIndex {
    val remotes = mutableListOf<RemoteEntry>()
    val macros = mutableListOf<Macro>()
    var remote: MutableMap<String, String>? = null
    var macro: MacroFields? = null

    fun flushRemote() {
        val f = remote ?: return
        remote = null
        val id = f["remote"]?.takeIf { it.isNotEmpty() } ?: return
        val title = f["title"]?.takeIf { it.isNotEmpty() } ?: return
        val file = f["file"] ?: return
        val count = f["count"]?.toIntOrNull()?.takeIf { it >= 0 } ?: return
        if (remotes.any { it.id == id }) return
        remotes += RemoteEntry(id, title.take(MAX_TITLE), file, count, f["protocol"]?.takeIf { it.isNotEmpty() })
    }

    fun flushMacro() {
        val m = macro ?: return
        macro = null
        val remoteId = m.remoteId ?: return
        if (m.name.isEmpty()) return
        macros += Macro(m.name.take(MAX_MACRO_NAME), remoteId, m.steps.toList())
    }

    for (line in splitLines(text)) {
        if (line.isEmpty()) continue
        val colon = line.indexOf(':')
        if (colon < 0) continue
        val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
        val value = line.substring(colon + 1).trim()
        when (key) {
            "remote" -> {
                flushRemote()
                flushMacro()
                remote = mutableMapOf("remote" to value)
            }
            "macro" -> {
                flushRemote()
                flushMacro()
                macro = MacroFields(value)
            }
            "macro_remote" -> macro?.remoteId = value
            "step" -> macro?.let { m -> parseStep(value)?.let { m.steps += it } }
            else -> remote?.put(key, value)
        }
    }
    flushRemote()
    flushMacro()

    // 宏只留指向存在的遥控器、步骤都在范围里的
    val counts = remotes.associate { it.id to it.count }
    val perRemote = mutableMapOf<String, Int>()
    val kept = macros.mapNotNull { m ->
        val count = counts[m.remoteId] ?: return@mapNotNull null
        val steps = m.steps.filter { it.signalIndex < count }.take(MAX_MACRO_STEPS)
        if (steps.isEmpty()) return@mapNotNull null
        val n = perRemote.getOrDefault(m.remoteId, 0)
        if (n >= MAX_MACROS_PER_REMOTE) return@mapNotNull null
        perRemote[m.remoteId] = n + 1
        m.copy(steps = steps)
    }
    return LibraryIndex(remotes, kept)
}

private class MacroFields(val name: String) {
    var remoteId: String? = null
    val steps = mutableListOf<MacroStep>()
}

/** 「3 2 500」→ 第 3 个信号、发 2 次、等 500 毫秒；次数、等待超出范围的返回 null。 */
private fun parseStep(value: String): MacroStep? {
    val parts = value.split(' ').filter { it.isNotEmpty() }
    if (parts.size != 3) return null
    val index = parts[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val times = parts[1].toIntOrNull()?.takeIf { it in 1..MAX_STEP_TIMES } ?: return null
    val gap = parts[2].toLongOrNull()?.takeIf { it in GAP_LADDER_MILLIS.first()..GAP_LADDER_MILLIS.last() } ?: return null
    return MacroStep(index, times, gap)
}

/** 「Samsung TV.ir」→「Samsung TV」：去掉扩展名，最多 [MAX_TITLE] 个字符；取不到名字时为 null。 */
fun titleFromFileName(name: String?): String? {
    val trimmed = name?.let(::oneLine)?.takeIf { it.isNotEmpty() } ?: return null
    val dot = trimmed.lastIndexOf('.')
    val base = (if (dot > 0) trimmed.substring(0, dot) else trimmed).trim()
    return base.take(MAX_TITLE).trim().takeIf { it.isNotEmpty() }
}

/** 新遥控器的编号：导入时刻毫秒数的 36 进制，和已有的重了就在后面加字母。 */
fun newRemoteId(nowMillis: Long, existing: Set<String>): String {
    var candidate = nowMillis.coerceAtLeast(0).toString(36)
    while (candidate in existing) {
        val stem = candidate
        candidate = ('a'..'z').map { stem + it }.firstOrNull { it !in existing } ?: (stem + 'z')
    }
    return candidate
}
