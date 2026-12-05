package dev.toolbox.ui.theme

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.boundingRect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/*
 * 平滑（连续曲率）圆角。
 *
 * 普通圆角是直边直接接四分之一圆弧：切点处曲率从 0 一下跳到 1/r，看起来那里有一道「折」。
 * 这里照 Figma「圆角平滑」（iOS 连续圆角）的做法：直边先经过一段三次贝塞尔，曲率从 0 连续地长上去
 * （一段三次贝塞尔做不到单调，中途会略高于圆弧，最多约 1.3 / r），再接一段短一些的圆弧，然后对称地过渡回另一条直边。
 * 整个角占的长度是 (1 + 平滑度) × 半径。
 *
 * 几何按 Figma 公开的推导（Desperately seeking squircles）。和那篇文章的参数只有一处不同：
 * 文章里贝塞尔起点到第一个控制点的距离 a 取成第一、二个控制点间距 b 的两倍，这样接圆弧处的曲率约是 1.47 / r，
 * 和圆弧的 1 / r 对不上，那里仍有一道小的曲率突变；这里按「接圆弧处曲率正好是 1 / r」解出 b（a 跟着变），两头都连续。
 * 两种算法的起止点、切线方向和圆弧完全一样，外形最多差半径的 0.4%（44 dp 的角在 3 倍屏上不到半个像素）。
 */

/**
 * 平滑圆角的默认平滑度：0.6，Figma「圆角平滑」里标着 iOS 的那一档。
 *
 * 0 就是普通圆角；越大，直边到圆弧的过渡段越长、圆弧越短；1 时圆弧缩成一个点。
 * 角放不下 (1 + 平滑度) × 半径 时（短边不够长）会自动降低这个角的平滑度，半径不变。
 */
const val DefaultCornerSmoothing = 0.6f

/**
 * 四个角都是平滑圆角的形状，用法和 `RoundedCornerShape` 一样（继承同一个 [CornerBasedShape]，
 * Material 的 `Shapes`、读 `topStart` 的地方都能直接用）。
 *
 * 没有平滑余地时（胶囊、圆、全部直角、平滑度为 0）返回和 `RoundedCornerShape` 完全一样的轮廓，不建路径。
 * 尺寸取整到整像素后半径比短边的一半少了不到半个像素的，也按胶囊算。
 *
 * @param smoothing 平滑度，0..1，默认 [DefaultCornerSmoothing]。
 */
@Immutable
class SmoothCornerShape(
    topStart: CornerSize,
    topEnd: CornerSize,
    bottomEnd: CornerSize,
    bottomStart: CornerSize,
    val smoothing: Float = DefaultCornerSmoothing,
) : CornerBasedShape(topStart, topEnd, bottomEnd, bottomStart) {

    init {
        require(smoothing in 0f..1f) { "smoothing 要在 0..1 之间，现在是 $smoothing" }
    }

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize,
    ): SmoothCornerShape = SmoothCornerShape(topStart, topEnd, bottomEnd, bottomStart, smoothing)

    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection,
    ): Outline = smoothCornerOutline(cornerLayout(size, topStart, topEnd, bottomEnd, bottomStart, layoutDirection), smoothing)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SmoothCornerShape) return false
        return topStart == other.topStart &&
            topEnd == other.topEnd &&
            bottomEnd == other.bottomEnd &&
            bottomStart == other.bottomStart &&
            smoothing == other.smoothing
    }

    override fun hashCode(): Int {
        var result = topStart.hashCode()
        result = 31 * result + topEnd.hashCode()
        result = 31 * result + bottomEnd.hashCode()
        result = 31 * result + bottomStart.hashCode()
        result = 31 * result + smoothing.hashCode()
        return result
    }

    override fun toString(): String =
        "SmoothCornerShape(topStart = $topStart, topEnd = $topEnd, bottomEnd = $bottomEnd, " +
            "bottomStart = $bottomStart, smoothing = $smoothing)"
}

/** 四个角一样大的平滑圆角。 */
fun SmoothCornerShape(corner: CornerSize, smoothing: Float = DefaultCornerSmoothing): SmoothCornerShape =
    SmoothCornerShape(corner, corner, corner, corner, smoothing)

