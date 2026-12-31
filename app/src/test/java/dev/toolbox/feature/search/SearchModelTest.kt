package dev.toolbox.feature.search

import dev.toolbox.R
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.search.catalogSearchEntries
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.RawSensor
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorHardwareInfo
import dev.toolbox.core.source.SensorListing
import dev.toolbox.feature.category.ToolCardStatus
import dev.toolbox.feature.category.ToolCardUi
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class SearchModelTest {

    private companion object {
        /** 真的中文文案（从 res/values 读），和 app 里看到的一样。 */
        val strings: (Int) -> String by lazy {
            val files = requireNotNull(File("src/main/res/values").listFiles())
                .filter { it.name.startsWith("strings") && it.extension == "xml" }
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            val values = buildMap {
                for (file in files) {
                    val nodes = xml.parse(file).getElementsByTagName("string")
                    for (i in 0 until nodes.length) {
                        val node = nodes.item(i) as Element
                        put(node.getAttribute("name"), node.textContent)
                    }
                }
            }
            val names = R.string::class.java.fields.associate { field -> field.getInt(null) to field.name }
            val lookup: (Int) -> String = { id -> values.getValue(names.getValue(id)) }
            lookup
        }
        val entries by lazy { catalogSearchEntries(strings) }
        val everything by lazy { SearchCatalog(entries, HardwareInventory.EVERYTHING) }
    }

    // ── id → 跳转目标 ──

    @Test
    fun everyToolIdRoundTrips() {
        for (id in ToolId.entries) {
            assertEquals(SearchTarget.Tool(id), SearchTarget.parse("tool:${id.name}"))
        }
    }

    @Test
    fun everyDataSourceRoundTrips() {
        for (id in DataSourceId.entries) {
            assertEquals(SearchTarget.Source(id), SearchTarget.parse("source:${id.name}"))
        }
    }

    @Test
    fun everyCatalogEntryMapsToATargetAndCoversEveryEnum() {
        val targets = entries.map { requireNotNull(SearchTarget.parse(it.id)) { it.id } }
        assertEquals(ToolId.entries.toSet(), targets.filterIsInstance<SearchTarget.Tool>().map { it.id }.toSet())
        assertEquals(DataSourceId.entries.toSet() - DataSourceId.GNSS, targets.filterIsInstance<SearchTarget.Source>().map { it.id }.toSet())
    }

    @Test
    fun unknownIdsAreRejected() {
        listOf(
            "", "tool:", "source:", "tool:NOPE", "source:NOPE", "tool:light_meter", "LIGHT_METER",
            "category:LIGHT_COLOR", "tool:LIGHT_METER ", " tool:LIGHT_METER", "source:LIGHT_METER", "tool:LIGHT",
        ).forEach { assertNull(it, SearchTarget.parse(it)) }
    }

    @Test
    fun targetCategoriesComeFromTheCatalog() {
        assertEquals(ToolCatalog[ToolId.COMPASS].category, SearchTarget.Tool(ToolId.COMPASS).category)
        assertEquals(DataSourceId.PRESSURE.category, SearchTarget.Source(DataSourceId.PRESSURE).category)
    }

    // ── 本机的传感器 ──

    private fun raw(type: Int, name: String, vendor: String, stringType: String, default: Boolean = false, mode: ReportingMode = ReportingMode.CONTINUOUS) =
        RawSensor(
            type, stringType, name, vendor, false, mode, default,
            SensorHardwareInfo(name, vendor, 1, 10f, 0.01f, 0.2f, 5_000, mode, false, 16_667, type, stringType),
        )

    private val sensors = SensorListing.build(
        listOf(
            raw(1, "BMI260 Accelerometer Non-wakeup", "Bosch", "android.sensor.accelerometer", default = true),
            raw(4, "BMI260 Gyroscope", "Bosch", "android.sensor.gyroscope", default = true),
            raw(17, "Significant Motion", "Qualcomm", "android.sensor.significant_motion", default = true, mode = ReportingMode.ONE_SHOT),
            raw(65_601, "amd", "Qualcomm", "qti.sensor.amd"),
        ),
    )
    private val withSensors = SearchCatalog(entries.withSensors(sensors, strings), HardwareInventory(HardwareInventory.EVERYTHING.present, sensors))

    private fun found(query: String) = withSensors.search(query).map { it.target }

    @Test
    fun sensorsAreFoundByModelVendorAndType() {
        val accelerometer = SearchTarget.Source(DataSourceId.ACCELEROMETER)
        val gyroscope = SearchTarget.Source(DataSourceId.GYROSCOPE)
        val amd = SearchTarget.Sensor(sensors.single { it.type == 65_601 })
        assertEquals(setOf(accelerometer, gyroscope), found("bosch").toSet())
        assertEquals(listOf(gyroscope), found("BMI260 gyro"))
        assertEquals(listOf(amd), found("qti.sensor"))
        assertEquals(listOf(amd), found("65601"))
        // 触发类的「数据源」页签上不列，这里要找得到
        val motion = SearchTarget.Sensor(sensors.single { it.type == 17 })
        assertEquals(listOf(motion), found("significant"))
        assertTrue(withSensors.search("qualcomm").all { it.status.clickable })
    }

    @Test
    fun aKnownSensorIsListedOnceWithItsModel() {
        val hit = withSensors.search("加速度计").single { it.target == SearchTarget.Source(DataSourceId.ACCELEROMETER) }
        assertTrue(hit.subtitle.orEmpty(), hit.subtitle.orEmpty().endsWith(" · BMI260 Accelerometer"))
        assertEquals(1, withSensors.search("bmi260 acc").size)
    }

    // ── 状态：和分类页同样的判断 ──

    @Test
    fun toolStatusMatchesTheCategoryPage() {
        val partial = HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.BAROMETER - Hardware.MICROPHONE)
        for (hardware in listOf(HardwareInventory.EVERYTHING, partial, HardwareInventory(emptySet()))) {
            for (tool in ToolCatalog.all) {
                val expected = when (ToolCardUi.of(tool, hardware).status) {
                    ToolCardStatus.READY -> SearchResultStatus.READY
                    ToolCardStatus.TODO -> SearchResultStatus.TODO
                    ToolCardStatus.UNSUPPORTED -> SearchResultStatus.UNSUPPORTED
                }
                assertEquals(tool.id.name, expected, SearchResultStatus.of(SearchTarget.Tool(tool.id), hardware))
            }
        }
    }

    @Test
    fun sourceStatusAbsentBeatsPending() {
        val noLight = HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.LIGHT)
        assertEquals(SearchResultStatus.ABSENT, SearchResultStatus.of(SearchTarget.Source(DataSourceId.LIGHT), noLight))
        for (id in DataSourceId.entries) {
            val expected = if (id.pending) SearchResultStatus.PENDING else SearchResultStatus.READY
            assertEquals(id.name, expected, SearchResultStatus.of(SearchTarget.Source(id), HardwareInventory.EVERYTHING))
            assertEquals(id.name, SearchResultStatus.ABSENT, SearchResultStatus.of(SearchTarget.Source(id), HardwareInventory(emptySet())))
        }
    }

    @Test
    fun onlyReadyResultsAreClickable() {
        assertEquals(listOf(SearchResultStatus.READY), SearchResultStatus.entries.filter { it.clickable })
        SearchResultStatus.entries.filter { !it.clickable }.forEach { assertTrue(it.name, it.label != null) }
    }

    // ── 标题分段 ──

    @Test
    fun noHighlightsIsOnePlainSegment() {
        assertEquals(listOf(TitleSegment("声级计", false)), titleSegments("声级计", emptyList()))
    }

    @Test
    fun emptyTitleHasNoSegments() {
        assertEquals(emptyList<TitleSegment>(), titleSegments("", listOf(0..3)))
    }

    @Test
    fun singleRangeSplitsIntoThree() {
        assertEquals(
            listOf(TitleSegment("全", false), TitleSegment("传感", true), TitleSegment("器列表", false)),
            titleSegments("全传感器列表", listOf(1..2)),
        )
    }

    @Test
    fun wholeTitleHighlighted() {
        assertEquals(listOf(TitleSegment("指南针", true)), titleSegments("指南针", listOf(0..2)))
    }

    @Test
    fun multipleRangesAndGaps() {
        // 「AR 测量」这样的名字里空格不在命中里：A、R 和 测、量 是两段
        assertEquals(
            listOf(TitleSegment("AR", true), TitleSegment(" ", false), TitleSegment("测量", true)),
            titleSegments("AR 测量", listOf(0..1, 3..4)),
        )
    }

    @Test
    fun overlappingUnorderedAndAdjacentRangesMerge() {
        assertEquals(
            listOf(TitleSegment("abcd", true), TitleSegment("ef", false)),
            titleSegments("abcdef", listOf(2..3, 0..1, 1..2)),
        )
    }

    @Test
    fun emptyAndOutOfBoundsRangesAreIgnoredOrClamped() {
        assertEquals(listOf(TitleSegment("abc", false)), titleSegments("abc", listOf(IntRange.EMPTY, 2..1, 5..9, -4..-1)))
        assertEquals(
            listOf(TitleSegment("a", false), TitleSegment("bc", true)),
            titleSegments("abc", listOf(1..99)),
        )
        assertEquals(
            listOf(TitleSegment("ab", true), TitleSegment("c", false)),
            titleSegments("abc", listOf(-3..1)),
        )
    }

    @Test
    fun surrogatePairsAreNotSplit() {
        val title = "a😀b"
        assertEquals(
            listOf(TitleSegment("a", false), TitleSegment("😀", true), TitleSegment("b", false)),
            titleSegments(title, listOf(2..2)),
        )
    }

    @Test
    fun segmentsAlwaysRebuildTheTitle() {
        val title = "海拔与气压趋势"
        val cases = listOf(emptyList(), listOf(0..0), listOf(6..6), listOf(1..2, 4..9), listOf(-1..100))
        for (ranges in cases) assertEquals(title, titleSegments(title, ranges).joinToString("") { it.text })
    }

    // ── 整个目录上的搜索 ──

    @Test
    fun pinyinInitialsAndEnglishFindTheExpectedFirstResult() {
        val expected = mapOf(
            "sjj" to SearchTarget.Tool(ToolId.SOUND_LEVEL),
            "shengji" to SearchTarget.Tool(ToolId.SOUND_LEVEL),
            "znz" to SearchTarget.Tool(ToolId.COMPASS),
            "lux" to SearchTarget.Tool(ToolId.LIGHT_METER),
            "gps" to SearchTarget.Tool(ToolId.GPS),
        )
        for ((query, target) in expected) assertEquals(query, target, everything.search(query).first().target)
    }

    @Test
    fun highlightsPointAtTheMatchedCharacters() {
        val hit = everything.search("sjj").first()
        assertEquals("声级计", hit.title)
        assertEquals(listOf(TitleSegment("声级计", true)), titleSegments(hit.title, hit.highlights))
    }

    @Test
    fun searchedWordsGoToTheFrontOnceAndAreCapped() {
        assertEquals(listOf("LUX", "a"), listOf("a", "lux").withSearched("  LUX "))
        assertEquals(listOf("a"), listOf("a").withSearched("  "))
        val full = (1..SEARCH_HISTORY_MAX).map { "w$it" }
        assertEquals(listOf("new") + full.dropLast(1), full.withSearched("new"))
    }

    @Test
    fun resultsCarryTheirStatus() {
        val hardware = HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.BAROMETER)
        val noBarometer = SearchCatalog(entries, hardware, AppPreferences(showUnsupported = true))
        val pressure = noBarometer.search("qiya").first { it.target == SearchTarget.Source(DataSourceId.PRESSURE) }
        assertEquals(SearchResultStatus.ABSENT, pressure.status)
    }

    @Test
    fun toolsTheUserTurnedOffAreNotFound() {
        val query = "shengjiji"
        val tool = SearchTarget.Tool(ToolId.SOUND_LEVEL)
        assertTrue(everything.search(query).any { it.target == tool })
        val off = AppPreferences(showUnsupported = true, hiddenTools = setOf(ToolId.SOUND_LEVEL))
        assertTrue(SearchCatalog(entries, HardwareInventory.EVERYTHING, off).search(query).none { it.target == tool })
    }

    @Test
    fun resultsWithoutTheirHardwareAreLeftOutUnlessShown() {
        val hardware = HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.BAROMETER)
        val hidden = SearchCatalog(entries, hardware).search("qiya")
        assertTrue(hidden.none { it.status.missingHardware })
        assertTrue(hidden.none { it.target == SearchTarget.Source(DataSourceId.PRESSURE) })
    }
}
