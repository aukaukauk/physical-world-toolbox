package dev.toolbox.core

import java.util.Locale

/**
 * 只填文字的格式串（`%s`、`%1$s`，`%%` 写成 `%`），事先拆好，用的时候直接拼。结果和 `String.format` 一个字不差。
 * 整数的 `%d` 也认，参数同样给写好的字。里面有别的写法（`%1$5s`）时照旧交给 `String.format`。
 */
class Phrase(private val pattern: String) {
    /** 固定的文字和占位符交替排：偶数位是文字，奇数位是第几个参数。拆不了时为 null。 */
    private val parts: List<Any>? = split(pattern)

    operator fun invoke(vararg args: String): String {
        val parts = parts ?: return String.format(Locale.ROOT, pattern, *args)
        val out = StringBuilder(pattern.length + args.sumOf { it.length })
        for (part in parts) if (part is Int) out.append(args[part]) else out.append(part as String)
        return out.toString()
    }

    private companion object {
        val PLACEHOLDER = Regex("%(?:(%)|(?:(\\d+)\\$)?[sd])")

        fun split(pattern: String): List<Any>? {
            val out = mutableListOf<Any>()
            val text = StringBuilder()
            var at = 0
            var next = 0
            while (at < pattern.length) {
                val c = pattern[at]
                if (c != '%') {
                    text.append(c)
                    at++
                    continue
                }
                val found = PLACEHOLDER.matchAt(pattern, at) ?: return null
                at = found.range.last + 1
                if (found.groupValues[1].isNotEmpty()) {
                    text.append('%')
                    continue
                }
                if (text.isNotEmpty()) out += text.toString()
                text.clear()
                // 没写第几个的按出现的先后数，写了的不影响它
                out += found.groupValues[2].toIntOrNull()?.let { it - 1 } ?: next++
            }
            if (text.isNotEmpty()) out += text.toString()
            return out
        }
    }
}