/** 四个角都是 [size] 的平滑圆角。 */
fun SmoothCornerShape(size: Dp, smoothing: Float = DefaultCornerSmoothing): SmoothCornerShape =
    SmoothCornerShape(CornerSize(size), smoothing)

/** 四个角各自指定（dp），没给的角是直角。 */
fun SmoothCornerShape(
    topStart: Dp = 0.dp,
    topEnd: Dp = 0.dp,
    bottomEnd: Dp = 0.dp,
    bottomStart: Dp = 0.dp,
    smoothing: Float = DefaultCornerSmoothing,
): SmoothCornerShape = SmoothCornerShape(
    topStart = CornerSize(topStart),
    topEnd = CornerSize(topEnd),
    bottomEnd = CornerSize(bottomEnd),
    bottomStart = CornerSize(bottomStart),
    smoothing = smoothing,
)

/** 四个角都是短边的 [percent]%（0..100）。50% 就是胶囊，没有平滑余地，和 `CircleShape` 一样。 */
fun SmoothCornerShape(percent: Int, smoothing: Float = DefaultCornerSmoothing): SmoothCornerShape =
    SmoothCornerShape(CornerSize(percent), smoothing)

/** 四个角各自按短边的百分比指定，没给的角是直角。 */
fun SmoothCornerShape(
    topStartPercent: Int = 0,
    topEndPercent: Int = 0,
    bottomEndPercent: Int = 0,
    bottomStartPercent: Int = 0,
    smoothing: Float = DefaultCornerSmoothing,
): SmoothCornerShape = SmoothCornerShape(
    topStart = CornerSize(topStartPercent),
    topEnd = CornerSize(topEndPercent),
    bottomEnd = CornerSize(bottomEndPercent),
    bottomStart = CornerSize(bottomStartPercent),
    smoothing = smoothing,
)

/**
 * 按布局方向把 start / end 落到左右四个角上（和 `RoundedCornerShape` 一样：RTL 时 start 在右边）。
 * 半径已经是 px，由 [CornerBasedShape] 换算并处理过上下两角之和超过短边的情况。
 */
internal fun cornerLayout(
    size: Size,
    topStart: Float,
    topEnd: Float,
    bottomEnd: Float,
    bottomStart: Float,
    layoutDirection: LayoutDirection,
): RoundRect {
    val ltr = layoutDirection == LayoutDirection.Ltr
    return RoundRect(
        rect = size.toRect(),
        topLeft = CornerRadius(if (ltr) topStart else topEnd),
        topRight = CornerRadius(if (ltr) topEnd else topStart),
        bottomRight = CornerRadius(if (ltr) bottomEnd else bottomStart),
        bottomLeft = CornerRadius(if (ltr) bottomStart else bottomEnd),
    )
}

/**
 * [corners] 的四个角（只看 x 半径）画成平滑圆角时需不需要路径：每个角实际的平滑度都是 0
 * （直角、半径够到或只差不到半个像素就够到短边一半的胶囊端、平滑度为 0）时，就是普通圆角矩形，不需要。
 */
internal fun needsSmoothPath(corners: RoundRect, smoothing: Float): Boolean {
    val budget = cornerBudget(corners.width, corners.height)
    return effectiveCornerSmoothing(corners.topLeftCornerRadius.x, smoothing, budget) > 0f ||
        effectiveCornerSmoothing(corners.topRightCornerRadius.x, smoothing, budget) > 0f ||
        effectiveCornerSmoothing(corners.bottomRightCornerRadius.x, smoothing, budget) > 0f ||
        effectiveCornerSmoothing(corners.bottomLeftCornerRadius.x, smoothing, budget) > 0f
}

/**
 * 平滑圆角矩形的轮廓：全是直角时是 [Outline.Rectangle]；没有平滑余地时是 [Outline.Rounded]（和普通圆角一模一样，
 * 半径截到短边一半）；其它情况建一条路径，返回 [Outline.Generic]。
 */
