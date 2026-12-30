package dev.toolbox.feature.lightcode

import dev.toolbox.core.camera.CameraFrame
import dev.toolbox.core.camera.PlaneView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** 一帧画面读到哪一步。 */
enum class DotCodeStage { NO_BORDER, NO_FIT, UNREADABLE, READ }

/**
 * 在相机画面里读彩点码。画面中心必须落在码里。
 *
 * 1. 从中心往外放射状地找「深色之后一段纯底色」，得到边框外沿；
 * 2. 拟合四条直边，交出四个角，算出透视关系；
 * 3. 用边框上每个小点的位置把透视关系修准；
 * 4. 每个格子取色，靠颜色已知的校色点认方向、校正偏色和明暗，再逐格认色、纠错。
 *
 * 上一帧刚读到过的话，码多半没挪多远，直接从上一帧的位置做第 3 步，省下前两步。
 *
 * 不是线程安全的，相机分析线程自己持有一个。
 */
class DotCodeReader {
    /** 这一帧的亮度，连同每行末尾的空档一起抄过来，一行占 [stride] 个。 */
    private var luma = ByteArray(0)
    private var width = 0
    private var height = 0
    private var stride = 0

    private val layout = DotCodeLayout
    private val workspace = DotCodeCodec.Workspace()
    private val cells = layout.cellX.size
    private val features = FloatArray(cells * 3)

    /** [features] 按认出的方向转正以后的样子，排法一样。 */
    private val upright = FloatArray(cells * 3)

    /** 最近一次 [read] 停在哪一步。 */
    var stage: DotCodeStage = DotCodeStage.NO_BORDER
        private set

    /** 最近一次认色里，有多少格子离第二近的颜色也不远、拿不准。 */
    private var doubtful = 0

    /** 最近一次认出的颜色，按格子排；只在走到取色之后有意义。 */
    internal val colors = ByteArray(cells)

    /** 读出一帧的字节；没读到返回 null，不抛异常。 */
    fun read(frame: CameraFrame): ByteArray? {
        stage = DotCodeStage.NO_BORDER
        if (!load(frame.y, frame.width, frame.height)) return null
        val tracked = track(frame)
        if (tracked >= 0) {
            val bytes = decode(tracked)
            // 颜色都清楚却读不出，是画面里拼了前后两帧，找得再准也没用；颜色拿不准，也可能是对错了位，从头再找
            if (bytes != null || doubtful < MIXED_DOUBT) return bytes
        }
        val turn = locate(frame)
        return if (turn < 0) null else decode(turn)
    }

    private fun decode(turn: Int): ByteArray? {
        stage = DotCodeStage.UNREADABLE
        val bytes = classify(turn)
        if (bytes != null) {
            stage = DotCodeStage.READ
            lastMap = map
        }
        return bytes
    }

    // ── 亮度 ──

    private fun load(plane: PlaneView, w: Int, h: Int): Boolean {
        if (plane.pixelStride != 1 || w < MIN_SIDE || h < MIN_SIDE) return false
        val size = (h - 1).toLong() * plane.rowStride + w
        if (size > plane.buffer.limit()) return false
        if (luma.size != size.toInt()) luma = ByteArray(size.toInt())
        if (w != width || h != height || plane.rowStride != stride) {
            width = w
            height = h
            stride = plane.rowStride
            layRays()
        }
        val buffer = plane.buffer.duplicate()
        buffer.position(0)
        buffer.get(luma, 0, luma.size)
        return true
    }

    private fun px(at: Int): Int = luma[at].toInt() and 0xFF

    // 3×3 取色和 7×7 找圆心都在规则格点上双线性插值。横坐标每列只算一次，纵坐标每行只算一次。
    private val pixelsX = IntArray(7)
    private val mixX = FloatArray(7)

