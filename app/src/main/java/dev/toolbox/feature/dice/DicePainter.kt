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
    private val hull = ConvexHull()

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

        if (shadow != null) castShadow(n, ground, at, radius, ct, st, lift, shadow, alpha)

        edges.rewind()
        for (face in solid.faces) {
            if (!faces(face, pose, ct, st)) continue
            val color = lerp(skin.dark, skin.light, tone(shape, pose * face.normal, ct, st))
            path.rewind()
            face.corners.forEachIndexed { i, c ->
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

        for (face in solid.faces) {
            if (!faces(face, pose, ct, st)) continue
            val normal = pose * face.normal
            // 四面骰没有朝上的面，数写在尖旁边，正对着人的面就写
            val seen = if (shape == SolidShape.D4) smooth((towardsEye(normal, ct, st) - 0.2f) / 0.2f) else smooth((normal.z - 0.8f) / 0.16f)
            if (seen <= 0f) continue
            for (m in face.marks) onFace(m, pose, ct, st, ::sx, ::sy) {
                when {
                    pips -> pips(m.number, radius, skin.ink, alpha * seen)
                    // 四面骰一面有三个数，只画顶上那个尖旁边的，就是掷出的点数；滚的时候谁转上来谁显出来
                    shape == SolidShape.D4 -> {
                        val near = (((pose * m.at).z - low - D4_LOW_MARK) / (D4_HIGH_MARK - D4_LOW_MARK)).coerceIn(0f, 1f)
                        label(mark(m.number), radius * shape.fontSize, skin.ink, alpha * seen * smooth(near))
                    }
                    else -> label(mark(m.number), radius * shape.fontSize, skin.ink, alpha * seen)
                }
            }
        }
    }

    /**
     * 一个面多亮，0 到 1。
     *
     * 朝上的面（四面骰是正对着人的面）最亮，其余按受光分三档；档与档之间平滑过渡，滚起来不会一跳一跳地变色。
     */
    private fun tone(shape: SolidShape, normal: Vec3, ct: Float, st: Float): Float {
        val lit = (normal dot LIGHT) * 0.5f + 0.5f
        val side = 0.36f * smooth((lit - 0.53f) / 0.1f) + 0.42f * smooth((lit - 0.76f) / 0.07f)
        val top = if (shape == SolidShape.D4) smooth((towardsEye(normal, ct, st) - 0.4f) / 0.2f) else smooth((normal.z - 0.78f) / 0.18f)
        return side + (1 - side) * top
    }

    private fun towardsEye(normal: Vec3, ct: Float, st: Float) = normal.z * ct - normal.y * st

    /** 这一面对着人；背着人的不画。 */
    private fun faces(face: SolidFace, pose: Quat, ct: Float, st: Float) = towardsEye(pose * face.normal, ct, st) > 0.02f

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
