package dev.toolbox.feature.sky

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.feature.gps.GLOBE_DISC_ALPHA
import dev.toolbox.feature.gps.GlobePlace
import dev.toolbox.feature.gps.GlobePose
import dev.toolbox.feature.gps.rememberGlobePainter
import dev.toolbox.feature.gps.rememberGlobeState
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.drawCapsule
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** 主图的两种看法：抬头看天，或者从太空看自己头顶的卫星。 */
enum class SkyPerspective { SKY, GLOBE }

/**
 * 主图。两种看法画在同一张画布上，切换时天空的圆盘变成地球，每颗卫星移到新的位置，不是两张图互相淡入淡出。
 *
 * - 天空：圆心是头顶，外圈是地平线，两道内圈是仰角 60° 和 30°，北在上方。
 * - 地球：卫星按真实的方位和仰角放在同一层球壳上（壳的高度压缩过，只是示意），和所在位置的连线表示参与定位。
 *   还不知道自己在哪时地球慢慢自转，不画卫星。
 *
 * @param only 只看这个星座，其余的变淡；为 null 时全部一样。
 */
@Composable
internal fun SkyStage(state: State<SkyViewUiState>, perspective: SkyPerspective, only: Constellation?, modifier: Modifier = Modifier) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val resources = LocalResources.current
    val description = if (perspective == SkyPerspective.SKY) R.string.sky_plot_description else R.string.sky_globe_description
    // 0 是天空，1 是地球；只在绘制里读
    val turned = animateFloatAsState(if (perspective == SkyPerspective.GLOBE) 1f else 0f, motion.viewMorph(), label = "sky-perspective")
    val shares = Constellation.entries.map {
        animateFloatAsState(if (only == null || only == it) 1f else 0f, motion.stateChange(), label = "sky-filter")
    }
    val globe = rememberGlobeState({ state.value.place }, awake = perspective == SkyPerspective.GLOBE, lookAt = ::lookFromSpace)
    val painter = rememberGlobePainter(category.container)
    // 弱的先画，强的压在上面
    val sorted = rememberStructure(state) { state.value.satellites.filter { it.hasPosition }.sortedBy { it.cn0DbHz } }
    val fades = rememberSatelliteFades(sorted)
    val markerPath = remember { Path() }
    val vector = remember { FloatArray(3) }
    // 地球的下半截、快落到地平线的卫星会画到图外面去：先画成方的，再用页面的底色把四个角盖圆
    val corners = remember { SmoothCornerCovers() }
    val shape = ToolboxTheme.shapes.stage

    val measurer = rememberTextMeasurer()
    val northText = stringResource(R.string.sky_north)
    val northStyle = typography.bodyStrong.copy(fontWeight = FontWeight.ExtraBold)
    // 「北」写在圆的上面，大字体下字变高：圆按它的实际行高让出位置
    val northHeight = remember(northText, northStyle, measurer) { measurer.measure(northText, northStyle).size.height }
    val ringStyle = typography.numericAxis.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold)
    val rings = listOf(60f to stringResource(R.string.sky_ring_60), 30f to stringResource(R.string.sky_ring_30))
        .map { (elevation, label) -> elevation to remember(label, ringStyle, measurer) { measurer.measure(label, ringStyle) } }

    InstrumentStage(
        containerColor = category.container,
        modifier = modifier.spoken { state.value.run { resources.getString(description, visibleCount, usedCount) } },
    ) {
        LiveCanvas(Modifier.fillMaxSize(), bleed = 0.dp) {
            val p = turned.value
            clipRect {
                val side = size.minDimension
                val dome = SkyMath.dome(side, northHeight + (NORTH_TOP + NORTH_GAP).toPx(), DOME_MARGIN.toPx())
                val o = lerp(Offset(center.x, dome.centerY), Offset(center.x, side * GLOBE_CENTER_Y), p)
                val r = lerp(dome.radius, side * GLOBE_RADIUS, p)

                // 是天空时看不见地球，它朝哪边、位置亮没亮都不读：地球在后面转到位时这里不用跟着重画
                val pose = GlobePose(if (p > 0f) globe.center() else Unseen, o, r)
                val view = pose.view
                painter.draw(this, pose, colors, detail = p, moving = p > 0f && (p < 1f || globe.moving))

                // 天空的刻度，变成地球时淡出
                val flat = 1f - p
                if (flat > 0f) {
                    val line = colors.ink.copy(alpha = 0.13f * flat)
                    for ((elevation, _) in rings) drawCircle(line, SkyMath.ringRadius(elevation) * r, o, style = Stroke(1.5.dp.toPx()))
                    drawLine(line, Offset(o.x - r, o.y), Offset(o.x + r, o.y), 1.5.dp.toPx())
                    drawLine(line, Offset(o.x, o.y - r), Offset(o.x, o.y + r), 1.5.dp.toPx())
                    for ((elevation, label) in rings) {
                        drawText(
                            label,
                            category.onContainerSecondary,
                            Offset(o.x + 5.dp.toPx(), o.y - r * SkyMath.ringRadius(elevation) + 2.dp.toPx()),
                            alpha = flat,
                        )
                    }
                }

                val satellites = fades.shown
                val place = if (p > 0f) globe.place else null
                val mark = if (p > 0f) globe.mark.value.coerceIn(0f, 1f) else 0f
                val me = place?.let { view.project(it.latitude, it.longitude) }?.let { (x, y) -> Offset(o.x + x * r, o.y + y * r) }
                // 地球那边不知道自己在哪就没法放卫星
                val known = lerp(1f, mark, p)
                val halo = lerp(lerp(category.container, colors.card, GLOBE_DISC_ALPHA), category.container, p)
                val scale = lerp(1f, GLOBE_MARKER_SCALE, p)

                /** 一颗卫星现在画在哪，和被地球挡住以后还露出多少。 */
                fun placed(azimuth: Float, elevation: Float): Pair<Offset, Float> {
                    val (x, y) = SkyMath.polar(azimuth, elevation)
                    val sky = Offset(o.x + x * r, o.y + y * r)
                    if (p == 0f || place == null) return sky to 1f
                    SkyMath.onShell(place.latitude, place.longitude, azimuth, elevation, SHELL, vector)
                    val (vx, vy, vz) = vector
                    val gx = view.x(vx, vy)
                    val gy = view.y(vx, vy, vz)
                    val hidden = if (view.depth(vx, vy, vz) < 0f) ((1.04f - hypot(gx, gy)) / 0.06f).coerceIn(0f, 1f) else 0f
                    return lerp(sky, Offset(o.x + gx * r, o.y + gy * r), p) to 1f - hidden * p
                }

                if (me != null) {
                    for (sat in satellites) {
                        if (!sat.usedInFix) continue
                        val (at, seen) = placed(sat.azimuthDegrees, sat.elevationDegrees)
                        val alpha = 0.75f * p * mark * seen * fades.alpha(sat) * shares[sat.constellation.ordinal].value
                        if (alpha > 0f) drawCapsule(colors.card.copy(alpha = alpha), me, at, 1.5.dp.toPx())
                    }
                }
                // 变淡的在下面，选中的在上面
                for (front in 0..1) {
                    for (sat in satellites) {
                        val share = shares[sat.constellation.ordinal].value
                        if ((share >= 0.5f) != (front == 1)) continue
                        val (at, seen) = placed(sat.azimuthDegrees, sat.elevationDegrees)
                        val visible = known * seen * fades.alpha(sat)
                        if (visible <= 0f) continue
                        val diameter = SkyMath.markerDiameterDp(sat.cn0DbHz).dp.toPx() * scale
                        // 周围留一圈底色，叠在一起也分得开
                        drawSatelliteMarker(sat.constellation, at, diameter + 4.dp.toPx(), halo, visible * share, markerPath)
                        val ink = if (sat.usedInFix) 1f else UNUSED_ALPHA
                        drawSatelliteMarker(sat.constellation, at, diameter, colors.ink, visible * lerp(FILTERED_ALPHA, ink, share), markerPath)
                    }
                }
                if (me != null) {
                    drawCircle(colors.ink, 10.dp.toPx() * mark * p, me)
                    drawCircle(colors.card, 5.5.dp.toPx() * mark * p, me)
                }
            }
            // 天空的圆盘离四个角很远，不用盖
            if (p > 0f) corners.draw(this, shape, colors.background)
        }
        Text(
            text = northText,
            style = northStyle,
            color = colors.ink,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = NORTH_TOP)
                .graphicsLayer { alpha = 1f - turned.value },
        )
    }
}

