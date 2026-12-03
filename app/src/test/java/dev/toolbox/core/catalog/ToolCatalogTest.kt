package dev.toolbox.core.catalog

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
    fun `exactly the five v0_0_1 tools are implemented and each has a route`() {
        val implemented = ToolCatalog.all.filter { it.implemented }.map { it.id }.toSet()
        assertEquals(
            setOf(ToolId.LIGHT_METER, ToolId.LEVEL, ToolId.COMPASS, ToolId.SOUND_LEVEL, ToolId.SKY_VIEW),
            implemented,
        )
        ToolId.entries.forEach { id ->
            if (id in implemented) assertNotNull(Routes.tool(id)) else assertNull(Routes.tool(id))
        }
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