    private inline fun samplePatch(x: Float, y: Float, step: Float, radius: Int, take: (Float) -> Unit) {
        for (i in -radius..radius) {
            val cx = (x + i * step).coerceIn(0f, width - 1.001f)
            val ix = cx.toInt()
            pixelsX[i + radius] = ix
            mixX[i + radius] = cx - ix
        }
        for (j in -radius..radius) {
            val cy = (y + j * step).coerceIn(0f, height - 1.001f)
            val iy = cy.toInt()
            val fy = cy - iy
            val row = iy * stride
            for (i in 0..radius * 2) {
                val at = row + pixelsX[i]
                val fx = mixX[i]
                val top = px(at) * (1 - fx) + px(at + 1) * fx
                val bottom = px(at + stride) * (1 - fx) + px(at + stride + 1) * fx
                take(top * (1 - fy) + bottom * fy)
            }
        }
    }

    // ── 边框 ──

    private val edgeX = FloatArray(RAYS)
    private val edgeY = FloatArray(RAYS)
    private val edgeOk = BooleanArray(RAYS)

    /**
     * 找边框用的射线：每 2 × 2 个像素平均成一个值，从画面中心起一条接一条排在 [rays] 里，第 r 条的在 [rayStart] 的第 r 和第 r + 1 个数之间。
     * [rayAt] 是每个值左上角那个像素在 [luma] 里的位置，画面尺寸不变就一直用同一份。
     */
    private var rays = FloatArray(0)
    private var rayAt = IntArray(0)
    private val rayStart = IntArray(RAYS + 1)
    private val edges = EdgeSearch(RAYS)

    /** 上一帧码的半边长（和射线上一样，两个像素算 1），多半还是这么大，先试它。 */
    private var lastHalf = 0f

    /** 这一帧对准的透视关系。 */
    private var map: Homography? = null

    /** 上一次读出时的透视关系；码找不到了就清掉。 */
    private var lastMap: Homography? = null

    /** 从上一次的位置接着对准，返回码转了几个 90°；对不准返回 -1。 */
    private fun track(frame: CameraFrame): Int {
        return align(refine(lastMap ?: return -1, TRACK_ROUNDS) ?: return -1, frame)
    }

    /** 按 [found] 取色、认方向。 */
    private fun align(found: Homography, frame: CameraFrame): Int {
        sample(found, frame.u, frame.v)
        val turn = findTurn()
        if (turn >= 0) {
            map = found
            lastHalf = found.pitch() * DotCodeLayout.HALF / 2
        }
        return turn
    }

    /** 找到码并取好色，返回它转了几个 90°；没找到返回 -1。码有多大事先不知道，从大到小各试一遍。 */
    private fun locate(frame: CameraFrame): Int {
        castRays()
        if (lastHalf > 0) {
            val turn = attempt(frame, lastHalf)
            if (turn >= 0) return turn
        }
        var half = minOf(width / 2, height / 2) * 0.5f
        while (half * 2 / DotCodeLayout.HALF >= MIN_PITCH * 0.8f) {
            val turn = attempt(frame, half)
            if (turn >= 0) return turn
            half *= 0.8f
        }
        lastHalf = 0f
        lastMap = null
        return -1
    }

    private fun attempt(frame: CameraFrame, half: Float): Int {
        val rough = findBorder(half) ?: return -1
        stage = DotCodeStage.NO_FIT
        return align(refine(rough, REFINE_ROUNDS) ?: return -1, frame)
    }

    /** 算好每条射线经过哪些像素，一直走到画面边上。 */
    private fun layRays() {
        var total = 0
        for (ray in 0 until RAYS) {
            rayStart[ray] = total
            var n = 0
            while (pixelOnRay(ray, n) >= 0) n++
            total += n
        }
        rayStart[RAYS] = total
        rays = FloatArray(total)
        rayAt = IntArray(total)
        for (ray in 0 until RAYS) {
            val start = rayStart[ray]
            for (i in start until rayStart[ray + 1]) rayAt[i] = pixelOnRay(ray, i - start)
        }
    }

    /** 第 [ray] 条射线上第 [n] 个值左上角的像素在 [luma] 里的位置；出了画面返回 -1。 */
    private fun pixelOnRay(ray: Int, n: Int): Int {
        val halfW = width / 2
        val halfH = height / 2
        val x = (halfW / 2f + COS[ray] * n).toInt()
        val y = (halfH / 2f + SIN[ray] * n).toInt()
        return if (x in 0 until halfW && y in 0 until halfH) 2 * y * stride + 2 * x else -1
    }

