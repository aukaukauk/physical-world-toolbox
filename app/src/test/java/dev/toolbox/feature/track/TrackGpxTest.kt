package dev.toolbox.feature.track

import java.io.ByteArrayInputStream
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

class TrackGpxTest {
    private val ns = "http://www.topografix.com/GPX/1/1"

    // 2026-12-03T15:04:05Z
    private val t0 = 1_796_310_245_000L

    private fun point(lat: Double, lon: Double, seconds: Long, segment: Int = 0, ele: Double? = null, utc: Boolean = true) =
        TrackPoint(GeoPoint(lat, lon), 4f, seconds * 1000, utcMillis = if (utc) t0 + seconds * 1000 else null, mslAltitudeMeters = ele, segment = segment)

    private fun track(points: List<TrackPoint>, name: String = "轨迹测量 2026-12-03 23:05", desc: String? = "距离 10 m") =
        GpxTrack(name = name, description = desc, creator = "工具箱", createdUtcMillis = t0, points = points)

    private fun parse(xml: String): Document {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))
    }

    private fun Document.all(tag: String): List<Element> {
        val nodes = getElementsByTagNameNS(ns, tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun Element.children(tag: String): List<Element> {
        val nodes = getElementsByTagNameNS(ns, tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test
    fun timeIsUtcIso8601ToTheSecond() {
        assertEquals("2026-12-03T15:04:05Z", TrackGpx.time(t0))
        assertEquals("2026-12-03T15:04:05Z", TrackGpx.time(t0 + 999))
        assertEquals("1970-01-01T00:00:00Z", TrackGpx.time(0))
    }

    @Test
    fun timeDoesNotDependOnDefaultLocaleOrZone() {
        val locale = Locale.getDefault()
        val zone = java.util.TimeZone.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
            assertEquals("2026-12-03T15:04:05Z", TrackGpx.time(t0))
        } finally {
            Locale.setDefault(locale)
            java.util.TimeZone.setDefault(zone)
        }
    }

    @Test
    fun coordinatesHaveSevenDecimalsAndDotSeparator() {
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("39.9042123", TrackGpx.coordinate(39.90421234))
            assertEquals("-122.0000001", TrackGpx.coordinate(-122.0000001))
            assertEquals("116.4000000", TrackGpx.coordinate(116.4))
            assertEquals("12.3", TrackGpx.elevation(12.34))
            val xml = TrackGpx.toGpx(track(listOf(point(39.9, 116.4, 0, ele = 43.25))))
            assertFalse(xml.contains("39,9"))
            assertTrue(xml.contains("lat=\"39.9000000\" lon=\"116.4000000\""))
        } finally {
            Locale.setDefault(locale)
        }
    }

    @Test
    fun escapesText() {
        assertEquals("a &amp; b &lt;c&gt; &quot;d&quot; &apos;e&apos;", TrackGpx.escape("a & b <c> \"d\" 'e'"))
        // XML 1.0 不允许的控制字符去掉，换行、制表符和中文、表情保留
        assertEquals("ab\tc\n轨迹😀", TrackGpx.escape("a\u0000b\tc\n轨迹\u0007😀"))
        val xml = TrackGpx.toGpx(track(listOf(point(1.0, 2.0, 0)), name = "A&B <测试>", desc = "x\"y"))
        val doc = parse(xml)
        assertEquals("A&B <测试>", doc.all("name").first().textContent)
        assertEquals("x\"y", doc.all("desc").single().textContent)
    }

    @Test
    fun emptyTrackIsValidGpxWithoutSegments() {
        val xml = TrackGpx.toGpx(track(emptyList(), desc = null))
        val doc = parse(xml)
        val root = doc.documentElement
        assertEquals("gpx", root.localName)
        assertEquals(ns, root.namespaceURI)
        assertEquals("1.1", root.getAttribute("version"))
        assertEquals("工具箱", root.getAttribute("creator"))
        assertEquals(1, doc.all("trk").size)
        assertEquals(0, doc.all("trkseg").size)
        assertEquals(0, doc.all("trkpt").size)
        assertEquals(0, doc.all("desc").size)
    }

    @Test
    fun singlePoint() {
        val doc = parse(TrackGpx.toGpx(track(listOf(point(39.9042, 116.4074, 5)))))
        assertEquals(1, doc.all("trkseg").size)
        val pt = doc.all("trkpt").single()
        assertEquals("39.9042000", pt.getAttribute("lat"))
        assertEquals("116.4074000", pt.getAttribute("lon"))
        assertEquals("2026-12-03T15:04:10Z", pt.children("time").single().textContent)
        // 没有海平面高：不写 ele（不填 0）
        assertEquals(0, pt.children("ele").size)
    }

    @Test
    fun elevationOnlyWhenPresentAndBeforeTime() {
        val xml = TrackGpx.toGpx(track(listOf(point(1.0, 2.0, 0, ele = 52.36), point(1.001, 2.0, 10))))
        val pts = parse(xml).all("trkpt")
        assertEquals("52.4", pts[0].children("ele").single().textContent)
        assertEquals(0, pts[1].children("ele").size)
        // wptType 的顺序：ele 在 time 前面
        assertTrue(xml.contains("<ele>52.4</ele>\n        <time>2026-12-03T15:04:05Z</time>"))
    }

    @Test
    fun pointWithoutUtcTimeHasNoTimeElement() {
        val doc = parse(TrackGpx.toGpx(track(listOf(point(1.0, 2.0, 0, utc = false)))))
        assertEquals(0, doc.all("trkpt").single().children("time").size)
    }

    @Test
    fun segmentsFollowPointSegmentNumbers() {
        val points = listOf(
            point(1.0, 2.0, 0, segment = 0),
            point(1.001, 2.0, 10, segment = 0),
            point(1.002, 2.0, 60, segment = 1),
            point(1.003, 2.0, 70, segment = 3),
            point(1.004, 2.0, 80, segment = 3),
        )
        assertEquals(listOf(2, 1, 2), TrackGpx.segments(points).map { it.size })
        val doc = parse(TrackGpx.toGpx(track(points)))
        val segs = doc.all("trkseg")
        assertEquals(3, segs.size)
        assertEquals(listOf(2, 1, 2), segs.map { it.children("trkpt").size })
        assertEquals("1.0020000", segs[1].children("trkpt").single().getAttribute("lat"))
    }

    @Test
    fun metadataAndTrackName() {
        val doc = parse(TrackGpx.toGpx(track(listOf(point(1.0, 2.0, 0)))))
        val metadata = doc.all("metadata").single()
        assertEquals("2026-12-03T15:04:05Z", metadata.children("time").single().textContent)
        assertEquals(2, doc.all("name").size)
        assertEquals("距离 10 m", doc.all("desc").single().textContent)
    }

    @Test
    fun summary() {
        assertNull(TrackGpx.summary(null, null, 0))
        assertEquals("距离 356 m · 12 个点", TrackGpx.summary(356.2, null, 12))
        assertEquals("距离 1.23 km · 面积 1,234 m²（约 1.9 亩） · 42 个点", TrackGpx.summary(1234.0, 1234.0, 42))
    }

    @Test
    fun resumingStartsANewSegment() {
        var s = TrackSession().start(0)
        s = s.onFix(point(40.0, 116.0, 1))
        s = s.onFix(point(40.0001, 116.0, 11))
        s = s.stop(12_000).start(20_000)
        s = s.onFix(point(40.0002, 116.0, 21))
        assertEquals(listOf(0, 0, 1), s.points.map { it.segment })
        // 停下后没有记到点就又停、又继续：不会出现空段
        s = s.stop(22_000).start(23_000).stop(24_000).start(25_000)
        s = s.onFix(point(40.0003, 116.0, 26))
        assertEquals(listOf(0, 0, 1, 3), s.points.map { it.segment })
        assertEquals(3, TrackGpx.segments(s.points).size)
        // 清空后从第 0 段重新开始
        assertEquals(0, TrackSession().start(0).onFix(point(40.0, 116.0, 1)).points.single().segment)
    }
}
