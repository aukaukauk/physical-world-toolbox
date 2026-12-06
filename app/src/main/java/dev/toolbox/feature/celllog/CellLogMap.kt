package dev.toolbox.feature.celllog

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.ceil
import kotlin.math.floor

/**
 * 足迹图：没有地图底图（应用没有联网权限），只有对齐原点的网格。每个小区一个实心圆点，
 * 高亮的（选中的、现在连着的）画成白底描边的空心圆，当前位置画一个小十字。
 *
 * @param description 整张图的读屏描述。
 * @param emptyText 一个点都没有时居中写的话；null 不写。
 */
@Composable
internal fun FootprintMap(map: CellLogMap, description: String, emptyText: String?) {
    val colors = ToolboxTheme.colors
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio((CellLogViewport.WIDTH / CellLogViewport.HEIGHT).toFloat()),
    ) {
        Canvas(
            Modifier
                .matchParentSize()
                .clipToBounds()
                .clearAndSetSemantics { contentDescription = description },
        ) {
            val viewport = map.viewport
            val s = (size.width / CellLogViewport.WIDTH).toFloat()
            val pxPerMeter = s / viewport.metersPerUnit
            val cx = size.width / 2
            val cy = size.height / 2
            fun x(east: Double) = (cx + (east - viewport.centerEast) * pxPerMeter).toFloat()
            fun y(north: Double) = (cy - (north - viewport.centerNorth) * pxPerMeter).toFloat()

            // 网格：对齐原点的整数倍
            val halfE = cx / pxPerMeter
            val halfN = cy / pxPerMeter
            val step = viewport.gridStep
            val gridWidth = 1.5f * s
            for (k in floor((viewport.centerEast - halfE) / step).toInt()..ceil((viewport.centerEast + halfE) / step).toInt()) {
                val gx = x(k * step)
                drawLine(colors.guide, Offset(gx, 0f), Offset(gx, size.height), gridWidth)
            }
            for (k in floor((viewport.centerNorth - halfN) / step).toInt()..ceil((viewport.centerNorth + halfN) / step).toInt()) {
                val gy = y(k * step)
                drawLine(colors.guide, Offset(0f, gy), Offset(size.width, gy), gridWidth)
            }

            // 先画普通的点，高亮的压在上面
            for (dot in map.dots) {
                if (!dot.highlight) drawCircle(colors.ink, DOT_RADIUS * s, Offset(x(dot.at.east), y(dot.at.north)))
            }
            for (dot in map.dots) {
                if (!dot.highlight) continue
                val c = Offset(x(dot.at.east), y(dot.at.north))
                drawCircle(colors.card, RING_RADIUS * s, c)
                drawCircle(colors.ink, RING_RADIUS * s, c, style = Stroke(width = RING_STROKE * s))
            }
            map.here?.let { here ->
                val c = Offset(x(here.east), y(here.north))
                val arm = CROSS_ARM * s
                val width = CROSS_STROKE * s
                drawLine(colors.ink, Offset(c.x - arm, c.y), Offset(c.x + arm, c.y), width)
                drawLine(colors.ink, Offset(c.x, c.y - arm), Offset(c.x, c.y + arm), width)
            }
        }
        if (map.dots.isEmpty() && emptyText != null) {
            // 垫一块卡片色的胶囊底：网格线正好经过中间，不垫的话横线从字中间穿过
            Text(
                emptyText,
                style = ToolboxTheme.typography.note,
                color = colors.inkSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(colors.card, ToolboxTheme.shapes.pill)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .clearAndSetSemantics {},
            )
        }
    }
}

/** 圆点、空心圆、十字的尺寸（设计单位）。 */
private const val DOT_RADIUS = 5f
private const val RING_RADIUS = 7f
private const val RING_STROKE = 3f
private const val CROSS_ARM = 7f
private const val CROSS_STROKE = 2.5f
