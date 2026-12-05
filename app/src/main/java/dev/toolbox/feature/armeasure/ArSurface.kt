package dev.toolbox.feature.armeasure

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.util.Log
import android.view.Surface
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.perf.traceMillis
import dev.toolbox.ui.color
import dev.toolbox.ui.components.CameraViewfinderPlaceholder
import dev.toolbox.ui.theme.PageMotion
import dev.toolbox.ui.theme.SmoothRoundRectPath
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.drawSmoothRoundRect
import dev.toolbox.ui.theme.rememberPageSettled
import kotlinx.coroutines.flow.collectLatest
import java.util.Locale

/**
 * 相机画面：一个 GLSurfaceView（[ArSessionController.renderer] 画背景），上面盖着取景框占位。
 *
 * - 页面打开的转场走完以前不建 GLSurfaceView（SurfaceView 不跟着页面的缩放转场走），只画占位；
 * - GL 线程按 [run] 切换（[glSwitch]）：会话在跑时连续画；开始离开时只停画，不在主线程上等 GL 线程；
 *   退后台、会话没在跑时 `onPause`（会话由 ViewModel 同时在会话线程上暂停）；
 * - 这次恢复后的第一帧画出来以后占位淡出；暂停、离开时占位淡回来盖住画面。
 */
@Composable
internal fun ArCameraView(vm: ArMeasureViewModel, run: GlRun, modifier: Modifier = Modifier) {
    val settled by rememberPageSettled()
    val streaming = vm.streaming.collectAsStateWithLifecycle()
    val renderer = vm.controller.renderer
    val density = LocalDensity.current
    val shape = ToolboxTheme.shapes.viewfinder
    val outer = Category.SIZE_ANGLE.color.container
    val fill = ToolboxTheme.colors.viewfinder
    SideEffect {
        renderer.outerColor = outer.toGl()
        renderer.fillColor = fill.toGl()
    }
    val reduced = ToolboxTheme.motion.reduced
    val isActive by rememberUpdatedState(run == GlRun.RUNNING)
    Box(
        modifier.onSizeChanged { size ->
            val corner = (shape as? CornerBasedShape)?.topStart
            renderer.cornerRadiusPx = corner?.toPx(Size(size.width.toFloat(), size.height.toFloat()), density) ?: 0f
        },
    ) {
        if (settled) {
            AndroidView(
                factory = { ctx ->
                    ArGlSurfaceView(ctx).apply {
                        preserveEGLContextOnPause = true
                        setEGLContextClientVersion(2)
                        setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                        setRenderer(renderer)
                        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }
                },
                modifier = Modifier.matchParentSize(),
                update = { view ->
                    renderer.displayRotation = view.display?.rotation ?: Surface.ROTATION_0
                    // GL 线程跟着会话（只在变化时调用）；当前状态记在 tag 上
                    val switch = glSwitch(view.tag as? GlRun, run)
                    switch.continuous?.let {
                        view.renderMode = if (it) GLSurfaceView.RENDERMODE_CONTINUOUSLY else GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    }
                    if (switch.resume) view.onResume()
                    if (switch.pause) {
                        val ms = traceMillis("ArMeasure.glPause") { view.onPause() }
                        Log.i(TAG, "GL 线程暂停 pause=$ms ms")
                    }
                    view.tag = switch.result
                },
                onRelease = { view ->
                    // 离开时 GL 线程已经不画了（IDLE），这里等得很短
                    val ms = traceMillis("ArMeasure.glPause") { view.onPause() }
                    Log.i(TAG, "GL 线程暂停 pause=$ms ms（离开组合）")
                },
            )
        }
        val cover = remember { Animatable(1f) }
        LaunchedEffect(cover, reduced) {
            snapshotFlow { streaming.value && isActive }.collectLatest { show ->
                cover.animateTo(if (show) 0f else 1f, PageMotion.contentFade(reduced))
            }
        }
        CameraViewfinderPlaceholder(Modifier.matchParentSize().graphicsLayer { alpha = cover.value })
    }
}

/**
 * 量一下拆掉 GL 画面要多久：离开组合时 GLSurfaceView 在主线程上等 GL 线程退出、销毁 EGL 表面和上下文，
 * 然后 SurfaceView 拆掉自己的表面。这一步躲不开（视图要随页面离开），只记下来，真机上看它占了最后一帧多少。
 */
