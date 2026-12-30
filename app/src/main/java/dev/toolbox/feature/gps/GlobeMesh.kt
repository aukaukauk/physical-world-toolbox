package dev.toolbox.feature.gps

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * 正在转的地球怎么画。
 *
 * 停着的地球描两条路径：陆地和经纬网。系统画这么复杂的路径，要先在 CPU 上涂一张和地球一样大的图，再交给 GPU。停着时这张图
 * 能接着用；转起来就得每一帧重涂两张，还没定位时地球一直在转，时间几乎都花在这上面。
 *
 * 转的时候换成三角形：事先把陆地切成球面上的小三角形（[LandMesh]），每一帧只算各个点挪到了哪，涂色全交给 GPU。
 * 边上一个像素宽的地方从不透明过渡到透明，就是抗锯齿，和描路径看不出差别。
 *
 * 这里只有几何，不碰 Android，单元测试里直接跑。
 */

/**
 * 切成三角形的陆地。顶点是海岸线上的点，和经纬网格落在陆地里的格点。切成 [CELL_DEGREES] 一格是为了贴着球面走；
 * 相邻两格共用格线上的点，转到哪都没有缝。
 */
internal class LandMesh private constructor(
    /** 各点的单位向量，x、y、z 连着放。前 [coast] 个点在海岸线上。 */
    val vectors: FloatArray,
    val coast: Int,
    /** 海岸线上各点的下一个、上一个点，陆地在前进方向的右手边。没有时是 −1：轮廓在 ±180° 断开。 */
    val next: IntArray,
    val previous: IntArray,
    /** 每三个数是一个三角形的顶点。 */
    val triangles: IntArray,
) {
    val size: Int get() = vectors.size / 3

    companion object {
        const val CELL_DEGREES = 5

        /** 从轮廓切出来，要几十毫秒，在后台算。 */
        fun of(land: WorldLand): LandMesh {
            val triangles = ArrayList<MeshPoint>(land.pointCount * 7)
            val cutter = LandCutter()
            cutter.cut(land) { triangulate(it, triangles) }
            // 只需要稳定地让海岸点排在前面。给两段各自编号，无须排序或拷出第二张点表。
            val points = cutter.points
            val coast = points.count { it.onCoast }
            var first = 0
            var second = coast
            val vectors = FloatArray(points.size * 3)
            for (p in points) {
                val i = if (p.onCoast) first++ else second++
                p.index = i
                vectors[i * 3] = p.x.toFloat()
                vectors[i * 3 + 1] = p.y.toFloat()
                vectors[i * 3 + 2] = p.z.toFloat()
            }
            val next = IntArray(coast)
            val previous = IntArray(coast)
            for (p in points) if (p.onCoast) {
                next[p.index] = p.next?.index ?: -1
                previous[p.index] = p.previous?.index ?: -1
            }
            return LandMesh(vectors, coast, next, previous, IntArray(triangles.size) { triangles[it].index })
        }
    }
}

/** 切割时的一个点：经纬度，和它的空间位置（海岸线两点之间是直的，中间的切口略低于球面）。 */
private class MeshPoint(val lon: Double, val lat: Double, val x: Double, val y: Double, val z: Double) {
    /** 沿海岸线的前后两个点。 */
    var next: MeshPoint? = null
    var previous: MeshPoint? = null
    var index = 0

    val onCoast: Boolean get() = next != null || previous != null

    companion object {
        fun onSphere(lon: Double, lat: Double): MeshPoint {
            val a = Math.toRadians(lat)
            val b = Math.toRadians(lon)
            return MeshPoint(lon, lat, cos(a) * cos(b), cos(a) * sin(b), sin(a))
        }
    }
}

/** 把陆地轮廓沿经线、纬线切成一格一格。 */
private class LandCutter {
    /** 所有的点，新添的切口也在里面。 */
    val points = ArrayList<MeshPoint>()

