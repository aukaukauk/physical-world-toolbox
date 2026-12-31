package dev.toolbox.core.search

import dev.toolbox.R
import dev.toolbox.core.AppLanguage
import dev.toolbox.core.catalog.Category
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
        fun strings(dir: String): Map<String, String> {
            val files = requireNotNull(File("src/main/res/$dir").listFiles()).filter { it.name.startsWith("strings") && it.extension == "xml" }
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            return buildMap {
                for (file in files) {
                    val nodes = xml.parse(file).getElementsByTagName("string")
                    for (i in 0 until nodes.length) {
                        val node = nodes.item(i) as Element
                        put(node.getAttribute("name"), node.textContent)
                    }
                }
            }
        }

        fun entriesOf(strings: Map<String, String>): List<SearchEntry> {
            val names = R.string::class.java.fields.associate { field -> field.getInt(null) to field.name }
            return catalogSearchEntries { id -> strings.getValue(names.getValue(id)) }
        }

        val resources: Map<String, String> by lazy { strings("values") }
        val entries by lazy { entriesOf(resources) }

        /** 英文界面：没翻译的（专名、单位）和系统一样退回默认那份。 */
        val english by lazy {
            AppLanguage.english = true
            try {
                entriesOf(resources + strings("values-en"))
            } finally {
                AppLanguage.english = false
            }
        }
        val englishIndex by lazy { SearchIndex(english) }
        val index by lazy { SearchIndex(entries) }
    }

    @Test
    fun catalogIdsNamesAndAliasesCoverEveryEnum() {
        assertEquals(49, ToolId.entries.size)
        assertEquals(ToolId.entries.size + DataSourceId.entries.size, entries.size)
        assertEquals(ToolId.entries.map { "tool:${it.name}" }.toSet(), entries.take(ToolCatalog.all.size).map { it.id }.toSet())
        assertEquals(DataSourceId.entries.map { "source:${it.name}" }, entries.drop(ToolCatalog.all.size).map { it.id })
        for (entry in entries) {
            assertTrue(entry.id, entry.keywords.any { alias -> alias.any { it in 'A'..'Z' || it in 'a'..'z' } })
            if (entry.id.startsWith("tool:")) assertTrue(entry.id, entry.keywords.any { alias -> alias.any(Char::isIdeographicChar) })
        }
        val light = entries.single { it.id == "tool:LIGHT_METER" }
        assertEquals("照度计", light.title)
        assertEquals("环境照度测量 · 光学", light.subtitle)
        assertEquals("路由器距离测量 · 射频", entries.single { it.id == "tool:WIFI_RTT" }.subtitle)
        assertEquals("前置照度", entries.single { it.id == "source:LIGHT" }.title)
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
            "打字" to "tool:TEXT_BOARD", "dazi" to "tool:TEXT_BOARD", "聋哑" to "tool:TEXT_BOARD", "大字" to "tool:TEXT_BOARD",
            "激光" to "tool:LASER_DISTANCE", "jgcj" to "tool:LASER_DISTANCE", "tof" to "tool:LASER_DISTANCE", "airtag" to "tool:BLE_SCAN",
            "贴屏" to "tool:COLOR_PICKER", "测色" to "tool:COLOR_PICKER",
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
    fun aUnitOrSystemNameAlsoFindsTheDataSourcesAndToolsBehindIt() {
        fun ids(query: String) = index.search(query).map { it.entry.id }
        // 照度的单位：工具在前，光线传感器也要出来
        assertEquals("tool:LIGHT_METER", ids("lux").first())
        assertTrue("source:LIGHT" in ids("lux"))
        assertTrue("source:LIGHT" in ids("zhaodu"))
        // GPS：名字就叫 GPS 的工具在前，用卫星定位的其他工具和两个数据源也要出来
        val gps = ids("gps")
        assertEquals("tool:GPS", gps.first())
        for (id in listOf("tool:SKY_VIEW", "tool:SPEEDOMETER", "source:GNSS", "source:GNSS_MEASUREMENTS")) {
            assertTrue(id, id in gps)
        }
        assertTrue("tool:SKY_VIEW" in ids("gnss") && "tool:GPS" in ids("gnss"))
        assertEquals("source:GNSS_MEASUREMENTS", ids("rinex").first())
        assertEquals("source:GNSS_MEASUREMENTS", ids("伪距").first())
    }

    @Test
    fun transitCardNamesFindTheNfcToolFirst() {
        val queries = listOf(
            "八达通", "badatong", "bdt", "shenzhentong", "suica", "tmoney", "ezlink", "opal",
            "交通联合", "jiaotonglianhe", "互联互通", "城市一卡通", "一卡通", "yikatong", "ykt", "公交卡", "gongjiaoka", "地铁卡",
            "深圳通", "武汉通", "wuhantong", "岭南通", "lingnantong", "lnt", "羊城通", "yangchengtong", "西瓜卡", "xiguaka",
            "Suica", "PASMO", "ICOCA", "Octopus", "T-money", "Cashbee", "EZ-Link", "NETS FlashPay", "flashpay", "Opal",
        )
        val differences = queries.mapNotNull { query ->
            val actual = index.search(query).firstOrNull()?.entry?.id
            if (actual == "tool:NFC") null else "$query：实际 $actual"
        }
        assertTrue(differences.joinToString("\n"), differences.isEmpty())
        // 还没在真卡上试过的卡种不收
        assertTrue(index.search("clipper").none { it.entry.id == "tool:NFC" })
    }

    @Test
    fun transitCardNamesDoNotPushOtherToolsDown() {
        fun first(query: String) = index.search(query).firstOrNull()?.entry?.id
        // 「达」不收古书里的 ta、ti：不然「八达通」的首字母会接住蓝牙、电池的缩写
        assertEquals(listOf("da"), Pinyin.readings('达'))
        assertEquals("tool:BLE_SCAN", first("bt"))
        assertTrue(index.search("bt").none { it.entry.id == "tool:NFC" })
        assertEquals("tool:BATTERY", first("batt"))
        // 「市」同理只收 shi：古书里的 fu 会让「城市一卡通」的首字母接住磁力计的 cf
        assertEquals("source:MAGNETIC_FIELD", first("cf"))
        assertEquals(listOf("shi"), Pinyin.readings('市'))
        // 卡名里的「公交」「一卡通」别的工具都不沾，只有 NFC
        for (query in listOf("公交", "一卡通", "gongjiao")) assertEquals(query, listOf("tool:NFC"), index.search(query).map { it.entry.id })
    }

    @Test
    fun rangingFindsAllRangingTools() {
        val ranging = setOf(
            "tool:WIFI_RTT", "tool:LASER_DISTANCE",
        )
        for (query in listOf("测距", "ceju")) {
            val ids = index.search(query).map { it.entry.id }
            assertEquals(query, ranging, ids.filter { it in ranging }.toSet())
            // 都排在最前面，不被说明里偶然带「测距」的条目挤下去
            assertEquals(query, ranging, ids.take(ranging.size).toSet())
        }
    }

    @Test
    fun miscAndOtherFindTheOtherToolsCategory() {
        val other = ToolCatalog.inCategory(Category.OTHER).map { "tool:${it.id.name}" }.toSet()
        assertEquals(4, other.size)
        for (query in listOf("杂项", "其他", "zaxiang")) {
            val ids = index.search(query).map { it.entry.id }
            assertEquals(query, other, ids.take(other.size).toSet())
        }
        // 拼音能拆在别的标题的字中间（qita 先接住「读卡器探测」的「器探」），首字母更短，只要求这一类都在
        for (query in listOf("qita", "zx", "qt")) {
            val ids = index.search(query).map { it.entry.id }
            assertTrue(query, ids.containsAll(other))
        }
        // 别的分类的工具不带这两个别名
        assertTrue(entries.filter { it.id !in other }.none { "杂项" in it.keywords || "其他" in it.keywords })
    }

    @Test
    fun categoryAliasesDoNotCatchOtherInitials() {
        // 「其」不收 ji、「杂」不收 duo：不然 jt、dx 这样的首字母会先落到综合这一类上
        assertEquals(listOf("qi"), Pinyin.readings('其'))
        assertEquals(listOf("za"), Pinyin.readings('杂'))
        val other = ToolCatalog.inCategory(Category.OTHER).map { "tool:${it.id.name}" }.toSet()
        for (query in listOf("jt", "dx")) assertTrue(query, index.search(query).none { it.entry.id in other })
        assertTrue(index.search("jt").any { it.entry.id == "tool:NFC" })
    }

    @Test
    fun everyEntryIsFoundByItsEnglishNameAndEveryToolByItsEnglishBlurb() {
        for (entry in english) {
            val first = englishIndex.search(entry.title).firstOrNull()?.entry
            assertEquals(entry.title, first?.title)
            for (part in entry.subtitle.orEmpty().split(" · ")) assertTrue("$part → ${entry.title}", englishIndex.search(part).any { it.entry.id == entry.id })
        }
    }

    @Test
    fun commonEnglishWordsFindTheTool() {
        val bad = listOf(
            "decibel" to "tool:SOUND_LEVEL", "tuner" to "tool:PITCH", "qr" to "tool:BARCODE", "flashlight" to "tool:FLASH",
            "protractor" to "tool:GYRO_ANGLE", "barometer" to "tool:ALTITUDE_PRESSURE", "satellite" to "tool:SKY_VIEW", "bubble" to "tool:LEVEL",
            "remote" to "tool:IR_REMOTE", "wifi" to "tool:WIFI_SIGNAL", "north" to "tool:COMPASS", "lux" to "tool:LIGHT_METER",
            "tilt" to "tool:LEVEL", "torch" to "tool:FLASH", "transit card" to "tool:NFC", "webcam" to "tool:USB",
        ).mapNotNull { (query, id) ->
            val found = englishIndex.search(query).map { it.entry.id }
            "$query → $id：$found".takeIf { id !in found.take(3) }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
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
