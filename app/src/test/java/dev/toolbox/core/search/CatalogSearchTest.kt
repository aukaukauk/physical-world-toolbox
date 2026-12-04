package dev.toolbox.core.search

import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.system.measureNanoTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class CatalogSearchTest {
    private companion object {
        val resources: Map<String, String> by lazy {
            val values = File("src/main/res/values")
            val files = requireNotNull(values.listFiles()).filter { it.name.startsWith("strings") && it.extension == "xml" }
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            buildMap {
                for (file in files) {
                    val nodes = xml.parse(file).getElementsByTagName("string")
                    for (i in 0 until nodes.length) {
                        val node = nodes.item(i) as Element
                        put(node.getAttribute("name"), node.textContent)
                    }
                }
            }
        }
        val entries by lazy {
            val names = R.string::class.java.fields.associate { field -> field.getInt(null) to field.name }
            catalogSearchEntries { id -> resources.getValue(names.getValue(id)) }
        }
        val index by lazy { SearchIndex(entries) }
    }

    @Test
    fun catalogIdsNamesAndAliasesCoverEveryEnum() {
        assertEquals(46, ToolId.entries.size)
        assertEquals(ToolId.entries.size + DataSourceId.entries.size, entries.size)
        assertEquals(ToolId.entries.map { "tool:${it.name}" }.toSet(), entries.take(ToolCatalog.all.size).map { it.id }.toSet())
        assertEquals(DataSourceId.entries.map { "source:${it.name}" }, entries.drop(ToolCatalog.all.size).map { it.id })
        for (entry in entries) {
            assertTrue(entry.id, entry.keywords.any { alias -> alias.any { it in 'A'..'Z' || it in 'a'..'z' } })
            if (entry.id.startsWith("tool:")) assertTrue(entry.id, entry.keywords.any { alias -> alias.any(Char::isIdeographicChar) })
        }
        val light = entries.single { it.id == "tool:LIGHT_METER" }
        assertEquals("测光表", light.title)
        assertEquals("照度，单位 lx · 光与色", light.subtitle)
        assertEquals("尺寸与角度", entries.single { it.id == "tool:WIFI_RTT" }.subtitle)
        assertEquals("光线传感器", entries.single { it.id == "source:LIGHT" }.title)
    }

    @Test
    fun readingsCoverResourceTitlesDescriptionsSensorNamesAndAliases() {
        // 只查会进搜索的文字：目录里的工具、数据源、传感器类型、分类，加上搜索条目本身的标题、说明和别名。
        // 各工具页自己的小标题（xxx_title）不进搜索，不要求字表里有。
        val fields = resources.filterKeys { name ->
            name.startsWith("tool_") || name.startsWith("source_") || name.startsWith("sensor_type_") ||
                name.startsWith("category_")
        }
        assertTrue(fields.containsKey("tool_sound_level") && fields.containsKey("sensor_type_head_tracker"))
        val text = fields.values + entries.flatMap { it.keywords + it.title + listOfNotNull(it.subtitle) }
        val missing = text.joinToString("").filter { it.isIdeographicChar() && Pinyin.readings(it).isEmpty() }.toSortedSet()
        assertTrue("缺少读音：$missing", missing.isEmpty())
    }

    @Test
    fun expectedFirstResultAcrossTheWholeCatalog() {
        val queries = mapOf(
            "声级" to "tool:SOUND_LEVEL", "sjj" to "tool:SOUND_LEVEL", "shengj" to "tool:SOUND_LEVEL",
            "shengjiji" to "tool:SOUND_LEVEL", "shengjj" to "tool:SOUND_LEVEL", "fenbei" to "tool:SOUND_LEVEL",
            "db" to "tool:SOUND_LEVEL", "ｄ Ｂ" to "tool:SOUND_LEVEL", "Lux" to "tool:LIGHT_METER",
            "ｇＰＳ" to "tool:GPS", "dingwei" to "source:GNSS", "zhinanzhen" to "tool:COMPASS",
            "znz" to "tool:COMPASS", "jiasudu" to "source:ACCELEROMETER", "qiya" to "source:PRESSURE",
            "wifi" to "source:WIFI", "蓝牙" to "source:BLUETOOTH", "lanya" to "source:BLUETOOTH",
            "nfc" to "tool:NFC", "hongwai" to "tool:IR_REMOTE", "jibu" to "tool:PEDOMETER",
            "步数" to "tool:PEDOMETER", "gyroscope" to "source:GYROSCOPE", "barometer" to "source:PRESSURE",
        )
        val differences = queries.mapNotNull { (query, expected) ->
            val actual = index.search(query).firstOrNull()?.entry?.id
            if (actual == expected) null else "$query：期望 $expected，实际 $actual"
        }
        assertTrue(differences.joinToString("\n"), differences.isEmpty())
        // 卫星定位的标题命中先于 GPS 的「定位」别名，两者都可达。
        assertTrue(index.search("dingwei").any { it.entry.id == "tool:GPS" })
    }

    @Test
    fun warmCatalogQueriesTakeLessThanFiveMilliseconds() {
        val queries = listOf("声级", "sjj", "shengjiji", "fenbei", "dingwei", "hongwai", "jiasudu", "xzyq")
        repeat(12) { queries.forEach { index.search(it) } }
        for (query in queries) {
            // 分开计时，取 21 次调用的中位数，避免共享构建机的一次调度暂停影响结果。
            val samples = List(21) { measureNanoTime { index.search(query) } }.sorted()
            val median = samples[samples.size / 2]
            println("$query 中位耗时 ${median / 1000} µs")
            assertTrue("$query 中位耗时 ${median / 1000} µs", median < 5_000_000)
        }
    }
}

private fun Char.isIdeographicChar(): Boolean = Character.isIdeographic(code)