    /** 陆地里面的格点，左右两列格子共用。 */
    private val corners = HashMap<Pair<Double, Double>, MeshPoint>()

    /** 切好的每一块交给 [onPiece]。 */
    fun cut(land: WorldLand, onPiece: (List<MeshPoint>) -> Unit) =
        cut(outlines(land), 0, 360 / LandMesh.CELL_DEGREES, byLongitude = true) { column ->
            cut(column, 0, 180 / LandMesh.CELL_DEGREES, byLongitude = false) { cell -> cell.forEach(onPiece) }
        }

    /** [rings] 占着从 [from] 到 [to] 的几列（几行）格子，从中间的格线切开，两边再接着切，直到只剩一列。 */
    private fun cut(rings: List<List<MeshPoint>>, from: Int, to: Int, byLongitude: Boolean, onPart: (List<List<MeshPoint>>) -> Unit) {
        if (rings.isEmpty()) return
        if (to - from == 1) {
            onPart(rings)
            return
        }
        val middle = (from + to) / 2
        val (low, high) = split(rings, middle * LandMesh.CELL_DEGREES - (if (byLongitude) 180 else 90) + OFFSET, byLongitude)
        cut(low, from, middle, byLongitude, onPart)
        cut(high, middle, to, byLongitude, onPart)
    }

    /** 各条轮廓，海岸线上的点前后连好。 */
    private fun outlines(land: WorldLand): List<List<MeshPoint>> = (0 until land.starts.size - 1).map { r ->
        val ring = (land.starts[r] until land.starts[r + 1]).map { MeshPoint.onSphere(land.lon[it].toDouble(), land.lat[it].toDouble()) }
        points += ring
        for (i in ring.indices) {
            val a = ring[i]
            val b = ring[(i + 1) % ring.size]
            // 轮廓在 ±180° 断开的地方不是海岸
            if (abs(a.lon) > MAP_EDGE && abs(b.lon) > MAP_EDGE) continue
            a.next = b
            b.previous = a
        }
        ring
    }

    /**
     * 沿一条格线把几条轮廓切成两边，返回经度（纬度）小的一边和大的一边。
     *
     * 格线穿过陆地的一段段，两头各是一个切口。所以切口沿格线排好，两个两个配对，断开的轮廓在两边都沿着格线从一个接到另一个。
     * 陆地里的湖不用另外管，它的切口也照样排在里面。
     */
    private fun split(rings: List<List<MeshPoint>>, line: Double, byLongitude: Boolean): Pair<List<List<MeshPoint>>, List<List<MeshPoint>>> {
        fun below(p: MeshPoint) = (if (byLongitude) p.lon else p.lat) < line
        val low = ArrayList<List<MeshPoint>>()
        val high = ArrayList<List<MeshPoint>>()
        // 每个切口只记往前走时在原轮廓上的起点。拼成闭环时直接读原轮廓，免去给整圈和各段各复制一份。
        val cuts = ArrayList<Cut>()
        for (ring in rings) {
            val start = cuts.size
            var side = below(ring[0])
            for (i in ring.indices) {
                val after = if (i == ring.lastIndex) 0 else i + 1
                val next = below(ring[after])
                if (next == side) continue
                val cut = Cut(cutPoint(ring[i], ring[after], line, byLongitude), ring, after, next)
                if (cuts.size > start) cuts.last().end = cut
                cuts += cut
                side = next
            }
            if (cuts.size == start) (if (side) low else high) += ring
            else cuts.last().end = cuts[start]
        }
        if (cuts.isEmpty()) return low to high
        // 两个切口不用排。保留原顺序另排一份，接回闭环时起点和顺序都不变。
        val sorted = if (cuts.size == 2) cuts else cuts.sortedWith(if (byLongitude) BY_LAT else BY_LON)
        var k = 0
        while (k + 1 < sorted.size) {
            val a = sorted[k]
            val b = sorted[k + 1]
            a.partner = b
            b.partner = a
            k += 2
        }
        for (cut in cuts) if (!cut.used) {
            val ring = ArrayList<MeshPoint>()
            var part: Cut? = cut
            while (part != null && !part.used && part.low == cut.low) {
                part.used = true
                val source = part.ring
                val end = part.end
                ring += part.point
                var i = part.after
                do {
                    ring += source[i]
                    if (++i == source.size) i = 0
                } while (i != end.after)
                ring += end.point
                part = end.partner
            }
            (if (cut.low) low else high) += ring
        }
        return low to high
    }

