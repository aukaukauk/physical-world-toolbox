package dev.toolbox.feature.barcode

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.toolbox.ui.components.FullPanel
import kotlin.math.ceil

/**
 * 模块阵：`true` = 黑。一维码 [height] = 1。不含静区。
 * 生成后不再改（[cells] 不外传给会改它的地方），所以标成不可变，界面可以跳过重组。
 */
@Immutable
class ModuleGrid(val width: Int, val height: Int, val cells: BooleanArray) {
    init {
        require(width > 0 && height > 0 && cells.size == width * height) { "bad grid size" }
    }

    operator fun get(x: Int, y: Int): Boolean = cells[y * width + x]
}

/**
 * 画一个码：先整块涂 [background]，再把每行连续的黑模块合成一个矩形画。模块宽按整数像素取（[BarcodeLayout.place]），
 * 放不下一像素时退回小数宽度。
 *
 * 模块写死成 [Color.Black]，底色默认 [Color.White]，不跟主题：扫码要最大对比。
 * 条码生成的预览直接画在分类色的主读数区上，传透明底。全屏的那一份见 [CarriedCode]。
 */
@Composable
internal fun ModuleGridCanvas(
    grid: ModuleGrid,
    quiet: Int,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    background: Color = Color.White,
) {
    val qr = rememberQr(grid)
    val semantics = if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier
    Canvas(modifier.then(semantics)) {
        if (background != Color.Transparent) drawRect(background)
        drawModules(grid, BarcodeLayout.place(grid, quiet, size.width, size.height, alongLongEdge = false), qr)
    }
}

/**
 * 全屏的码，盖满整屏的一层。从面板上那一份的位置连着走过来、边走边放大（一维码还要转成竖的），收回时原路回去，中间不淡出淡入。
 * 停下以后按整数像素画，和 [ModuleGridCanvas] 一样；途中画的是同一个码录成的一张图，缩放时格子之间不会闪出细缝。
 *
 * @param spot 面板上放码的那一块，途中从它出发；它不在了就直接在全屏的位置上。
 * @param area 码能用的地方（让开开孔和四周的留白以后）离整屏四边多远。
 * @param maxModulePx 限制一维码线宽；[barLengthPx] 是一维码条的长度，null 时铺满另一个方向。
 */
@Composable
internal fun CarriedCode(
    grid: ModuleGrid,
    quiet: Int,
    panel: FullPanel,
    spot: () -> LayoutCoordinates?,
    area: PaddingValues,
    contentDescription: String?,
    maxModulePx: Int,
    barLengthPx: Float?,
) {
    val self = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val qr = rememberQr(grid)
    Spacer(
        Modifier
            .fillMaxSize()
            .onPlaced { self[0] = it }
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .drawWithCache {
                val left = area.calculateLeftPadding(layoutDirection).toPx()
                val top = area.calculateTopPadding().toPx()
                val width = size.width - left - area.calculateRightPadding(layoutDirection).toPx()
                val height = size.height - top - area.calculateBottomPadding().toPx()
                val place = BarcodeLayout.place(grid, quiet, width, height, alongLongEdge = true, maxModulePx, barLengthPx)
                val end = CodeSpot.of(grid, place, left, top)
                val flat = BarcodeLayout.Placement(place.cell, 0f, 0f, vertical = false, place.barLength)
                val picture = obtainGraphicsLayer().apply {
                    compositingStrategy = CompositingStrategy.Offscreen
                    record(size = IntSize(ceil(end.along).toInt(), ceil(end.across).toInt())) { drawModules(grid, flat) }
                }
                onDrawBehind {
                    val progress = panel.grown
                    if (progress >= 1f) {
                        translate(left, top) { drawModules(grid, place, qr) }
                        return@onDrawBehind
                    }
                    val start = startOf(grid, quiet, self[0], spot())
                    val frame = panel.frame(self[0], size)
                    val now = (start?.towards(end, progress) ?: end).within(frame.width, frame.height)
                    withTransform({
                        translate(now.centerX, now.centerY)
                        rotate(now.turn, Offset.Zero)
                        scale(now.along / end.along, now.across / end.across, Offset.Zero)
                        translate(-end.along / 2, -end.across / 2)
                    }) { drawLayer(picture) }
                }
            },
    )
}

/** 面板上的那一份在哪，坐标是 [layer] 的。 */
private fun startOf(grid: ModuleGrid, quiet: Int, layer: LayoutCoordinates?, spot: LayoutCoordinates?): CodeSpot? {
    if (layer?.isAttached != true || spot?.isAttached != true) return null
    val box = layer.localBoundingBoxOf(spot, clipBounds = false)
    if (box.width <= 0f || box.height <= 0f) return null
    return CodeSpot.of(grid, BarcodeLayout.place(grid, quiet, box.width, box.height, alongLongEdge = false), box.left, box.top)
}

/** 模块按整数像素放大时，每模块一像素就能完整表示原图。未显示、太小或一维的码不用建图。 */
@Composable
private fun rememberQr(grid: ModuleGrid): Lazy<ImageBitmap>? = remember(grid) {
    if (grid.height <= 1) null else lazy(LazyThreadSafetyMode.NONE) {
        val pixels = IntArray(grid.cells.size) { if (grid.cells[it]) android.graphics.Color.BLACK else 0 }
        Bitmap.createBitmap(pixels, grid.width, grid.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}

/** 整数像素的二维码用最近邻，过渡中录制的图层、小数宽度和条码均逐行画。 */
private fun DrawScope.drawModules(grid: ModuleGrid, p: BarcodeLayout.Placement, qr: Lazy<ImageBitmap>? = null) {
    if (qr != null && p.cell >= 1f) {
        drawImage(
            image = qr.value,
            dstOffset = IntOffset(p.originX.toInt(), p.originY.toInt()),
            dstSize = IntSize(grid.width * p.cell.toInt(), grid.height * p.cell.toInt()),
            filterQuality = FilterQuality.None,
        )
        return
    }
    for (y in 0 until grid.height) {
        var x = 0
        while (x < grid.width) {
            if (!grid[x, y]) {
                x++
                continue
            }
            val start = x
            while (x < grid.width && grid[x, y]) x++
            val along = start * p.cell
            val run = (x - start) * p.cell
            when {
                grid.height > 1 -> drawRect(Color.Black, Offset(p.originX + along, p.originY + y * p.cell), Size(run, p.cell))
                p.vertical -> drawRect(Color.Black, Offset(p.originX, p.originY + along), Size(p.barLength, run))
                else -> drawRect(Color.Black, Offset(p.originX + along, p.originY), Size(run, p.barLength))
            }
        }
    }
}
