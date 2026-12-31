package dev.toolbox.feature.hid

import dev.toolbox.core.tr
import java.io.File
import java.io.IOException

/** 一份存着的脚本：名称就是文件名（不带 .txt），内容原样。 */
data class StoredScript(val name: String, val text: String)

/** 脚本的存储。所有方法都在后台线程调用；写不了时抛 [IOException]。 */
interface ScriptStore {
    /** 全部脚本，新加的在前。第一次用时先放进 [STARTER_SCRIPTS]。 */
    fun load(): List<StoredScript>

    /** 写一份；[replacing] 是它原来的名称（改了名时旧文件删掉，位置不变），新加的为 null。 */
    fun write(script: StoredScript, replacing: String?)

    fun delete(name: String)
}

/**
 * 存在 [dir] 下：每份脚本一个 `<名称>.txt`，和 Flipper 的 badusb 文件夹里一样；`order` 记着先后，一行一个名称。
 * 有 `starters` 这个文件就是自带脚本已经放过，用户删掉的不会再放回来。
 * 先写临时文件再改名，写到一半被杀掉也不会留下半份。
 */
class FileScriptStore(private val dir: File) : ScriptStore {
    private val orderFile get() = File(dir, "order")
    private val startersFile get() = File(dir, "starters")

    override fun load(): List<StoredScript> {
        addStarters()
        val names = dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(EXTENSION) }.map { it.name.removeSuffix(EXTENSION) }
        val rank = order().withIndex().associate { (i, name) -> name to i }
        return names.sortedWith(compareBy<String> { rank[it] ?: -1 }.thenBy { it })
            .mapNotNull { name -> readText(file(name))?.let { StoredScript(name, it) } }
    }

    /** 没放过自带脚本就全部放一遍，再记下来；同名的不覆盖。以前的版本在标记里写第几批，有就算放过。 */
    private fun addStarters() {
        if (startersFile.isFile) return
        STARTER_SCRIPTS.asReversed().filter { !file(it.name).exists() }.forEach { write(it, null) }
        replace(startersFile, "1")
    }

    override fun write(script: StoredScript, replacing: String?) {
        dir.mkdirs()
        replace(file(script.name), script.text)
        val order = order().toMutableList()
        val at = order.indexOf(replacing)
        order.removeAll { it == script.name && it != replacing }
        if (at >= 0) order[order.indexOf(replacing)] = script.name else order.add(0, script.name)
        if (replacing != null && replacing != script.name) file(replacing).delete()
        replace(orderFile, order.joinToString("\n"))
    }

    override fun delete(name: String) {
        file(name).delete()
        replace(orderFile, order().filter { it != name }.joinToString("\n"))
    }

    private fun file(name: String) = File(dir, name + EXTENSION)

    private fun order(): List<String> = readText(orderFile)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    private fun readText(file: File): String? = try {
        file.takeIf { it.isFile }?.readText(Charsets.UTF_8)
    } catch (_: IOException) {
        null
    }

    private fun replace(target: File, text: String) {
        val tmp = File(dir, target.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            // 有的文件系统不允许改名覆盖已有文件：先删再改
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("rename failed")
        }
    }

    private companion object {
        const val EXTENSION = ".txt"
    }
}

/** 名称最长几个字符。 */
const val MAX_SCRIPT_NAME = 40

/** 去掉文件名里不能用的字符和首尾的空格、点；什么都不剩时为空串。 */
fun cleanScriptName(name: String): String =
    name.filter { it >= ' ' && it !in "/\\:*?\"<>|\u007F" }.trim(' ', '.', '\u00A0').take(MAX_SCRIPT_NAME).trimEnd(' ', '.')

/** 和 [taken] 重名（不分大小写）时在后面加数字：「锁屏 2」。 */
fun freeScriptName(name: String, taken: Collection<String>): String {
    val used = taken.map { it.lowercase() }.toSet()
    if (name.lowercase() !in used) return name
    return generateSequence(2) { it + 1 }
        .map { n -> " $n".let { name.take(MAX_SCRIPT_NAME - it.length) + it } }
        .first { it.lowercase() !in used }
}

/** 导入的脚本最大多少字节。 */
const val MAX_SCRIPT_BYTES = 256 * 1024

/** 文件内容 → 脚本文字；不是 UTF-8 文本时为 null。 */
fun decodeScript(bytes: ByteArray): String? {
    if (bytes.any { it == 0.toByte() }) return null
    return try {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
}

/** 第一次打开时就有的几份：几个快捷键，和一份能看出脚本怎么写的例子。用户可以改、可以删，删了不会再出现。 */
val STARTER_SCRIPTS: List<StoredScript> get() = listOf(
    StoredScript(
        tr("Win 打开记事本", "Win open Notepad"),
        """
        REM ${tr("打开记事本写一句话", "Open Notepad and write a line")}
        DELAY 500
        GUI r
        DELAY 300
        STRING notepad
        ENTER
        DELAY 800
        STRING Hello from phone
        """.trimIndent(),
    ),
    StoredScript(tr("Win 锁屏", "Win lock screen"), "GUI l"),
    StoredScript(tr("Win 截图", "Win screenshot"), "GUI SHIFT s"),
    StoredScript(tr("Win 投影", "Win project screen"), "GUI p"),
    StoredScript(tr("Mac 锁屏", "Mac lock screen"), "CTRL GUI q"),
    StoredScript(tr("Mac 截图", "Mac screenshot"), "GUI SHIFT 4"),
    // 打开这个项目的主页。Windows 上用 Alt 加小键盘打网址，开着中文输入法也不会被拿去拼音；
    // Mac 没有这种输入方式，多按一次回车，让输入法里还没上屏的英文先上屏
    StoredScript(
        tr("Win 打开项目主页", "Win open project page"),
        """
        REM ${tr("在浏览器里打开这个工具箱的主页", "Open the home page of this toolbox in a browser")}
        GUI r
        DELAY 600
        ALTSTRING https://github.com/aukaukauk/physical-world-toolbox
        DELAY 200
        ENTER
        """.trimIndent(),
    ),
    StoredScript(
        tr("Mac 打开项目主页", "Mac open project page"),
        """
        REM ${tr("在浏览器里打开这个工具箱的主页", "Open the home page of this toolbox in a browser")}
        GUI SPACE
        DELAY 600
        STRING https://github.com/aukaukauk/physical-world-toolbox
        DELAY 500
        ENTER
        DELAY 500
        ENTER
        """.trimIndent(),
    ),
)