    /** 从这个切口沿原轮廓走到 [end]，再接到 [end] 的配对切口。 */
    private class Cut(val point: MeshPoint, val ring: List<MeshPoint>, val after: Int, val low: Boolean) {
        lateinit var end: Cut
        var partner: Cut? = null
        var used = false
    }

    private fun cutPoint(a: MeshPoint, b: MeshPoint, line: Double, byLongitude: Boolean): MeshPoint {
        val t = if (byLongitude) (line - a.lon) / (b.lon - a.lon) else (line - a.lat) / (b.lat - a.lat)
        val lon = if (byLongitude) line else a.lon + (b.lon - a.lon) * t
        val lat = if (byLongitude) a.lat + (b.lat - a.lat) * t else line
        if (a.next !== b) return corners.getOrPut(lon to lat) { MeshPoint.onSphere(lon, lat).also(points::add) }
        // 海岸线两点之间画的是直线，切口也落在这条直线上
        val cut = MeshPoint(lon, lat, a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t)
        points += cut
        a.next = cut
        cut.previous = a
        cut.next = b
        b.previous = cut
        return cut
    }

    private companion object {
        /** 轮廓上的点都在 0.02° 的整数倍上，格线错开半步，不会正好压着点。 */
        const val OFFSET = 0.01
        val BY_LAT = Comparator<Cut> { a, b -> a.point.lat.compareTo(b.point.lat) }
        val BY_LON = Comparator<Cut> { a, b -> a.point.lon.compareTo(b.point.lon) }
        const val MAP_EDGE = 179.99
    }
}

/**
 * 把一格里的一块陆地剪成三角形：每次剪掉一只「耳朵」，也就是朝外凸、又没有套住别的顶点的一个角。
 * 凸不凸按从这一格正上方看到的样子算，从别的方向看也差不了多少，三角形不会翻到海里去。
 */
private fun triangulate(outline: List<MeshPoint>, into: MutableList<MeshPoint>) {
    val upX = outline.sumOf { it.x }
    val upY = outline.sumOf { it.y }
    val upZ = outline.sumOf { it.z }

    /** 从上面看，从 [a] 经 [b] 到 [c] 往左拐是正的，往右拐是负的。陆地在右手边，凸出去的角都往右拐。 */
    fun turn(a: MeshPoint, b: MeshPoint, c: MeshPoint): Double {
        val ux = b.x - a.x
        val uy = b.y - a.y
        val uz = b.z - a.z
        val vx = c.x - a.x
        val vy = c.y - a.y
        val vz = c.z - a.z
        return upX * (uy * vz - uz * vy) + upY * (uz * vx - ux * vz) + upZ * (ux * vy - uy * vx)
    }

    val left = ArrayList(outline)
    fun before(i: Int) = left[(i + left.size - 1) % left.size]
    fun after(i: Int) = left[(i + 1) % left.size]
    fun isEar(i: Int): Boolean {
        val a = before(i)
        val b = left[i]
        val c = after(i)
        if (turn(a, b, c) >= 0) return false
        for (j in left.indices) {
            val p = left[j]
            if (p !== a && p !== b && p !== c && turn(a, b, p) < 0 && turn(b, c, p) < 0 && turn(c, a, p) < 0) return false
        }
        return true
    }
    while (left.size >= 3) {
        // 几个点挤在一条直线上时可能一只也找不到，去掉最平的那个角接着剪
        var ear = 0
        while (ear < left.size && !isEar(ear)) ear++
        if (ear == left.size) ear = left.indices.minBy { abs(turn(before(it), left[it], after(it))) }
        if (turn(before(ear), left[ear], after(ear)) < 0) {
            into += before(ear)
            into += left[ear]
            into += after(ear)
        }
        left.removeAt(ear)
    }
}