/** 看不见地球时随便给的朝向。 */
private val Unseen = GlobePlace(0.0, 0.0)

/** 从太空看：所在的位置放在地球的上半部分，头顶的卫星才都在画面里。南半球也一样，最多转到正对南极。 */
private fun lookFromSpace(at: GlobePlace) = GlobePlace((at.latitude - 54).coerceAtLeast(-89.0), at.longitude - 4)

/** 地球在图里的位置和大小，占边长的比例。 */
private const val GLOBE_CENTER_Y = 0.775f
private const val GLOBE_RADIUS = 0.355f

/** 卫星那层球壳的半径，地球半径是 1。真实的约 4.2，压缩过才放得下。 */
private const val SHELL = 1.6f
private const val GLOBE_MARKER_SCALE = 0.85f

/** 「北」离图上沿的距离，和它与外圈之间的空；圆的下沿至少离图边多远。 */
private val NORTH_TOP = 9.dp
private val NORTH_GAP = 3.dp
private val DOME_MARGIN = 14.dp

/** 没参与定位的卫星、筛选时没选中的卫星的透明度。 */
private const val UNUSED_ALPHA = 0.35f
private const val FILTERED_ALPHA = 0.1f

/**
 * 按星座画一个图形，[center] 是中心，[diameter] 是大小：GPS 圆、北斗圆角方块、伽利略菱形、格洛纳斯三角、其他六边形。
 * 方块和菱形画小一点，几种图形看起来才一样大。
 *
 * [path] 是三角、六边形用的 Path，画之前会清空；逐帧、逐颗画时传一个复用的进来。
 */
