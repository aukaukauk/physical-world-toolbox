package dev.toolbox.feature.gps

import dev.toolbox.core.fixed
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atanh
import kotlin.math.cos
import kotlin.math.cosh
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt

/** 坐标显示格式（设计稿的三个选项）。 */
enum class CoordinateFormat { DECIMAL, DMS, UTM }

/** 一个坐标排成两行（经纬度各一行；UTM 是「带号 东距」「北距」）。 */
data class CoordinateLines(val first: String, val second: String)

/**
 * UTM 坐标：带号 1–60、纬度带字母（C–X，不含 I、O）、东距和北距（米，南半球北距加 10 000 km）。
 */
data class UtmCoordinate(val zone: Int, val band: Char, val easting: Double, val northing: Double)

/**
 * 经纬度的格式化和 UTM 换算。纯计算，不碰 Android，单元测试覆盖。
 *
 * 半球用 N / S / E / W 字母（和设计稿一致），角度符号 °′″，数字与小数点不受系统语言影响。
 */
object CoordinateMath {

    /** 十进制度：「40.748441° N」，6 位小数（约 0.1 m）。非有限值返回 null。 */
    fun decimal(degrees: Double, positive: Char, negative: Char): String? {
        if (!degrees.isFinite()) return null
        return "${fixed(abs(degrees), 6)}° ${hemisphere(degrees, positive, negative)}"
    }

    /**
     * 度分秒：「40°44′54.39″ N」，秒保留两位小数（约 0.3 m）。先把总秒数取整到 0.01″ 再拆，
     * 59.995″ 这种会正确进位成下一分，不会出现「60.00″」。非有限值返回 null。
     */
    fun dms(degrees: Double, positive: Char, negative: Char): String? {
        if (!degrees.isFinite()) return null
        val hundredths = (abs(degrees) * 360_000.0).roundToLong()
        val d = hundredths / 360_000
        val m = hundredths % 360_000 / 6_000
        val s = hundredths % 6_000
        return buildString(16) {
            append(d).append('°')
            twoDigits(m.toInt())
            append('′')
            twoDigits((s / 100).toInt())
            append('.')
            twoDigits((s % 100).toInt())
            append("″ ").append(hemisphere(degrees, positive, negative))
        }
    }

    private fun StringBuilder.twoDigits(n: Int) {
        append('0' + n / 10).append('0' + n % 10)
    }

    private fun hemisphere(degrees: Double, positive: Char, negative: Char): Char = if (degrees < 0) negative else positive

    /** 纬度、经度按 [format] 排成两行。超出范围（纬度不在 ±90、经度不在 ±180）或 UTM 覆盖不到时返回 null。 */
    fun lines(latitude: Double, longitude: Double, format: CoordinateFormat): CoordinateLines? {
        if (!valid(latitude, longitude)) return null
        return when (format) {
            CoordinateFormat.DECIMAL -> CoordinateLines(decimal(latitude, 'N', 'S')!!, decimal(longitude, 'E', 'W')!!)
            CoordinateFormat.DMS -> CoordinateLines(dms(latitude, 'N', 'S')!!, dms(longitude, 'E', 'W')!!)
            CoordinateFormat.UTM -> utm(latitude, longitude)?.let {
                CoordinateLines(
                    "${it.zone}${it.band} ${it.easting.roundToLong()} E",
                    "${it.northing.roundToLong()} N",
                )
            }
        }
    }

    /**
     * 复制到剪贴板的一行文字：十进制是「39.909200, 116.390000」（带正负号，地图软件都认），
     * 度分秒是「39°54′33.12″ N 116°23′24.00″ E」，UTM 是「50S 447347 4417590」。拿不到时返回 null。
     */
    fun clipboardText(latitude: Double, longitude: Double, format: CoordinateFormat): String? {
        if (!valid(latitude, longitude)) return null
        return when (format) {
            CoordinateFormat.DECIMAL -> "${fixed(latitude, 6)}, ${fixed(longitude, 6)}"
            CoordinateFormat.DMS -> "${dms(latitude, 'N', 'S')} ${dms(longitude, 'E', 'W')}"
            CoordinateFormat.UTM -> utm(latitude, longitude)?.let {
                "${it.zone}${it.band} ${it.easting.roundToLong()} ${it.northing.roundToLong()}"
            }
        }
    }

    private fun valid(latitude: Double, longitude: Double): Boolean =
        latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0

    // ── UTM ──

    /** UTM 只定义在南纬 80° 到北纬 84° 之间；两极用 UPS，这里不做。 */
    const val UTM_MIN_LATITUDE = -80.0
    const val UTM_MAX_LATITUDE = 84.0

