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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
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
 *
 * 每个角沿两条边的过渡段分开算：沿水平边最多占宽度的一半，沿竖直边最多占高度的一半，两边的平滑度各自截断
 * （推导里每一侧的贝塞尔只用到这一侧自己的平滑度，两侧本来就互不相干）。胶囊（半径 = 短边一半）短边方向没有余地，
 * 那一侧不平滑，两端的圆弧在短边中点相接，圆心、半径都相同，曲率连续；长边方向照常平滑，直边先经过渡段逐渐弯进圆弧，
 * 就是 iOS 那种连续胶囊。正圆两个方向都没有余地，仍是正圆。
 */

/**
 * 平滑圆角的默认平滑度：0.6，Figma「圆角平滑」里标着 iOS 的那一档。
 *
 * 0 就是普通圆角；越大，直边到圆弧的过渡段越长、圆弧越短；1 时圆弧缩成一个点。
 * 某条边的一半放不下 (1 + 平滑度) × 半径 时，只降低这个角在这条边上的平滑度，半径和另一条边上的平滑度不变。
 */
const val DefaultCornerSmoothing = 0.6f

/**
 * 四个角都是平滑圆角的形状，用法和 `RoundedCornerShape` 一样（继承同一个 [CornerBasedShape]，
 * Material 的 `Shapes`、读 `topStart` 的地方都能直接用）。
 *
 * 每个角两个方向都没有平滑余地时（正圆、全部直角、平滑度为 0）返回和 `RoundedCornerShape` 完全一样的轮廓，不建路径。
 * 胶囊只是短边方向没有余地，长边方向仍然平滑（两端是平滑端头），要建路径。
 * 尺寸取整到整像素后半径比某条边的一半少了不到半个像素的，这个角在这条边上按胶囊端算（不平滑），另一条边照常。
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

/** 四个角都是短边的 [percent]%（0..100）。50% 是胶囊：长条时两端是平滑端头，正方形时是正圆（和 `CircleShape` 一样）。 */
fun SmoothCornerShape(percent: Int, smoothing: Float = DefaultCornerSmoothing): SmoothCornerShape =
    SmoothCornerShape(CornerSize(percent), smoothing)

/**
 * 平滑胶囊：四个角都是短边的一半。长条（按钮、药丸、分段、导航栏）两端是平滑端头，直边逐渐弯进半圆；
 * 正方形时就是正圆，和 `CircleShape` 画出来完全一样。
 */
val SmoothCapsuleShape: SmoothCornerShape = SmoothCornerShape(50)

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
 * [corners] 的四个角（只看 x 半径）画成平滑圆角时需不需要路径：每个角沿两条边的实际平滑度都是 0
 * （直角、正圆、半径够到或只差不到半个像素就够到两条边的一半、平滑度为 0）时，就是普通圆角矩形，不需要。
 * 胶囊只在短边方向是 0，长边方向要平滑，需要。
 */
internal fun needsSmoothPath(corners: RoundRect, smoothing: Float): Boolean {
    val budget = cornerBudget(corners.width, corners.height)
    val halfW = corners.width / 2f
    val halfH = corners.height / 2f
    return cornerIsSmooth(corners.topLeftCornerRadius.x, smoothing, budget, halfW, halfH) ||
        cornerIsSmooth(corners.topRightCornerRadius.x, smoothing, budget, halfW, halfH) ||
        cornerIsSmooth(corners.bottomRightCornerRadius.x, smoothing, budget, halfW, halfH) ||
        cornerIsSmooth(corners.bottomLeftCornerRadius.x, smoothing, budget, halfW, halfH)
}

/** 这个角沿水平边或沿竖直边有没有平滑的过渡段。 */
private fun cornerIsSmooth(radius: Float, smoothing: Float, budget: Float, halfW: Float, halfH: Float): Boolean {
    val r = cornerRadiusWithin(radius, budget)
    return effectiveCornerSmoothing(r, smoothing, halfW) > 0f || effectiveCornerSmoothing(r, smoothing, halfH) > 0f
}

