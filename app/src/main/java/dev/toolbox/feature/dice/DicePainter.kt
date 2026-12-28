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
import kotlin.math.pow
import kotlin.math.sin

/** 一颗骰子的颜色：正对着光的面、背光的面、数字。 */
@Immutable
internal data class DieSkin(val light: Color, val dark: Color, val ink: Color, val edge: Float) {
    fun towards(o: DieSkin, k: Float): DieSkin = when {
        k <= 0f -> this
        k >= 1f -> o
        else -> DieSkin(lerp(light, o.light, k), lerp(dark, o.dark, k), lerp(ink, o.ink, k), edge + (o.edge - edge) * k)
    }
}

/**
 * 骰子用到的几种颜色，都从分类色里调出来。
 *
 * @property plain 平时：象牙白，背光面偏紫。
 * @property held 留住的，也用在骰子栏里盘中有的那几种。
 * @property muted 骰子栏里盘中没有的。
 * @property spent 盘放满了、加不进去的。
 * @property container 盘的底色；不算进结果的骰子往这个颜色淡下去。
 */
@Immutable
internal data class DicePalette(
    val plain: DieSkin,
    val held: DieSkin,
    val muted: DieSkin,
    val spent: DieSkin,
    val container: Color,
    val shadow: Color,
) {
    fun skin(held: Float, faded: Float): DieSkin {
        val base = plain.towards(this.held, held)
        if (faded <= 0f) return base
        val k = faded * FADE
        return DieSkin(lerp(base.light, container, k), lerp(base.dark, container, k), lerp(base.ink, container, k), base.edge)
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
        val shade = category.container.multiply(category.container).multiply(category.container)
        val dusk = shade.multiply(category.container)
        DicePalette(
            plain = DieSkin(Color.White, shade, ink, edge = 0.3f),
            held = DieSkin(lerp(dusk, deep, 0.3f), lerp(deep, Color.Black, 0.25f), Color.White, edge = 0.14f),
            muted = DieSkin(lerp(shade, Color.White, 0.08f), lerp(dusk, deep, 0.45f), Color.White, edge = 0.14f),
            spent = DieSkin(lerp(category.container, Color.White, 0.3f), category.container, Color.White, edge = 0.14f),
            container = category.container,
            shadow = deep,
        )
    }
}