/** 一帧里要涂的三角形，坐标是像素，数组重复用。画之前先 `place`。 */
internal abstract class GlobeTriangles(vertices: Int, corners: Int) {
    /** 各顶点的 x、y。 */
    val positions = FloatArray(vertices * 2)

    /** 各顶点的不透明度，0 或 1；固定不变。 */
    abstract fun isSolid(vertex: Int): Boolean

    val vertexCount: Int get() = positions.size / 2

    /** 画布只需要用到这之前的点（不含这个下标）。 */
    var used: Int = vertexCount
        protected set

    /** 每三个数是一个三角形，前 [count] 个有效。 */
    val indices = ShortArray(corners)
    var count = 0
        protected set

    protected fun triangle(a: Int, b: Int, c: Int) {
        indices[count++] = a.toShort()
        indices[count++] = b.toShort()
        indices[count++] = c.toShort()
    }

    protected fun move(vertex: Int, x: Float, y: Float) {
        positions[vertex * 2] = x
        positions[vertex * 2 + 1] = y
    }

    /**
     * 把 [vectors] 里第 [i] 个点投影成像素，写到第 [vertex] 个顶点；返回它是不是在背面。
     * 背面的点挪到地球边缘上：跨着边缘的三角形照样画，正好填到边，多出来的一点点盖在外圈下面。
     */
    protected fun project(view: GlobeView, vectors: FloatArray, i: Int, vertex: Int, ox: Float, oy: Float, r: Float): Boolean {
        val a = vectors[i * 3]
        val b = vectors[i * 3 + 1]
        val c = vectors[i * 3 + 2]
        val x = view.x(a, b)
        val y = view.y(a, b, c)
        val behind = view.depth(a, b, c) < 0f
        val from = if (behind) sqrt(x * x + y * y) else 1f
        val scale = if (from > 0f) r / from else r
        move(vertex, ox + x * scale, oy + y * scale)
        return behind
    }
}

/** 陆地。海岸线上的点有两个顶点：往陆地里缩半个像素的不透明，往海里伸半个像素的透明，中间就是抗锯齿。 */
internal class LandTriangles(private val mesh: LandMesh) : GlobeTriangles(mesh.size + mesh.coast, mesh.triangles.size + mesh.coast * 6) {
    private val behind = BooleanArray(mesh.size)

    private val border = IntArray(mesh.coast)

    // 从每个点到下一个点的这段海岸，海在哪个方向
    private val seaX = FloatArray(mesh.coast)
    private val seaY = FloatArray(mesh.coast)

    /** 透明的那些排在后面。 */
    override fun isSolid(vertex: Int): Boolean = vertex < mesh.size