/**
 * 平滑圆角矩形的轮廓：全是直角时是 [Outline.Rectangle]；每个角两个方向都没有平滑余地时是 [Outline.Rounded]
 * （和普通圆角一模一样，半径截到短边一半）；其它情况（包括胶囊）建一条路径，返回 [Outline.Generic]。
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

    /**
     * 圆心 ([cx], [cy])、半径 [radius] 的圆弧，从 [startDegrees] 扫过 [sweepDegrees]，接在当前点后面。
     * ([endX], [endY]) 就是这段圆弧的终点，直接按边算出来，落在边上时坐标和那条边一位不差（从圆心推会差一点舍入误差）。
     */
    fun arcTo(cx: Float, cy: Float, radius: Float, startDegrees: Float, sweepDegrees: Float, endX: Float, endY: Float)
    fun close()
}

/** 角的半径不能超过的长度：短边的一半，否则相邻两个角的圆弧会叠在一起。 */
internal fun cornerBudget(width: Float, height: Float): Float = (min(width, height) / 2f).coerceAtLeast(0f)

/** 截到 [budget]（短边一半）以内的半径；直角或没有地方时是 0。 */
private fun cornerRadiusWithin(radius: Float, budget: Float): Float = if (radius <= 0f || budget <= 0f) 0f else min(radius, budget)

/**
 * 半径离一条边的一半不到这么多（px），这个角在这条边上就算胶囊端。布局尺寸取整到整像素，dp 换算出的半径不取整：
 * 高 60 dp、圆角 30 dp 的按钮在 2.625 倍屏上高 158 px、半径 78.75 px，竖直方向本该没有余地，却会留出 0.003 的平滑度。
 * 这时那一侧的过渡段最多比半径长出不到半个像素，看不出来；半径跨过这一点时外形的变化远小于一个像素，变形动画里不会跳。
 */
private const val CapsuleSnapPx = 0.5f

// 卡片展开时半径每帧都变，大部分帧的平滑度仍是默认值。只复用角度相同的三角函数，
// 半径参与的浮点运算顺序不变。胶囊、过渡到直角等场合仍按实际角度算。
private const val DefaultAngle = 45f * DefaultCornerSmoothing
private val defaultBeta = Math.toRadians(DefaultAngle.toDouble()).toFloat()
private val defaultSin = sin(defaultBeta)
private val defaultCos = cos(defaultBeta)
private val defaultTanHalf = tan(defaultBeta / 2f)

/**
 * 一个角沿一条边实际用的平滑度，[budget] 是这条边的一半。半径先截到 [budget] 以内；过渡段 (1 + 平滑度) × 半径
 * 也要放得下，放不下就把平滑度降到正好放得下（保住半径，少平滑一点，和 Figma 的默认处理一样）。
 * 半径够到 [budget]（或只差不到 [CapsuleSnapPx]）时这条边上没有平滑余地，是 0：胶囊的短边方向就是这样。
 */
internal fun effectiveCornerSmoothing(radius: Float, smoothing: Float, budget: Float): Float {
    if (radius <= 0f || budget <= 0f) return 0f
    val r = min(radius, budget)
    if (budget - r < CapsuleSnapPx) return 0f
    return min(smoothing.coerceIn(0f, 1f), budget / r - 1f).coerceAtLeast(0f)
}

