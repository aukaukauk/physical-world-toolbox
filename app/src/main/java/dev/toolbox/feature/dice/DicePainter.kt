package dev.toolbox.feature.dice

import android.graphics.Paint
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.cos
import kotlin.math.sin

/** 一颗骰子的颜色：朝上的面、背光的面、数字、描边。 */
@Immutable
internal data class DieSkin(val light: Color, val dark: Color, val ink: Color, val line: Color) {
    fun towards(o: DieSkin, k: Float): DieSkin = when {
        k <= 0f -> this
        k >= 1f -> o
        else -> DieSkin(lerp(light, o.light, k), lerp(dark, o.dark, k), lerp(ink, o.ink, k), lerp(line, o.line, k))
    }
}

/**
 * 骰子用到的几种颜色，都从分类色里调出来。
 *
 * @property plain 平时：朝上白，背光面紫。
 * @property held 留住的；骰子栏里盘中有的那几种用它朝上那面的颜色。
 * @property container 盘的底色；不算进结果的骰子往这个颜色淡下去。也是骰子栏里盘中没有的那几种的底色。
 * @property deep 影子，也是骰子栏里浅底上的字。
 */
@Immutable
internal data class DicePalette(val plain: DieSkin, val held: DieSkin, val container: Color, val deep: Color) {
    fun skin(held: Float, faded: Float): DieSkin {
        val base = plain.towards(this.held, held)
        return base.towards(DieSkin(container, container, container, container), faded * FADE)
    }

    private companion object {
        const val FADE = 0.62f
    }
}

@Composable
internal fun rememberDicePalette(): DicePalette {
    val category = Category.OTHER.color
    val ink = ToolboxTheme.colors.ink
    return remember(category, ink) {
        val deep = category.onContainerSecondary
        // 往深处调用正片叠底：和次要文字色直接混会发灰，叠底还是原来的紫
        val mid = category.container.multiply(category.container)
        val shade = mid.multiply(category.container)
        val dusk = shade.multiply(category.container)
        DicePalette(
            plain = DieSkin(Color.White, lerp(shade, mid, 0.8f), ink, line = deep),
            held = DieSkin(lerp(dusk, deep, 0.3f), lerp(deep, Color.Black, 0.25f), Color.White, line = deep),
            container = category.container,
            deep = deep,
        )
    }
}

private fun Color.multiply(o: Color) = Color(red * o.red, green * o.green, blue * o.blue)

