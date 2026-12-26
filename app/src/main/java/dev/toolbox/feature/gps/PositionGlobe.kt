package dev.toolbox.feature.gps

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.theme.ToolboxColors
import dev.toolbox.ui.theme.ToolboxTheme
import java.util.TimeZone
import kotlinx.coroutines.launch

/** 地球上的一个位置。 */
data class GlobePlace(val latitude: Double, val longitude: Double)

/**
 * 地球：陆地、经纬网，和标在上面的位置。还没定位（[place] 为 null）时慢慢自转；定位成功后转到所在的位置，再标出经线、纬线和圆点。
 * 「减少动态效果」打开时不自转，直接转到位。
 *
 * 只是示意在地球的哪一块，坐标另有文字，所以不给读屏。
 */
@Composable
fun PositionGlobe(place: GlobePlace?, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val painter = rememberGlobePainter()
    val state = rememberGlobeState(place) { GlobePlace(it.latitude * TILT, it.longitude - ASIDE) }
    val cross = remember { Path() }
    Canvas(modifier.clearAndSetSemantics { }) {
        val center = state.center()
        val view = GlobeView(center.latitude, center.longitude)
        val r = size.minDimension / 2 - 2.dp.toPx()
        val o = this.center
        painter.draw(this, view, o, r, colors)

        val mark = state.mark.value
        val at = state.place
        if (mark > 0f && at != null) {
            cross.rewind()
            val sink = PathSink(cross, o, r)
            val (parallel, meridian) = state.lines(at)
            GlobeProjector.line(view, parallel, sink)
            GlobeProjector.line(view, meridian, sink)
            drawPath(cross, colors.card.copy(alpha = mark.coerceIn(0f, 1f)), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
            val (x, y) = view.project(at.latitude, at.longitude)
            val spot = Offset(o.x + x * r, o.y + y * r)
            drawCircle(colors.ink, 11.dp.toPx() * mark, spot)
            drawCircle(colors.card, 6.dp.toPx() * mark, spot)
        }
    }
}

/** 画地球：浅色圆盘、经纬网、陆地、外圈。中间结果重复用，只在界面线程用。 */
internal class GlobePainter(private val projector: GlobeProjector) {
    private val land = Path().apply { fillType = PathFillType.EvenOdd }
    private val grid = Path()

    /** @param detail 经纬网和陆地露出多少；0 时只有圆盘和外圈。 */
    fun draw(scope: DrawScope, view: GlobeView, o: Offset, r: Float, colors: ToolboxColors, detail: Float = 1f) = with(scope) {
        drawCircle(colors.card.copy(alpha = GLOBE_DISC_ALPHA), r, o)
        if (detail > 0f) {
            land.rewind()
            projector.land(view, PathSink(land, o, r))
            grid.rewind()
            val gridSink = PathSink(grid, o, r)
            Graticule.forEach { GlobeProjector.line(view, it, gridSink) }
            drawPath(grid, colors.ink.copy(alpha = 0.13f * detail), style = Stroke(1.dp.toPx()))
            drawPath(land, colors.inkFill, detail)
        }
        drawCircle(colors.ink, r, o, style = Stroke(3.dp.toPx()))
    }
}

/** 地球圆盘的不透明度，盖在分类色上。 */
internal const val GLOBE_DISC_ALPHA = 0.42f

@Composable
internal fun rememberGlobePainter(): GlobePainter {
    val context = LocalContext.current
    return remember(context) { GlobePainter(GlobeProjector(worldLand(context))) }
}

/**
 * 地球的朝向：[place] 为 null 时慢慢自转，有了以后转到 [lookAt] 说的方向，再把标记亮出来。
 *
 * @param awake 地球现在看得见。看不见时不自转。
 * @param lookAt 位置在这里时，正对着我们的应该是哪里。
 */
@Composable
internal fun rememberGlobeState(place: GlobePlace?, awake: Boolean = true, lookAt: (GlobePlace) -> GlobePlace): GlobeState {
    val motion = ToolboxTheme.motion
    val state = remember { GlobeState(lookAt) }
    if (place != null) state.place = place
    LaunchedEffect(place != null, awake, motion) {
        if (place != null) {
            state.turn.animateTo(1f, motion.globeTurn())
            state.mark.animateTo(1f, motion.control())
        } else {
            state.release()
            launch { state.mark.animateTo(0f, motion.valueOut()) }
            if (awake && !motion.reduced) {
                var last = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    // 地球自西向东转，正对着我们的经度越来越小
                    state.from = state.from.let { it.copy(longitude = it.longitude - (now - last) / 1e9 * SPIN_DEGREES_PER_SECOND) }
                    last = now
                }
            }
        }
    }
    return state
}

/** 地球朝着哪边。[turn] 从 0 到 1 是从 [from] 转到 [place]。 */
@Stable
internal class GlobeState(private val lookAt: (GlobePlace) -> GlobePlace) {
    var from by mutableStateOf(GlobePlace(START_LATITUDE, TimeZone.getDefault().rawOffset / 240_000.0))
    var place by mutableStateOf<GlobePlace?>(null)
    val turn = Animatable(0f)
    val mark = Animatable(0f)
    private var lines: Triple<GlobePlace, GlobeLine, GlobeLine>? = null

    /** 正对着我们的位置。所在的位置不放在正中：偏一点才看得出是个球。 */
    fun center(): GlobePlace {
        val at = place ?: return from
        val t = turn.value
        if (t == 0f) return from
        val (lat, lon) = lookAt(at)
        return GlobePlace(
            from.latitude + (lat - from.latitude) * t,
            from.longitude + GlobeProjector.shortestDegrees(from.longitude, lon) * t,
        )
    }

    /** 位置没了：从现在的朝向接着转。 */
    suspend fun release() {
        from = center()
        turn.snapTo(0f)
    }

    /** 过 [at] 的纬线和经线；挪动不到百分之一度时用原来的。 */
    fun lines(at: GlobePlace): Pair<GlobeLine, GlobeLine> {
        val rounded = GlobePlace(Math.round(at.latitude * 100) / 100.0, Math.round(at.longitude * 100) / 100.0)
        val kept = lines?.takeIf { it.first == rounded }
            ?: Triple(rounded, GlobeLine.parallel(rounded.latitude), GlobeLine.meridian(rounded.longitude)).also { lines = it }
        return kept.second to kept.third
    }
}

private class PathSink(private val path: Path, private val o: Offset, private val r: Float) : GlobeSink {
    override fun moveTo(x: Float, y: Float) = path.moveTo(o.x + x * r, o.y + y * r)
    override fun lineTo(x: Float, y: Float) = path.lineTo(o.x + x * r, o.y + y * r)
    override fun close() = path.close()
}

private val Graticule: List<GlobeLine> by lazy {
    (-60..60 step 30).map { GlobeLine.parallel(it.toDouble()) } + (-180 until 180 step 30).map { GlobeLine.meridian(it.toDouble()) }
}

@Volatile
private var cachedLand: WorldLand? = null

/** 轮廓只有十来 KB，第一次打开时读一次，之后留在内存里。 */
private fun worldLand(context: Context): WorldLand = cachedLand
    ?: WorldLand.decode(context.resources.openRawResource(R.raw.world_land).use { it.readBytes() }).also { cachedLand = it }

private const val SPIN_DEGREES_PER_SECOND = 7.0
private const val START_LATITUDE = 18.0
private const val TILT = 0.6
private const val ASIDE = 14.0