    /** 地球中心在 ([ox], [oy])、半径 [r] 时陆地在哪。 */
    fun place(view: GlobeView, ox: Float, oy: Float, r: Float) {
        for (i in behind.indices) behind[i] = project(view, mesh.vectors, i, i, ox, oy, r)
        for (i in seaX.indices) {
            val n = mesh.next[i]
            val dx = if (n < 0) 0f else positions[n * 2] - positions[i * 2]
            val dy = if (n < 0) 0f else positions[n * 2 + 1] - positions[i * 2 + 1]
            val length = sqrt(dx * dx + dy * dy)
            seaX[i] = if (length > 0f) dy / length else 0f
            seaY[i] = if (length > 0f) -dx / length else 0f
        }
        var head = mesh.size
        for (i in seaX.indices) {
            val p = mesh.previous[i]
            var x = seaX[i]
            var y = seaY[i]
            if (p >= 0 && mesh.next[i] >= 0) {
                x += seaX[p]
                y += seaY[p]
                // 两边各挪开半个像素，拐角上要多挪一点；很尖的角不多挪
                val k = 2f / maxOf(x * x + y * y, 1f)
                x *= k
                y *= k
            } else if (p >= 0) {
                x = seaX[p]
                y = seaY[p]
            }
            val px = positions[i * 2]
            val py = positions[i * 2 + 1]
            move(i, px - x / 2, py - y / 2)
            // 只有在正面，才可能用到半透明的海岸。压紧这些顶点，减少逐帧传给画布的数据。
            if (!behind[i]) {
                border[i] = head
                move(head++, px + x / 2, py + y / 2)
            }
        }
        used = head
        count = 0
        val t = mesh.triangles
        for (k in t.indices step 3) {
            if (!behind[t[k]] || !behind[t[k + 1]] || !behind[t[k + 2]]) triangle(t[k], t[k + 1], t[k + 2])
        }
        for (i in seaX.indices) {
            val n = mesh.next[i]
            if (n < 0 || behind[i] || behind[n]) continue
            triangle(i, border[i], n)
            triangle(n, border[i], border[n])
        }
    }
}

/** 经纬网：每条线铺成一条带子，横着四个顶点，外面两个透明，中间两个不透明。 */
internal class GridTriangles(private val lines: List<GlobeLine>) :
    GlobeTriangles(lines.sumOf { it.size } * ACROSS, lines.sumOf { it.size - 1 } * 18) {
    // 一条线上各点的位置
    private val x = FloatArray(lines.maxOf { it.size })
    private val y = FloatArray(x.size)
    private val behind = BooleanArray(x.size)

    override fun isSolid(vertex: Int): Boolean = vertex % ACROSS == 1 || vertex % ACROSS == 2

    /** 同 [LandTriangles.place]，线宽 [width]。 */
    fun place(view: GlobeView, ox: Float, oy: Float, r: Float, width: Float) {
        val outer = width / 2 + 0.5f
        val inner = maxOf(width / 2 - 0.5f, 0f)
        count = 0
        var base = 0
        for (lineIndex in lines.indices) {
            val line = lines[lineIndex]
            val last = line.size - 1
            for (i in 0..last) {
                behind[i] = project(view, line.vectors, i, base, ox, oy, r)
                x[i] = positions[base * 2]
                y[i] = positions[base * 2 + 1]
            }
            for (i in 0..last) {
                val from = maxOf(i - 1, 0)
                val to = minOf(i + 1, last)
                // 两段都沉到背面时，这一点不会出现在任何三角形里。投影坐标仍留给相邻点算法线。
                if (behind[i] && behind[from] && behind[to]) continue
                val dx = x[to] - x[from]
                val dy = y[to] - y[from]
                val length = sqrt(dx * dx + dy * dy)
                val ux = if (length > 0f) dx / length else 0f
                val uy = if (length > 0f) dy / length else 0f
                // 两头多画半个像素，首尾相接的地方才没有缝
                val along = if (i == 0) -0.5f else if (i == last) 0.5f else 0f
                val cx = x[i] + ux * along
                val cy = y[i] + uy * along
                val v = base
                base += ACROSS
                move(v, cx - uy * outer, cy + ux * outer)
                move(v + 1, cx - uy * inner, cy + ux * inner)
                move(v + 2, cx + uy * inner, cy - ux * inner)
                move(v + 3, cx + uy * outer, cy - ux * outer)
                if (i == 0 || (behind[i] && behind[i - 1])) continue
                for (k in v until v + ACROSS - 1) {
                    triangle(k - ACROSS, k, k - ACROSS + 1)
                    triangle(k - ACROSS + 1, k, k + 1)
                }
            }
        }
        used = base
    }

    private companion object {
        const val ACROSS = 4
    }
}