    /** 只取射线经过的那些像素，画面里其它地方找边框用不到。 */
    private fun castRays() {
        for (i in rays.indices) {
            val at = rayAt[i]
            rays[i] = (px(at) + px(at + 1) + px(at + stride) + px(at + stride + 1)) / 4f
        }
        edges.scan(rays, rayStart)
    }

    private fun findBorder(half: Float): Homography? {
        val run = maxOf(EdgeSearch.MIN_RUN, (QUIET_RUN * half / DotCodeLayout.HALF).toInt())
        val start = (half * 0.55f).toInt()
        val halfW = width / 2
        val halfH = height / 2
        var count = 0
        for (ray in 0 until RAYS) {
            val d = edges.find(ray, start, run)
            edgeOk[ray] = d > 0
            if (d <= 0) continue
            edgeX[ray] = (halfW / 2f + COS[ray] * d) * 2
            edgeY[ray] = (halfH / 2f + SIN[ray] * d) * 2
            count++
        }
        // 四条边各要这么多个点，一个点只归一条边，凑不够就不用找了
        if (count < 4 * MIN_LINE_POINTS) return null
        val lines = List(4) { bestLine() ?: return null }.sortedBy { atan2(it.b, it.a) }
        // 四条边的朝向要依次差 90° 上下，差太多就不是一个四边形
        for (i in 0 until 4) {
            val p = lines[i]
            val q = lines[(i + 1) % 4]
            val cross = p.a * q.b - p.b * q.a
            if (cross < 0.75f) return null
        }
        val e = DotCodeLayout.BORDER_HALF + 0.35f
        val from = floatArrayOf(-e, -e, e, -e, e, e, -e, e)
        val to = FloatArray(8)
        for (i in 0 until 4) {
            val p = lines[(i + 3) % 4]
            val q = lines[i]
            val det = p.a * q.b - p.b * q.a
            to[2 * i] = (p.c * q.b - p.b * q.c) / det
            to[2 * i + 1] = (p.a * q.c - p.c * q.a) / det
        }
        return Homography.fit(from, to, null, 4)
    }

    /** a·x + b·y = c，(a, b) 是朝外的单位法向。 */
    private class Line {
        var a = 0f
        var b = 0f
        var c = 0f

        fun distance(x: Float, y: Float): Float = abs(a * x + b * y - c)
    }

    /** 找直边时要试几百条线，都写在这一个里。 */
    private val trial = Line()

    /** 还没划掉的点，挤在一起按射线的次序排。 */
    private val restX = FloatArray(RAYS)
    private val restY = FloatArray(RAYS)

    /** 剩下的点里最像一条直边的；用掉的点划掉。 */
    private fun bestLine(): Line? {
        var rest = 0
        for (k in 0 until RAYS) if (edgeOk[k]) {
            restX[rest] = edgeX[k]
            restY[rest] = edgeY[k]
            rest++
        }
        val best = Line()
        // 不到 MIN_LINE_POINTS 个点的不算一条边
        var bestCount = MIN_LINE_POINTS - 1
        // 一条边上有好几十个点，隔一个试一个就够
        for (pair in 0 until RAYS / 2) {
            val i = pair * 2
            if (!edgeOk[i]) continue
            for (attempt in 0..3) {
                val gap = 6 + attempt * 8
                val j = (i + gap) % RAYS
                if (!edgeOk[j]) continue
                if (!trial.passThrough(edgeX[i], edgeY[i], edgeX[j] - edgeX[i], edgeY[j] - edgeY[i])) continue
                var count = 0
                for (k in 0 until rest) {
                    // 后面的点全算上也多不过已有的那条，不用数完
                    if (count + rest - k <= bestCount) break
                    if (trial.distance(restX[k], restY[k]) < LINE_TOLERANCE) count++
                }
                if (count > bestCount) {
                    bestCount = count
                    best.a = trial.a
                    best.b = trial.b
                    best.c = trial.c
                }
            }
        }
        if (bestCount < MIN_LINE_POINTS) return null
        var sx = 0.0
        var sy = 0.0
        var n = 0
        for (k in 0 until rest) if (best.distance(restX[k], restY[k]) < LINE_TOLERANCE) {
            sx += restX[k]
            sy += restY[k]
            n++
        }
        val mx = sx / n
        val my = sy / n
        var xx = 0.0
        var xy = 0.0
        var yy = 0.0
        for (k in 0 until rest) if (best.distance(restX[k], restY[k]) < LINE_TOLERANCE) {
            val dx = restX[k] - mx
            val dy = restY[k] - my
            xx += dx * dx
            xy += dx * dy
            yy += dy * dy
        }
        val a = 0.5 * atan2(2 * xy, xx - yy)
        for (k in 0 until RAYS) {
            if (edgeOk[k] && best.distance(edgeX[k], edgeY[k]) < 2 * LINE_TOLERANCE) edgeOk[k] = false
        }
        return best.takeIf { it.passThrough(mx.toFloat(), my.toFloat(), cos(a).toFloat(), sin(a).toFloat()) }
    }

