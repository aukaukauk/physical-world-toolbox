package dev.toolbox.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints

/**
 * 把内容转 90°（顺时针）铺满：按交换了宽高的尺寸量内容，再转过来放回原来的框里，把手机横过来看。
 * 框本来就是横的（手机已经转成横屏）时不转。
 *
 * 不转 Activity，所以进出全屏不会重建页面，正在读的传感器、正在录的也不会断。
 */
fun Modifier.sideways(): Modifier = layout { measurable, constraints ->
    val w = constraints.maxWidth
    val h = constraints.maxHeight
    if (w >= h) {
        val placeable = measurable.measure(Constraints.fixed(w, h))
        return@layout layout(w, h) { placeable.place(0, 0) }
    }
    val placeable = measurable.measure(Constraints.fixed(h, w))
    layout(w, h) {
        placeable.placeWithLayer((w - h) / 2, (h - w) / 2) { rotationZ = 90f }
    }
}