private class ArGlSurfaceView(context: Context, attrs: AttributeSet? = null) : GLSurfaceView(context, attrs) {
    override fun onDetachedFromWindow() {
        val ms = traceMillis("ArMeasure.glDetach") { super.onDetachedFromWindow() }
        Log.i(TAG, "GL 画面拆除 detach=$ms ms")
    }
}

/** 可见性：页面在跑、第一帧已经出来时才画点和线（否则占位盖着画面，点线会浮在占位上）。 */
@Composable
internal fun ArOverlay(
    snapshot: State<ArFrameSnapshot?>,
    visible: State<Boolean>,
    mode: MeasureMode,
    modifier: Modifier = Modifier,
) {
    val colors = ToolboxTheme.colors
    val measurer = rememberTextMeasurer()
    val labelStyle = ToolboxTheme.typography.numericLabel.copy(color = colors.ink)
    val labels = rememberValueLabels()
    // 跟着相机每帧重画：面积多边形的 Path、虚线样式、准星的线样只跟屏幕密度有关，放进绘制缓存，不每帧新建
    Spacer(
        modifier.drawWithCache {
            val tools = ArDrawTools(this)
            onDrawBehind {
                if (!visible.value) return@onDrawBehind
                val s = snapshot.value ?: return@onDrawBehind
                val tracking = s.tracking == ArTracking.TRACKING
                if (tracking) drawMeasurement(s, mode, colors.onInk, colors.ink, measurer, labelStyle, labels, tools)
                drawCrosshair(colors.onInk, hit = tracking && s.hit != null, tools)
            }
        },
    )
}

/** 每帧画点线要用的东西：线样只跟屏幕密度有关，路径每次用前重写；建一次反复用。[area] 每次用前先 rewind。 */
private class ArDrawTools(density: Density) {
    val area = Path()

    /** 读数标签的平滑胶囊底，一个标签一条，按出现的顺序取；文字宽度不变时路径不重建，只跟着标签平移。 */
    private val tagPaths = ArrayList<SmoothRoundRectPath>()

    fun tagPath(index: Int): SmoothRoundRectPath {
        while (tagPaths.size <= index) tagPaths += SmoothRoundRectPath()
        return tagPaths[index]
    }

    val solid: Float
    val dashed: PathEffect
    val dot: Float
    val dotCore: Float
    val padH: Float
    val padV: Float
    val crossRadius: Float
    val crossDot: Float
    val crossHit: Stroke
    val crossMiss: Stroke

    init {
        with(density) {
            solid = 4.dp.toPx()
            dashed = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 8.dp.toPx()))
            dot = 9.dp.toPx()
            dotCore = 2.5.dp.toPx()
            padH = 8.dp.toPx()
            padV = 3.dp.toPx()
            crossRadius = 14.dp.toPx()
            crossDot = 3.dp.toPx()
            val stroke = 3.dp.toPx()
            crossHit = Stroke(stroke)
            crossMiss = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())))
        }
    }
}

/** 把 [MeasureText] 拼成「1.42 m」。单位文字取自资源，拼接在绘制阶段做。 */
internal class ValueLabels(private val format: String, private val units: Map<MeasureUnit, String>) {
    fun of(text: MeasureText?): String? = text?.let { String.format(Locale.ROOT, format, it.number, units[it.unit].orEmpty()) }
}

@Composable
internal fun rememberValueLabels(): ValueLabels {
    val format = stringResource(R.string.armeasure_value_format)
    val m = stringResource(R.string.armeasure_unit_m)
    val cm = stringResource(R.string.armeasure_unit_cm)
    val m2 = stringResource(R.string.armeasure_unit_m2)
    val cm2 = stringResource(R.string.armeasure_unit_cm2)
    return remember(format, m, cm, m2, cm2) {
        ValueLabels(format, mapOf(MeasureUnit.M to m, MeasureUnit.CM to cm, MeasureUnit.M2 to m2, MeasureUnit.CM2 to cm2))
    }
}