/**
 * 平滑圆角矩形的路径：从左上角的过渡段终点出发，顺时针绕一圈，最后闭合。四个角半径各自给（px），0 是直角。
 * 半径先截到短边一半；每个角沿水平边的平滑度只受宽度一半限制，沿竖直边的只受高度一半限制（见文件开头）。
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
    val width = right - left
    val height = bottom - top
    val budget = cornerBudget(width, height)
    val halfW = width / 2f
    val halfH = height / 2f
    val rTl = cornerRadiusWithin(topLeft, budget)
    val rTr = cornerRadiusWithin(topRight, budget)
    val rBr = cornerRadiusWithin(bottomRight, budget)
    val rBl = cornerRadiusWithin(bottomLeft, budget)
    // 每个角沿水平边（h）、沿竖直边（v）各自的平滑度
    val hTl = effectiveCornerSmoothing(rTl, smoothing, halfW)
    val vTl = effectiveCornerSmoothing(rTl, smoothing, halfH)
    val hTr = effectiveCornerSmoothing(rTr, smoothing, halfW)
    val vTr = effectiveCornerSmoothing(rTr, smoothing, halfH)
    val hBr = effectiveCornerSmoothing(rBr, smoothing, halfW)
    val vBr = effectiveCornerSmoothing(rBr, smoothing, halfH)
    val hBl = effectiveCornerSmoothing(rBl, smoothing, halfW)
    val vBl = effectiveCornerSmoothing(rBl, smoothing, halfH)
    // 直边的两头是相邻两个角在这条边上的过渡段起点：(1 + 平滑度) × 半径
    sink.moveTo(left + (1f + hTl) * rTl, top)
    sink.lineTo(right - (1f + hTr) * rTr, top)
    sink.corner(right, top, 1f, 0f, 0f, 1f, -90f, rTr, hTr, vTr)
    sink.lineTo(right, bottom - (1f + vBr) * rBr)
    sink.corner(right, bottom, 0f, 1f, -1f, 0f, 0f, rBr, vBr, hBr)
    sink.lineTo(left + (1f + hBl) * rBl, bottom)
    sink.corner(left, bottom, -1f, 0f, 0f, -1f, 90f, rBl, hBl, vBl)
    sink.lineTo(left, top + (1f + vTl) * rTl)
    sink.corner(left, top, 0f, -1f, 1f, 0f, 180f, rTl, vTl, hTl)
    sink.close()
}

/**
 * 画一个角：当前点在来路那条边上、离顶点 ([vx], [vy]) 一个来路过渡段长的地方，画完停在去路那条边上、离顶点一个去路过渡段长的地方。
 * ([inX], [inY]) 是来路的方向，([outX], [outY]) 是去路的方向（都是单位向量）；[edgeDegrees] 是圆心指向来路切点的方向角。
 * [radius] 已经截到短边一半以内，0 是直角；[xiIn]、[xiOut] 是这个角在来路、去路那条边上的平滑度。
 *
 * 以右上角为例（来路向右，去路向下），β = 45° × ξ：
 * - 贝塞尔从 (W − p_h, 0) 出发（p_h = (1 + ξ_h) r），前三个控制点都在上边上，所以起点处曲率是 0；末端切线转过 β_h，
 *   正好落在圆弧上、和圆弧相切，第一、二个控制点的间距 b 取成让末端曲率正好等于 1 / r（见文件开头）；
 * - 圆弧圆心 (W − r, r)，从 −90° + β_h 扫到 −β_v；
 * - 再按 ξ_v 一段贝塞尔到 (W, p_v)。
 * 每段贝塞尔只用到它那一侧的平滑度。某一侧的 ξ 为 0 时那一侧的贝塞尔缩成一个点，圆弧直接接直边（两侧都是 0 就是普通圆角）；
 * 胶囊的短边方向就是这样，两个角的圆弧在短边中点相接。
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
    xiIn: Float,
    xiOut: Float,
) {
    // 直角：前面那段直线已经走到顶点
    if (radius <= 0f) return
    val r = radius
    val cx = vx + r * (outX - inX)
    val cy = vy + r * (outY - inY)
    // 来路这一侧：从顶点沿来路往回量（-in），离开这条边往角里是去路方向（out）
    if (xiIn > 0f) transition(vx, vy, -inX, -inY, outX, outY, r, xiIn, towardArc = true)
    val betaIn = 45f * xiIn
    val betaOut = 45f * xiOut
    // 圆弧的终点到顶点：沿去路 r(1 − sinβ)、往角里 r(1 − cosβ)，和去路那一侧过渡段的起点是同一个点
    val beta = Math.toRadians(betaOut.toDouble()).toFloat()
    val along = r * (1f - if (xiOut == DefaultCornerSmoothing) defaultSin else sin(beta))
    val inward = r * (1f - if (xiOut == DefaultCornerSmoothing) defaultCos else cos(beta))
    arcTo(cx, cy, r, edgeDegrees + betaIn, 90f - betaIn - betaOut, vx + along * outX - inward * inX, vy + along * outY - inward * inY)
    // 去路这一侧：沿去路量（out），离开这条边往角里是来路的反方向（-in）
    if (xiOut > 0f) transition(vx, vy, outX, outY, -inX, -inY, r, xiOut, towardArc = false)
}

/**
 * 角的一侧的过渡段（一段三次贝塞尔），只看这一侧的平滑度 [xi]。([alongX], [alongY]) 从顶点指向这一侧的直边，
 * ([inwardX], [inwardY]) 从这条边指向角里面。[towardArc] 为 true 时从直边走到圆弧（来路一侧），否则从圆弧走回直边（去路一侧）。
 */