private fun Color.multiply(o: Color) = Color(red * o.red, green * o.green, blue * o.blue)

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
    private val hull = ConvexHull()

    /**
     * 画一颗。
     *
     * @param at 落点，骰子中心正下方的桌面。
     * @param lift 离桌面多高，以 [radius] 为单位。
     * @param tilt 从正上方往前倾多少看（弧度）。
     * @param mark 每个面上写什么；六面骰 [pips] 时画点。
     * @param onlyTop 只在朝上那一面的正中写一个数（骰子栏里的小图）。
     */
    fun DrawScope.die(
        shape: SolidShape,
        pose: Quat,
        at: Offset,
        radius: Float,
        skin: DieSkin,
        lift: Float = 0f,
        tilt: Float = TILT,
        alpha: Float = 1f,
        shadow: Color? = null,
        pips: Boolean = false,
        onlyTop: Boolean = false,
        mark: (Int) -> String,
    ) {
        if (alpha <= 0f || radius <= 0f) return
        val solid = Solid.of(shape)
        val ct = cos(tilt)
        val st = sin(tilt)
        val n = solid.vertices.size
        if (world.size < n * 3) world = FloatArray(n * 3)
        var low = Float.MAX_VALUE
        for (i in 0 until n) {
            val v = pose * solid.vertices[i]
            world[i * 3] = v.x
            world[i * 3 + 1] = v.y
            world[i * 3 + 2] = v.z
            low = minOf(low, v.z)
        }
        val ground = lift - low
        fun sx(x: Float) = at.x + x * radius
        fun sy(y: Float, z: Float) = at.y - (y * ct + (z + ground) * st) * radius

        if (shadow != null) castShadow(n, ground, at, radius, ct, lift, shadow, alpha)

        edges.rewind()
        for (face in solid.faces) {
            if (!faces(face, pose, ct, st)) continue
            val normal = pose * face.normal
            val lit = ((normal dot LIGHT) * 0.5f + 0.5f).coerceIn(0f, 1f).pow(2.2f)
            // 四面骰只有斜着的三个面，不提亮的话正对着人的那面总是最暗的
            val color = lerp(skin.dark, skin.light, if (shape == SolidShape.D4 && !onlyTop) D4_GLOW + (1 - D4_GLOW) * lit else lit)
            path.rewind()
            face.corners.forEachIndexed { i, c ->
                val x = sx(world[c * 3])
                val y = sy(world[c * 3 + 1], world[c * 3 + 2])
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            edges.addPath(path)
            fill.color = color.copy(alpha = alpha).toArgb()
            fill.strokeWidth = radius * 0.07f
            drawContext.canvas.nativeCanvas.drawPath(path.asAndroidPath(), fill)
        }
        // 棱上压一道细亮边
        drawPath(edges, Color.White, alpha * skin.edge, Stroke(radius * 0.018f, join = StrokeJoin.Round))

        for (face in solid.faces) {
            if (!faces(face, pose, ct, st)) continue
            if (onlyTop) {
                if ((pose * face.normal).z < 0.95f) continue
                val middle = face.marks.fold(Vec3(0f, 0f, 0f)) { sum, m -> sum + m.at } * (1f / face.marks.size)
                onFace(FaceMark(0, middle, face.marks[0].right, face.marks[0].up), pose, ct, st, ::sx, ::sy) {
                    label(mark(0), radius * shape.dockFontSize, skin.ink, alpha)
                }
                continue
            }
            for (m in face.marks) onFace(m, pose, ct, st, ::sx, ::sy) {
                when {
                    pips -> pips(m.number, radius, skin.ink, alpha)
                    // 四面骰读顶上那个尖旁边的数，越靠下的越淡，一眼就知道看哪个
                    shape == SolidShape.D4 -> {
                        val near = (((pose * m.at).z - low - D4_LOW_MARK) / (D4_HIGH_MARK - D4_LOW_MARK)).coerceIn(0f, 1f)
                        label(mark(m.number), radius * shape.fontSize, skin.ink, alpha * (0.22f + 0.78f * near))
                    }
                    else -> label(mark(m.number), radius * shape.fontSize, skin.ink, alpha)
                }
            }
        }
    }

    /** 这一面对着人；背着人的不画。 */
    private fun faces(face: SolidFace, pose: Quat, ct: Float, st: Float): Boolean {
        val normal = pose * face.normal
        return normal.z * ct - normal.y * st > 0.02f
    }

    /** 把画布贴到面上 [m] 那个数的位置，原点是数的中心，y 向下。 */
    private inline fun DrawScope.onFace(
        m: FaceMark,
        pose: Quat,
        ct: Float,
        st: Float,
        sx: (Float) -> Float,
        sy: (Float, Float) -> Float,
        crossinline draw: DrawScope.() -> Unit,
    ) {
        val o = pose * m.at
        val r = pose * m.right
        val u = pose * m.up
        matrix.reset()
        matrix.values[0] = r.x
        matrix.values[1] = -(r.y * ct + r.z * st)
        matrix.values[4] = -u.x
        matrix.values[5] = u.y * ct + u.z * st
        matrix.values[12] = sx(o.x)
        matrix.values[13] = sy(o.y, o.z)
        withTransform({ transform(matrix) }) { draw() }
    }

    /** 影子：每个顶点顺着光投到桌面上，取外圈。离桌面越高越淡、偏得越远。 */
    private fun DrawScope.castShadow(n: Int, ground: Float, at: Offset, radius: Float, ct: Float, lift: Float, color: Color, alpha: Float) {
        val slant = 0.16f + lift * 0.3f
        hull.start()
        for (i in 0 until n) {
            val z = world[i * 3 + 2] + ground
            hull.add(at.x + (world[i * 3] + z * slant) * radius, at.y - (world[i * 3 + 1] - z * 0.1f) * ct * radius)
        }
        hull.trace(path)
        val a = 0.2f * alpha / (1f + lift * 0.9f)
        drawPath(path, color, a)
        drawPath(path, color, a * 0.45f, Stroke(radius * (0.1f + lift * 0.12f), join = StrokeJoin.Round))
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

        /** 四面骰整体提亮多少。 */
        const val D4_GLOW = 0.38f

        /** 四面骰上的数离桌面这么低时最淡、这么高时最清楚（以半径为单位）；立稳时下面的 0.32、顶上的 1.10。 */
        const val D4_LOW_MARK = 0.45f
        const val D4_HIGH_MARK = 1f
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
    }

/** 骰子栏里四面骰的数写在一整面的正中，可以大一点。 */
private val SolidShape.dockFontSize: Float get() = if (this == SolidShape.D4) 0.78f else fontSize

/** 一堆点的外圈（单调链）。 */
internal class ConvexHull {
    private val points = ArrayList<Offset>()
    private val ring = ArrayList<Offset>()

    fun start() = points.clear()

    fun add(x: Float, y: Float) {
        points += Offset(x, y)
    }

    fun trace(path: Path) {
        path.rewind()
        val out = solve()
        for (i in out.indices) if (i == 0) path.moveTo(out[i].x, out[i].y) else path.lineTo(out[i].x, out[i].y)
        path.close()
    }

    fun solve(): List<Offset> {
        points.sortWith(ORDER)
        ring.clear()
        for (p in points) push(p, 0)
        ring.removeAt(ring.lastIndex)
        val floor = ring.size
        for (i in points.indices.reversed()) push(points[i], floor)
        ring.removeAt(ring.lastIndex)
        return ring
    }

    private fun push(p: Offset, floor: Int) {
        while (ring.size - floor >= 2) {
            val a = ring[ring.size - 2]
            val b = ring[ring.size - 1]
            if ((b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x) > 0f) break
            ring.removeAt(ring.lastIndex)
        }
        ring += p
    }

    private companion object {
        val ORDER = compareBy<Offset>({ it.x }, { it.y })
    }
}
