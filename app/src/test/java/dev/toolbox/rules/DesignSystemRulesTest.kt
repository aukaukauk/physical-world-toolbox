package dev.toolbox.rules

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 把设计系统的硬约束锁进单元测试，替代散文式的禁止清单：
 * 页面层不硬编码色值、普通圆角和动画时长，不引入未约定的 Material 控件、阴影、暗色主题、
 * 预测性返回或强制横屏，保证固定柔和配色、平滑圆角与「减少动态效果」在全应用一致成立。
 */
class DesignSystemRulesTest {

    private val mainSrc = File("src/main/java/dev/toolbox")
    private val featureSrc = File("src/main/java/dev/toolbox/feature")

    @Test
    fun `feature screens use theme colors, smooth shapes and motion specs instead of hardcoded literals`() {
        val rules = listOf(
            "硬编码色值 Color(0x...)，请改用 ToolboxTheme.colors 或 Category.color" to Regex("""\bColor\s*\(\s*0x"""),
            "硬编码 RoundedCornerShape(...)，请改用 ToolboxTheme.shapes 或 SmoothCornerShape" to Regex("""\bRoundedCornerShape\s*\("""),
            "硬编码动画规格 tween/spring/rememberInfiniteTransition，请改用 ToolboxTheme.motion" to
                Regex("""\b(tween|spring|rememberInfiniteTransition)\s*\("""),
            "直接读取 ToolboxTheme.categories.*，请改用 Category.color 或 DataSourceId.color" to
                Regex("""ToolboxTheme\.categories\."""),
        )
        val violations = findCodeViolations(featureSrc, rules)
        assertTrue(formatViolations("设计系统字面量约束失败", violations), violations.isEmpty())
    }

    @Test
    fun `feature layer only imports approved Material3 primitives`() {
        val allowed = setOf("Text", "Icon")
        val importRegex = Regex("""^\s*import\s+androidx\.compose\.material3\.([A-Za-z0-9_*]+)""")
        val violations = mutableListOf<String>()
        for (file in ktFiles(featureSrc)) {
            file.readLines().forEachIndexed { idx, line ->
                val match = importRegex.find(line) ?: return@forEachIndexed
                val symbol = match.groupValues[1]
                if (symbol !in allowed) {
                    violations += "${rel(file)}:${idx + 1} 导入了未允许的 Material3 符号 $symbol（仅允许 Text、Icon）"
                }
            }
        }
        assertTrue(formatViolations("Material3 导入白名单检查失败", violations), violations.isEmpty())
    }

    @Test
    fun `app code avoids dark theme, elevation shadows, toasts, predictive back and orientation overrides`() {
        val rules = listOf(
            "禁止 isSystemInDarkTheme()，应用使用固定浅色配色" to Regex("""\bisSystemInDarkTheme\s*\("""),
            "禁止 Modifier.shadow(...)，浮动元素统一使用 Modifier.floatingHalo" to Regex("""\.shadow\s*\("""),
            "禁止 Toast，结果与提示应在页面内就地展示" to Regex("""\bToast\."""),
            "禁止 PredictiveBackHandler，返回只走普通 BackHandler 与系统手势" to Regex("""\bPredictiveBackHandler\b"""),
            "禁止页面改写 requestedOrientation，应用锁定竖屏" to Regex("""\brequestedOrientation\b"""),
            "禁止直接操作 View.keepScreenOn，请改用 KeepScreenOn(enabled)" to Regex("""\.\s*keepScreenOn\s*="""),
        )
        val violations = findCodeViolations(mainSrc, rules)
        assertTrue(formatViolations("应用级视觉与交互约束失败", violations), violations.isEmpty())
    }

    private fun ktFiles(dir: File): List<File> =
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()

    private fun findCodeViolations(dir: File, rules: List<Pair<String, Regex>>): List<String> {
        val violations = mutableListOf<String>()
        for (file in ktFiles(dir)) {
            val code = stripComments(file.readText())
            code.lines().forEachIndexed { idx, line ->
                for ((message, pattern) in rules) {
                    if (pattern.containsMatchIn(line)) {
                        violations += "${rel(file)}:${idx + 1} $message -> ${line.trim()}"
                    }
                }
            }
        }
        return violations
    }

    private fun rel(file: File): String = file.path.replace('\\', '/')

    private fun formatViolations(header: String, violations: List<String>): String =
        if (violations.isEmpty()) "" else "$header（共 ${violations.size} 处）：\n" + violations.joinToString("\n")
}

/** 去掉 Kotlin 单行与块级注释，保留换行符以维持原始行号。 */
internal fun stripComments(source: String): String {
    val out = StringBuilder(source.length)
    var i = 0
    var inString = false
    var inRawString = false
    var inChar = false
    while (i < source.length) {
        val c = source[i]
        val next = if (i + 1 < source.length) source[i + 1] else '\u0000'
        when {
            inRawString -> {
                if (c == '"' && source.startsWith("\"\"\"", i)) {
                    out.append("\"\"\"")
                    i += 3
                    inRawString = false
                } else {
                    out.append(c)
                    i++
                }
            }
            inString -> {
                out.append(c)
                if (c == '\\' && i + 1 < source.length) {
                    out.append(next)
                    i += 2
                } else {
                    if (c == '"') inString = false
                    i++
                }
            }
            inChar -> {
                out.append(c)
                if (c == '\\' && i + 1 < source.length) {
                    out.append(next)
                    i += 2
                } else {
                    if (c == '\'') inChar = false
                    i++
                }
            }
            c == '"' && source.startsWith("\"\"\"", i) -> {
                out.append("\"\"\"")
                i += 3
                inRawString = true
            }
            c == '"' -> {
                out.append(c)
                inString = true
                i++
            }
            c == '\'' -> {
                out.append(c)
                inChar = true
                i++
            }
            c == '/' && next == '/' -> {
                i += 2
                while (i < source.length && source[i] != '\n') i++
            }
            c == '/' && next == '*' -> {
                var depth = 1
                i += 2
                while (i < source.length && depth > 0) {
                    if (source[i] == '/' && i + 1 < source.length && source[i + 1] == '*') {
                        depth++
                        i += 2
                    } else if (source[i] == '*' && i + 1 < source.length && source[i + 1] == '/') {
                        depth--
                        i += 2
                    } else {
                        if (source[i] == '\n') out.append('\n')
                        i++
                    }
                }
            }
            else -> {
                out.append(c)
                i++
            }
        }
    }
    return out.toString()
}