internal fun DrawScope.drawSatelliteMarker(
    constellation: Constellation,
    center: Offset,
    diameter: Float,
    color: Color,
    alpha: Float = 1f,
    path: Path? = null,
) {
    val r = diameter / 2
    when (constellation) {
        Constellation.GPS -> drawCircle(color, r, center, alpha)
        Constellation.BEIDOU -> drawSquare(color, r * 0.92f, center, alpha)
        Constellation.GALILEO -> rotate(45f, center) { drawSquare(color, r * 0.84f, center, alpha) }
        Constellation.GLONASS -> {
            val shape = (path?.apply { rewind() } ?: Path()).apply {
                moveTo(center.x, center.y - r)
                lineTo(center.x + r, center.y + r)
                lineTo(center.x - r, center.y + r)
                close()
            }
            drawPath(shape, color, alpha)
        }
        Constellation.OTHER -> {
            val shape = (path?.apply { rewind() } ?: Path()).apply {
                for (i in 0 until 6) {
                    val a = PI / 3 * i - PI / 2
                    val x = center.x + r * cos(a).toFloat()
                    val y = center.y + r * sin(a).toFloat()
                    if (i == 0) moveTo(x, y) else lineTo(x, y)
                }
                close()
            }
            drawPath(shape, color, alpha)
        }
    }
}

private fun DrawScope.drawSquare(color: Color, half: Float, center: Offset, alpha: Float) = drawRoundRect(
    color,
    Offset(center.x - half, center.y - half),
    Size(half * 2, half * 2),
    CornerRadius(minOf(3.dp.toPx(), half / 2)),
    alpha = alpha,
)