    /** 改成过点 ([x], [y])、方向 ([dx], [dy]) 的直线；两点重合或离画面中心太近的不要，返回 false。 */
    private fun Line.passThrough(x: Float, y: Float, dx: Float, dy: Float): Boolean {
        val len = hypot(dx, dy)
        if (len < 1e-3f) return false
        val na = dy / len
        val nb = -dx / len
        val out = na * (x - width / 2f) + nb * (y - height / 2f)
        if (abs(out) < MIN_RADIUS) return false
        a = if (out < 0) -na else na
        b = if (out < 0) -nb else nb
        c = a * x + b * y
        return true
    }

    // ── 修准 ──

    /** [refine] 一帧要用好几遍的数组：边框点在码里的位置、在画面里找到的位置、用不用它。 */
    private val borderFrom = FloatArray(2 * layout.borderX.size)
    private val borderTo = FloatArray(2 * layout.borderX.size)
    private val borderUse = BooleanArray(layout.borderX.size)

    private fun refine(rough: Homography, rounds: Int): Homography? {
        var map = rough
        val n = layout.borderX.size
        val from = borderFrom
        val to = borderTo
        val use = borderUse
        val point = FloatArray(2)
        repeat(rounds) { round ->
            val pitch = map.pitch()
            var found = 0
            for (i in 0 until n) {
                from[2 * i] = layout.borderX[i]
                from[2 * i + 1] = layout.borderY[i]
                // 四边正中可能是缺口，朝向还不知道，都先不用
                use[i] = i % (n / 4) >= 3 && dotCenter(map, pitch, layout.borderX[i], layout.borderY[i], point)
                if (use[i]) {
                    to[2 * i] = point[0]
                    to[2 * i + 1] = point[1]
                    found++
                }
            }
            if (found < n / 3) return null
            var next = Homography.fit(from, to, use, n) ?: return null
            // 去掉偏得最多的（手指、反光），再拟合一次
            val limit = pitch * (if (round == 0) 0.4f else 0.2f)
            var kept = 0
            for (i in 0 until n) if (use[i]) {
                next.map(from[2 * i], from[2 * i + 1], point)
                use[i] = hypot(point[0] - to[2 * i], point[1] - to[2 * i + 1]) < limit
                if (use[i]) kept++
            }
            if (kept < n / 3) return null
            next = Homography.fit(from, to, use, n) ?: return null
            map = next
        }
        return if (map.pitch() >= MIN_PITCH) map else null
    }

    /** 小点周围 7 × 7 处的亮度，[dotCenter] 用。 */
    private val patch = FloatArray(49)

