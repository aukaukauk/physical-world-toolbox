package dev.toolbox.feature.irlibrary

import java.util.Locale

// 码库的索引：导入了哪些遥控器。存成和 .ir 一样的「键: 值」行，值里没有换行，所以不用转义。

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

data class LibraryIndex(val remotes: List<RemoteEntry> = emptyList()) {
    fun remote(id: String): RemoteEntry? = remotes.firstOrNull { it.id == id }

    fun withRemote(entry: RemoteEntry): LibraryIndex = copy(remotes = remotes + entry)

    fun withoutRemote(id: String): LibraryIndex = copy(remotes = remotes.filter { it.id != id })

    /** 把编号是 [id] 的那一个换成 [change] 的结果；没有这个编号时不变。 */
    fun updated(id: String, change: (RemoteEntry) -> RemoteEntry): LibraryIndex =
        copy(remotes = remotes.map { if (it.id == id) change(it) else it })
}

/** 文件名（遥控器标题）：去掉换行和首尾空白，最多 [MAX_TITLE] 个字符；什么都不剩时为 null。 */
fun cleanTitle(text: String): String? = oneLine(text).take(MAX_TITLE).trim().takeIf { it.isNotEmpty() }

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
}

/**
 * 解码要宽容：不认识的键忽略；缺字段的遥控器丢掉，其余照常读出来。
 * 以前的版本还存过宏（`macro:` 开头的一段），读到时那一段整段跳过。
 */
fun decodeIndex(text: String): LibraryIndex {
    val remotes = mutableListOf<RemoteEntry>()
    var remote: MutableMap<String, String>? = null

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

    for (line in splitLines(text)) {
        if (line.isEmpty()) continue
        val colon = line.indexOf(':')
        if (colon < 0) continue
        val key = line.substring(0, colon).trim().lowercase(Locale.ROOT)
        val value = line.substring(colon + 1).trim()
        when (key) {
            "remote" -> {
                flushRemote()
                remote = mutableMapOf("remote" to value)
            }
            // 旧版的宏：先收起手上的遥控器，这一段后面的行没有归属，直到下一个 remote
            "macro" -> flushRemote()
            else -> remote?.put(key, value)
        }
    }
    flushRemote()
    return LibraryIndex(remotes)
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
