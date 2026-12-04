package dev.toolbox.feature.track

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 导出一条轨迹的内容。
 *
 * @property name 轨迹名（`<metadata>` 和 `<trk>` 的 `<name>`）。
 * @property description 一句话的汇总（距离、面积、点数），写进 `<trk>` 的 `<desc>`；null 不写。
 * @property creator 写进根元素 `creator` 属性的应用名。
 * @property createdUtcMillis 导出时刻（UTC 毫秒），`<metadata>` 的 `<time>`。
 */
internal data class GpxTrack(
    val name: String,
    val description: String?,
    val creator: String,
    val createdUtcMillis: Long,
    val points: List<TrackPoint>,
)

/**
 * 把轨迹写成 GPX 1.1（纯函数，有单元测试）：一个 `<trk>`，每段（[TrackPoint.segment]，停下后继续记录算新的一段）
 * 一个 `<trkseg>`，每个点 `<trkpt lat lon>`，有海平面高时带 `<ele>`，有 UTC 时间时带 `<time>`。
 *
 * - 经纬度 7 位小数（约 1 cm），海拔 1 位小数，都按 `Locale.ROOT` 格式化（小数点永远是「.」）。
 * - `<ele>` 只写海平面高：GPX 的约定是海平面以上的高度；系统只给了椭球高时不写，不拿椭球高冒充、也不填 0。
 * - 时间是 UTC、ISO 8601，精确到秒（`2026-12-03T15:04:05Z`）。
 * - 文字按 XML 转义，XML 1.0 不允许的控制字符去掉。
 * - 没有点时只有空的 `<trk>`（GPX 1.1 允许没有 `<trkseg>`）。
 */
internal object TrackGpx {
    const val MIME_TYPE = "application/gpx+xml"
    const val EXTENSION = "gpx"

    private const val NS = "http://www.topografix.com/GPX/1/1"
    private const val SCHEMA = "http://www.topografix.com/GPX/1/1 http://www.topografix.com/GPX/1/1/gpx.xsd"
    private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)

    fun toGpx(track: GpxTrack): String = StringBuilder().also { write(it, track) }.toString()

    fun write(out: Appendable, track: GpxTrack) {
        out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        out.append("<gpx version=\"1.1\" creator=\"").append(escape(track.creator)).append("\" xmlns=\"").append(NS)
            .append("\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:schemaLocation=\"").append(SCHEMA).append("\">\n")
        out.append("  <metadata>\n")
        out.append("    <name>").append(escape(track.name)).append("</name>\n")
        out.append("    <time>").append(time(track.createdUtcMillis)).append("</time>\n")
        out.append("  </metadata>\n")
        out.append("  <trk>\n")
        out.append("    <name>").append(escape(track.name)).append("</name>\n")
        track.description?.let { out.append("    <desc>").append(escape(it)).append("</desc>\n") }
        segments(track.points).forEach { segment ->
            out.append("    <trkseg>\n")
            segment.forEach { p -> writePoint(out, p) }
            out.append("    </trkseg>\n")
        }
        out.append("  </trk>\n")
        out.append("</gpx>\n")
    }

    private fun writePoint(out: Appendable, p: TrackPoint) {
        out.append("      <trkpt lat=\"").append(coordinate(p.position.latitude))
            .append("\" lon=\"").append(coordinate(p.position.longitude)).append("\">")
        val ele = p.mslAltitudeMeters?.takeIf { it.isFinite() }
        val utc = p.utcMillis?.takeIf { it > 0 }
        if (ele == null && utc == null) {
            out.append("</trkpt>\n")
            return
        }
        out.append('\n')
        // wptType 的顺序：ele 在 time 前面
        if (ele != null) out.append("        <ele>").append(elevation(ele)).append("</ele>\n")
        if (utc != null) out.append("        <time>").append(time(utc)).append("</time>\n")
        out.append("      </trkpt>\n")
    }

    /** 按 [TrackPoint.segment] 切段：编号变了就是新的一段（保持点的顺序）。 */
    fun segments(points: List<TrackPoint>): List<List<TrackPoint>> {
        val result = mutableListOf<MutableList<TrackPoint>>()
        var current: Int? = null
        points.forEach { p ->
            if (p.segment != current || result.isEmpty()) {
                result += mutableListOf<TrackPoint>()
                current = p.segment
            }
            result.last() += p
        }
        return result
    }

    /** 经纬度：7 位小数，`Locale.ROOT`。 */
    fun coordinate(degrees: Double): String = String.format(Locale.ROOT, "%.7f", degrees)

    /** 海拔：1 位小数，`Locale.ROOT`。 */
    fun elevation(meters: Double): String = String.format(Locale.ROOT, "%.1f", meters)

    /** UTC 时间，ISO 8601，精确到秒。 */
    fun time(utcMillis: Long): String = timeFormat.format(Instant.ofEpochMilli(utcMillis))

    /** XML 转义（元素内容和属性值都能用），并去掉 XML 1.0 不允许的字符。 */
    fun escape(text: String): String = buildString(text.length) {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when {
                cp == '&'.code -> append("&amp;")
                cp == '<'.code -> append("&lt;")
                cp == '>'.code -> append("&gt;")
                cp == '"'.code -> append("&quot;")
                cp == '\''.code -> append("&apos;")
                allowedInXml(cp) -> appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
    }

    private fun allowedInXml(cp: Int): Boolean =
        cp == 0x9 || cp == 0xA || cp == 0xD ||
            cp in 0x20..0xD7FF || cp in 0xE000..0xFFFD || cp in 0x10000..0x10FFFF

    /**
     * `<desc>` 里的一句汇总：「距离 356 m · 面积 1,234 m²（约 1.9 亩）· 42 个点」。没有闭合时不写面积；没有点为 null。
     */
    fun summary(distanceMeters: Double?, areaSquareMeters: Double?, pointCount: Int): String? {
        if (pointCount <= 0) return null
        return buildString {
            append("距离 ").append(TrackFormat.distance(distanceMeters))
            if (areaSquareMeters != null && areaSquareMeters.isFinite()) {
                append(" · 面积 ").append(TrackFormat.area(areaSquareMeters))
                append("（约 ").append(TrackFormat.mu(areaSquareMeters)).append(" 亩）")
            }
            append(" · ").append(pointCount).append(" 个点")
        }
    }
}