private fun SmoothCornerPathSink.transition(
    vx: Float,
    vy: Float,
    alongX: Float,
    alongY: Float,
    inwardX: Float,
    inwardY: Float,
    r: Float,
    xi: Float,
    towardArc: Boolean,
) {
    val beta = Math.toRadians((45f * xi).toDouble()).toFloat()
    val common = xi == DefaultCornerSmoothing
    val sinB = if (common) defaultSin else sin(beta)
    val cosB = if (common) defaultCos else cos(beta)
    val p = (1f + xi) * r
    // Figma 推导里的 arcSectionLength：两侧 β 相同时圆弧两端在边方向上的跨度
    val arcSpan = r * (cosB - sinB)
    // 贝塞尔末段（第三个控制点 → 圆弧端点）沿边、离开边的分量
    val span = r * if (common) defaultTanHalf else tan(beta / 2f)
    val c = span * cosB
    val d = span * sinB
    // 末端曲率 (2/3)·b·sinβ / |P3 − P2|² = 1 / r，|P3 − P2| = r·tan(β/2)，化简得下式
    val b = 1.5f * r * sinB / ((1f + cosB) * (1f + cosB))
    val a = p - arcSpan - c - d - b
    // 各点到顶点沿边的距离：直边端 p，第二、三个控制点 p − a、p − a − b，圆弧端点 arcSpan + d（= r(1 − sinβ)，只和这一侧的 β 有关）
    val far = p - a
    val near = far - b
    val arcEnd = arcSpan + d
    if (towardArc) {
        cubicTo(
            vx + far * alongX, vy + far * alongY,
            vx + near * alongX, vy + near * alongY,
            vx + arcEnd * alongX + d * inwardX, vy + arcEnd * alongY + d * inwardY,
        )
    } else {
        cubicTo(
            vx + near * alongX, vy + near * alongY,
            vx + far * alongX, vy + far * alongY,
            vx + p * alongX, vy + p * alongY,
        )
    }
}

// ── 写进 Compose 的路径 ──

/**
 * 把圆弧换成一段三次贝塞尔再往下传，写出来的整条路径在浮点误差下也处处往里拐（严格外凸）。
 *
 * 系统只有认出一条路径是外凸的，才会直接在 GPU 上画它；认不出就得在 CPU 上画一张和图形一样大的蒙版再传上去，
 * 图形在缩放时（页面从卡片展开、收回）每一帧都要重来。`Path.arcTo` 的起点是它自己从圆心和角度算的，和前一段的终点常差不到千分之一像素，
 * 它会补上一小截方向不定的直线，整条路径就被当成凹的。这里圆弧直接从当前点出发，两头的切线再各往里偏 [ConvexLean]，盖过舍入误差。
 *
 * 扫过 90° 时离真正的圆弧最多差半径的万分之三，偏的那一点再加万分之二，都远小于一个像素。
 */
internal abstract class ConvexArcSink : SmoothCornerPathSink {
    private var x = 0f
    private var y = 0f

    protected abstract fun move(x: Float, y: Float)
    protected abstract fun line(x: Float, y: Float)
    protected abstract fun cubic(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float)