internal fun smoothCornerOutline(corners: RoundRect, smoothing: Float): Outline {
    val tl = corners.topLeftCornerRadius.x
    val tr = corners.topRightCornerRadius.x
    val br = corners.bottomRightCornerRadius.x
    val bl = corners.bottomLeftCornerRadius.x
    val rect = corners.boundingRect
    if (tl + tr + br + bl == 0f) return Outline.Rectangle(rect)
    if (!needsSmoothPath(corners, smoothing)) {
        val budget = cornerBudget(corners.width, corners.height)
        return Outline.Rounded(
            RoundRect(
                rect = rect,
                topLeft = CornerRadius(min(tl, budget)),
                topRight = CornerRadius(min(tr, budget)),
                bottomRight = CornerRadius(min(br, budget)),
                bottomLeft = CornerRadius(min(bl, budget)),
            ),
        )
    }
    val path = Path()
    path.addSmoothRoundRect(corners.left, corners.top, corners.right, corners.bottom, tl, tr, br, bl, smoothing)
    return Outline.Generic(path)
}

// ── 几何 ──

/**
 * 平滑圆角路径写到哪里。几何只管算点：正式画的时候写进 Compose 的 [Path]，测试里记成一串命令再检查。
 * 角度和 Android 的 `Path.arcTo` 一样：单位是度，0° 指向 +x，正值顺时针（屏幕坐标 y 向下）。
 */
internal interface SmoothCornerPathSink {
    fun moveTo(x: Float, y: Float)
    fun lineTo(x: Float, y: Float)
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float)

    /** 圆心 ([cx], [cy])、半径 [radius] 的圆弧，从 [startDegrees] 扫过 [sweepDegrees]，接在当前点后面。 */
    fun arcTo(cx: Float, cy: Float, radius: Float, startDegrees: Float, sweepDegrees: Float)
    fun close()
}

/** 每个角能用的长度：短边的一半。角的半径和整个过渡段都不能超过它，否则相邻两个角会叠在一起。 */
internal fun cornerBudget(width: Float, height: Float): Float = (min(width, height) / 2f).coerceAtLeast(0f)

/**
 * 半径离 budget 不到这么多（px）就算胶囊端。布局尺寸取整到整像素，dp 换算出的半径不取整：高 60 dp、圆角 30 dp 的按钮
 * 在 2.625 倍屏上高 158 px、半径 78.75 px，本该是胶囊，却会留出 0.003 的平滑度，白白建一条路径、丢掉圆角矩形轮廓。
 * 这时过渡段最多比半径长出不到半个像素，看不出来；半径跨过这一点时外形的变化远小于一个像素，变形动画里不会跳。
 */
private const val CapsuleSnapPx = 0.5f

/**
 * 一个角实际用的平滑度。半径先截到 [budget] 以内；过渡段 (1 + 平滑度) × 半径 也要放得下，放不下就把平滑度
 * 降到正好放得下（保住半径，少平滑一点，和 Figma 的默认处理一样）。半径够到 [budget]（或只差不到 [CapsuleSnapPx]）
 * 的胶囊端没有平滑余地，是 0。
 */
internal fun effectiveCornerSmoothing(radius: Float, smoothing: Float, budget: Float): Float {
    if (radius <= 0f || budget <= 0f) return 0f
    val r = min(radius, budget)
    if (budget - r < CapsuleSnapPx) return 0f
    return min(smoothing.coerceIn(0f, 1f), budget / r - 1f).coerceAtLeast(0f)
}

/** 一个角从顶点往两条边各占多长（过渡段的起点到顶点的距离）。 */
private fun cornerExtent(radius: Float, smoothing: Float, budget: Float): Float {
    if (radius <= 0f || budget <= 0f) return 0f
    return (1f + effectiveCornerSmoothing(radius, smoothing, budget)) * min(radius, budget)
}

/**
 * 平滑圆角矩形的路径：从左上角的过渡段终点出发，顺时针绕一圈，最后闭合。四个角半径各自给（px），0 是直角。
 * 形状、画布、页面转场的裁切都用这一个函数，所以同样的参数画出来的外形完全一样。
 */
