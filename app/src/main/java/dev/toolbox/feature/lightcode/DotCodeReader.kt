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
 * 4. 先对四个朝向的校色点取色认方向，对准后再取其余格子，校正偏色和明暗、逐格认色并纠错。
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

    /** 这一帧的 U / V 色度平面，只在走到取色时按帧整块抄一次，避免逐格做几万次直接缓冲区读取。 */
    private var chromaU = ByteArray(0)
    private var chromaV = ByteArray(0)
    private var chromaReady = false
    private var chromaLoaded = false
    private var uRowStride = 0
    private var uPixelStride = 0
    private var uWidth = 0
    private var uHeight = 0
    private var vRowStride = 0
    private var vPixelStride = 0
    private var vWidth = 0
    private var vHeight = 0

    private val layout = DotCodeLayout
    private val cells = layout.cellX.size
    private val features = FloatArray(cells * 3)

    /** [features] 按认出的方向转正以后的样子，排法一样。 */
    private val upright = FloatArray(cells * 3)

    /** 复用的 RS 解码器与符号缓冲，避免每帧分配。 */
    private val rsDecoder = ReedSolomonDecoder4096(DotCodeCodec.paritySymbols)
    private val rsWords = IntArray(DotCodeCodec.symbols)

    /** 复用的二遍渗色拟合工作区，避免每帧分配。 */
    private val nearBuf = FloatArray(cells * 6)
    private val pilotAtb = DoubleArray(PILOT_N * 3)
    private val pilotSolution = DoubleArray(PILOT_N * 3)
    private val fbBaseAta = DoubleArray(PILOT_N * PILOT_N)
    private val fbAtb = DoubleArray(3 * FEEDBACK_N)
    private val fbCol13 = DoubleArray(3 * FEEDBACK_N)
    private val fbCol14 = DoubleArray(3 * FEEDBACK_N)
    private val fbSolveA = DoubleArray(FEEDBACK_N * FEEDBACK_N)
    private val fbSolveB = DoubleArray(FEEDBACK_N)
    private val samplePoint = FloatArray(2)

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
        chromaLoaded = false
        chromaReady = false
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

    // ── 亮度与色度 ──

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

    private fun ensureChroma(u: PlaneView, v: PlaneView) {
        if (chromaLoaded) return
        chromaLoaded = true
        val uSize = (u.height - 1).toLong() * u.rowStride + (u.width - 1).toLong() * u.pixelStride + 1
        val vSize = (v.height - 1).toLong() * v.rowStride + (v.width - 1).toLong() * v.pixelStride + 1
        if (uSize <= 0 || vSize <= 0 || uSize > u.buffer.limit() || vSize > v.buffer.limit()) {
            chromaReady = false
            return
        }
        val uLen = uSize.toInt()
        val vLen = vSize.toInt()
        if (chromaU.size < uLen) chromaU = ByteArray(uLen)
        if (chromaV.size < vLen) chromaV = ByteArray(vLen)
        u.buffer.duplicate().apply { position(0) }.get(chromaU, 0, uLen)
        v.buffer.duplicate().apply { position(0) }.get(chromaV, 0, vLen)
        uRowStride = u.rowStride
        uPixelStride = u.pixelStride
        uWidth = u.width
        uHeight = u.height
        vRowStride = v.rowStride
        vPixelStride = v.pixelStride
        vWidth = v.width
        vHeight = v.height
        chromaReady = true
    }

    private fun px(at: Int): Int = luma[at].toInt() and 0xFF

    /** 双线性取亮度，画面外取边上的值。 */
    private fun lumaAt(x: Float, y: Float): Float {
        val maxX = width - 1.001f
        val maxY = height - 1.001f
        val cx = when {
            x <= 0f -> 0f
            x >= maxX -> maxX
            else -> x
        }
        val cy = when {
            y <= 0f -> 0f
            y >= maxY -> maxY
            else -> y
        }
        val ix = cx.toInt()
        val iy = cy.toInt()
        val fx = cx - ix
        val fy = cy - iy
        val at = iy * stride + ix
        val p00 = luma[at].toInt() and 0xFF
        val p01 = luma[at + 1].toInt() and 0xFF
        val p10 = luma[at + stride].toInt() and 0xFF
        val p11 = luma[at + stride + 1].toInt() and 0xFF
        val top = p00 + (p01 - p00) * fx
        val bottom = p10 + (p11 - p10) * fx
        return top + (bottom - top) * fy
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

    /** 按 [found] 先只对四个方向的校色点取色认方向，对准以后再取其余格子。 */
    private fun align(found: Homography, frame: CameraFrame): Int {
        ensureChroma(frame.u, frame.v)
        val reach = found.pitch() * 0.2f
        sampleSubset(found, reach, frame.u, frame.v, PILOT_RING_CELLS)
        val turn = findTurn()
        if (turn >= 0) {
            sampleSubset(found, reach, frame.u, frame.v, NON_PILOT_RING_CELLS)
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
        for (i in 0 until RAYS step 2) {
            if (!edgeOk[i]) continue
            for (gap in 6..30 step 8) {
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
        val point = samplePoint
        val quarter = n / 4
        repeat(rounds) { round ->
            val pitch = map.pitch()
            var found = 0
            for (i in 0 until n) {
                from[2 * i] = layout.borderX[i]
                from[2 * i + 1] = layout.borderY[i]
                // 四边正中可能是缺口，朝向还不知道，都先不用
                use[i] = i % quarter >= 3 && dotCenter(map, pitch, layout.borderX[i], layout.borderY[i], point)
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
            val limitSq = limit * limit
            var kept = 0
            for (i in 0 until n) if (use[i]) {
                next.map(from[2 * i], from[2 * i + 1], point)
                val dx = point[0] - to[2 * i]
                val dy = point[1] - to[2 * i + 1]
                use[i] = dx * dx + dy * dy < limitSq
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
        val maxShiftSq = (pitch * 0.7f).let { it * it }
        repeat(4) {
            var bright = 0f
            var k = 0
            for (j in -3..3) {
                val py = y + j * step
                for (i in -3..3) {
                    val light = lumaAt(x + i * step, py)
                    patch[k++] = light
                    if (light > bright) bright = light
                }
            }
            if (!(bright > 0f)) return false
            var sum = 0f
            var sx = 0f
            var sy = 0f
            k = 0
            for (j in -3..3) {
                for (i in -3..3) {
                    val dark = (bright - patch[k]) * GAUSS2D[k]
                    k++
                    sum += dark
                    sx += dark * i
                    sy += dark * j
                }
            }
            if (!(sum >= GAUSS_WEIGHT_SUM * bright * MIN_DOT_CONTRAST)) return false
            val dx = sx / sum * step * 1.5f
            val dy = sy / sum * step * 1.5f
            x += dx
            y += dy
            val totalDx = x - startX
            val totalDy = y - startY
            if (!(totalDx * totalDx + totalDy * totalDy <= maxShiftSq)) return false
            if (dx * dx + dy * dy < DOT_CONVERGED_SQ) {
                out[0] = x
                out[1] = y
                return true
            }
        }
        out[0] = x
        out[1] = y
        return true
    }

    // ── 取色 ──

    private fun sampleSubset(map: Homography, reach: Float, u: PlaneView, v: PlaneView, subset: IntArray) {
        val p = samplePoint
        val fastChroma = chromaReady
        for (cell in subset) {
            map.map(layout.centerX(cell), layout.centerY(cell), p)
            val px0 = p[0]
            val py0 = p[1]
            var sum = 0f
            for (j in -1..1) {
                val yy = py0 + j * reach
                sum += lumaAt(px0 - reach, yy) + lumaAt(px0, yy) + lumaAt(px0 + reach, yy)
            }
            val at = 3 * cell
            features[at] = sum / 9f
            // 色度的一格盖住亮度的 2 × 2
            val cx = px0 * 0.5f - 0.25f
            val cy = py0 * 0.5f - 0.25f
            if (fastChroma) {
                features[at + 1] = chromaAtArray(chromaU, uWidth, uHeight, uRowStride, uPixelStride, cx, cy)
                features[at + 2] = chromaAtArray(chromaV, vWidth, vHeight, vRowStride, vPixelStride, cx, cy)
            } else {
                features[at + 1] = chromaAt(u, cx, cy)
                features[at + 2] = chromaAt(v, cx, cy)
            }
        }
    }

    private fun chromaAtArray(
        buf: ByteArray,
        w: Int,
        h: Int,
        rowStride: Int,
        pixelStride: Int,
        x: Float,
        y: Float,
    ): Float {
        val maxX = w - 1.001f
        val maxY = h - 1.001f
        val cx = when {
            x <= 0f -> 0f
            x >= maxX -> maxX
            else -> x
        }
        val cy = when {
            y <= 0f -> 0f
            y >= maxY -> maxY
            else -> y
        }
        val ix = cx.toInt()
        val iy = cy.toInt()
        val fx = cx - ix
        val fy = cy - iy
        val base = iy * rowStride + ix * pixelStride
        val p00 = buf[base].toInt() and 0xFF
        val p01 = buf[base + pixelStride].toInt() and 0xFF
        val p10 = buf[base + rowStride].toInt() and 0xFF
        val p11 = buf[base + rowStride + pixelStride].toInt() and 0xFF
        val top = p00 + (p01 - p00) * fx
        val bottom = p10 + (p11 - p10) * fx
        return top + (bottom - top) * fy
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

    /** 四个方向里，校色点同色的最聚拢的那个；都不聚拢说明没对准，返回 -1。 */
    private fun findTurn(): Int {
        var best = -1
        var bestSpread = pilotSpread() * ALIGNED_SPREAD
        val pilots = layout.pilots
        val pilotColors = layout.pilotColors
        val sum = DoubleArray(DotCodeLayout.COLORS * 3)
        val count = IntArray(DotCodeLayout.COLORS)
        for (turn in 0 until 4) {
            val map = TURNED[turn]
            sum.fill(0.0)
            count.fill(0)
            for (i in pilots.indices) {
                val at = 3 * map[pilots[i]]
                val color = pilotColors[i]
                count[color]++
                sum[3 * color] += features[at].toDouble()
                sum[3 * color + 1] += features[at + 1].toDouble()
                sum[3 * color + 2] += features[at + 2].toDouble()
            }
            for (color in 0 until DotCodeLayout.COLORS) {
                val inv = 1.0 / count[color]
                sum[3 * color] *= inv
                sum[3 * color + 1] *= inv
                sum[3 * color + 2] *= inv
            }
            var spread = 0.0
            for (i in pilots.indices) {
                val at = 3 * map[pilots[i]]
                val c3 = 3 * pilotColors[i]
                spread += abs(features[at] - sum[c3]) +
                    abs(features[at + 1] - sum[c3 + 1]) +
                    abs(features[at + 2] - sum[c3 + 2])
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
        val pilots = layout.pilots
        var m0 = 0.0
        var m1 = 0.0
        var m2 = 0.0
        for (cell in pilots) {
            val at = 3 * cell
            m0 += features[at]
            m1 += features[at + 1]
            m2 += features[at + 2]
        }
        val inv = 1.0 / pilots.size
        m0 *= inv
        m1 *= inv
        m2 *= inv
        var spread = 0.0
        for (cell in pilots) {
            val at = 3 * cell
            spread += abs(features[at] - m0) + abs(features[at + 1] - m1) + abs(features[at + 2] - m2)
        }
        return spread
    }

    // ── 认色 ──

    /**
     * 每个通道的取色值写成「这种颜色的值 + 随位置缓慢变化的明暗 + 四邻和斜邻渗过来的颜色」，最小二乘求系数。
     * 第一遍只用校色点、不算渗色；读不出来再拿上一遍的结果当已知，把渗色也算进去重来一遍。
     */
    private fun classify(turn: Int): ByteArray? {
        val f = if (turn == 0) {
            features
        } else {
            val map = TURNED[turn]
            for (cell in 0 until cells) {
                val src = 3 * map[cell]
                val dst = 3 * cell
                upright[dst] = features[src]
                upright[dst + 1] = features[src + 1]
                upright[dst + 2] = features[src + 2]
            }
            upright
        }
        val centers = pilotCenters(f)
        assign(f, centers, null, null)
        DotCodeCodec.decode(colors, rsDecoder, rsWords)?.let { return it }
        if (doubtful < MIXED_DOUBT) return null
        val near = neighbors(centers.values)
        val next = feedbackCenters(f, near) ?: return null
        assign(f, next, near, next.bleed)
        return DotCodeCodec.decode(colors, rsDecoder, rsWords)
    }

    /**
     * @property values 每种颜色三个通道的值。
     * @property shade 每个通道的明暗曲面系数。
     * @property bleed 每个通道四邻、斜邻的渗色系数。
     * @property weight 每个通道的权重，残差越大越轻。
     */
    private class Centers(val values: DoubleArray, val shade: DoubleArray, val bleed: DoubleArray?, val weight: DoubleArray)

    /** 第一遍拟合：设计矩阵恒定，直接乘以预先求好的 (AᵀA)⁻¹，不分配矩阵也不做消元。 */
    private fun pilotCenters(f: FloatArray): Centers {
        val atb = pilotAtb
        atb.fill(0.0)
        var sq0 = 0.0
        var sq1 = 0.0
        var sq2 = 0.0
        val pilots = layout.pilots
        val pilotColors = layout.pilotColors
        for (i in pilots.indices) {
            val cell = pilots[i]
            val f3 = 3 * cell
            val y0 = f[f3].toDouble()
            val y1 = f[f3 + 1].toDouble()
            val y2 = f[f3 + 2].toDouble()
            sq0 += y0 * y0
            sq1 += y1 * y1
            sq2 += y2 * y2
            val c3 = 3 * pilotColors[i]
            atb[c3] += y0
            atb[c3 + 1] += y1
            atb[c3 + 2] += y2
            val sb = cell * SHADE
            for (k in 0 until SHADE) {
                val s = SHADE_BASIS[sb + k]
                val row = 3 * (DotCodeLayout.COLORS + k)
                atb[row] += s * y0
                atb[row + 1] += s * y1
                atb[row + 2] += s * y2
            }
        }
        val x = pilotSolution
        val inv = PILOT_ATA_INV
        for (i in 0 until PILOT_N) {
            val rowOff = i * PILOT_N
            var x0 = 0.0
            var x1 = 0.0
            var x2 = 0.0
            for (j in 0 until PILOT_N) {
                val m = inv[rowOff + j]
                val j3 = 3 * j
                x0 += m * atb[j3]
                x1 += m * atb[j3 + 1]
                x2 += m * atb[j3 + 2]
            }
            val i3 = 3 * i
            x[i3] = x0
            x[i3 + 1] = x1
            x[i3 + 2] = x2
        }
        var res0 = sq0
        var res1 = sq1
        var res2 = sq2
        for (i in 0 until PILOT_N) {
            val i3 = 3 * i
            res0 -= x[i3] * atb[i3]
            res1 -= x[i3 + 1] * atb[i3 + 1]
            res2 -= x[i3 + 2] * atb[i3 + 2]
        }
        val invCount = 1.0 / pilots.size
        val split = DotCodeLayout.COLORS * 3
        return Centers(
            x.copyOfRange(0, split),
            x.copyOfRange(split, split + SHADE * 3),
            null,
            doubleArrayOf(
                1.0 / (maxOf(0.0, res0) * invCount + 1.0),
                1.0 / (maxOf(0.0, res1) * invCount + 1.0),
                1.0 / (maxOf(0.0, res2) * invCount + 1.0),
            ),
        )
    }

    /** 二遍渗色拟合：8×8 颜色块是对角阵、5×5 明暗块是常量、前 13×13 三通道共用，消掉 90% 重复乘加。 */
    private fun feedbackCenters(f: FloatArray, near: FloatArray): Centers? {
        val pilots = layout.pilots
        val pilotColors = layout.pilotColors
        for (i in pilots.indices) colors[pilots[i]] = pilotColors[i].toByte()

        val base = fbBaseAta
        base.fill(0.0)
        for (r in 0 until SHADE) {
            for (c in 0 until SHADE) {
                base[(DotCodeLayout.COLORS + r) * PILOT_N + DotCodeLayout.COLORS + c] = SHADE_ATA[r * SHADE + c]
            }
        }
        val atb = fbAtb
        val col13 = fbCol13
        val col14 = fbCol14
        atb.fill(0.0)
        col13.fill(0.0)
        col14.fill(0.0)
        var sq0 = 0.0
        var sq1 = 0.0
        var sq2 = 0.0
        val basis = SHADE_BASIS

        for (cell in 0 until cells) {
            val k = colors[cell].toInt() and 7
            val sb = cell * SHADE
            val s0 = basis[sb]
            val s1 = basis[sb + 1]
            val s2 = basis[sb + 2]
            val s3 = basis[sb + 3]
            val s4 = basis[sb + 4]

            val kRow = k * PILOT_N
            base[kRow + k] += 1.0
            base[kRow + 8] += s0
            base[kRow + 9] += s1
            base[kRow + 10] += s2
            base[kRow + 11] += s3
            base[kRow + 12] += s4

            val f3 = 3 * cell
            val n6 = 6 * cell
            for (c in 0 until 3) {
                val y = f[f3 + c].toDouble()
                val n0 = near[n6 + c].toDouble()
                val n1 = near[n6 + 3 + c].toDouble()
                when (c) {
                    0 -> sq0 += y * y
                    1 -> sq1 += y * y
                    else -> sq2 += y * y
                }
                val off = c * FEEDBACK_N
                atb[off + k] += y
                atb[off + 8] += s0 * y
                atb[off + 9] += s1 * y
                atb[off + 10] += s2 * y
                atb[off + 11] += s3 * y
                atb[off + 12] += s4 * y
                atb[off + 13] += n0 * y
                atb[off + 14] += n1 * y

                col13[off + k] += n0
                col13[off + 8] += s0 * n0
                col13[off + 9] += s1 * n0
                col13[off + 10] += s2 * n0
                col13[off + 11] += s3 * n0
                col13[off + 12] += s4 * n0
                col13[off + 13] += n0 * n0
                col13[off + 14] += n0 * n1

                col14[off + k] += n1
                col14[off + 8] += s0 * n1
                col14[off + 9] += s1 * n1
                col14[off + 10] += s2 * n1
                col14[off + 11] += s3 * n1
                col14[off + 12] += s4 * n1
                col14[off + 14] += n1 * n1
            }
        }
        // 补齐前 13×13 的左下对称部分
        for (k in 0 until DotCodeLayout.COLORS) {
            for (s in 0 until SHADE) {
                base[(DotCodeLayout.COLORS + s) * PILOT_N + k] = base[k * PILOT_N + DotCodeLayout.COLORS + s]
            }
        }

        val values = DoubleArray(DotCodeLayout.COLORS * 3)
        val shade = DoubleArray(SHADE * 3)
        val bleed = DoubleArray(6)
        val weight = DoubleArray(3)
        val invCells = 1.0 / cells
        val a = fbSolveA
        val b = fbSolveB
        for (c in 0 until 3) {
            val off = c * FEEDBACK_N
            for (r in 0 until PILOT_N) {
                System.arraycopy(base, r * PILOT_N, a, r * FEEDBACK_N, PILOT_N)
                val v13 = col13[off + r]
                val v14 = col14[off + r]
                a[r * FEEDBACK_N + 13] = v13
                a[r * FEEDBACK_N + 14] = v14
                a[13 * FEEDBACK_N + r] = v13
                a[14 * FEEDBACK_N + r] = v14
            }
            a[13 * FEEDBACK_N + 13] = col13[off + 13]
            a[13 * FEEDBACK_N + 14] = col13[off + 14]
            a[14 * FEEDBACK_N + 13] = col13[off + 14]
            a[14 * FEEDBACK_N + 14] = col14[off + 14]
            System.arraycopy(atb, off, b, 0, FEEDBACK_N)
            if (!solveInPlace(a, b, FEEDBACK_N)) return null
            for (k in 0 until DotCodeLayout.COLORS) values[3 * k + c] = b[k]
            for (k in 0 until SHADE) shade[3 * k + c] = b[DotCodeLayout.COLORS + k]
            bleed[2 * c] = b[13]
            bleed[2 * c + 1] = b[14]
            var res = when (c) {
                0 -> sq0
                1 -> sq1
                else -> sq2
            }
            for (i in 0 until FEEDBACK_N) res -= b[i] * atb[off + i]
            weight[c] = 1.0 / (maxOf(0.0, res) * invCells + 1.0)
        }
        return Centers(values, shade, bleed, weight)
    }

    /** 每个格子六个数：四邻三通道的平均、斜邻三通道的平均；边上缺的用所有颜色的平均代替。 */
    private fun neighbors(values: DoubleArray): FloatArray {
        val m0 = ((values[0] + values[3] + values[6] + values[9] + values[12] + values[15] + values[18] + values[21]) / 8.0).toFloat()
        val m1 = ((values[1] + values[4] + values[7] + values[10] + values[13] + values[16] + values[19] + values[22]) / 8.0).toFloat()
        val m2 = ((values[2] + values[5] + values[8] + values[11] + values[14] + values[17] + values[20] + values[23]) / 8.0).toFloat()
        val vals = FloatArray(DotCodeLayout.COLORS * 3) { values[it].toFloat() }
        val out = nearBuf
        val nbr = NEIGHBOR_CELLS
        for (cell in 0 until cells) {
            val nb = cell * 8
            var o0 = 0f
            var o1 = 0f
            var o2 = 0f
            for (k in 0 until 4) {
                val other = nbr[nb + k]
                if (other < 0) {
                    o0 += m0; o1 += m1; o2 += m2
                } else {
                    val idx = 3 * (colors[other].toInt() and 7)
                    o0 += vals[idx]; o1 += vals[idx + 1]; o2 += vals[idx + 2]
                }
            }
            var d0 = 0f
            var d1 = 0f
            var d2 = 0f
            for (k in 4 until 8) {
                val other = nbr[nb + k]
                if (other < 0) {
                    d0 += m0; d1 += m1; d2 += m2
                } else {
                    val idx = 3 * (colors[other].toInt() and 7)
                    d0 += vals[idx]; d1 += vals[idx + 1]; d2 += vals[idx + 2]
                }
            }
            val at = 6 * cell
            out[at] = o0 * 0.25f
            out[at + 1] = o1 * 0.25f
            out[at + 2] = o2 * 0.25f
            out[at + 3] = d0 * 0.25f
            out[at + 4] = d1 * 0.25f
            out[at + 5] = d2 * 0.25f
        }
        return out
    }

    private fun assign(f: FloatArray, m: Centers, near: FloatArray?, bleed: DoubleArray?) {
        val basis = SHADE_BASIS
        val shade = m.shade
        val vals = m.values
        val w0 = m.weight[0]
        val w1 = m.weight[1]
        val w2 = m.weight[2]
        val hasBleed = near != null && bleed != null
        val b00 = if (hasBleed) bleed[0] else 0.0
        val b01 = if (hasBleed) bleed[1] else 0.0
        val b10 = if (hasBleed) bleed[2] else 0.0
        val b11 = if (hasBleed) bleed[3] else 0.0
        val b20 = if (hasBleed) bleed[4] else 0.0
        val b21 = if (hasBleed) bleed[5] else 0.0
        doubtful = 0
        for (cell in 0 until cells) {
            val sb = cell * SHADE
            val s0 = basis[sb]
            val s1 = basis[sb + 1]
            val s2 = basis[sb + 2]
            val s3 = basis[sb + 3]
            val s4 = basis[sb + 4]
            val f3 = 3 * cell
            var v0 = f[f3].toDouble() - (shade[0] * s0 + shade[3] * s1 + shade[6] * s2 + shade[9] * s3 + shade[12] * s4)
            var v1 = f[f3 + 1].toDouble() - (shade[1] * s0 + shade[4] * s1 + shade[7] * s2 + shade[10] * s3 + shade[13] * s4)
            var v2 = f[f3 + 2].toDouble() - (shade[2] * s0 + shade[5] * s1 + shade[8] * s2 + shade[11] * s3 + shade[14] * s4)
            if (hasBleed) {
                val n6 = 6 * cell
                v0 -= b00 * near[n6] + b01 * near[n6 + 3]
                v1 -= b10 * near[n6 + 1] + b11 * near[n6 + 4]
                v2 -= b20 * near[n6 + 2] + b21 * near[n6 + 5]
            }
            var best = 0
            var bestD = Double.MAX_VALUE
            var secondD = Double.MAX_VALUE
            for (k in 0 until DotCodeLayout.COLORS) {
                val k3 = 3 * k
                val e0 = v0 - vals[k3]
                val e1 = v1 - vals[k3 + 1]
                val e2 = v2 - vals[k3 + 2]
                val d = e0 * e0 * w0 + e1 * e1 * w1 + e2 * e2 * w2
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
        const val PILOT_N = DotCodeLayout.COLORS + SHADE
        const val FEEDBACK_N = PILOT_N + 2

        /** 小点重心一步挪不到 0.05 像素时已收敛，提前结束迭代。 */
        const val DOT_CONVERGED_SQ = 0.05f * 0.05f

        /** 对准以后，校色点按颜色分开的散布应当小于不分颜色时的这个比例；没对准时接近 1。 */
        const val ALIGNED_SPREAD = 0.8

        /** 拿不准的格子少于这么多还读不出，错的就不是认色，多算也救不回来。 */
        const val MIXED_DOUBT = 700

        val COS = FloatArray(RAYS) { cos(2 * PI * it / RAYS).toFloat() }
        val SIN = FloatArray(RAYS) { sin(2 * PI * it / RAYS).toFloat() }

        /** 间隔 0.18、标准差 0.27 的高斯权重，预先乘成 7 × 7 查表。 */
        val GAUSS = floatArrayOf(1f, 0.801f, 0.411f, 0.135f)
        val GAUSS2D = FloatArray(49).also { table ->
            var k = 0
            for (j in -3..3) for (i in -3..3) table[k++] = GAUSS[abs(i)] * GAUSS[abs(j)]
        }
        val GAUSS_WEIGHT_SUM = GAUSS2D.sum()

        /** 四个 90° 朝向的格子下标查表。 */
        val TURNED: Array<IntArray> = Array(4) { turn ->
            IntArray(DotCodeLayout.cellX.size) { cell ->
                var x = DotCodeLayout.cellX[cell]
                var y = DotCodeLayout.cellY[cell]
                repeat(turn) {
                    val t = x
                    x = DotCodeLayout.GRID - 1 - y
                    y = t
                }
                DotCodeLayout.cellAt(x, y)
            }
        }

        /** 四个朝向下所有校色点占用的格子（先只取这 25% 认方向），以及其余 75% 格子。 */
        val PILOT_RING_CELLS: IntArray
        val NON_PILOT_RING_CELLS: IntArray

        /** 每个格子的 5 项明暗多项式基 [x, y, x², y², xy]。 */
        val SHADE_BASIS: DoubleArray

        /** 明暗基的 5×5 正规矩阵 Σ sᵢ·sᵢᵀ，全图恒定。 */
        val SHADE_ATA: DoubleArray

        /** 第一遍校色点拟合的 (AᵀA)⁻¹（13×13），编译期恒定。 */
        val PILOT_ATA_INV: DoubleArray

        /** 每个格子的 4 个正邻 + 4 个斜邻格子下标（越界为 -1）。 */
        val NEIGHBOR_CELLS: IntArray

        init {
            val layout = DotCodeLayout
            val n = layout.cellX.size
            val isPilotRing = BooleanArray(n)
            for (turn in 0 until 4) {
                val map = TURNED[turn]
                for (cell in layout.pilots) isPilotRing[map[cell]] = true
            }
            val pilotList = ArrayList<Int>(layout.pilots.size * 4)
            val restList = ArrayList<Int>(n)
            for (c in 0 until n) if (isPilotRing[c]) pilotList += c else restList += c
            PILOT_RING_CELLS = pilotList.toIntArray()
            NON_PILOT_RING_CELLS = restList.toIntArray()

            SHADE_BASIS = DoubleArray(n * SHADE).also { out ->
                for (cell in 0 until n) {
                    val x = layout.centerX(cell) / 36.0
                    val y = layout.centerY(cell) / 36.0
                    val at = cell * SHADE
                    out[at] = x
                    out[at + 1] = y
                    out[at + 2] = x * x
                    out[at + 3] = y * y
                    out[at + 4] = x * y
                }
            }

            SHADE_ATA = DoubleArray(SHADE * SHADE).also { ata ->
                for (cell in 0 until n) {
                    val sb = cell * SHADE
                    for (r in 0 until SHADE) {
                        val vr = SHADE_BASIS[sb + r]
                        for (c in 0 until SHADE) ata[r * SHADE + c] += vr * SHADE_BASIS[sb + c]
                    }
                }
            }

            PILOT_ATA_INV = run {
                val ata = DoubleArray(PILOT_N * PILOT_N)
                val row = DoubleArray(PILOT_N)
                for (i in layout.pilots.indices) {
                    row.fill(0.0)
                    row[layout.pilotColors[i]] = 1.0
                    System.arraycopy(SHADE_BASIS, layout.pilots[i] * SHADE, row, DotCodeLayout.COLORS, SHADE)
                    for (r in 0 until PILOT_N) {
                        val vr = row[r]
                        if (vr == 0.0) continue
                        for (c in 0 until PILOT_N) ata[r * PILOT_N + c] += vr * row[c]
                    }
                }
                invertMatrix(ata, PILOT_N)
            }

            NEIGHBOR_CELLS = IntArray(n * 8).also { out ->
                val orthoDx = intArrayOf(0, -1, 1, 0)
                val orthoDy = intArrayOf(-1, 0, 0, 1)
                val diagDx = intArrayOf(-1, 1, -1, 1)
                val diagDy = intArrayOf(-1, -1, 1, 1)
                for (cell in 0 until n) {
                    val x = layout.cellX[cell]
                    val y = layout.cellY[cell]
                    val base = cell * 8
                    for (k in 0 until 4) out[base + k] = layout.cellAt(x + orthoDx[k], y + orthoDy[k])
                    for (k in 0 until 4) out[base + 4 + k] = layout.cellAt(x + diagDx[k], y + diagDy[k])
                }
            }
        }

        /** 就地高斯-约当求 [n]×[n] 方程组 Ax = b；退化或含 NaN 时返回 false。 */
        fun solveInPlace(a: DoubleArray, b: DoubleArray, n: Int): Boolean {
            for (c in 0 until n) {
                var p = c
                var best = abs(a[c * n + c])
                for (r in c + 1 until n) {
                    val v = abs(a[r * n + c])
                    if (v > best) {
                        best = v
                        p = r
                    }
                }
                if (!(best >= 1e-9)) return false
                if (p != c) {
                    val cOff = c * n
                    val pOff = p * n
                    for (j in c until n) {
                        val t = a[cOff + j]; a[cOff + j] = a[pOff + j]; a[pOff + j] = t
                    }
                    val tb = b[c]; b[c] = b[p]; b[p] = tb
                }
                val cOff = c * n
                val invDiag = 1.0 / a[cOff + c]
                for (r in 0 until n) {
                    if (r == c) continue
                    val rOff = r * n
                    val m = a[rOff + c] * invDiag
                    if (m == 0.0) continue
                    for (j in c + 1 until n) a[rOff + j] -= m * a[cOff + j]
                    b[r] -= m * b[c]
                }
            }
            for (c in 0 until n) b[c] /= a[c * n + c]
            return true
        }

        /** 对非奇异对称矩阵 [ata] 求逆（仅初始化运行一次）。 */
        fun invertMatrix(ata: DoubleArray, n: Int): DoubleArray {
            val a = ata.copyOf()
            val inv = DoubleArray(n * n)
            for (i in 0 until n) inv[i * n + i] = 1.0
            for (c in 0 until n) {
                var p = c
                for (r in c + 1 until n) if (abs(a[r * n + c]) > abs(a[p * n + c])) p = r
                check(abs(a[p * n + c]) >= 1e-9) { "singular pilot matrix" }
                if (p != c) {
                    for (j in 0 until n) {
                        val ta = a[c * n + j]; a[c * n + j] = a[p * n + j]; a[p * n + j] = ta
                        val ti = inv[c * n + j]; inv[c * n + j] = inv[p * n + j]; inv[p * n + j] = ti
                    }
                }
                val diag = a[c * n + c]
                for (j in 0 until n) {
                    a[c * n + j] /= diag
                    inv[c * n + j] /= diag
                }
                for (r in 0 until n) {
                    if (r == c) continue
                    val m = a[r * n + c]
                    if (m == 0.0) continue
                    for (j in 0 until n) {
                        a[r * n + j] -= m * a[c * n + j]
                        inv[r * n + j] -= m * inv[c * n + j]
                    }
                }
            }
            return inv
        }
    }
}
