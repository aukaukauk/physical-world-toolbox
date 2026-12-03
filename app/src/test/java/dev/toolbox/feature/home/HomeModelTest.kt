package dev.toolbox.feature.home

import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.feature.compass.CompassMath
import dev.toolbox.feature.level.LevelMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeModelTest {

    @Test
    fun `category tiles come from the catalog`() {
        val tiles = CategoryTileUi.all(ToolCatalog)
        assertEquals(Category.entries, tiles.map { it.category })
        assertEquals(listOf(9, 10, 4, 8, 7, 6, 3), tiles.map { it.toolCount })
        assertEquals(
            setOf(Category.LIGHT_COLOR, Category.SOUND, Category.WIRELESS),
            tiles.filter { it.hasEmit }.map { it.category }.toSet(),
        )
    }

    @Test
    fun `live tiles need their sensors`() {
        val all = DataSourceId.dataLayer.toSet()
        assertEquals(LiveTile.entries, LiveTile.available(all))
        assertEquals(emptyList<LiveTile>(), LiveTile.available(setOf(DataSourceId.MICROPHONE)))
        assertEquals(
            listOf(LiveTile.LEVEL),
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
