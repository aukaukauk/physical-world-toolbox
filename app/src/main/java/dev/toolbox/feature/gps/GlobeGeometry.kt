package dev.toolbox.feature.gps

import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** 往哪里画轮廓。坐标以地球中心为原点、半径为 1，x 向右、y 向下。 */
interface GlobeSink {
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun close()
}

/**
 * 世界陆地轮廓。数据是 `res/raw/world_land.bin`，由 `tools/build_world_land.py` 从 Natural Earth（公有领域）精简而来，
 * 只有陆地，没有国界；海岸线特意拉直磨圆，只留主要的陆地，画小了才不碎。
 */
class WorldLand private constructor(
    /** 第 i 条轮廓的点是 `starts[i]` 到 `starts[i + 1]`。 */
    internal val starts: IntArray,
    internal val lon: FloatArray,
    internal val lat: FloatArray,
) {
    /** 各点的单位向量，x、y、z 连着放。 */
    internal val vectors = FloatArray(lon.size * 3).also {
        for (i in lon.indices) {
            val a = Math.toRadians(lat[i].toDouble())
            val b = Math.toRadians(lon[i].toDouble())
            it[i * 3] = (cos(a) * cos(b)).toFloat()
            it[i * 3 + 1] = (cos(a) * sin(b)).toFloat()
            it[i * 3 + 2] = sin(a).toFloat()
        }
    }

    val pointCount: Int get() = lon.size

    /** 这个地方是不是陆地。轮廓在 ±180° 断开，所以直接在经纬度平面上数穿过几次边界。 */
    fun contains(latitude: Double, longitude: Double): Boolean {
        val x = longitude - 360 * floor((longitude + 180) / 360)
        var inside = false
        for (r in 0 until starts.size - 1) {
            var j = starts[r + 1] - 1
            for (i in starts[r] until starts[r + 1]) {
                if ((lat[i] > latitude) != (lat[j] > latitude) &&
                    x < (lon[j] - lon[i]) * (latitude - lat[i]) / (lat[j] - lat[i]) + lon[i]
                ) {
                    inside = !inside
                }
                j = i
            }
        }
        return inside
    }

    companion object {
        private const val UNIT = 0.02f

        fun decode(bytes: ByteArray): WorldLand {
            val b = ByteBuffer.wrap(bytes)
            val rings = b.short.toInt() and 0xFFFF
            val starts = IntArray(rings + 1)
            val total = (bytes.size - 2 - rings * 2) / 4
            val lon = FloatArray(total)
            val lat = FloatArray(total)
            var at = 0
            for (r in 0 until rings) {
                val n = b.short.toInt() and 0xFFFF
                repeat(n) {
                    lon[at] = b.short * UNIT
                    lat[at] = b.short * UNIT
                    at++
                }
                starts[r + 1] = at
            }
            return WorldLand(starts, lon, lat)
        }
    }
}

/**
 * 从太空看地球（正射投影）：正对着纬度 [latitude]、经度 [longitude]，北在上。
 */
class GlobeView(val latitude: Double, val longitude: Double) {
    private val sinLat = sin(Math.toRadians(latitude)).toFloat()
    private val cosLat = cos(Math.toRadians(latitude)).toFloat()
    private val sinLon = sin(Math.toRadians(longitude)).toFloat()
    private val cosLon = cos(Math.toRadians(longitude)).toFloat()

    internal fun x(vx: Float, vy: Float): Float = -sinLon * vx + cosLon * vy
    internal fun y(vx: Float, vy: Float, vz: Float): Float = sinLat * (cosLon * vx + sinLon * vy) - cosLat * vz

    /** 朝着我们的程度，大于 0 才看得见。 */
    internal fun depth(vx: Float, vy: Float, vz: Float): Float = cosLat * (cosLon * vx + sinLon * vy) + sinLat * vz

    /** 把 [latitude]、[longitude] 投影出来：x、y（半径为 1）、朝着我们的程度。 */
    fun project(latitude: Double, longitude: Double): FloatArray {
        val a = Math.toRadians(latitude)
        val b = Math.toRadians(longitude)
        val vx = (cos(a) * cos(b)).toFloat()
        val vy = (cos(a) * sin(b)).toFloat()
        val vz = sin(a).toFloat()
        return floatArrayOf(x(vx, vy), y(vx, vy, vz), depth(vx, vy, vz))
    }
}

/**
 * 把球面上的线和陆地投影成能直接画的轮廓，背面的部分裁掉。每帧可能都算一次，中间结果重复用同一块内存；只在一个线程用。
 */
class GlobeProjector(private val land: WorldLand) {
    private val px = FloatArray(land.pointCount)
    private val py = FloatArray(land.pointCount)
    private val pz = FloatArray(land.pointCount)
    private var limb = 0f

    /**
     * 看得见的陆地，按**奇偶规则**填充。
     *
     * 转到背面的一段沿着地球边缘走。这样每条轮廓分开的是「看得见的点」和「正背面那一点」，所以正背面那一点在陆地上时，
     * 再加一整圈边缘把里外翻过来。
     */
    fun land(view: GlobeView, sink: GlobeSink) {
        val v = land.vectors
        for (i in px.indices) {
            val a = v[i * 3]
            val b = v[i * 3 + 1]
            val c = v[i * 3 + 2]
            px[i] = view.x(a, b)
            py[i] = view.y(a, b, c)
            pz[i] = view.depth(a, b, c)
        }
        var flip = land.contains(-view.latitude, view.longitude + 180)
        for (r in 0 until land.starts.size - 1) {
            val from = land.starts[r]
            val to = land.starts[r + 1]
            if (visible(from, to)) ring(from, to, sink) else if (turns(from, to)) flip = !flip
        }
        if (flip) {
            sink.moveTo(1f, 0f)
            limb = 0f
            repeat(4) { arcTo(limb + QUARTER, sink) }
            sink.close()
        }
    }