private fun DrawScope.drawMeasurement(
    s: ArFrameSnapshot,
    mode: MeasureMode,
    line: Color,
    ink: Color,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
    labels: ValueLabels,
    tools: ArDrawTools,
) {
    if (s.width <= 0 || s.height <= 0) return
    val w = s.width.toFloat()
    val h = s.height.toFloat()
    // 快照按 GL 画面的像素算；画布和 GL 画面铺满同一个框，按比例换算以防万一
    val sx = size.width / w
    val sy = size.height / h
    fun point(p: Vec3): Offset? = ArMath.project(s.viewProj, p, w, h)?.let { Offset(it.x * sx, it.y * sy) }
    fun segment(a: Vec3, b: Vec3): Pair<Offset, Offset>? =
        ArMath.projectSegment(s.viewProj, a, b, w, h)?.let { (p, q) -> Offset(p.x * sx, p.y * sy) to Offset(q.x * sx, q.y * sy) }

    val points = s.points
    val live = s.hit?.position
    val solid = tools.solid
    val dashed = tools.dashed
    val tags = ArrayList<Pair<Offset, String>>()
    fun tag(p: Offset, q: Offset, a: Vec3, b: Vec3) {
        val value = Measure.segmentValue(mode, a, b)
        val text = labels.of(MeasureFormat.length(value)) ?: return
        tags += Offset((p.x + q.x) / 2f, (p.y + q.y) / 2f) to text
    }

    // 面积：多边形（含准星）淡淡地填上
    if (mode == MeasureMode.AREA) {
        val vertices = if (live != null) points + live else points
        if (vertices.size >= 3) {
            val projected = vertices.map { point(it) }
            if (projected.all { it != null }) {
                val path = tools.area.apply {
                    rewind()
                    projected.forEachIndexed { i, o -> if (i == 0) moveTo(o!!.x, o.y) else lineTo(o!!.x, o.y) }
                    close()
                }
                drawPath(path, line.copy(alpha = AREA_FILL_ALPHA))
            }
        }
    }
    // 已放下的各段
    points.zipWithNext { a, b ->
        segment(a, b)?.let { (p, q) ->
            drawLine(line, p, q, solid, StrokeCap.Round)
            tag(p, q, a, b)
        }
    }
    // 面积：闭合边（没有准星命中时从最后一点连回起点）
    if (mode == MeasureMode.AREA && points.size >= 3 && live == null) {
        segment(points.last(), points.first())?.let { (p, q) ->
            drawLine(line, p, q, solid * 0.75f, StrokeCap.Round, dashed)
            tag(p, q, points.last(), points.first())
        }
    }
    // 预览：最后一点到准星（还没放下）
    if (live != null && points.isNotEmpty()) {
        segment(points.last(), live)?.let { (p, q) ->
            drawLine(line, p, q, solid * 0.75f, StrokeCap.Round, dashed)
            tag(p, q, points.last(), live)
        }
        if (mode == MeasureMode.AREA && points.size >= 2) {
            segment(live, points.first())?.let { (p, q) -> drawLine(line, p, q, solid * 0.5f, StrokeCap.Round, dashed) }
        }
    }
    points.forEach { p ->
        point(p)?.let {
            drawCircle(line, tools.dot, it)
            drawCircle(ink, tools.dotCore, it)
        }
    }
    val padH = tools.padH
    val padV = tools.padV
    tags.forEachIndexed { i, (center, text) ->
        val layout = measurer.measure(text, labelStyle)
        val bw = layout.size.width + padH * 2
        val bh = layout.size.height + padV * 2
        val topLeft = Offset(center.x - bw / 2f, center.y - bh / 2f)
        // 胶囊底在原点建好再平移过去：标签每帧都跟着相机动，尺寸不变就不用重算路径
        translate(topLeft.x, topLeft.y) { drawSmoothRoundRect(tools.tagPath(i), line, size = Size(bw, bh), cornerRadius = bh / 2f) }
        drawText(layout, topLeft = Offset(topLeft.x + padH, topLeft.y + padV))
    }
}

/** 屏幕中心的准星：有命中时实线圆加圆心点，没有命中时半透明虚线圆。 */
private fun DrawScope.drawCrosshair(color: Color, hit: Boolean, tools: ArDrawTools) {
    val r = tools.crossRadius
    if (hit) {
        drawCircle(color, r, center, style = tools.crossHit)
        drawCircle(color, tools.crossDot, center)
    } else {
        drawCircle(
            color.copy(alpha = NO_HIT_ALPHA),
            r,
            center,
            style = tools.crossMiss,
        )
    }
}

private fun Color.toGl(): FloatArray = floatArrayOf(red, green, blue, alpha)

private const val TAG = "ArMeasure"
private const val AREA_FILL_ALPHA = 0.22f
private const val NO_HIT_ALPHA = 0.55f
