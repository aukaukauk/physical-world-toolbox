package dev.toolbox.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.theme.ToolboxTheme

/** 设备的剪影。 */
enum class DeviceGlyph { SPEAKER, CAR, LAPTOP, SCREEN, PHONE, TABLET, HEADPHONES, WATCH, KEYBOARD, MOUSE, GAMEPAD, PRINTER, CAMERA, OTHER }

/**
 * 在边长 [side] 的方格里画一个设备的剪影，纯装饰。
 *
 * @param topLeft 方格的左上角。
 * @param ink 剪影的颜色。
 * @param hole 镂空处的颜色，和底色一样。
 */
fun DrawScope.deviceGlyph(glyph: DeviceGlyph, topLeft: Offset, side: Float, ink: Color, hole: Color) {
    fun at(x: Float, y: Float) = Offset(topLeft.x + x * side, topLeft.y + y * side)
    fun box(x: Float, y: Float, w: Float, h: Float, r: Float, color: Color = ink) =
        drawRoundRect(color, at(x, y), Size(w * side, h * side), CornerRadius(r * side))
    fun dot(x: Float, y: Float, r: Float, color: Color = ink) = drawCircle(color, r * side, at(x, y))
    fun shape(vararg points: Pair<Float, Float>, color: Color = ink) = drawPath(
        Path().apply {
            points.forEachIndexed { i, (x, y) -> at(x, y).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
            close()
        },
        color,
    )
    fun line(vararg points: Pair<Float, Float>, width: Float, color: Color) = drawPath(
        Path().apply { points.forEachIndexed { i, (x, y) -> at(x, y).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } } },
        color,
        style = Stroke(width * side, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
    when (glyph) {
        DeviceGlyph.SPEAKER -> {
            box(.24f, .06f, .52f, .88f, .12f)
            dot(.5f, .28f, .09f, hole)
            dot(.5f, .64f, .17f, hole)
        }
        DeviceGlyph.CAR -> {
            line(.22f to .48f, .33f to .23f, .67f to .23f, .78f to .48f, width = .07f, color = ink)
            box(.08f, .44f, .84f, .32f, .1f)
            box(.14f, .66f, .17f, .22f, .06f)
            box(.69f, .66f, .17f, .22f, .06f)
            dot(.24f, .6f, .055f, hole)
            dot(.76f, .6f, .055f, hole)
        }
        DeviceGlyph.LAPTOP -> {
            box(.14f, .18f, .72f, .5f, .08f)
            box(.2f, .24f, .6f, .38f, .04f, hole)
            box(.03f, .73f, .94f, .1f, .05f)
        }
        DeviceGlyph.SCREEN -> {
            box(.05f, .14f, .9f, .58f, .08f)
            box(.11f, .2f, .78f, .46f, .04f, hole)
            box(.28f, .79f, .44f, .08f, .04f)
        }
        DeviceGlyph.PHONE -> {
            box(.27f, .05f, .46f, .9f, .11f)
            box(.32f, .13f, .36f, .66f, .04f, hole)
            dot(.5f, .87f, .035f, hole)
        }
        DeviceGlyph.TABLET -> {
            box(.16f, .07f, .68f, .86f, .1f)
            box(.22f, .14f, .56f, .64f, .04f, hole)
            dot(.5f, .855f, .035f, hole)
        }
        DeviceGlyph.HEADPHONES -> {
            drawArc(
                ink, 180f, 180f, false,
                at(.14f, .14f), Size(.72f * side, .8f * side), style = Stroke(.09f * side),
            )
            box(.06f, .5f, .22f, .38f, .1f)
            box(.72f, .5f, .22f, .38f, .1f)
        }
        DeviceGlyph.WATCH -> {
            box(.33f, .04f, .34f, .92f, .08f)
            dot(.5f, .5f, .31f)
            dot(.5f, .5f, .22f, hole)
            line(.5f to .37f, .5f to .5f, .59f to .56f, width = .06f, color = ink)
        }
        DeviceGlyph.KEYBOARD -> {
            box(.03f, .24f, .94f, .52f, .1f)
            for (row in 0..1) for (key in 0..4) box(.12f + key * .16f, .33f + row * .14f, .1f, .08f, .025f, hole)
            box(.28f, .61f, .44f, .07f, .025f, hole)
        }
        DeviceGlyph.MOUSE -> {
            box(.25f, .08f, .5f, .84f, .25f)
            box(.465f, .2f, .07f, .2f, .035f, hole)
        }
        DeviceGlyph.GAMEPAD -> {
            box(.04f, .26f, .92f, .46f, .23f)
            shape(.08f to .5f, .4f to .6f, .2f to .84f)
            shape(.92f to .5f, .6f to .6f, .8f to .84f)
            box(.18f, .455f, .2f, .07f, .02f, hole)
            box(.245f, .39f, .07f, .2f, .02f, hole)
            dot(.68f, .53f, .045f, hole)
            dot(.79f, .43f, .045f, hole)
        }
        DeviceGlyph.PRINTER -> {
            box(.24f, .1f, .52f, .3f, .04f)
            box(.07f, .34f, .86f, .4f, .09f)
            box(.24f, .56f, .52f, .34f, .04f)
            box(.3f, .62f, .4f, .22f, .03f, hole)
            dot(.8f, .45f, .04f, hole)
        }
        DeviceGlyph.CAMERA -> {
            box(.32f, .16f, .36f, .24f, .07f)
            box(.05f, .27f, .9f, .57f, .11f)
            dot(.5f, .55f, .2f, hole)
            dot(.5f, .55f, .11f)
        }
        DeviceGlyph.OTHER -> {
            box(.18f, .06f, .64f, .88f, .3f)
            line(.36f to .36f, .63f to .63f, .5f to .77f, .5f to .23f, .63f to .37f, .36f to .64f, width = .065f, color = hole)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Preview(name = "设备剪影", widthDp = 360, heightDp = 340)
@Composable
private fun DeviceGlyphPreview() {
    ToolboxTheme(reducedMotion = true) {
        val pink = Category.WIRELESS.color.container
        val ink = ToolboxTheme.colors.ink
        FlowRow(Modifier.background(pink).padding(12.dp)) {
            DeviceGlyph.entries.forEach { glyph ->
                Canvas(Modifier.padding(8.dp).size(62.dp)) { deviceGlyph(glyph, Offset.Zero, size.width, ink, pink) }
            }
        }
    }
}