    final override fun moveTo(x: Float, y: Float) {
        this.x = x
        this.y = y
        move(x, y)
    }

    final override fun lineTo(x: Float, y: Float) {
        // 两个角之间没有直边时，舍入误差会留下极短的一截，方向还可能是倒着的
        if (abs(x - this.x) + abs(y - this.y) < ShortestLine) return
        this.x = x
        this.y = y
        line(x, y)
    }

    final override fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        x = x3
        y = y3
        cubic(x1, y1, x2, y2, x3, y3)
    }

    final override fun arcTo(cx: Float, cy: Float, radius: Float, startDegrees: Float, sweepDegrees: Float, endX: Float, endY: Float) {
        // 平滑度 1 时圆弧缩成一个点，两边的过渡段直接相接
        if (sweepDegrees < SmallestArcDegrees) return
        val sweep = Math.toRadians(sweepDegrees.toDouble())
        val start = Math.toRadians(startDegrees.toDouble())
        val arm = 4.0 / 3.0 * tan(sweep / 4.0) * radius
        val from = start + ConvexLean
        val to = start + sweep - ConvexLean
        // 顺时针走，角 a 处的切线方向是 (−sin a, cos a)
        cubicTo(
            (x - arm * sin(from)).toFloat(), (y + arm * cos(from)).toFloat(),
            (endX + arm * sin(to)).toFloat(), (endY - arm * cos(to)).toFloat(),
            endX, endY,
        )
    }

    private companion object {
        /** 圆弧两头的切线往里偏多少（弧度）。 */
        const val ConvexLean = 0.001

        const val SmallestArcDegrees = 0.25f

        /** 比这还短的直线不画（px）。 */
        const val ShortestLine = 1f / 64f
    }
}

/** 把几何写进 Compose 的 [Path]。 */
private class ComposePathSink(private val path: Path) : ConvexArcSink() {
    override fun move(x: Float, y: Float) = path.moveTo(x, y)
    override fun line(x: Float, y: Float) = path.lineTo(x, y)
    override fun cubic(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) = path.cubicTo(x1, y1, x2, y2, x3, y3)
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

    private val radii = FloatArray(4)

    /**
     * [shape] 在 [size] 上的轮廓（左上角在原点），画布里每帧都画同一个形状时用（滑动的选中块）。
     * 半径的换算和 RTL 和这个形状自己的 `createOutline` 一样（[shapeCornerRadii]），画出来和它裁出来的外形重合；
     * 尺寸不变时直接返回上次的路径。
     */
    fun update(shape: SmoothCornerShape, size: Size, layoutDirection: LayoutDirection, density: Density): Path {
        shapeCornerRadii(shape, size, layoutDirection, density, radii)
        return update(0f, 0f, size.width, size.height, radii[0], radii[1], radii[2], radii[3], shape.smoothing)
    }
}

/**
 * 四个角上圆角外面的那四小块。内容铺满到角上、每帧又都在变的地方（地平线、取景框）画完内容再用外面的底色盖住它们，
 * 看起来和 `Modifier.clip` 裁过一样。
 *
 * 平滑圆角只能按路径裁，路径裁切每一帧都要在 CPU 上重画一张和内容一样大的蒙版；这四小块尺寸不变就一直是同一条路径，不用重做。
 * 只能用在外面是一整块纯色的地方。一个实例对应画面上的一个图形，用 `remember` 留住。
 */
class SmoothCornerCovers {
    private val paths = Array(4) { Path() }
    private val radii = FloatArray(4)
    private var shape: SmoothCornerShape? = null
    private var size = Size.Unspecified
    private var density = 0f
    private var direction = LayoutDirection.Ltr