internal fun smoothRoundRect(
    sink: SmoothCornerPathSink,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    topLeft: Float,
    topRight: Float,
    bottomRight: Float,
    bottomLeft: Float,
    smoothing: Float,
) {
    val budget = cornerBudget(right - left, bottom - top)
    val pTl = cornerExtent(topLeft, smoothing, budget)
    val pTr = cornerExtent(topRight, smoothing, budget)
    val pBr = cornerExtent(bottomRight, smoothing, budget)
    val pBl = cornerExtent(bottomLeft, smoothing, budget)
    sink.moveTo(left + pTl, top)
    sink.lineTo(right - pTr, top)
    sink.corner(right, top, 1f, 0f, 0f, 1f, -90f, topRight, smoothing, budget)
    sink.lineTo(right, bottom - pBr)
    sink.corner(right, bottom, 0f, 1f, -1f, 0f, 0f, bottomRight, smoothing, budget)
    sink.lineTo(left + pBl, bottom)
    sink.corner(left, bottom, -1f, 0f, 0f, -1f, 90f, bottomLeft, smoothing, budget)
    sink.lineTo(left, top + pTl)
    sink.corner(left, top, 0f, -1f, 1f, 0f, 180f, topLeft, smoothing, budget)
    sink.close()
}

/**
 * 画一个角：当前点在来路那条边上、离顶点 ([vx], [vy]) 一个过渡段长的地方，画完停在去路那条边上同样远的地方。
 * ([inX], [inY]) 是来路的方向，([outX], [outY]) 是去路的方向（都是单位向量）；[edgeDegrees] 是圆心指向来路切点的方向角。
 *
 * 以右上角为例（来路向右，去路向下），过渡段长 p = (1 + ξ) r，β = 45° × ξ：
 * - 贝塞尔从 (W − p, 0) 出发，前三个控制点都在上边上，所以起点处曲率是 0；末端切线转过 β，正好落在圆弧上、和圆弧相切，
 *   第一、二个控制点的间距 b 取成让末端曲率正好等于 1 / r（见文件开头）；
 * - 圆弧圆心 (W − r, r)，从 −90° + β 扫过 90° − 2β；
 * - 再对称地一段贝塞尔到 (W, p)。
 * ξ 为 0 时两段贝塞尔缩成一个点，只剩四分之一圆弧，就是普通圆角。
 */
private fun SmoothCornerPathSink.corner(
    vx: Float,
    vy: Float,
    inX: Float,
    inY: Float,
    outX: Float,
    outY: Float,
    edgeDegrees: Float,
    radius: Float,
    smoothing: Float,
    budget: Float,
) {
    // 直角：前面那段直线已经走到顶点
    if (radius <= 0f || budget <= 0f) return
    val r = min(radius, budget)
    val xi = effectiveCornerSmoothing(r, smoothing, budget)
    val cx = vx + r * (outX - inX)
    val cy = vy + r * (outY - inY)
    if (xi <= 0f) {
        arcTo(cx, cy, r, edgeDegrees, 90f)
        return
    }
    val betaDegrees = 45f * xi
    val beta = Math.toRadians(betaDegrees.toDouble()).toFloat()
    val sinB = sin(beta)
    val cosB = cos(beta)
    val p = (1f + xi) * r
    // 圆弧两端在两条边方向上的跨度（Figma 推导里的 arcSectionLength）
    val arcSpan = r * (cosB - sinB)
    // 贝塞尔末段（第三个控制点 → 圆弧起点）在两条边方向上的分量
    val c = r * tan(beta / 2f) * cosB
    val d = r * tan(beta / 2f) * sinB
    // 末端曲率 (2/3)·b·sinβ / |P3 − P2|² = 1 / r，|P3 − P2| = r·tan(β/2)，化简得下式
    val b = 1.5f * r * sinB / ((1f + cosB) * (1f + cosB))
    val a = p - arcSpan - c - d - b
    // 来路这一侧：控制点到顶点的距离依次是 p − a、p − a − b（= arcSpan + c + d），末端在圆弧起点
    val near = p - a - b
    cubicTo(
        vx - (p - a) * inX, vy - (p - a) * inY,
        vx - near * inX, vy - near * inY,
        vx - (arcSpan + d) * inX + d * outX, vy - (arcSpan + d) * inY + d * outY,
    )
    arcTo(cx, cy, r, edgeDegrees + betaDegrees, 90f - 2f * betaDegrees)
    // 去路这一侧和来路对称
    cubicTo(
        vx + near * outX, vy + near * outY,
        vx + (p - a) * outX, vy + (p - a) * outY,
        vx + p * outX, vy + p * outY,
    )
}

// ── 写进 Compose 的路径 ──

