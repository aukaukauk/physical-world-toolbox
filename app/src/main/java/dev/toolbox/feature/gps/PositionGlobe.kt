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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.toolbox.R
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
    val motion = ToolboxTheme.motion
    val context = LocalContext.current
    val projector = remember(context) { GlobeProjector(worldLand(context)) }
    val state = remember { GlobeState() }
    if (place != null) state.place = place
    LaunchedEffect(place != null, motion) {
        if (place != null) {
            state.turn.animateTo(1f, motion.globeTurn())
            state.mark.animateTo(1f, motion.control())
        } else {
            state.release()
            launch { state.mark.animateTo(0f, motion.valueOut()) }
            if (!motion.reduced) {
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
    val land = remember { Path().apply { fillType = PathFillType.EvenOdd } }
    val grid = remember { Path() }
    val cross = remember { Path() }
    Canvas(modifier.clearAndSetSemantics { }) {
        val center = state.center()
        val view = GlobeView(center.latitude, center.longitude)
        val r = size.minDimension / 2 - 2.dp.toPx()
        val o = this.center
        land.rewind()
        projector.land(view, PathSink(land, o, r))
        grid.rewind()
        val gridSink = PathSink(grid, o, r)
        Graticule.forEach { GlobeProjector.line(view, it, gridSink) }

        drawCircle(colors.card.copy(alpha = 0.42f), r, o)
        drawPath(grid, colors.ink.copy(alpha = 0.13f), style = Stroke(1.dp.toPx()))
        drawPath(land, colors.inkFill)
        drawCircle(colors.ink, r, o, style = Stroke(3.dp.toPx()))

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

/** 地球朝着哪边。[turn] 从 0 到 1 是从 [from] 转到 [place]。 */
@Stable
private class GlobeState {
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
        val lat = at.latitude * TILT
        val lon = at.longitude - ASIDE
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

/** 轮廓只有二十几 KB，第一次打开时读一次，之后留在内存里。 */
private fun worldLand(context: Context): WorldLand = cachedLand
    ?: WorldLand.decode(context.resources.openRawResource(R.raw.world_land).use { it.readBytes() }).also { cachedLand = it }

private const val SPIN_DEGREES_PER_SECOND = 7.0
private const val START_LATITUDE = 18.0
private const val TILT = 0.6
private const val ASIDE = 14.0