    /** 把 [scope] 的画布按 [shape] 收成圆角：四个角涂成外面的底色 [color]。 */
    fun draw(scope: DrawScope, shape: SmoothCornerShape, color: Color) {
        if (shape != this.shape || scope.size != size || scope.density != density || scope.layoutDirection != direction) {
            this.shape = shape
            size = scope.size
            density = scope.density
            direction = scope.layoutDirection
            shapeCornerRadii(shape, size, direction, scope, radii)
            paths.forEachIndexed { corner, path ->
                path.rewind()
                smoothCornerCover(ComposePathSink(path), corner, size.width, size.height, radii[corner], shape.smoothing)
            }
        }
        for (path in paths) scope.drawPath(path, color)
    }
}

/**
 * 宽 [width]、高 [height] 的画布（左上角在原点）上，第 [corner] 个角（0 左上、1 右上、2 右下、3 左下）圆角外面的那一小块。
 * 靠外的两边各往外多一个像素：画布被缩放、边落在半个像素上时，角上不会露出一丝内容。
 */
internal fun smoothCornerCover(sink: SmoothCornerPathSink, corner: Int, width: Float, height: Float, radius: Float, smoothing: Float) {
    val r = cornerRadiusWithin(radius, cornerBudget(width, height))
    if (r <= 0f) return
    val alongWidth = effectiveCornerSmoothing(r, smoothing, width / 2f)
    val alongHeight = effectiveCornerSmoothing(r, smoothing, height / 2f)
    val vx = if (corner == 1 || corner == 2) width else 0f
    val vy = if (corner == 2 || corner == 3) height else 0f
    // 来路、去路的方向和 smoothRoundRect 里这个角的一样（顺时针）：上边向右、右边向下、下边向左、左边向上
    val inX = when (corner) { 1 -> 1f; 3 -> -1f; else -> 0f }
    val inY = when (corner) { 0 -> -1f; 2 -> 1f; else -> 0f }
    val outX = when (corner) { 0 -> 1f; 2 -> -1f; else -> 0f }
    val outY = when (corner) { 1 -> 1f; 3 -> -1f; else -> 0f }
    val xiIn = if (inX != 0f) alongWidth else alongHeight
    val xiOut = if (outX != 0f) alongWidth else alongHeight
    val pIn = (1f + xiIn) * r
    val pOut = (1f + xiOut) * r
    val startX = vx - pIn * inX
    val startY = vy - pIn * inY
    sink.moveTo(startX, startY)
    sink.corner(vx, vy, inX, inY, outX, outY, (corner - 2) * 90f, r, xiIn, xiOut)
    // 从去路那条边往外退一个像素，绕过顶点，再从来路那条边外面回到起点
    sink.lineTo(vx + pOut * outX + inX, vy + pOut * outY + inY)
    sink.lineTo(vx + inX - outX, vy + inY - outY)
    sink.lineTo(startX - outX, startY - outY)
    sink.close()
}

/**
 * [shape] 在 [size] 上四个角的半径（px），按左上、右上、右下、左下写进 [out]，不分配。
 * 和 [CornerBasedShape] 的 `createOutline` 换算得一样：同一侧上下两个角加起来超过短边时按比例缩小，
 * 再按布局方向把 start / end 落到左右（和 [cornerLayout] 一样）。
 */
internal fun shapeCornerRadii(shape: CornerBasedShape, size: Size, layoutDirection: LayoutDirection, density: Density, out: FloatArray) {
    var topStart = shape.topStart.toPx(size, density)
    var topEnd = shape.topEnd.toPx(size, density)
    var bottomEnd = shape.bottomEnd.toPx(size, density)
    var bottomStart = shape.bottomStart.toPx(size, density)
    val minDimension = size.minDimension
    if (topStart + bottomStart > minDimension) {
        val scale = minDimension / (topStart + bottomStart)
        topStart *= scale
        bottomStart *= scale
    }
    if (topEnd + bottomEnd > minDimension) {
        val scale = minDimension / (topEnd + bottomEnd)
        topEnd *= scale
        bottomEnd *= scale
    }
    val ltr = layoutDirection == LayoutDirection.Ltr
    out[0] = if (ltr) topStart else topEnd
    out[1] = if (ltr) topEnd else topStart
    out[2] = if (ltr) bottomEnd else bottomStart
    out[3] = if (ltr) bottomStart else bottomEnd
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
