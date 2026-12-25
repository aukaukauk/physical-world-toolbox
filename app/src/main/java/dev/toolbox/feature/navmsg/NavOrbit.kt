package dev.toolbox.feature.navmsg

import dev.toolbox.core.source.gnss.Constellation
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/*
 * 主图（地球、轨道、卫星）和柱子的小计算，都是纯函数、纯类，单元测试覆盖。
 */

/** 一颗星的星历收到了几页、一共要几页。 */
data class NavProgress(val pages: Int, val total: Int) {
    val fraction: Float get() = if (total <= 0) 0f else (pages.toFloat() / total).coerceIn(0f, 1f)
}

/** 星历进度；我们不解的卫星为 null。 */
val NavSatRow.progress: NavProgress?
    get() = when (val d = detail) {
        is NavSatDetail.Ephemeris -> ephemerisPages(constellation).let { NavProgress(it, it) }
        is NavSatDetail.Partial -> NavProgress(d.pages, d.total)
        NavSatDetail.NotDecoded -> null
    }

/** 一套星历有几页：GPS、QZSS 是子帧 1–3，Galileo 是字类型 1–4。 */
fun ephemerisPages(constellation: Int): Int = if (constellation == NavTypes.GALILEO) 4 else 3

/** 星座号 → 天空图上用的图形。 */
fun markerOf(constellation: Int): Constellation = when (constellation) {
    NavTypes.GPS -> Constellation.GPS
    NavTypes.BEIDOU -> Constellation.BEIDOU
    NavTypes.GALILEO -> Constellation.GALILEO
    NavTypes.GLONASS -> Constellation.GLONASS
    else -> Constellation.OTHER
}

/** 柱子的顺序：能解出星历的在前，两组里各自照旧按星座、编号。 */
fun columnOrder(rows: List<NavSatRow>): List<NavSatRow> = rows.partition { it.progress != null }.let { (decoded, rest) -> decoded + rest }

/**
 * 轨道上的一个位置。[tilt] 是椭圆顺时针转过的角度，[phase] 是在椭圆上走过的比例（0 在长轴右端，顺时针）。
 * 前一半（0 到 0.5）在地球前面。
 */
data class OrbitSpot(val tilt: Float, val phase: Float) {
    /** 离地球中心多远：向右、向下，单位同 [semiMajor]、[semiMinor]。 */
    fun offset(semiMajor: Float, semiMinor: Float): Pair<Float, Float> {
        val a = 2 * PI * phase
        val x = semiMajor * cos(a)
        val y = semiMinor * sin(a)
        val t = Math.toRadians(tilt.toDouble())
        return (x * cos(t) - y * sin(t)).toFloat() to (x * sin(t) + y * cos(t)).toFloat()
    }
}

/** 两条轨道的倾斜角度。 */
val ORBIT_TILTS: List<Float> = listOf(-24f, 28f)

/** 卫星在主图上的位置，按这个顺序坐满：彼此不挨着，只有第五个在地球前面。 */
val ORBIT_SPOTS: List<OrbitSpot> = listOf(
    OrbitSpot(-24f, 0.04f),
    OrbitSpot(28f, 0.56f),
    OrbitSpot(-24f, 0.42f),
    OrbitSpot(28f, 0.93f),
    OrbitSpot(28f, 0.27f),
    OrbitSpot(28f, 0.12f),
)

/**
 * 主图上哪个位置是哪颗卫星。坐下以后不再换位置：新来的只坐空位；位子坐满时，能解的可以顶替不能解的。
 * 空位先给收得多的。不是线程安全的，只在组合里用。
 */
class OrbitSlots(size: Int = ORBIT_SPOTS.size) {
    private val keys = arrayOfNulls<Int>(size)

    fun update(rows: List<NavSatRow>): List<NavSatRow?> {
        val byKey = rows.associateBy { it.key }
        for (i in keys.indices) if (keys[i] !in byKey) keys[i] = null
        val waiting = rows
            .filter { it.key !in keys }
            .sortedWith(compareByDescending<NavSatRow> { it.progress?.fraction ?: -1f }.thenByDescending { it.count })
        for (row in waiting) {
            var seat = keys.indexOfFirst { it == null }
            if (seat < 0 && row.progress != null) seat = keys.indexOfFirst { byKey.getValue(it!!).progress == null }
            if (seat < 0) break
            keys[seat] = row.key
        }
        return keys.map { byKey[it] }
    }
}