/** 0 到 1 之间平滑过渡，两头不拐弯。 */
private fun smooth(x: Float): Float {
    val t = x.coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

/**
 * 画骰子。每一帧要画很多次，路径、顶点数组和数字的位图都重复用。
 *
 * 数字先写成一张小位图，再贴到面上：直接画字的话，骰子每转一点系统都要重新生成一遍字形，滚起来会掉帧。
 */
internal class DicePainter(private val measurer: TextMeasurer, private val style: TextStyle) {
    private val path = Path()

    /** 看得见的棱都放在一条路径里，一次画完。 */
    private val edges = Path()

    /** 填色的同时描一圈，角就圆了；分两次画的话路径要多一倍。 */
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val matrix = Matrix()
    private val glyphs = HashMap<String, ImageBitmap>()

    /** 顶点在桌面坐标里的位置，每个三个数。 */
    private var world = FloatArray(0)

    /** 各面旋转后的法向量（每面 3 个数）与朝向人眼的分量，每帧每面只转一次，零 Vec3 分配。 */
    private var normals = FloatArray(0)
    private var eyeDot = FloatArray(0)
    private val hull = ConvexHull()

    /** 百面骰每个面朝上几成、亮几成、是不是对着人。 */
    private var up = FloatArray(0)
    private var glow = FloatArray(0)
    private var front = BooleanArray(0)

    /** 百面骰的三角形：角的位置（每个两个数）和颜色。 */
    private var corners = FloatArray(1024)
    private var colors = IntArray(1024)
    private val triangles = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }

    /**
     * 画一颗。
     *
     * @param at 落点，骰子中心正下方的桌面。
     * @param lift 离桌面多高，以 [radius] 为单位。
     * @param mark 每个面上写什么；六面骰 [pips] 时画点。只有朝上的面写，侧面留空，一眼就知道看哪个。
     */
    fun DrawScope.die(
        shape: SolidShape,
        pose: Quat,
        at: Offset,
        radius: Float,
        skin: DieSkin,
        lift: Float = 0f,
        alpha: Float = 1f,
        shadow: Color? = null,
        pips: Boolean = false,
        mark: (Int) -> String,
    ) {
        if (alpha <= 0f || radius <= 0f) return
        val solid = Solid.of(shape)
        val ct = cos(TILT)
        val st = sin(TILT)
        // 四元数转 3×3 旋转矩阵：每颗骰子算一次，旋转全部顶点与法线零对象分配
        val qw = pose.w; val qx = pose.x; val qy = pose.y; val qz = pose.z
        val xx = qx * qx; val yy = qy * qy; val zz = qz * qz
        val xy = qx * qy; val xz = qx * qz; val yz = qy * qz
        val wx = qw * qx; val wy = qw * qy; val wz = qw * qz
        val m00 = 1f - 2f * (yy + zz); val m01 = 2f * (xy - wz); val m02 = 2f * (xz + wy)
        val m10 = 2f * (xy + wz); val m11 = 1f - 2f * (xx + zz); val m12 = 2f * (yz - wx)
        val m20 = 2f * (xz - wy); val m21 = 2f * (yz + wx); val m22 = 1f - 2f * (xx + yy)

        val n = solid.vertices.size
        if (world.size < n * 3) world = FloatArray(n * 3)
        var low = Float.MAX_VALUE
        for (i in 0 until n) {
            val v = solid.vertices[i]
            val vx = v.x; val vy = v.y; val vz = v.z
            val rx = m00 * vx + m01 * vy + m02 * vz
            val ry = m10 * vx + m11 * vy + m12 * vz
            val rz = m20 * vx + m21 * vy + m22 * vz
            world[i * 3] = rx
            world[i * 3 + 1] = ry
            world[i * 3 + 2] = rz
            if (rz < low) low = rz
        }
        val faceCount = solid.faces.size
        if (normals.size < faceCount * 3) {
            normals = FloatArray(faceCount * 3)
            eyeDot = FloatArray(faceCount)
            front = BooleanArray(faceCount)
        }
        for (i in 0 until faceCount) {
            val fn = solid.faces[i].normal
            val nx = m00 * fn.x + m01 * fn.y + m02 * fn.z
            val ny = m10 * fn.x + m11 * fn.y + m12 * fn.z
            val nz = m20 * fn.x + m21 * fn.y + m22 * fn.z
            normals[i * 3] = nx
            normals[i * 3 + 1] = ny
            normals[i * 3 + 2] = nz
            val eye = nz * ct - ny * st
            eyeDot[i] = eye
            front[i] = eye > 0.02f
        }
        val ground = lift - low
        fun sx(x: Float) = at.x + x * radius
        fun sy(y: Float, z: Float) = at.y - (y * ct + (z + ground) * st) * radius

        if (shadow != null) castShadow(n, ground, at, radius, ct, st, lift, shadow, alpha)

        if (shape == SolidShape.D100) ball(solid, radius, skin, alpha, ::sx, ::sy) else planes(solid, radius, skin, alpha, ::sx, ::sy)

        for (i in 0 until faceCount) {
            if (!front[i]) continue
            val nz = normals[i * 3 + 2]
            // 四面骰没有朝上的面，数写在尖旁边，正对着人的面就写
            val seen = when (shape) {
                SolidShape.D4 -> smooth((eyeDot[i] - 0.2f) / 0.2f)
                SolidShape.D100 -> smooth((nz - BALL_MARK) / BALL_MARK_BAND)
                else -> smooth((nz - 0.8f) / 0.16f)
            }
            if (seen <= 0f) continue
            for (m in solid.faces[i].marks) onFace(m, m00, m01, m02, m10, m11, m12, m20, m21, m22, ct, st, ::sx, ::sy) {
                when {
                    pips -> pips(m.number, radius, skin.ink, alpha * seen)
                    // 四面骰一面有三个数，只画顶上那个尖旁边的，就是掷出的点数；滚的时候谁转上来谁显出来
                    shape == SolidShape.D4 -> {
                        val oz = m20 * m.at.x + m21 * m.at.y + m22 * m.at.z
                        val near = ((oz - low - D4_LOW_MARK) / (D4_HIGH_MARK - D4_LOW_MARK)).coerceIn(0f, 1f)
                        label(mark(m.number), radius * shape.fontSize, skin.ink, alpha * seen * smooth(near))
                    }
                    else -> {
                        val text = mark(m.number)
                        label(text, radius * shape.fontSize * (if (text.length > 2) THREE_DIGITS else 1f), skin.ink, alpha * seen)
                    }
                }
            }
        }
    }

    /** 面不多的骰子：一面一面填色，再描棱。 */
    private inline fun DrawScope.planes(
        solid: Solid,
        radius: Float,
        skin: DieSkin,
        alpha: Float,
        sx: (Float) -> Float,
        sy: (Float, Float) -> Float,
    ) {
        edges.rewind()
        val faces = solid.faces
        for (fi in faces.indices) {
            if (!front[fi]) continue
            val face = faces[fi]
            val o = fi * 3
            val color = lerp(skin.dark, skin.light, tone(solid.shape, normals[o], normals[o + 1], normals[o + 2], eyeDot[fi]))
            path.rewind()
            val cs = face.corners
            for (i in cs.indices) {
                val c = cs[i]
                val x = sx(world[c * 3])
                val y = sy(world[c * 3 + 1], world[c * 3 + 2])
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            edges.addPath(path)
            fill.color = color.copy(alpha = alpha).toArgb()
            fill.strokeWidth = radius * 0.04f
            drawContext.canvas.nativeCanvas.drawPath(path.asAndroidPath(), fill)
        }
        drawPath(edges, skin.line, alpha, Stroke(radius * 0.05f, join = StrokeJoin.Round))
    }

    /**
     * 百面骰：一面太小，写不下看得清的数。朝上的那面和挨着它的几面连成一片白，中间的棱隐去，数写在这一片上。
     *
     * 一次要画几十个面，不一面一面填，所有的三角形一起交给系统。
     */
    private inline fun DrawScope.ball(
        solid: Solid,
        radius: Float,
        skin: DieSkin,
        alpha: Float,
        sx: (Float) -> Float,
        sy: (Float, Float) -> Float,
    ) {
        val count = solid.faces.size
        if (up.size < count) {
            up = FloatArray(count)
            glow = FloatArray(count)
        }
        for (i in 0 until count) {
            val u = smooth((normals[i * 3 + 2] - BALL_UP) / BALL_UP_BAND)
            up[i] = u
            glow[i] = u
        }
        for (e in solid.edges) {
            glow[e.left] = maxOf(glow[e.left], up[e.right])
            glow[e.right] = maxOf(glow[e.right], up[e.left])
        }

        var used = 0
        for (i in 0 until count) {
            if (!front[i]) continue
            val face = solid.faces[i]
            val o = i * 3
            val color = lerp(skin.dark, skin.light, maxOf(BALL_SIDE * shade(normals[o], normals[o + 1], normals[o + 2]), glow[i])).copy(alpha = alpha).toArgb()
            for (k in 1 until face.corners.size - 1) {
                if (corners.size < used * 2 + 6) {
                    corners = corners.copyOf(corners.size * 2)
                    colors = colors.copyOf(corners.size)
                }
                for (at in 0..2) {
                    val v = face.corners[if (at == 0) 0 else k + at - 1]
                    corners[used * 2] = sx(world[v * 3])
                    corners[used * 2 + 1] = sy(world[v * 3 + 1], world[v * 3 + 2])
                    colors[used] = color
                    used++
                }
            }
        }
        drawContext.canvas.nativeCanvas.drawVertices(
            android.graphics.Canvas.VertexMode.TRIANGLES, used * 2, corners, 0, null, 0, colors, 0, null, 0, 0, triangles,
        )

        edges.rewind()
        val width = radius * BALL_LINE
        for (e in solid.edges) {
            if (!front[e.left] && !front[e.right]) continue
            val a = Offset(sx(world[e.from * 3]), sy(world[e.from * 3 + 1], world[e.from * 3 + 2]))
            val b = Offset(sx(world[e.to * 3]), sy(world[e.to * 3 + 1], world[e.to * 3 + 2]))
            val hidden = minOf(glow[e.left], glow[e.right])
            if (hidden <= 0f) {
                edges.moveTo(a.x, a.y)
                edges.lineTo(b.x, b.y)
            } else if (hidden < 1f) {
                drawLine(skin.line, a, b, width, StrokeCap.Round, alpha = alpha * (1 - hidden))
            }
        }
        drawPath(edges, skin.line, alpha, Stroke(width, cap = StrokeCap.Round))
    }

    /**
     * 一个面多亮，0 到 1。
     *
     * 朝上的面（四面骰是正对着人的面）最亮，其余按受光分三档；档与档之间平滑过渡，滚起来不会一跳一跳地变色。
     */
    private fun tone(shape: SolidShape, nx: Float, ny: Float, nz: Float, eye: Float): Float {
        val side = shade(nx, ny, nz)
        val top = if (shape == SolidShape.D4) smooth((eye - 0.4f) / 0.2f) else smooth((nz - 0.78f) / 0.18f)
        return side + (1 - side) * top
    }

    /** 侧面受光多少，分三档。 */
    private fun shade(nx: Float, ny: Float, nz: Float): Float {
        val lit = (nx * LIGHT.x + ny * LIGHT.y + nz * LIGHT.z) * 0.5f + 0.5f
        return 0.36f * smooth((lit - 0.53f) / 0.1f) + 0.42f * smooth((lit - 0.76f) / 0.07f)
    }

    /** 把画布贴到面上 [m] 那个数的位置，原点是数的中心，y 向下。 */
    private inline fun DrawScope.onFace(
        m: FaceMark,
        m00: Float, m01: Float, m02: Float,
        m10: Float, m11: Float, m12: Float,
        m20: Float, m21: Float, m22: Float,
        ct: Float,
        st: Float,
        sx: (Float) -> Float,
        sy: (Float, Float) -> Float,
        crossinline draw: DrawScope.() -> Unit,
    ) {
        val ox = m00 * m.at.x + m01 * m.at.y + m02 * m.at.z
        val oy = m10 * m.at.x + m11 * m.at.y + m12 * m.at.z
        val oz = m20 * m.at.x + m21 * m.at.y + m22 * m.at.z
        val rx = m00 * m.right.x + m01 * m.right.y + m02 * m.right.z
        val ry = m10 * m.right.x + m11 * m.right.y + m12 * m.right.z
        val rz = m20 * m.right.x + m21 * m.right.y + m22 * m.right.z
        val ux = m00 * m.up.x + m01 * m.up.y + m02 * m.up.z
        val uy = m10 * m.up.x + m11 * m.up.y + m12 * m.up.z
        val uz = m20 * m.up.x + m21 * m.up.y + m22 * m.up.z
        matrix.reset()
        matrix.values[0] = rx
        matrix.values[1] = -(ry * ct + rz * st)
        matrix.values[4] = -ux
        matrix.values[5] = uy * ct + uz * st
        matrix.values[12] = sx(ox)
        matrix.values[13] = sy(oy, oz)
        withTransform({ transform(matrix) }) { draw() }
    }

    /** 影子：骰子的外形整个往右下挪一点，每颗一样长、一个方向。离桌面越高越淡、挪得越远。 */
    private fun DrawScope.castShadow(n: Int, ground: Float, at: Offset, radius: Float, ct: Float, st: Float, lift: Float, color: Color, alpha: Float) {
        val aside = 0.15f + lift * 0.3f
        hull.start()
        for (i in 0 until n) {
            val z = world[i * 3 + 2] + ground - lift
            hull.add(at.x + (world[i * 3] + aside) * radius, at.y - (world[i * 3 + 1] * ct + z * st - 0.13f) * radius)
        }
        hull.trace(path)
        drawPath(path, color, 0.17f * alpha / (1f + lift * 0.9f))
    }

    private fun DrawScope.pips(number: Int, radius: Float, ink: Color, alpha: Float) {
        val g = radius * 0.33f
        fun dot(x: Float, y: Float) = drawCircle(ink, radius * 0.115f, Offset(x, y), alpha)
        if (number % 2 == 1) dot(0f, 0f)
        if (number >= 2) {
            dot(-g, g)
            dot(g, -g)
        }
        if (number >= 4) {
            dot(g, g)
            dot(-g, -g)
        }
        if (number == 6) {
            dot(-g, 0f)
            dot(g, 0f)
        }
    }

    private fun DrawScope.label(text: String, fontPx: Float, ink: Color, alpha: Float) {
        val glyph = glyphs.getOrPut(text) { glyph(text) }
        val k = fontPx / GLYPH_FONT.toPx()
        withTransform({ scale(k, k, Offset.Zero) }) {
            drawImage(
                glyph,
                topLeft = Offset(-glyph.width / 2f, -glyph.height / 2f),
                alpha = alpha,
                colorFilter = ColorFilter.tint(ink),
            )
        }
    }

    private fun DrawScope.glyph(text: String): ImageBitmap {
        val layout = measurer.measure(text, style.copy(color = Color.White, fontSize = GLYPH_FONT))
        val bitmap = ImageBitmap(layout.size.width + 2, layout.size.height + 2)
        CanvasDrawScope().draw(this, layoutDirection, Canvas(bitmap), Size(bitmap.width.toFloat(), bitmap.height.toFloat())) {
            drawText(layout, topLeft = Offset(1f, 1f))
        }
        return bitmap
    }

    private companion object {
        val LIGHT = Vec3(-0.38f, 0.3f, 0.87f).unit()

        /** 四面骰上的数离桌面这么低时不画、这么高时最清楚（以半径为单位）；立稳时下面的 0.32、顶上的 1.10。 */
        const val D4_LOW_MARK = 0.6f
        const val D4_HIGH_MARK = 1f

        /** 百面骰的一面朝上到多正才亮起来。相邻的面隔 19.5° 以上，停稳时只有一面够得着。 */
        const val BALL_UP = 0.95f
        const val BALL_UP_BAND = 0.035f

        /** 朝上到多正才写数：歪了不到相邻两面夹角的一半，滚的时候两个数就不会叠在一起。 */
        const val BALL_MARK = 0.986f
        const val BALL_MARK_BAND = 0.008f

        /** 百面骰侧面最亮的一档压暗一点，朝上的那一片才跳得出来。 */
        const val BALL_SIDE = 0.85f
        const val BALL_LINE = 0.028f

        /** 「100」三个字，缩一点才放得下。 */
        const val THREE_DIGITS = 0.8f
    }
}

@Composable
internal fun rememberDicePainter(): DicePainter {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val style = ToolboxTheme.typography.readingStepper
    return remember(measurer, style) { DicePainter(measurer, style) }
}

/** 从正上方往前倾这么多看骰子。 */
private val TILT = Math.toRadians(27.0).toFloat()

/** 数字位图的字号；贴到面上时再缩放。 */
private val GLYPH_FONT = 40.sp

/** 数字的字号是半径的几倍：面越多字越小。 */
private val SolidShape.fontSize: Float
    get() = when (this) {
        SolidShape.D4 -> 0.66f
        SolidShape.D6 -> 1f
        SolidShape.D8 -> 0.68f
        SolidShape.D10 -> 0.55f
        SolidShape.D12 -> 0.62f
        SolidShape.D20 -> 0.46f
        SolidShape.D100 -> 0.5f
    }

/**
 * 一堆点的外圈（单调链）。滚动时每颗每帧算一次影子，百面骰一次将近两百个点，所以点和外圈都放在数组里，就地排，不建对象。
 */
internal class ConvexHull {
    /** 一个点一个数，见 [pack]。 */
    private var points = LongArray(64)
    private var count = 0

    /** 外圈上的点，每个两个数。 */
    private var ring = FloatArray(64)
    private var size = 0

    fun start() {
        count = 0
    }

    fun add(x: Float, y: Float) {
        if (count == points.size) points = points.copyOf(count * 2)
        points[count++] = pack(x, y)
    }

    fun trace(path: Path) {
        path.rewind()
        for (i in 0 until solve()) if (i == 0) path.moveTo(x(i), y(i)) else path.lineTo(x(i), y(i))
        path.close()
    }

    /** 算出外圈，返回有几个点；第几个在哪儿，问 [x] 和 [y]。 */
    fun solve(): Int {
        points.sort(0, count)
        size = 0
        for (i in 0 until count) push(points[i], 0)
        size--
        val floor = size
        for (i in count - 1 downTo 0) push(points[i], floor)
        size--
        return size
    }

    fun x(i: Int): Float = ring[i * 2]

    fun y(i: Int): Float = ring[i * 2 + 1]

    private fun push(point: Long, floor: Int) {
        val px = Float.fromBits(ordered((point shr 32).toInt()))
        val py = Float.fromBits(ordered(point.toInt() xor Int.MIN_VALUE))
        while (size - floor >= 2) {
            val ax = x(size - 2)
            val ay = y(size - 2)
            if ((x(size - 1) - ax) * (py - ay) - (y(size - 1) - ay) * (px - ax) > 0f) break
            size--
        }
        if (ring.size < size * 2 + 2) ring = ring.copyOf(ring.size * 2)
        ring[size * 2] = px
        ring[size * 2 + 1] = py
        size++
    }

    private companion object {
        /** x 在高位、y 在低位拼成一个数：从小到大排，就是先按 x、x 一样再按 y。 */
        fun pack(x: Float, y: Float): Long =
            (ordered(x.toRawBits()).toLong() shl 32) or ((ordered(y.toRawBits()) xor Int.MIN_VALUE).toLong() and 0xFFFF_FFFFL)

        /** 浮点数的二进制当成整数比，正数的先后是对的，负数的正好反着，翻过来就都对了；再翻一次变回原样。 */
        fun ordered(bits: Int): Int = bits xor ((bits shr 31) and Int.MAX_VALUE)
    }
}
