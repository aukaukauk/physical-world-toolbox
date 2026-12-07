package dev.toolbox.feature.barcode

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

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
 * 条码生成的预览直接画在分类色的主读数区上，传透明底；全屏和屏幕传文件用白底。
 *
 * [alongLongEdge] 只对一维码有用：区域竖长时模块从上往下排，每个模块是一条横向的带（不转屏、不旋转画布）。
 * [maxModulePx] 限制一维码线宽；[barLengthPx] 是一维码条的长度，null 时铺满另一个方向。
 * 和屏幕传文件共用。
 */
@Composable
internal fun ModuleGridCanvas(
    grid: ModuleGrid,
    quiet: Int,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    alongLongEdge: Boolean = false,
    maxModulePx: Int = Int.MAX_VALUE,
    barLengthPx: Float? = null,
    background: Color = Color.White,
) {
    val semantics = if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription } else Modifier
    Canvas(modifier.then(semantics)) {
        if (background != Color.Transparent) drawRect(background)
        val p = BarcodeLayout.place(grid, quiet, size.width, size.height, alongLongEdge, maxModulePx, barLengthPx)
        if (grid.height == 1) {
            var x = 0
            while (x < grid.width) {
                if (!grid[x, 0]) {
                    x++
                    continue
                }
                val start = x
                while (x < grid.width && grid[x, 0]) x++
                val along = start * p.cell
                val run = (x - start) * p.cell
                if (p.vertical) {
                    drawRect(Color.Black, Offset(p.originX, p.originY + along), Size(p.barLength, run))
                } else {
                    drawRect(Color.Black, Offset(p.originX + along, p.originY), Size(run, p.barLength))
                }
            }
        } else {
            for (y in 0 until grid.height) {
                var x = 0
                while (x < grid.width) {
                    if (!grid[x, y]) {
                        x++
                        continue
                    }
                    val start = x
                    while (x < grid.width && grid[x, y]) x++
                    drawRect(
                        Color.Black,
                        Offset(p.originX + start * p.cell, p.originY + y * p.cell),
                        Size((x - start) * p.cell, p.cell),
                    )
                }
            }
        }
    }
}