/** 把几何写进 Compose 的 [Path]。圆弧直接交给底层的 android.graphics.Path，不为每段圆弧建一个 Rect。 */
private class ComposePathSink(private val path: Path) : SmoothCornerPathSink {
    override fun moveTo(x: Float, y: Float) = path.moveTo(x, y)
    override fun lineTo(x: Float, y: Float) = path.lineTo(x, y)
    override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) = path.cubicTo(x1, y1, x2, y2, x3, y3)
    override fun arcTo(cx: Float, cy: Float, radius: Float, startDegrees: Float, sweepDegrees: Float) {
        path.asAndroidPath().arcTo(cx - radius, cy - radius, cx + radius, cy + radius, startDegrees, sweepDegrees, false)
    }
    override fun close() = path.close()
}

/** 往路径里加一个平滑圆角矩形（和 `addRoundRect` 一样不先清空）。四个角的半径是 px，0 是直角。 */
fun Path.addSmoothRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    topLeft: Float,
    topRight: Float,
    bottomRight: Float,
    bottomLeft: Float,
    smoothing: Float = DefaultCornerSmoothing,
) = smoothRoundRect(ComposePathSink(this), left, top, right, bottom, topLeft, topRight, bottomRight, bottomLeft, smoothing)

/** 四个角一样大的版本。 */
fun Path.addSmoothRoundRect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    cornerRadius: Float,
    smoothing: Float = DefaultCornerSmoothing,
) = addSmoothRoundRect(left, top, right, bottom, cornerRadius, cornerRadius, cornerRadius, cornerRadius, smoothing)

/**
 * 画布里反复画的平滑圆角矩形：位置、大小、半径、平滑度都和上次一样时直接用上次的路径，不重新计算、不分配，
 * 实时重画的图表、转场里每帧取裁切路径都用它。一个实例对应画面上的一个图形，用 `remember` 留住；只在绘制线程里用。
 */
class SmoothRoundRectPath {
    private val path = Path()
    private val sink = ComposePathSink(path)
    private val last = FloatArray(9) { Float.NaN }

    /** 按这些参数返回路径；和上次一样就原样返回，不一样才重建。返回的总是同一个 [Path] 对象。 */
    fun update(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        topLeft: Float,
        topRight: Float,
        bottomRight: Float,
        bottomLeft: Float,
        smoothing: Float = DefaultCornerSmoothing,
    ): Path {
        val k = last
        if (k[0] == left && k[1] == top && k[2] == right && k[3] == bottom &&
            k[4] == topLeft && k[5] == topRight && k[6] == bottomRight && k[7] == bottomLeft && k[8] == smoothing
        ) {
            return path
        }
        k[0] = left
        k[1] = top
        k[2] = right
        k[3] = bottom
        k[4] = topLeft
        k[5] = topRight
        k[6] = bottomRight
        k[7] = bottomLeft
        k[8] = smoothing
        path.rewind()
        smoothRoundRect(sink, left, top, right, bottom, topLeft, topRight, bottomRight, bottomLeft, smoothing)
        return path
    }

    /** 四个角一样大的版本。 */
    fun update(left: Float, top: Float, right: Float, bottom: Float, cornerRadius: Float, smoothing: Float = DefaultCornerSmoothing): Path =
        update(left, top, right, bottom, cornerRadius, cornerRadius, cornerRadius, cornerRadius, smoothing)
}

/**
 * `drawRoundRect` 的平滑圆角版。[path] 是这个图形自己的 [SmoothRoundRectPath]（`remember` 住的），
 * 尺寸不变的重画直接复用里面的路径。
 */
fun DrawScope.drawSmoothRoundRect(
    path: SmoothRoundRectPath,
    color: Color,
    topLeft: Offset = Offset.Zero,
    size: Size = Size(this.size.width - topLeft.x, this.size.height - topLeft.y),
    cornerRadius: Float,
    smoothing: Float = DefaultCornerSmoothing,
    alpha: Float = 1f,
    style: DrawStyle = Fill,
) {
    val shape = path.update(topLeft.x, topLeft.y, topLeft.x + size.width, topLeft.y + size.height, cornerRadius, smoothing)
    drawPath(shape, color, alpha = alpha, style = style)
}
