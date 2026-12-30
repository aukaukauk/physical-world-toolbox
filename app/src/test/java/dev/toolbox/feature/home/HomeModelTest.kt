package dev.toolbox.feature.home

import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.settings.AppPreferences
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.feature.compass.CompassMath
import dev.toolbox.feature.level.LevelMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeModelTest {

    // ── 页签 ──

    @Test
    fun `back goes to the tools tab first, then leaves`() {
        assertNull(HomeTab.TOOLS.backTarget())
        assertEquals(HomeTab.TOOLS, HomeTab.SOURCES.backTarget())
        assertEquals(HomeTab.TOOLS, HomeTab.RECORDS.backTarget())
        // 回到「工具」以后再按就交给系统
        assertNull(HomeTab.RECORDS.backTarget()!!.backTarget())
    }

    @Test
    fun `search bar shows only on tools`() {
        assertEquals(listOf(HomeTab.TOOLS), HomeTab.entries.filter { it.showsSearchBar })
    }

    @Test
    fun `saved tab name is restored, unknown names fall back to tools`() {
        HomeTab.entries.forEach { assertEquals(it, HomeTab.parse(it.name)) }
        assertEquals(HomeTab.TOOLS, HomeTab.parse(null))
        assertEquals(HomeTab.TOOLS, HomeTab.parse("DATA"))
        assertEquals(HomeTab.TOOLS, HomeTab.parse(""))
    }

    // ── 工具页签 ──

    @Test
    fun `category tiles come from the catalog`() {
        val tiles = CategoryTileUi.all(ToolCatalog, HardwareInventory.EVERYTHING)
        assertEquals(Category.entries, tiles.map { it.category })
        assertEquals(listOf(10, 9, 7, 7, 8, 4, 5), tiles.map { it.toolCount })
    }

    @Test
    fun `category tiles leave out tools without their hardware unless shown`() {
        val noIr = HardwareInventory(HardwareInventory.EVERYTHING.present - Hardware.CONSUMER_IR)
        // 红外发射、红外快门
        assertEquals(8, CategoryTileUi.all(ToolCatalog, noIr).first().toolCount)
        assertEquals(10, CategoryTileUi.all(ToolCatalog, noIr, AppPreferences(showUnsupported = true)).first().toolCount)
    }

    @Test
    fun `category grid puts other tools bottom right and device across both columns`() {
        val rows = CategoryRowUi.of(CategoryTileUi.all(ToolCatalog, HardwareInventory.EVERYTHING))
        assertEquals(
            listOf(
                listOf(Category.LIGHT_COLOR, Category.SOUND),
                listOf(Category.MOTION, Category.POSITION),
                listOf(Category.WIRELESS, Category.OTHER),
                listOf(Category.DEVICE),
            ),
            rows.map { row -> row.tiles.map { it.category } },
        )
        assertEquals(listOf(false, false, false, true), rows.map { it.wide })
    }

    @Test
    fun `a category without tools loses its tile and a leftover tile goes wide`() {
        val motion = ToolCatalog.inCategory(Category.MOTION).map { it.id }.toSet()
        val tiles = CategoryTileUi.all(ToolCatalog, HardwareInventory.EVERYTHING, AppPreferences(hiddenTools = motion))
        assertEquals(Category.entries - Category.MOTION, tiles.map { it.category })
        val rows = CategoryRowUi.of(tiles)
        assertEquals(listOf(false, false, true, true), rows.map { it.wide })
        assertEquals(listOf(Category.OTHER), rows[2].tiles.map { it.category })
    }

    @Test
    fun `home tiles keep the saved choice and fill the gaps`() {
        val all = LiveTile.entries
        val default = listOf(LiveTile.LIGHT, LiveTile.LEVEL, LiveTile.COMPASS)
        assertEquals(default, HomeTiles.resolve(emptyList(), all))
        assertEquals(
            listOf(LiveTile.PRESSURE, LiveTile.LEVEL, LiveTile.BATTERY_LEVEL),
            HomeTiles.resolve(listOf("PRESSURE", "LEVEL", "BATTERY_LEVEL"), all),
        )
        // 认不出的、重复的去掉，空位按顺序补，不和选过的重复
        assertEquals(
            listOf(LiveTile.LEVEL, LiveTile.LIGHT, LiveTile.COMPASS),
            HomeTiles.resolve(listOf("NOPE", "LEVEL", "LEVEL"), all),
        )
        // 本机没有光线传感器和气压计
        val fewer = all - LiveTile.LIGHT - LiveTile.PRESSURE
        assertEquals(
            listOf(LiveTile.LEVEL, LiveTile.COMPASS, LiveTile.G_FORCE),
            HomeTiles.resolve(listOf("PRESSURE"), fewer),
        )
        assertEquals(listOf(LiveTile.BATTERY_LEVEL), HomeTiles.resolve(emptyList(), listOf(LiveTile.BATTERY_LEVEL)))
    }

    @Test
    fun `choosing a reading that is already shown swaps the two`() {
        val tiles = listOf(LiveTile.LIGHT, LiveTile.LEVEL, LiveTile.COMPASS)
        assertEquals(listOf(LiveTile.LIGHT, LiveTile.PRESSURE, LiveTile.COMPASS), HomeTiles.put(tiles, 1, LiveTile.PRESSURE))
        assertEquals(listOf(LiveTile.COMPASS, LiveTile.LEVEL, LiveTile.LIGHT), HomeTiles.put(tiles, 0, LiveTile.COMPASS))
        assertEquals(tiles, HomeTiles.put(tiles, 1, LiveTile.LEVEL))
        assertEquals(tiles, HomeTiles.put(tiles, 3, LiveTile.PRESSURE))
    }

    @Test
    fun `a phone with everything offers every reading`() {
        val everything = HardwareInventory.EVERYTHING
        assertEquals(LiveTile.entries, LiveTile.available(LiveReadings.candidates(everything).toSet()))
        val noBattery = HardwareInventory(everything.present - Hardware.BATTERY)
        assertEquals(
            LiveTile.entries - LiveTile.BATTERY_LEVEL - LiveTile.BATTERY_TEMPERATURE,
            LiveTile.available(LiveReadings.candidates(noBattery).toSet()),
        )
    }

    @Test
    fun `live tiles need their sensors`() {
        val all = DataSourceId.entries.toSet()
        assertEquals(LiveTile.entries, LiveTile.available(all))
        assertEquals(emptyList<LiveTile>(), LiveTile.available(setOf(DataSourceId.MICROPHONE)))
        assertEquals(
            listOf(LiveTile.LEVEL, LiveTile.G_FORCE),
            LiveTile.available(setOf(DataSourceId.ACCELEROMETER)),
        )
        assertEquals(DataSourceId.GRAVITY, LiveTile.levelSource(all))
        assertEquals(DataSourceId.ACCELEROMETER, LiveTile.levelSource(setOf(DataSourceId.ACCELEROMETER)))
        assertNull(LiveTile.levelSource(setOf(DataSourceId.LIGHT)))
        assertEquals(
            listOf(LiveTile.LIGHT, LiveTile.COMPASS),
            LiveTile.available(setOf(DataSourceId.LIGHT, DataSourceId.ROTATION_VECTOR)),
        )
    }

    @Test
    fun `live tiles never need a permission`() {
        // 首页不为一张卡片申请权限：三格对应的工具都不需要权限
        LiveTile.entries.mapNotNull { it.tool }.forEach { assertTrue(ToolCatalog[it].permissions.isEmpty()) }
    }

    @Test
    fun `lux uses k above ten thousand`() {
        assertEquals("318", HomeFormat.lux(318.4f))
        assertEquals("9999", HomeFormat.lux(9999f))
        assertEquals("12.3k", HomeFormat.lux(12_345f))
    }

    @Test
    fun `tilt and heading text`() {
        assertEquals("0.6°", HomeFormat.tilt(0.61f))
        assertEquals("247°", HomeFormat.heading(247.2f))
        assertEquals("0°", HomeFormat.heading(359.6f))
    }

    @Test
    fun `live number picks the format of each tile`() {
        assertEquals("318", HomeFormat.liveNumber(LiveTile.LIGHT, 318.4f))
        assertEquals("0.6°", HomeFormat.liveNumber(LiveTile.LEVEL, -0.61f))
        assertEquals("247°", HomeFormat.liveNumber(LiveTile.COMPASS, 247.2f))
        assertEquals("1.00", HomeFormat.liveNumber(LiveTile.G_FORCE, 1.001f))
        assertEquals("1013", HomeFormat.liveNumber(LiveTile.PRESSURE, 1013.2f))
        assertEquals("46", HomeFormat.liveNumber(LiveTile.MAGNETIC, 46.3f))
        assertEquals("82", HomeFormat.liveNumber(LiveTile.BATTERY_LEVEL, 82f))
        assertEquals("31.5", HomeFormat.liveNumber(LiveTile.BATTERY_TEMPERATURE, 31.5f))
    }

    @Test
    fun `a reading looks the same only while its number and caption stay as they were`() {
        assertTrue(HomeFormat.looksSame(LiveTile.LIGHT, 318.2f, 318.4f))
        assertFalse(HomeFormat.looksSame(LiveTile.LIGHT, 318.2f, 318.6f))
        assertTrue(HomeFormat.looksSame(LiveTile.LEVEL, 0.61f, -0.58f))
        assertFalse(HomeFormat.looksSame(LiveTile.LEVEL, 0.61f, 0.72f))
        assertTrue(HomeFormat.looksSame(LiveTile.COMPASS, 359.6f, 0.2f))
        assertFalse(HomeFormat.looksSame(LiveTile.COMPASS, 22.4f, 22.6f))
        assertTrue(HomeFormat.looksSame(LiveTile.G_FORCE, 1.001f, 0.999f))
    }

    @Test
    fun `fast tile comparisons include units, zero signs and directions`() {
        val cases = listOf(-1e9f, -100.5f, -.25f, -.05f, -.004f, -0f, 0f, .003f, 22.49f, 22.5f, 359.6f, 9999.9f, 10000f, 10120f)
        for (tile in LiveTile.entries) for (a in cases) for (b in cases) {
            val expected = HomeFormat.liveNumber(tile, a) == HomeFormat.liveNumber(tile, b) &&
                HomeFormat.liveCaption(tile, a) == HomeFormat.liveCaption(tile, b)
            assertEquals("$tile $a $b", expected, HomeFormat.looksSame(tile, a, b))
        }
    }

    @Test
    fun `home tiles show the same text as the level and compass screens`() {
        var v = 0f
        while (v < 45f) {
            assertEquals(LevelMath.formatMagnitude(v), HomeFormat.tilt(v))
            v += 0.05f
        }
        var h = -10f
        while (h < 370f) {
            assertEquals(CompassMath.formatHeading(h), HomeFormat.heading(h))
            h += 0.25f
        }
    }

    @Test
    fun `home tilt is the level tilt from core measure`() {
        // 平放、左右各抬一点、竖起来：首页的倾角就是 Tilt.total
        val flat = TiltMath.fromGravity(0f, 0f, 9.81f)!!
        assertEquals("0.0°", HomeFormat.tilt(flat.total))
        val tilted = TiltMath.fromGravity(0f, 9.8f, 0f)!!
        assertEquals("90.0°", HomeFormat.tilt(tilted.total))
    }

    @Test
    fun `compass points are centred on their direction`() {
        assertEquals(R.string.home_point_n, HomeFormat.compassPoint(0f))
        assertEquals(R.string.home_point_n, HomeFormat.compassPoint(22.4f))
        assertEquals(R.string.home_point_ne, HomeFormat.compassPoint(22.5f))
        assertEquals(R.string.home_point_e, HomeFormat.compassPoint(90f))
        assertEquals(R.string.home_point_sw, HomeFormat.compassPoint(247f))
        assertEquals(R.string.home_point_nw, HomeFormat.compassPoint(337.4f))
        assertEquals(R.string.home_point_n, HomeFormat.compassPoint(337.5f))
        assertEquals(R.string.home_point_n, HomeFormat.compassPoint(359.9f))
        assertEquals(R.string.home_point_w, HomeFormat.compassPoint(-90f))
    }
}
