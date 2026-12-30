package dev.toolbox.feature.gps

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.theme.ToolboxColors
import dev.toolbox.ui.theme.ToolboxTheme
import java.util.TimeZone
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.launch

/** 地球上的一个位置。 */
data class GlobePlace(val latitude: Double, val longitude: Double)

/**
 * 地球：陆地、经纬网，和标在上面的位置。还没定位（[place] 给 null）时慢慢自转一小会儿就停；定位成功后转到所在的位置，再标出经线、纬线和圆点。
 * 「减少动态效果」打开时不自转，直接转到位。
 *
 * 只是示意在地球的哪一块，坐标另有文字，所以不给读屏。
 *
 * @param backdrop 地球铺在什么颜色上，见 [GlobePainter]。
 */
@Composable
fun PositionGlobe(place: () -> GlobePlace?, backdrop: Color, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val painter = rememberGlobePainter(backdrop, soon = true)
    val state = rememberGlobeState(place) { GlobePlace(it.latitude * TILT, it.longitude - ASIDE) }
    val cross = remember { KeptPath() }
    LiveCanvas(modifier.clearAndSetSemantics { }) {
        val pose = GlobePose(state.center(), this.center, size.minDimension / 2 - 2.dp.toPx())
        painter.draw(this, pose, colors, moving = state.moving)

        val mark = state.mark.value
        val at = state.place
        if (mark > 0f && at != null) {
            val lines = cross.traced(pose to at, pose) { sink ->
                val (parallel, meridian) = state.lines(at)
                GlobeProjector.line(pose.view, parallel, sink)
                GlobeProjector.line(pose.view, meridian, sink)
            }
            drawPath(lines, colors.card.copy(alpha = mark.coerceIn(0f, 1f)), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
            val (x, y) = pose.view.project(at.latitude, at.longitude)
            val spot = Offset(pose.o.x + x * pose.r, pose.o.y + y * pose.r)
            drawCircle(colors.ink, 11.dp.toPx() * mark, spot)
            drawCircle(colors.card, 6.dp.toPx() * mark, spot)
        }
    }
}

/** 地球画成什么样：正对着我们的是 [center]，中心在画布的 [o]，半径 [r]。 */
internal data class GlobePose(val center: GlobePlace, val o: Offset, val r: Float) {
    val view = GlobeView(center.latitude, center.longitude)
}

/**
 * 画地球：浅色圆盘、经纬网、陆地、外圈。中间结果重复用，只在界面线程用。
 *
 * 停着时描路径，朝向和大小没变就接着用描好的那份。转着时每一帧都不一样，描路径太费，改成涂三角形（见 GlobeMesh.kt），看起来一样。
 *
 * @param backdrop 地球铺在什么颜色上，要是一整块颜色：转着时经纬网不能半透明地叠，得先算出叠完是什么颜色。
 * @param turns 地球会转。不转的（「减少动态效果」打开时）一直描路径，三角形也就不用算。
 */
internal class GlobePainter(private val resources: Resources, private val backdrop: Color, private val turns: Boolean) {
    private val projector by lazy(LazyThreadSafetyMode.NONE) { GlobeProjector(GlobeShapes.land(resources)) }
    private val land = KeptPath(PathFillType.EvenOdd)
    private val grid = KeptPath()

    /**
     * @param detail 经纬网和陆地露出多少；0 时只有圆盘和外圈。
     * @param moving 正在转或者正在变大小，下一帧又是另一个样子。
     */
    fun draw(scope: DrawScope, pose: GlobePose, colors: ToolboxColors, detail: Float = 1f, moving: Boolean = false) = with(scope) {
        val disc = colors.card.copy(alpha = GLOBE_DISC_ALPHA)
        drawCircle(disc, pose.r, pose.o)
        if (detail > 0f) {
            val line = colors.ink.copy(alpha = 0.13f * detail)
            val width = 1.dp.toPx()
            val turning = if (moving && turns) GlobeShapes.turning(resources) else null
            if (turning != null) {
                val inkFill = colors.inkFill.copy(alpha = detail.coerceAtMost(1f))
                turning.draw(drawContext.canvas.nativeCanvas, pose, line.compositeOver(disc.compositeOver(backdrop)), width, inkFill)
            } else {
                val lines = grid.traced(pose, pose) { sink -> GlobeShapes.graticule.forEach { GlobeProjector.line(pose.view, it, sink) } }
                drawPath(lines, line, style = Stroke(width))
                drawPath(land.traced(pose, pose) { projector.land(pose.view, it) }, colors.inkFill, detail)
            }
        }
        drawCircle(colors.ink, pose.r, pose.o, style = Stroke(3.dp.toPx()))
    }
}

/** 地球圆盘的不透明度，盖在分类色上。 */
internal const val GLOBE_DISC_ALPHA = 0.42f

/**
 * @param soon 一打开就要转：转着时用的三角形现在就让后台去算。否则等第一次转起来再算。
 */
@Composable
internal fun rememberGlobePainter(backdrop: Color, soon: Boolean = false): GlobePainter {
    val resources = LocalResources.current
    val turns = !ToolboxTheme.motion.reduced
    return remember(resources, backdrop, turns) {
        if (soon && turns) GlobeShapes.turning(resources) else GlobeShapes.readAhead(resources)
        GlobePainter(resources, backdrop, turns)
    }
}

/**
 * 地球的朝向：[place] 给 null 时慢慢自转一小会儿（[GlobeState.spin]），有了以后转到 [lookAt] 说的方向，再把标记亮出来。
 * 已经转到位的页面被盖住再露出来，直接停在那个方向，不重新转一遍。
 *
 * @param awake 地球现在看得见。看不见时不自转。
 * @param lookAt 位置在这里时，正对着我们的应该是哪里。
 */
@Composable
internal fun rememberGlobeState(place: () -> GlobePlace?, awake: Boolean = true, lookAt: (GlobePlace) -> GlobePlace): GlobeState {
    val motion = ToolboxTheme.motion
    var arrived by rememberSaveable { mutableStateOf(false) }
    val state = remember {
        val at = Snapshot.withoutReadObservation(place)
        GlobeState(lookAt, arrived = arrived && at != null).also { if (at != null) it.show(at) }
    }
    val known by rememberStructure(place) { place() != null }
    LaunchedEffect(known, awake, motion) {
        if (known) {
            place()?.let(state::show)
            state.turn.animateTo(1f, motion.globeTurn())
            state.mark.animateTo(1f, motion.control())
            arrived = true
        } else {
            arrived = false
            state.release()
            launch { state.mark.animateTo(0f, motion.valueOut()) }
            if (awake && !motion.reduced) state.spin()
        }
    }
    LaunchedEffect(place) { snapshotFlow(place).collect { if (it != null) state.show(it) } }
    return state
}

/** 地球朝着哪边。[turn] 从 0 到 1 是从 [from] 转到 [place]。 */
@Stable
internal class GlobeState(private val lookAt: (GlobePlace) -> GlobePlace, arrived: Boolean = false) {
    private var from by mutableStateOf(GlobePlace(START_LATITUDE, TimeZone.getDefault().rawOffset / 240_000.0))
    var place by mutableStateOf<GlobePlace?>(null)
        private set
    private var spinning by mutableStateOf(false)
    val turn = Animatable(if (arrived) 1f else 0f)
    val mark = Animatable(if (arrived) 1f else 0f)
    private var lines: Triple<GlobePlace, GlobeLine, GlobeLine>? = null

    /** 朝向正在变：自转着，或者正在转到所在的位置。 */
    val moving: Boolean get() = spinning || turn.isRunning

    /** 所在的位置是 [at]。每秒的定位总差那么一点点，挪动不到百分之一度的不管：图上不到十分之一个像素，却要把地球重画一遍。 */
    fun show(at: GlobePlace) {
        val now = place
        if (now == null || abs(at.latitude - now.latitude) > STILL_DEGREES || abs(at.longitude - now.longitude) > STILL_DEGREES) place = at
    }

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

    /** 自转 [SPIN_SECONDS] 秒，越转越慢，停下。等定位可能要好几分钟，不一直转着费电。 */
    suspend fun spin() {
        spinning = true
        try {
            val start = withFrameNanos { it }
            var last = start
            while (true) {
                val now = withFrameNanos { it }
                val left = SPIN_SECONDS - (now - start) / 1e9
                if (left <= 0) break
                val speed = SPIN_DEGREES_PER_SECOND * (left / SPIN_SLOWING_SECONDS).coerceAtMost(1.0)
                // 地球自西向东转，正对着我们的经度越来越小
                from = from.let { it.copy(longitude = it.longitude - (now - last) / 1e9 * speed) }
                last = now
            }
        } finally {
            spinning = false
        }
    }

    /** 过 [at] 的纬线和经线；挪动不到百分之一度时用原来的。 */
    fun lines(at: GlobePlace): Pair<GlobeLine, GlobeLine> {
        val rounded = GlobePlace(Math.round(at.latitude * 100) / 100.0, Math.round(at.longitude * 100) / 100.0)
        val kept = lines?.takeIf { it.first == rounded }
            ?: Triple(rounded, GlobeLine.parallel(rounded.latitude), GlobeLine.meridian(rounded.longitude)).also { lines = it }
        return kept.second to kept.third
    }
}

/** 描好的一条路径，留着下次用。没有重描过时，系统也接着用上次涂好的那张图。 */
private class KeptPath(fill: PathFillType = PathFillType.NonZero) {
    private val path = Path().apply { fillType = fill }
    private var key: Any? = null

    /** [key] 和上次一样时用描好的，不一样时照 [pose] 的位置和大小重新描。 */
    inline fun traced(key: Any, pose: GlobePose, trace: (GlobeSink) -> Unit): Path {
        if (key != this.key) {
            this.key = key
            path.rewind()
            trace(PathSink(path, pose.o, pose.r))
        }
        return path
    }
}

private class PathSink(private val path: Path, private val o: Offset, private val r: Float) : GlobeSink {
    override fun moveTo(x: Float, y: Float) = path.moveTo(o.x + x * r, o.y + y * r)
    override fun lineTo(x: Float, y: Float) = path.lineTo(o.x + x * r, o.y + y * r)
    override fun close() = path.close()
}

/** 画地球要用的数据，各页共用一份，备好以后一直留在内存里。 */
private object GlobeShapes {
    @Volatile
    private var land: WorldLand? = null

    @Volatile
    private var turning: TurningGlobe? = null
    private var asked = false

    /** 经纬网，每 30° 一条。 */
    val graticule: List<GlobeLine> by lazy {
        (-60..60 step 30).map { GlobeLine.parallel(it.toDouble()) } + (-180 until 180 step 30).map { GlobeLine.meridian(it.toDouble()) }
    }

    /** 陆地轮廓，只有十来 KB。 */
    fun land(resources: Resources): WorldLand = land ?: synchronized(this) {
        land ?: WorldLand.decode(resources.openRawResource(R.raw.world_land).use { it.readBytes() }).also { land = it }
    }

    /** 先在后台读好轮廓；画的时候还没读完才等一下。 */
    fun readAhead(resources: Resources) {
        if (land == null) inBackground { land(resources) }
    }

    /** 转着的地球。要算几十毫秒，第一次问的时候才让后台去算；算好之前是 null，先照停着的画。只在主线程问。 */
    fun turning(resources: Resources): TurningGlobe? {
        if (!asked) {
            asked = true
            inBackground { turning = TurningGlobe(LandMesh.of(land(resources)), graticule) }
        }
        return turning
    }

    private fun inBackground(work: Runnable) = Dispatchers.Default.asExecutor().execute(work)
}

/** 转着的地球：陆地和经纬网都铺成三角形来涂，见 GlobeMesh.kt。画的时候系统会把数据抄走，所以各页共用一份。只在界面线程用。 */
private class TurningGlobe(mesh: LandMesh, graticule: List<GlobeLine>) {
    private val land = Fill(LandTriangles(mesh))
    private val grid = Fill(GridTriangles(graticule))

    /** @param line 经纬网的颜色，要是不透明的：线和线交叉的地方才不会叠得更深。 */
    fun draw(canvas: Canvas, pose: GlobePose, line: Color, lineWidth: Float, land: Color) {
        grid.triangles.place(pose.view, pose.o.x, pose.o.y, pose.r, lineWidth)
        grid.draw(canvas, line.toArgb())
        this.land.triangles.place(pose.view, pose.o.x, pose.o.y, pose.r)
        this.land.draw(canvas, land.toArgb())
    }

    private class Fill<T : GlobeTriangles>(val triangles: T) {
        private val colors = IntArray(triangles.vertexCount)
        private var solid = 0

        // 顶点颜色会和画笔的颜色相乘，画笔用白色，乘上去才是原来的颜色
        private val paint = Paint().apply { color = android.graphics.Color.WHITE }

        fun draw(canvas: Canvas, color: Int) {
            if (triangles.count == 0) return
            if (color != solid) {
                solid = color
                for (i in colors.indices) colors[i] = if (triangles.isSolid(i)) color else color and 0xFFFFFF
            }
            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES, triangles.positions.size, triangles.positions, 0, null, 0, colors, 0,
                triangles.indices, 0, triangles.count, paint,
            )
        }
    }
}

private const val SPIN_DEGREES_PER_SECOND = 7.0

/** 没有定位时转多久，最后这么久是慢慢停下来。 */
private const val SPIN_SECONDS = 12.0
private const val SPIN_SLOWING_SECONDS = 2.0
private const val START_LATITUDE = 18.0
private const val TILT = 0.6
private const val ASIDE = 14.0
private const val STILL_DEGREES = 0.01