    /** 从预计位置出发，找深色小点的重心；[pitch] 是 [map] 的点距。周围不够暗时返回 false。 */
    private fun dotCenter(map: Homography, pitch: Float, u: Float, v: Float, out: FloatArray): Boolean {
        map.map(u, v, out)
        val startX = out[0]
        val startY = out[1]
        var x = startX
        var y = startY
        val step = pitch * 0.18f
        repeat(4) {
            var bright = 0f
            var k = 0
            samplePatch(x, y, step, 3) { light ->
                patch[k++] = light
                bright = maxOf(bright, light)
            }
            // 被死黑的东西盖住了：下面会除以 0，算出来的 NaN 会让整帧都读不出
            if (bright <= 0f) return false
            var sum = 0f
            var sx = 0f
            var sy = 0f
            k = 0
            for (j in -3..3) for (i in -3..3) {
                val dark = (bright - patch[k]) * WEIGHTS[k]
                k++
                sum += dark
                sx += dark * i
                sy += dark * j
            }
            if (sum < WEIGHT_SUM * bright * MIN_DOT_CONTRAST) return false
            x += sx / sum * step * 1.5f
            y += sy / sum * step * 1.5f
            if (hypot(x - startX, y - startY) > pitch * 0.7f) return false
        }
        out[0] = x
        out[1] = y
        return true
    }

    // ── 取色 ──

    private fun sample(map: Homography, u: PlaneView, v: PlaneView) {
        val p = FloatArray(2)
        val reach = map.pitch() * 0.2f
        for (cell in 0 until cells) {
            map.map(layout.centerX(cell), layout.centerY(cell), p)
            var sum = 0f
            samplePatch(p[0], p[1], reach, 1) { sum += it }
            features[3 * cell] = sum / 9
            // 色度的一格盖住亮度的 2 × 2
            features[3 * cell + 1] = chromaAt(u, p[0] / 2 - 0.25f, p[1] / 2 - 0.25f)
            features[3 * cell + 2] = chromaAt(v, p[0] / 2 - 0.25f, p[1] / 2 - 0.25f)
        }
    }

