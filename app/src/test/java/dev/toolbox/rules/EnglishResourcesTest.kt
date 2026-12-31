package dev.toolbox.rules

import dev.toolbox.core.AppLanguage
import dev.toolbox.core.gatt.GattNames
import dev.toolbox.feature.blescan.BleNames
import java.io.File
import java.util.UUID
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** 英文字符串（`values-en/`）和中文（`values/`）对得上：一条不缺、占位符一样、没有漏译的汉字。 */
class EnglishResourcesTest {

    /** 一条字符串、数组或复数：[texts] 是里面的各项文字。 */
    private class Entry(val file: String, val type: String, val texts: List<String>)

    private val chinese = read("values")
    private val english = read("values-en")

    private fun read(dir: String): Map<String, Entry> {
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return buildMap {
            for (file in File("src/main/res/$dir").listFiles().orEmpty().filter { it.name.startsWith("strings") }.sortedBy { it.name }) {
                val nodes = xml.parse(file).documentElement.childNodes
                for (i in 0 until nodes.length) {
                    val e = nodes.item(i) as? Element ?: continue
                    if (e.getAttribute("translatable") == "false") continue
                    val items = e.getElementsByTagName("item")
                    val texts = if (e.tagName == "string") listOf(e.textContent) else List(items.length) { items.item(it).textContent }
                    put(e.getAttribute("name"), Entry(file.name, e.tagName, texts))
                }
            }
        }
    }

    @Test
    fun `every translatable resource has an English version in the file of the same name`() {
        assertEquals("缺英文", emptySet<String>(), chinese.keys - english.keys)
        assertEquals("中文里没有", emptySet<String>(), english.keys - chinese.keys)
        for ((name, zh) in chinese) {
            val en = english.getValue(name)
            assertEquals(name, zh.file, en.file)
            assertEquals(name, zh.type, en.type)
            // 复数按各语言自己的档数写；数组的项和代码里的下标对应，一项都不能少
            if (zh.type == "string-array") assertEquals(name, zh.texts.size, en.texts.size)
        }
    }

    @Test
    fun `placeholders take the same arguments in both languages`() {
        val bad = chinese.flatMap { (name, zh) ->
            val en = english[name] ?: return@flatMap emptyList()
            val expected = zh.texts.map(::arguments)
            en.texts.mapIndexedNotNull { i, text ->
                val want = if (zh.type == "plurals") expected.last() else expected[i]
                "$name: $want → ${arguments(text)}".takeIf { arguments(text) != want }
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** 用到第几个参数、按什么类型取。宽度和补零可以不同（英文的「14:05」要补零，中文的「14 时 5 分」不用）。 */
    private fun arguments(text: String): Set<String> =
        PLACEHOLDER.findAll(text).filter { it.value != "%%" }.mapTo(sortedSetOf()) { "${it.groupValues[1]}${it.groupValues[2]}" }

    @Test
    fun `no Chinese characters or punctuation are left in the English resources`() {
        val left = english.filterKeys { it !in KEEP_CHINESE }.filterValues { e -> e.texts.any(CHINESE::containsMatchIn) }
        assertTrue(left.entries.joinToString("\n") { "${it.key}: ${it.value.texts}" }, left.isEmpty())
    }

    @Test
    fun `Bluetooth company names and GATT names have English`() {
        AppLanguage.english = true
        try {
            val left = BleNames.companyNames.filter(CHINESE::containsMatchIn)
            assertTrue(left.joinToString(), left.isEmpty())
            assertEquals("Battery", GattNames.service(UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb"))?.display)
        } finally {
            AppLanguage.english = false
        }
    }

    private companion object {
        val PLACEHOLDER = Regex("""%(?:%|(\d+\$)?[-+0,#]*\d*(?:\.\d+)?([a-zA-Z]))""")

        /** 汉字、全角标点。 */
        val CHINESE = Regex("[\\u3000-\\u303f\\u3400-\\u9fff\\uff00-\\uffef]")

        /** 英文里照样写中文的几条，写明理由。 */
        val KEEP_CHINESE = emptySet<String>()
    }
}