    private const val K0 = 0.9996
    private const val FALSE_EASTING = 500_000.0
    private const val FALSE_NORTHING_SOUTH = 10_000_000.0

    // WGS84 椭球
    private const val A = 6_378_137.0
    private const val F = 1 / 298.257223563
    private val N3 = F / (2 - F)
    private val ECC = 2 * sqrt(N3) / (1 + N3)

    /** 子午线弧长的比例：A / (1 + n) · (1 + n²/4 + n⁴/64 + n⁶/256)。 */
    private val RECTIFYING_RADIUS = A / (1 + N3) * (1 + N3 * N3 / 4 + N3.pow(4) / 64 + N3.pow(6) / 256)

    /** Krüger 级数的系数 α1…α6（Karney 2011，展开到 n⁶，带内误差在毫米以下）。 */
    private val ALPHA = doubleArrayOf(
        N3 / 2 - 2 * N3.pow(2) / 3 + 5 * N3.pow(3) / 16 + 41 * N3.pow(4) / 180 - 127 * N3.pow(5) / 288 +
            7891 * N3.pow(6) / 37800,
        13 * N3.pow(2) / 48 - 3 * N3.pow(3) / 5 + 557 * N3.pow(4) / 1440 + 281 * N3.pow(5) / 630 -
            1983433 * N3.pow(6) / 1935360,
        61 * N3.pow(3) / 240 - 103 * N3.pow(4) / 140 + 15061 * N3.pow(5) / 26880 + 167603 * N3.pow(6) / 181440,
        49561 * N3.pow(4) / 161280 - 179 * N3.pow(5) / 168 + 6601661 * N3.pow(6) / 7257600,
        34729 * N3.pow(5) / 80640 - 3418889 * N3.pow(6) / 1995840,
        212378941 * N3.pow(6) / 319334400,
    )

    private fun Double.pow(k: Int): Double {
        var r = 1.0
        repeat(k) { r *= this }
        return r
    }

    /** UTM 带号：经度每 6° 一带，加上挪威西南（32V）和斯瓦尔巴（31X、33X、35X、37X）的例外。 */
    fun utmZone(latitude: Double, longitude: Double): Int {
        var zone = (floor((longitude + 180) / 6).toInt() + 1).coerceIn(1, 60)
        if (latitude >= 56 && latitude < 64 && longitude >= 3 && longitude < 12) zone = 32
        if (latitude >= 72 && longitude >= 0 && longitude < 42) {
            zone = when {
                longitude < 9 -> 31
                longitude < 21 -> 33
                longitude < 33 -> 35
                else -> 37
            }
        }
        return zone
    }

    /** 纬度带字母：南纬 80° 起每 8° 一个，C 到 X（不用 I、O），X 带一直到北纬 84°。 */
    fun utmBand(latitude: Double): Char {
        val index = floor((latitude + 80) / 8).toInt().coerceIn(0, BANDS.length - 1)
        return BANDS[index]
    }

    private const val BANDS = "CDEFGHJKLMNPQRSTUVWX"

    /**
     * WGS84 经纬度 → UTM（横轴墨卡托，Krüger 级数）。纬度超出 [UTM_MIN_LATITUDE]..[UTM_MAX_LATITUDE] 或非有限值时返回 null。
     */
    fun utm(latitude: Double, longitude: Double): UtmCoordinate? {
        if (!valid(latitude, longitude) || latitude < UTM_MIN_LATITUDE || latitude > UTM_MAX_LATITUDE) return null
        val zone = utmZone(latitude, longitude)
        val centralMeridian = (zone - 1) * 6 - 180 + 3
        val phi = Math.toRadians(latitude)
        val lambda = Math.toRadians(longitude - centralMeridian)

        // 共形纬度的正切
        val sinPhi = sin(phi)
        val t = sinh(atanh(sinPhi) - ECC * atanh(ECC * sinPhi))
        val xiPrime = atan(t / cos(lambda))
        val etaPrime = atanh(sin(lambda) / sqrt(1 + t * t))

        var xi = xiPrime
        var eta = etaPrime
        for (j in 1..ALPHA.size) {
            val a = ALPHA[j - 1]
            xi += a * sin(2 * j * xiPrime) * cosh(2 * j * etaPrime)
            eta += a * cos(2 * j * xiPrime) * sinh(2 * j * etaPrime)
        }
        val easting = FALSE_EASTING + K0 * RECTIFYING_RADIUS * eta
        val northing = K0 * RECTIFYING_RADIUS * xi + if (latitude < 0) FALSE_NORTHING_SOUTH else 0.0
        return UtmCoordinate(zone, utmBand(latitude), easting, northing)
    }
}