    private fun chromaAt(plane: PlaneView, x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, plane.width - 1.001f)
        val cy = y.coerceIn(0f, plane.height - 1.001f)
        val ix = cx.toInt()
        val iy = cy.toInt()
        val fx = cx - ix
        val fy = cy - iy
        val top = plane.at(ix, iy) * (1 - fx) + plane.at(ix + 1, iy) * fx
        val bottom = plane.at(ix, iy + 1) * (1 - fx) + plane.at(ix + 1, iy + 1) * fx
        return top * (1 - fy) + bottom * fy
    }

    /** 码转了几个 90° 时，格子 [cell] 在取色表里的位置。 */
    private fun turned(cell: Int, turn: Int): Int {
        var x = layout.cellX[cell]
        var y = layout.cellY[cell]
        repeat(turn) {
            val t = x
            x = DotCodeLayout.GRID - 1 - y
            y = t
        }
        return layout.cellAt(x, y)
    }

    // 版式和校色点数固定，四种转向的下标及每种颜色的个数也固定。
    private val pilotAt = Array(4) { turn -> IntArray(layout.pilots.size) { 3 * turned(layout.pilots[it], turn) } }
    private val counts = IntArray(DotCodeLayout.COLORS).also { for (color in layout.pilotColors) it[color]++ }
    private val sums = DoubleArray(DotCodeLayout.COLORS * 3)

    /** 四个方向里，校色点同色的最聚拢的那个；都不聚拢说明没对准，返回 -1。 */
    private fun findTurn(): Int {
        var best = -1
        var bestSpread = pilotSpread() * ALIGNED_SPREAD
        for (turn in 0 until 4) {
            var spread = 0.0
            sums.fill(0.0)
            val indices = pilotAt[turn]
            for (i in indices.indices) {
                val at = indices[i]
                val color = layout.pilotColors[i] * 3
                for (c in 0..2) sums[color + c] += features[at + c].toDouble()
            }
            for (i in sums.indices) sums[i] /= counts[i / 3].toDouble()
            for (i in indices.indices) {
                val at = indices[i]
                val color = layout.pilotColors[i] * 3
                for (c in 0..2) spread += abs(features[at + c] - sums[color + c])
            }
            if (spread < bestSpread) {
                bestSpread = spread
                best = turn
            }
        }
        return best
    }

    /** 不分颜色时，校色点离平均值有多散。 */
    private fun pilotSpread(): Double {
        val mean = DoubleArray(3)
        var spread = 0.0
        for (pass in 0..1) for (cell in layout.pilots) for (c in 0 until 3) {
            if (pass == 0) mean[c] += features[3 * cell + c].toDouble() / layout.pilots.size
            else spread += abs(features[3 * cell + c] - mean[c])
        }
        return spread
    }

    // ── 认色 ──

    /**
     * 每个通道的取色值写成「这种颜色的值 + 随位置缓慢变化的明暗 + 四邻和斜邻渗过来的颜色」，最小二乘求系数。
     * 第一遍只用校色点、不算渗色；读不出来再拿上一遍的结果当已知，把渗色也算进去重来一遍。
     */
    private fun classify(turn: Int): ByteArray? {
        val f = if (turn == 0) features else upright
        if (turn != 0) for (cell in 0 until cells) {
            val at = turned(cell, turn)
            for (c in 0 until 3) f[3 * cell + c] = features[3 * at + c]
        }
        val centers = pilotCenters(f)
        assign(f, centers, null, null)
        DotCodeCodec.decode(colors, workspace)?.let { return it }
        if (doubtful < MIXED_DOUBT) return null
        val near = neighbors(centers.values)
        val next = feedbackCenters(f, near) ?: return null
        assign(f, next, near, next.bleed)
        return DotCodeCodec.decode(colors, workspace)
    }

    /**
     * @property values 每种颜色三个通道的值。
     * @property shade 每个通道的明暗曲面系数。
     * @property bleed 每个通道四邻、斜邻的渗色系数。
     * @property weight 每个通道的权重，残差越大越轻。
     */
    private class Centers(val values: DoubleArray, val shade: DoubleArray, val bleed: DoubleArray?, val weight: DoubleArray)

    private fun shadeBasis(cell: Int, out: DoubleArray, at: Int) {
        val x = layout.centerX(cell) / 36.0
        val y = layout.centerY(cell) / 36.0
        out[at] = x
        out[at + 1] = y
        out[at + 2] = x * x
        out[at + 3] = y * y
        out[at + 4] = x * y
    }

    private fun pilotCenters(f: FloatArray): Centers {
        val n = DotCodeLayout.COLORS + SHADE
        val fit = LeastSquares(n, 3)
        val row = DoubleArray(n)
        for (i in layout.pilots.indices) {
            row.fill(0.0)
            row[layout.pilotColors[i]] = 1.0
            shadeBasis(layout.pilots[i], row, DotCodeLayout.COLORS)
            fit.add(row, f, 3 * layout.pilots[i])
        }
        return centers(fit, null)!!
    }

    private fun feedbackCenters(f: FloatArray, near: FloatArray): Centers? {
        val n = DotCodeLayout.COLORS + SHADE + 2
        // 邻居的颜色每个通道不同，三个通道分开拟合
        val fits = Array(3) { LeastSquares(n, 1) }
        val row = DoubleArray(n)
        for (i in layout.pilots.indices) colors[layout.pilots[i]] = layout.pilotColors[i].toByte()
        for (cell in 0 until cells) for (c in 0 until 3) {
            row.fill(0.0)
            row[colors[cell].toInt()] = 1.0
            shadeBasis(cell, row, DotCodeLayout.COLORS)
            row[n - 2] = near[6 * cell + c].toDouble()
            row[n - 1] = near[6 * cell + 3 + c].toDouble()
            fits[c].add(row, f, 3 * cell + c)
        }
        val values = DoubleArray(DotCodeLayout.COLORS * 3)
        val shade = DoubleArray(SHADE * 3)
        val bleed = DoubleArray(6)
        val weight = DoubleArray(3)
        for (c in 0 until 3) {
            val x = fits[c].solve() ?: return null
            for (k in 0 until DotCodeLayout.COLORS) values[3 * k + c] = x[k]
            for (k in 0 until SHADE) shade[3 * k + c] = x[DotCodeLayout.COLORS + k]
            bleed[2 * c] = x[n - 2]
            bleed[2 * c + 1] = x[n - 1]
            weight[c] = 1 / (fits[c].residual(x, 0) + 1.0)
        }
        return Centers(values, shade, bleed, weight)
    }

    private fun centers(fit: LeastSquares, bleed: DoubleArray?): Centers? {
        val x = fit.solve() ?: return null
        val split = DotCodeLayout.COLORS * 3
        return Centers(
            x.copyOfRange(0, split),
            x.copyOfRange(split, split + SHADE * 3),
            bleed,
            DoubleArray(3) { 1 / (fit.residual(x, it) + 1.0) },
        )
    }

    private var nearBuffer: FloatArray? = null

    /** 每个格子六个数：四邻三通道的平均、斜邻三通道的平均；边上缺的用所有颜色的平均代替。 */
    private fun neighbors(values: DoubleArray): FloatArray {
        val mean = FloatArray(3)
        for (k in 0 until DotCodeLayout.COLORS) for (c in 0 until 3) mean[c] += (values[3 * k + c] / DotCodeLayout.COLORS).toFloat()
        val out = nearBuffer?.also { it.fill(0f) } ?: FloatArray(cells * 6).also { nearBuffer = it }
        for (cell in 0 until cells) {
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val other = layout.cellAt(layout.cellX[cell] + dx, layout.cellY[cell] + dy)
                val at = 6 * cell + (if (dx == 0 || dy == 0) 0 else 3)
                for (c in 0 until 3) out[at + c] += (if (other < 0) mean[c] else values[3 * colors[other] + c].toFloat()) / 4
            }
        }
        return out
    }

    private fun assign(f: FloatArray, m: Centers, near: FloatArray?, bleed: DoubleArray?) {
        val basis = DoubleArray(SHADE)
        val v = DoubleArray(3)
        doubtful = 0
        for (cell in 0 until cells) {
            shadeBasis(cell, basis, 0)
            for (c in 0 until 3) {
                v[c] = f[3 * cell + c].toDouble()
                for (k in 0 until SHADE) v[c] -= m.shade[3 * k + c] * basis[k]
                if (near != null && bleed != null) v[c] -= bleed[2 * c] * near[6 * cell + c] + bleed[2 * c + 1] * near[6 * cell + 3 + c]
            }
            var best = 0
            var bestD = Double.MAX_VALUE
            var secondD = Double.MAX_VALUE
            for (k in 0 until DotCodeLayout.COLORS) {
                var d = 0.0
                for (c in 0 until 3) {
                    val e = v[c] - m.values[3 * k + c]
                    d += e * e * m.weight[c]
                }
                if (d < bestD) {
                    secondD = bestD
                    bestD = d
                    best = k
                } else if (d < secondD) {
                    secondD = d
                }
            }
            if (bestD * DOUBT > secondD) doubtful++
            colors[cell] = best.toByte()
        }
    }

    private companion object {
        const val MIN_SIDE = 200
        const val RAYS = 240
        const val MIN_RADIUS = 40

        /** 纯底色要连着多宽才算出了码，单位是点距；要小于 [DotCodeLayout.QUIET]。 */
        const val QUIET_RUN = 2.7f
        const val LINE_TOLERANCE = 2.5f
        const val MIN_LINE_POINTS = 14
        const val REFINE_ROUNDS = 3
        const val TRACK_ROUNDS = 2

        /** 离最近颜色的距离平方乘这么多还超过第二近的，算拿不准。 */
        const val DOUBT = 4.0

        /** 小点一带平均比底色暗多少才算有点；糊得厉害时对比会很低。 */
        const val MIN_DOT_CONTRAST = 0.08f
        const val MIN_PITCH = 4f
        const val SHADE = 5

        /** 对准以后，校色点按颜色分开的散布应当小于不分颜色时的这个比例；没对准时接近 1。 */
        const val ALIGNED_SPREAD = 0.8
        /** 拿不准的格子少于这么多还读不出，错的就不是认色，多算也救不回来。 */
        const val MIXED_DOUBT = 700

        val COS = FloatArray(RAYS) { cos(2 * PI * it / RAYS).toFloat() }
        val SIN = FloatArray(RAYS) { sin(2 * PI * it / RAYS).toFloat() }

        /** 间隔 0.18、标准差 0.27 的高斯权重。 */
        val GAUSS = floatArrayOf(1f, 0.801f, 0.411f, 0.135f)
        val WEIGHTS = FloatArray(49) { GAUSS[abs(it % 7 - 3)] * GAUSS[abs(it / 7 - 3)] }
        val WEIGHT_SUM = WEIGHTS.sum()
    }
}
