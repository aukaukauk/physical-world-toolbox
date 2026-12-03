package dev.toolbox.core.catalog

import dev.toolbox.R
import dev.toolbox.core.nav.Routes
import dev.toolbox.core.permission.AppPermission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCatalogTest {

    @Test
    fun `47 tools, one per id`() {
        assertEquals(47, ToolCatalog.all.size)
        assertEquals(ToolId.entries.toSet(), ToolCatalog.all.map { it.id }.toSet())
    }

    @Test
    fun `tool counts per category follow the PRD`() {
        val expected = mapOf(
            Category.LIGHT_COLOR to 9,
            Category.SOUND to 10,
            Category.MOTION to 4,
            Category.SIZE_ANGLE to 8,
            Category.POSITION to 7,
            Category.WIRELESS to 6,
            Category.DEVICE to 3,
        )
        assertEquals(expected, Category.entries.associateWith { ToolCatalog.inCategory(it).size })
    }

    @Test
    fun `categories are in PRD order`() {
        assertEquals(
            listOf("LIGHT_COLOR", "SOUND", "MOTION", "SIZE_ANGLE", "POSITION", "WIRELESS", "DEVICE"),
            Category.entries.map { it.name },
        )
    }

    @Test
    fun `v0_0_1 tools plus all of light and color are implemented and each has a route`() {
        val implemented = ToolCatalog.all.filter { it.implemented }.map { it.id }.toSet()
        assertEquals(
            setOf(ToolId.LIGHT_METER, ToolId.LEVEL, ToolId.COMPASS, ToolId.SOUND_LEVEL, ToolId.SKY_VIEW) +
                ToolCatalog.inCategory(Category.LIGHT_COLOR).map { it.id },
            implemented,
        )
        assertEquals(13, implemented.size)
        ToolId.entries.forEach { id ->
            if (id in implemented) assertNotNull(Routes.tool(id)) else assertNull(Routes.tool(id))
        }
    }

    @Test
    fun `camera tools need the camera permission and a back camera, emitters need none`() {
        listOf(ToolId.COLOR_PICKER, ToolId.COLOR_TEMPERATURE, ToolId.FLICKER_DETECTOR, ToolId.MAGNIFIER).forEach {
            val tool = ToolCatalog[it]
            assertEquals("$it", setOf(AppPermission.CAMERA), tool.permissions)
            assertFalse("$it", tool.isSupportedOn(Hardware.entries.toSet() - Hardware.BACK_CAMERA))
            // 只有前置摄像头也不行
            assertFalse("$it", tool.isSupportedOn(setOf(Hardware.CAMERA)))
            assertTrue("$it", tool.isSupportedOn(setOf(Hardware.BACK_CAMERA)))
        }
        val exposure = ToolCatalog[ToolId.EXPOSURE]
        assertTrue(exposure.permissions.isEmpty())
        assertEquals(setOf(AppPermission.CAMERA), exposure.optionalPermissions)
        assertTrue(exposure.isSupportedOn(setOf(Hardware.LIGHT)))
        assertTrue(exposure.isSupportedOn(setOf(Hardware.BACK_CAMERA)))
        assertFalse(exposure.isSupportedOn(setOf(Hardware.CAMERA)))

        val torch = ToolCatalog[ToolId.FLASHLIGHT]
        assertTrue(torch.permissions.isEmpty())
        assertFalse(torch.isSupportedOn(setOf(Hardware.BACK_CAMERA)))
        assertTrue(torch.isSupportedOn(setOf(Hardware.FLASH)))
        assertTrue(ToolCatalog[ToolId.STROBE].isSupportedOn(emptySet()))
        assertTrue(ToolCatalog[ToolId.COLOR_GENERATOR].isSupportedOn(emptySet()))
        assertTrue(AppPermission.CAMERA.supportedInThisVersion)
    }

    @Test
    fun `sections follow the new design and cover every tool once in catalog order`() {
        Category.entries.forEach { category ->
            val sectioned = ToolCatalog.sections(category).flatMap { it.tools }
            assertEquals("$category", ToolCatalog.inCategory(category).map { it.id }, sectioned)
        }
        fun counts(c: Category) = ToolCatalog.sections(c).map { it.tools.size }
        assertEquals(listOf(6, 3), counts(Category.LIGHT_COLOR))
        assertEquals(listOf(7, 3), counts(Category.SOUND))
        assertEquals(listOf(4), counts(Category.MOTION))
        assertEquals(listOf(4, 4), counts(Category.SIZE_ANGLE))
        assertEquals(listOf(2, 5), counts(Category.POSITION))
        assertEquals(listOf(4, 2), counts(Category.WIRELESS))
        assertEquals(listOf(3), counts(Category.DEVICE))
        // 头部分栏统计：光与色、声音、尺寸与角度、无线信号
        assertEquals(
            setOf(Category.LIGHT_COLOR, Category.SOUND, Category.SIZE_ANGLE, Category.WIRELESS),
            Category.entries.filter { ToolCatalog.showsSectionCounts(it) }.toSet(),
        )
    }

    @Test
    fun `category header text`() {
        // 假的 getString：只认这几个资源，按 strings_catalog.xml 的写法拼
        val fake = mapOf(
            R.string.catalog_tool_count to "%1\$d 个工具",
            R.string.catalog_section_count to "%1\$d 个%2\$s",
            R.string.catalog_count_separator to " · ",
            R.string.catalog_section_separator to "，",
            R.string.section_measure to "测量",
            R.string.section_emit to "发出",
            R.string.section_read_write_emit_count to "读写发射",
        )
        val string = { id: Int, args: Array<Any> -> String.format(fake.getValue(id), *args) }
        assertEquals("9 个工具 · 6 个测量，3 个发出", ToolCatalog.header(Category.LIGHT_COLOR).format(string))
        assertEquals("6 个工具 · 4 个测量，2 个读写发射", ToolCatalog.header(Category.WIRELESS).format(string))
        assertEquals("7 个工具", ToolCatalog.header(Category.POSITION).format(string))
    }

    @Test
    fun `sources behind each category`() {
        assertEquals(listOf(DataSourceId.LIGHT), ToolCatalog.sourcesBehind(Category.LIGHT_COLOR))
        assertEquals(listOf(DataSourceId.MICROPHONE), ToolCatalog.sourcesBehind(Category.SOUND))
        assertEquals(4, ToolCatalog.sourcesBehind(Category.MOTION).size)
        assertEquals(
            listOf(DataSourceId.MAGNETIC_FIELD, DataSourceId.PRESSURE, DataSourceId.GNSS_MEASUREMENTS),
            ToolCatalog.sourcesBehind(Category.POSITION),
        )
        assertEquals(
            listOf(DataSourceId.BATTERY, DataSourceId.VENDOR_SENSORS),
            ToolCatalog.sourcesBehind(Category.DEVICE),
        )
    }

    @Test
    fun `tags and card names`() {
        assertEquals(R.string.tool_level_card, ToolCatalog[ToolId.LEVEL].cardTitle)
        assertEquals(R.string.tool_compass, ToolCatalog[ToolId.COMPASS].cardTitle)
        assertEquals(
            setOf(ToolId.AR_MEASURE, ToolId.WIFI_RTT, ToolId.UWB_RANGING, ToolId.ALTITUDE_PRESSURE, ToolId.IR_REMOTE),
            ToolCatalog.all.filter { it.tag != null }.map { it.id }.toSet(),
        )
    }

    @Test
    fun `emit tools only in categories with an emit column`() {
        ToolCatalog.all.filter { Direction.EMIT in it.directions }.forEach {
            assertTrue("${it.id} 在 ${it.category}", it.category.hasEmitColumn)
        }
        Category.entries.filter { it.hasEmitColumn }.forEach { category ->
            assertTrue(ToolCatalog.inCategory(category).any { Direction.EMIT in it.directions })
        }
    }

    @Test
    fun `NFC measures and emits, sits in the measure column`() {
        val nfc = ToolCatalog[ToolId.NFC]
        assertEquals(setOf(Direction.MEASURE, Direction.EMIT), nfc.directions)
        assertEquals(Direction.MEASURE, nfc.primaryDirection)
        assertTrue(ToolCatalog.all.filter { it.id != ToolId.NFC }.all { it.directions.size == 1 })
    }

    @Test
    fun `columns cover every tool once, measure first`() {
        Category.entries.forEach { category ->
            val columns = ToolCatalog.columns(category)
            assertEquals(ToolCatalog.inCategory(category), columns.flatMap { it.second })
            assertEquals(Direction.MEASURE, columns.first().first)
            if (!category.hasEmitColumn) assertEquals(1, columns.size)
        }
    }

    @Test
    fun `implemented tools only need permissions this version can request`() {
        ToolCatalog.all.filter { it.implemented }.forEach { tool ->
            (tool.permissions + tool.optionalPermissions).forEach {
                assertTrue("${tool.id} 需要 $it", it.supportedInThisVersion)
            }
        }
        assertEquals(setOf(AppPermission.MICROPHONE), ToolCatalog[ToolId.SOUND_LEVEL].permissions)
        assertEquals(setOf(AppPermission.LOCATION_PRECISE), ToolCatalog[ToolId.SKY_VIEW].permissions)
        assertTrue(ToolCatalog[ToolId.COMPASS].permissions.isEmpty())
        assertEquals(setOf(AppPermission.LOCATION_APPROXIMATE), ToolCatalog[ToolId.COMPASS].optionalPermissions)
        assertTrue(ToolCatalog[ToolId.LIGHT_METER].permissions.isEmpty())
        assertTrue(ToolCatalog[ToolId.LEVEL].permissions.isEmpty())
    }

    @Test
    fun `tools that read a data source declare some hardware requirement`() {
        ToolCatalog.all.filter { it.sources.isNotEmpty() }.forEach { tool ->
            assertTrue("${tool.id}", tool.requires.isNotEmpty())
        }
    }

    @Test
    fun `support depends on hardware alternatives`() {
        val level = ToolCatalog[ToolId.LEVEL]
        assertTrue(level.isSupportedOn(setOf(Hardware.ACCELEROMETER)))
        assertTrue(level.isSupportedOn(setOf(Hardware.GRAVITY)))
        assertFalse(level.isSupportedOn(emptySet()))

        val compass = ToolCatalog[ToolId.COMPASS]
        assertTrue(compass.isSupportedOn(setOf(Hardware.MAGNETOMETER, Hardware.ACCELEROMETER)))
        assertFalse(compass.isSupportedOn(setOf(Hardware.ROTATION_VECTOR, Hardware.ACCELEROMETER)))

        // 没有硬件要求的工具在任何手机上都支持
        assertTrue(ToolCatalog[ToolId.RULER].isSupportedOn(emptySet()))
    }

    @Test
    fun `usingSource lists the tools behind a data source`() {
        assertEquals(listOf(ToolId.LIGHT_METER, ToolId.EXPOSURE), ToolCatalog.usingSource(DataSourceId.LIGHT).map { it.id })
        assertTrue(ToolId.COMPASS in ToolCatalog.usingSource(DataSourceId.MAGNETIC_FIELD).map { it.id })
        // 新稿的顺序
        assertEquals(
            listOf(ToolId.G_METER, ToolId.LEVEL, ToolId.VIBRATION_SPECTRUM),
            ToolCatalog.usingSource(DataSourceId.ACCELEROMETER).map { it.id },
        )
        assertTrue(ToolCatalog.usingSource(DataSourceId.GYROSCOPE).isEmpty())
        // 新稿没画的按工具声明推出来
        assertEquals(
            listOf(ToolId.GPS, ToolId.SKY_VIEW, ToolId.SPEEDOMETER, ToolId.TRACK),
            ToolCatalog.usingSource(DataSourceId.GNSS).map { it.id },
        )
        // 列出来的工具都真的读这个数据源（「用到它的工具」不能是凭空写的）
        DataSourceId.entries.forEach { source ->
            ToolCatalog.usingSource(source).forEach { assertTrue("$source ${it.id}", source in it.sources) }
        }
    }

    @Test
    fun `pending sources are the non-sensor ones not wired this round`() {
        assertEquals(
            setOf(
                DataSourceId.GNSS_MEASUREMENTS, DataSourceId.CELLULAR, DataSourceId.WIFI,
                DataSourceId.BLUETOOTH, DataSourceId.BATTERY, DataSourceId.VENDOR_SENSORS,
            ),
            DataSourceId.entries.filter { it.pending }.toSet(),
        )
        assertEquals(10, DataSourceId.homeList.size)
    }

    @Test
    fun `data layer holds nine sensors and the microphone`() {
        assertEquals(10, DataSourceId.dataLayer.size)
        assertTrue(DataSourceId.MICROPHONE in DataSourceId.dataLayer)
        assertFalse(DataSourceId.GNSS in DataSourceId.dataLayer)
    }

    @Test
    fun `string resources are distinct`() {
        val names = ToolCatalog.all.map { it.name }
        val blurbs = ToolCatalog.all.map { it.blurb }
        assertEquals(names.size, names.toSet().size)
        assertEquals(blurbs.size, blurbs.toSet().size)
    }
}
