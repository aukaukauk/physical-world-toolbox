package dev.toolbox.rules

import java.io.File
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * 字符串资源规范与公开仓库防泄露检查：
 * 1. 禁止字面不可见排版字符（U+00A0 / U+2060 / U+200B），必须写成显式转义。
 * 2. 字符串资源文件保持命名空间前缀，`strings_ui.xml` 只放共用 `ui_` 键。
 * 3. 拦截私有材料引用、本机绝对路径、署名行、内部过程用语以及已知真实交通卡号（按哈希比对）。
 */
class StringAndHygieneRulesTest {

    private val mainSrc = File("src/main/java/dev/toolbox")
    private val valuesDir = File("src/main/res/values")
    private val appSrc = File("src")
    private val repoRoot = File("..")

    @Test
    fun `no raw invisible unicode spacing or joiner characters in Kotlin or string XML`() {
        val invisible = setOf('\u00A0', '\u2060', '\u200B')
        val violations = mutableListOf<String>()

        fun scan(file: File) {
            file.readLines().forEachIndexed { idx, line ->
                val hit = line.firstOrNull { it in invisible } ?: return@forEachIndexed
                val code = "U+%04X".format(hit.code)
                violations += "${file.path.replace('\\', '/')}:${idx + 1} 包含裸不可见字符 $code，请改写为显式转义"
            }
        }

        mainSrc.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.forEach(::scan)
        valuesDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("strings") && it.extension == "xml" }
            .sortedBy { it.name }
            .forEach(::scan)

        assertTrue("发现裸不可见字符（共 ${violations.size} 处）：\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun `string resource files follow namespace prefixes`() {
        val customPrefixes = mapOf(
            "strings_catalog.xml" to listOf(
                "category_", "direction_", "permission_", "section_", "catalog_", "source_",
                "sensor_type_", "sensor_kind_", "sensor_unavailable_", "reporting_", "unit_", "axis_", "tool_",
            ),
            "strings_records.xml" to listOf("records_", "recording_"),
            "strings_blescan_auracast.xml" to listOf("blescan_"),
            "strings_blescan_translate.xml" to listOf("blescan_"),
            "strings_wifisignal_ap.xml" to listOf("wifisignal_"),
            "strings_source_bluetooth.xml" to listOf("bt_", "datasource_", "radio_table_"),
            "strings_source_cellular.xml" to listOf("datasource_cell_"),
            "strings_source_gnss_raw.xml" to listOf("gnss_raw_"),
            "strings_source_wifi.xml" to listOf("datasource_wifi_"),
        )
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        val violations = mutableListOf<String>()

        valuesDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith("strings_") && it.extension == "xml" }
            .sortedBy { it.name }
            .forEach { file ->
                val allowed = customPrefixes[file.name]
                    ?: listOf(file.name.removePrefix("strings_").removeSuffix(".xml") + "_")
                val root = xml.parse(file).documentElement
                val children = root.childNodes
                for (i in 0 until children.length) {
                    val elem = children.item(i) as? Element ?: continue
                    val name = elem.getAttribute("name")
                    if (name.isNotEmpty() && allowed.none { name.startsWith(it) }) {
                        violations += "${file.name}: 键名 \"$name\" 未以 ${allowed.joinToString("/")} 开头"
                    }
                }
            }

        assertTrue("字符串前缀规范检查失败：\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun `public source files contain no private references, local paths, attribution lines or real transit PANs`() {
        // 用转义/拼接构造检测模式，避免本测试文件本身带入禁用字面量。
        val bannedPatterns = listOf(
            "私有设计目录引用" to Regex("\\.design" + "-ref"),
            "本机路径" to Regex(
                listOf(
                    "/" + "Users/",
                    "/" + "home/" + "user",
                    "/" + "root/",
                    "/" + "tmp/",
                    "C:\\\\" + "Users\\\\",
                    "D:\\\\" + "code\\\\",
                ).joinToString("|", prefix = "(", postfix = ")"),
            ),
            "提交署名行" to Regex("(Co-" + "Authored-By:|Claude-" + "Session:)"),
            "内部过程用语" to Regex("(\u811a\u624b\u67b6|\u6e05\u5355\u7b2c|\u5de5\u4f5c\u7ebf)"),
        )
        // 用 SHA-256 哈希拦截曾误入测试的真实交通卡号，避免把原卡号写进公开测试文件。
        val bannedNumberHashes = setOf(
            "f91baea2d69e6d1aae6449b514c9b1ad633a5228d0f91aba3cac38e73592a740",
        )
        val digitsRx = Regex("""\b\d{12,19}\b""")
        val violations = mutableListOf<String>()

        fun scanFile(file: File) {
            val rel = file.canonicalFile.path.removePrefix(repoRoot.canonicalFile.path).replace('\\', '/').trimStart('/')
            file.readLines().forEachIndexed { idx, line ->
                for ((label, rx) in bannedPatterns) {
                    if (rx.containsMatchIn(line)) {
                        violations += "$rel:${idx + 1} 命中$label"
                    }
                }
                for (m in digitsRx.findAll(line)) {
                    if (sha256(m.value) in bannedNumberHashes) {
                        violations += "$rel:${idx + 1} 命中已禁用的真实卡号（测试请使用合成卡号）"
                    }
                }
            }
        }

        appSrc.walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java", "xml") }
            .sortedBy { it.path }
            .forEach(::scanFile)

        // 受追踪的公开文档与根目录指令同样受防泄露约束。
        listOf(File(repoRoot, "README.md"), File(repoRoot, "AGENTS.md"))
            .filter(File::isFile)
            .forEach(::scanFile)
        File(repoRoot, "docs").listFiles().orEmpty()
            .filter { it.isFile && it.extension == "md" }
            .sortedBy { it.name }
            .forEach(::scanFile)

        assertTrue("公开仓库卫生检查失败：\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun `source comments and tracked docs do not link to removed markdown files`() {
        val docRefRx = Regex("""\bdocs/[A-Za-z0-9_.\-\u4e00-\u9fff]+\.md\b""")
        val violations = mutableListOf<String>()

        fun checkRefs(file: File) {
            val rel = file.canonicalFile.path.removePrefix(repoRoot.canonicalFile.path).replace('\\', '/').trimStart('/')
            file.readLines().forEachIndexed { idx, line ->
                for (m in docRefRx.findAll(line)) {
                    val target = File(repoRoot, m.value)
                    if (!target.isFile) {
                        violations += "$rel:${idx + 1} 引用了不存在的文档 ${m.value}"
                    }
                }
            }
        }

        appSrc.walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java", "xml") }
            .sortedBy { it.path }
            .forEach(::checkRefs)
        listOf(File(repoRoot, "README.md"), File(repoRoot, "AGENTS.md"))
            .filter(File::isFile)
            .forEach(::checkRefs)
        File(repoRoot, "docs").listFiles().orEmpty()
            .filter { it.isFile && it.extension == "md" }
            .sortedBy { it.name }
            .forEach(::checkRefs)

        assertTrue("发现悬空文档引用：\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    private fun sha256(input: String): String =
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