    private fun visible(from: Int, to: Int): Boolean {
        for (i in from until to) if (pz[i] >= 0f) return true
        return false
    }

    /** 整条都在背面的轮廓有没有绕正背面那一点一圈。 */
    private fun turns(from: Int, to: Int): Boolean {
        // 所有点严格在原点同一侧时，轮廓不可能包住原点。压在坐标轴上的点仍交给角度求和。
        var left = false
        var right = false
        var above = false
        var below = false
        for (i in from until to) {
            if (px[i] <= 0f) left = true
            if (px[i] >= 0f) right = true
            if (py[i] <= 0f) above = true
            if (py[i] >= 0f) below = true
            if (left && right && above && below) break
        }
        if (!left || !right || !above || !below) return false
        var sum = 0f
        var last = atan2(py[to - 1], px[to - 1])
        for (i in from until to) {
            val a = atan2(py[i], px[i])
            sum += shortest(a - last)
            last = a
        }
        return abs(sum) > PI.toFloat()
    }

    private fun ring(from: Int, to: Int, sink: GlobeSink) {
        var p = to - 1
        if (pz[p] >= 0f) {
            sink.moveTo(px[p], py[p])
        } else {
            limb = atan2(py[p], px[p])
            sink.moveTo(cos(limb), sin(limb))
        }
        for (i in from until to) {
            val was = pz[p] >= 0f
            val now = pz[i] >= 0f
            if (was != now) {
                val t = pz[p] / (pz[p] - pz[i])
                val edge = atan2(py[p] + (py[i] - py[p]) * t, px[p] + (px[i] - px[p]) * t)
                if (was) {
                    limb = edge
                    sink.lineTo(cos(edge), sin(edge))
                } else {
                    arcTo(edge, sink)
                }
            }
            if (now) sink.lineTo(px[i], py[i]) else arcTo(atan2(py[i], px[i]), sink)
            p = i
        }
        sink.close()
    }

    /** 沿地球边缘走近的那一边到 [angle]。 */
    private fun arcTo(angle: Float, sink: GlobeSink) {
        val from = limb
        val turn = shortest(angle - from)
        val steps = ceil(abs(turn) / ARC_STEP).toInt()
        for (k in 1..steps) {
            val a = from + turn * k / steps
            sink.lineTo(cos(a), sin(a))
        }
        limb = angle
    }

    companion object {
        private const val QUARTER = (PI / 2).toFloat()
        private const val TURN = (2 * PI).toFloat()

        /** 沿边缘每段最多转多少：4°，和真正的圆弧差不到半个像素。 */
        private const val ARC_STEP = (4 * PI / 180).toFloat()

        private fun shortest(angle: Float): Float = angle - TURN * floor(angle / TURN + 0.5f)

        /** [line] 看得见的部分。 */
        fun line(view: GlobeView, line: GlobeLine, sink: GlobeSink) {
            val v = line.vectors
            var x = 0f
            var y = 0f
            var z = -1f
            for (i in 0 until v.size / 3) {
                val a = v[i * 3]
                val b = v[i * 3 + 1]
                val c = v[i * 3 + 2]
                val nx = view.x(a, b)
                val ny = view.y(a, b, c)
                val nz = view.depth(a, b, c)
                if (i > 0 && (z >= 0f) != (nz >= 0f)) {
                    val t = z / (z - nz)
                    val ex = x + (nx - x) * t
                    val ey = y + (ny - y) * t
                    val r = hypot(ex, ey)
                    if (nz >= 0f) sink.moveTo(ex / r, ey / r) else sink.lineTo(ex / r, ey / r)
                }
                if (nz >= 0f) if (i == 0) sink.moveTo(nx, ny) else sink.lineTo(nx, ny)
                x = nx
                y = ny
                z = nz
            }
        }

        /** 从经度 [from] 转到 [to] 最近要转多少度，−180 到 180。 */
        fun shortestDegrees(from: Double, to: Double): Double = (to - from) - 360 * floor((to - from) / 360 + 0.5)
    }
}

/** 球面上的一条经线或纬线，每 3° 一个点。 */
class GlobeLine private constructor(internal val vectors: FloatArray) {
    internal val size: Int get() = vectors.size / 3

    companion object {
        /** 纬度 [latitude] 的一整圈。 */
        fun parallel(latitude: Double) = of(120) { latitude to it * 3.0 }

        /** 经度 [longitude] 从南极到北极的半圈。 */
        fun meridian(longitude: Double) = of(60) { -90 + it * 3.0 to longitude }

        private inline fun of(count: Int, point: (Int) -> Pair<Double, Double>): GlobeLine {
            val out = FloatArray((count + 1) * 3)
            for (i in 0..count) {
                val (lat, lon) = point(i)
                val a = Math.toRadians(lat)
                val b = Math.toRadians(lon)
                out[i * 3] = (cos(a) * cos(b)).toFloat()
                out[i * 3 + 1] = (cos(a) * sin(b)).toFloat()
                out[i * 3 + 2] = sin(a).toFloat()
            }
            return GlobeLine(out)
        }
    }
}
