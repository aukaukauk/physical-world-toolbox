package dev.toolbox.feature.gps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CoordinateMathTest {

    // ── 十进制度、度分秒 ──

    @Test
    fun smallSignedCoordinatesAndDecimalTiesKeepAllDigits() {
        assertEquals("-0.000000, 0.000001", CoordinateMath.clipboardText(-0.0, 0.0000005, CoordinateFormat.DECIMAL))
        assertEquals("0°00′00.01″ S", CoordinateMath.dms(-0.000003, 'N', 'S'))
        assertEquals("180°00′00.00″ W", CoordinateMath.dms(-179.999999999, 'E', 'W'))
    }

    @Test
    fun `decimal degrees use six decimals and hemisphere letters`() {
        assertEquals("40.748441° N", CoordinateMath.decimal(40.748441, 'N', 'S'))
        assertEquals("73.985664° W", CoordinateMath.decimal(-73.985664, 'E', 'W'))
        assertEquals("0.000000° N", CoordinateMath.decimal(0.0, 'N', 'S'))
        assertNull(CoordinateMath.decimal(Double.NaN, 'N', 'S'))
    }

    @Test
    fun `dms splits degrees minutes and seconds with two decimals`() {
        assertEquals("40°44′54.39″ N", CoordinateMath.dms(40.748441, 'N', 'S'))
        assertEquals("33°51′24.48″ S", CoordinateMath.dms(-33.8568, 'N', 'S'))
        assertEquals("116°23′51.00″ E", CoordinateMath.dms(116.3975, 'E', 'W'))
    }

    @Test
    fun `dms carries rounded seconds into the next minute and degree`() {
        // 10.999999° = 10°59′59.9964″，取整到 0.01″ 后是 11°00′00.00″，不能出现 60.00″
        assertEquals("11°00′00.00″ N", CoordinateMath.dms(10.999999, 'N', 'S'))
        // 0.0166666° = 59.99976″ → 1′00.00″
        assertEquals("0°01′00.00″ E", CoordinateMath.dms(0.0166666, 'E', 'W'))
        assertNull(CoordinateMath.dms(Double.POSITIVE_INFINITY, 'E', 'W'))
    }

    @Test
    fun `lines put latitude first and longitude second`() {
        assertEquals(
            CoordinateLines("39.908700° N", "116.397500° E"),
            CoordinateMath.lines(39.9087, 116.3975, CoordinateFormat.DECIMAL),
        )
        assertEquals(
            CoordinateLines("39°54′31.32″ N", "116°23′51.00″ E"),
            CoordinateMath.lines(39.9087, 116.3975, CoordinateFormat.DMS),
        )
        assertEquals(
            CoordinateLines("50S 448502 E", "4417798 N"),
            CoordinateMath.lines(39.9087, 116.3975, CoordinateFormat.UTM),
        )
    }

    @Test
    fun `invalid coordinates give no lines`() {
        assertNull(CoordinateMath.lines(Double.NaN, 0.0, CoordinateFormat.DECIMAL))
        assertNull(CoordinateMath.lines(91.0, 0.0, CoordinateFormat.DMS))
        assertNull(CoordinateMath.lines(0.0, 180.5, CoordinateFormat.DECIMAL))
        // UTM 不覆盖两极
        assertNull(CoordinateMath.lines(85.0, 0.0, CoordinateFormat.UTM))
        assertNotNull(CoordinateMath.lines(85.0, 0.0, CoordinateFormat.DECIMAL))
    }

    @Test
    fun `clipboard text is one line that map apps understand`() {
        assertEquals("39.908700, 116.397500", CoordinateMath.clipboardText(39.9087, 116.3975, CoordinateFormat.DECIMAL))
        assertEquals("-33.856800, 151.215300", CoordinateMath.clipboardText(-33.8568, 151.2153, CoordinateFormat.DECIMAL))
        assertEquals("39°54′31.32″ N 116°23′51.00″ E", CoordinateMath.clipboardText(39.9087, 116.3975, CoordinateFormat.DMS))
        assertEquals("50S 448502 4417798", CoordinateMath.clipboardText(39.9087, 116.3975, CoordinateFormat.UTM))
        assertNull(CoordinateMath.clipboardText(-85.0, 0.0, CoordinateFormat.UTM))
    }

    // ── UTM ──

    /** 参考值：独立的 Snyder 级数实现（WGS84）算出的，和 Krüger 级数在带内差不到 1 cm。 */
    private fun assertUtm(lat: Double, lon: Double, zone: String, easting: Double, northing: Double, tolerance: Double = 0.01) {
        val utm = CoordinateMath.utm(lat, lon)
        assertNotNull(utm)
        utm!!
        assertEquals(zone, "${utm.zone}${utm.band}")
        assertEquals(easting, utm.easting, tolerance)
        assertEquals(northing, utm.northing, tolerance)
    }

    @Test
    fun `utm matches reference values`() {
        assertUtm(40.748441, -73.985664, "18T", 585631.396, 4511327.034)
        assertUtm(39.9087, 116.3975, "50S", 448502.182, 4417797.609)
        assertUtm(31.2304, 121.4737, "51R", 354633.649, 3456140.530)
        assertUtm(-33.8568, 151.2153, "56H", 334900.570, 6252288.753)
        assertUtm(51.5074, -0.1278, "30U", 699316.234, 5710163.759)
        assertUtm(-80.0, -179.9, "1C", 443803.943, 1117013.303)
    }

    @Test
    fun `utm on the equator and central meridian`() {
        assertUtm(0.0, 3.0, "31N", 500000.0, 0.0, tolerance = 1e-6)
        // 南半球北距加 10 000 km
        assertUtm(-0.0001, 3.0, "31M", 500000.0, 9999988.947)
    }

    @Test
    fun `utm zone exceptions for norway and svalbard`() {
        assertUtm(60.0, 4.0, "32V", 221288.770, 6661953.041, tolerance = 0.05)
        assertUtm(78.0, 10.0, "33X", 384085.475, 8663320.202, tolerance = 0.05)
        assertUtm(84.0, 0.5, "31X", 470833.804, 9328726.756, tolerance = 0.05)
        assertEquals(31, CoordinateMath.utmZone(60.0, 2.9))
        assertEquals(32, CoordinateMath.utmZone(56.0, 3.0))
        assertEquals(31, CoordinateMath.utmZone(55.9, 3.0))
        assertEquals(31, CoordinateMath.utmZone(75.0, 8.9))
        assertEquals(33, CoordinateMath.utmZone(75.0, 9.0))
        assertEquals(35, CoordinateMath.utmZone(75.0, 21.0))
        assertEquals(37, CoordinateMath.utmZone(75.0, 41.9))
        assertEquals(38, CoordinateMath.utmZone(75.0, 42.0))
        assertEquals(1, CoordinateMath.utmZone(0.0, -180.0))
        assertEquals(60, CoordinateMath.utmZone(0.0, 180.0))
    }

    @Test
    fun `utm latitude bands skip I and O and X runs to 84 north`() {
        assertEquals('C', CoordinateMath.utmBand(-80.0))
        assertEquals('M', CoordinateMath.utmBand(-0.0001))
        assertEquals('N', CoordinateMath.utmBand(0.0))
        assertEquals('S', CoordinateMath.utmBand(39.9))
        assertEquals('W', CoordinateMath.utmBand(71.9))
        assertEquals('X', CoordinateMath.utmBand(72.0))
        assertEquals('X', CoordinateMath.utmBand(84.0))
    }

    @Test
    fun `utm is undefined outside 80 south to 84 north`() {
        assertNull(CoordinateMath.utm(84.01, 0.0))
        assertNull(CoordinateMath.utm(-80.01, 0.0))
        assertNull(CoordinateMath.utm(Double.NaN, 0.0))
        assertNotNull(CoordinateMath.utm(84.0, 0.0))
        assertNotNull(CoordinateMath.utm(-80.0, 0.0))
    }
}
