package dev.toolbox.feature.inputtest

import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 手柄，正面看。按着的键、推出去的摇杆填深色，扳机按行程渐渐变深。
 * 轮廓取自 OpenGameArt 的「8th gen console vector gamepad collection」（CC0），重新描线上色。
 *
 * @param pose 现在的样子，画的时候才读：推摇杆时每帧都变，只重画这一张图。
 */
@Composable
internal fun GamepadDrawing(pose: () -> PadPose, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val base = Category.DEVICE.color.container
    val pale = lerp(base, colors.card, 0.5f)
    val well = lerp(colors.card, base, 0.55f)
    // 两边握把的弧线比画布宽出一点
    LiveCanvas(modifier.fillMaxWidth().aspectRatio(PAD_WIDTH / PAD_HEIGHT), bleed = 16.dp) {
        val now = pose()
        val k = size.width / PAD_WIDTH
        scale(k, k, Offset.Zero) {
            translate(-PAD_LEFT, -PAD_TOP) {
                val outline = Stroke(3.dp.toPx() / k, join = StrokeJoin.Round)
                val thin = Stroke(2.5.dp.toPx() / k, join = StrokeJoin.Round)
                fun on(code: Int) = code in now.pressed
                fun part(path: Path, color: Color, stroke: Stroke = outline) {
                    drawPath(path, color)
                    drawPath(path, colors.ink, style = stroke)
                }
                part(PadPaths.leftTrigger, lerp(pale, colors.inkFill, now.leftTrigger))
                part(PadPaths.rightTrigger, lerp(pale, colors.inkFill, now.rightTrigger))
                part(PadPaths.leftBumper, if (on(KeyEvent.KEYCODE_BUTTON_L1)) colors.inkFill else pale)
                part(PadPaths.rightBumper, if (on(KeyEvent.KEYCODE_BUTTON_R1)) colors.inkFill else pale)
                part(PadPaths.body, colors.card)
                part(PadPaths.top, base)

                fun ring(center: Offset, radius: Float, pressed: Boolean) {
                    if (pressed) drawCircle(colors.inkFill, radius, center)
                    drawCircle(colors.ink, radius, center, style = thin)
                }
                ring(GUIDE, 34f, on(KeyEvent.KEYCODE_BUTTON_MODE))
                ring(SELECT, 24f, on(KeyEvent.KEYCODE_BUTTON_SELECT))
                ring(START, 24f, on(KeyEvent.KEYCODE_BUTTON_START))
                for (face in FACE_BUTTONS) {
                    ring(face.center, 50f, on(face.code))
                    drawPath(face.letter, if (on(face.code)) colors.onInk else colors.ink)
                }

                stick(LEFT_STICK, now.left, well, colors.card, colors.inkFill, colors.ink, thin)
                stick(RIGHT_STICK, now.right, well, colors.card, colors.inkFill, colors.ink, thin)

                drawPath(PadPaths.dpad, well)
                for ((code, corner, arm) in DPAD_ARMS) if (on(code)) drawRect(colors.inkFill, corner, arm)
                drawPath(PadPaths.dpad, colors.ink, style = thin)
            }
        }
    }
}

private fun DrawScope.stick(center: Offset, pose: StickPose, well: Color, idle: Color, active: Color, ink: Color, stroke: Stroke) {
    drawCircle(well, 106f, center)
    drawCircle(ink, 106f, center, style = stroke)
    val knob = center + Offset(pose.x, pose.y) * STICK_TRAVEL
    drawCircle(if (pose.active) active else idle, 70f, knob)
    drawCircle(ink, 70f, knob, style = stroke)
}

/** 键盘的主键区。正按着的键填深色，按过的浅一些。 */
@Composable
internal fun KeyboardDrawing(pressed: Set<Int>, seen: Set<Int>, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val idle = lerp(colors.card, Category.DEVICE.color.container, 0.4f)
    val used = lerp(colors.card, colors.inkFill, 0.35f)
    Canvas(modifier.fillMaxWidth().aspectRatio(320f / 126f)) {
        val u = size.width / 320f
        val corner = Offset(1.5f * u, 1.5f * u)
        val board = Size(317f * u, 123f * u)
        val radius = CornerRadius(16f * u)
        drawRoundRect(colors.card, corner, board, radius)
        drawRoundRect(colors.ink, corner, board, radius, style = Stroke(3.dp.toPx()))
        val unit = 296f / KeyboardLayout.ROW_UNITS
        KeyboardLayout.rows.forEachIndexed { r, row ->
            var x = 12f
            for (cap in row) {
                val color = when (cap.code) {
                    in pressed -> colors.inkFill
                    in seen -> used
                    else -> idle
                }
                drawRoundRect(
                    color,
                    Offset((x + 1.4f) * u, (13.6f + r * 20.6f) * u),
                    Size((cap.units * unit - 2.8f) * u, 17.4f * u),
                    CornerRadius(5f * u),
                )
                x += cap.units * unit
            }
        }
    }
}

// 下面的坐标都是原图的坐标

private const val PAD_LEFT = 317f
private const val PAD_TOP = 528f
private const val PAD_WIDTH = 1420f
private const val PAD_HEIGHT = 1130f
private const val STICK_TRAVEL = 40f

private val LEFT_STICK = Offset(653.5f, 837.5f)
private val RIGHT_STICK = Offset(1210.5f, 1125.5f)
private val GUIDE = Offset(1027.5f, 660f)
private val SELECT = Offset(923.5f, 837.5f)
private val START = Offset(1137.5f, 837.5f)

private class FaceButton(val code: Int, val center: Offset, val letter: Path)

private val FACE_BUTTONS = listOf(
    FaceButton(KeyEvent.KEYCODE_BUTTON_A, Offset(1408.5f, 940.5f), PadPaths.letterA),
    FaceButton(KeyEvent.KEYCODE_BUTTON_B, Offset(1512.5f, 837.5f), PadPaths.letterB),
    FaceButton(KeyEvent.KEYCODE_BUTTON_X, Offset(1304.5f, 837.5f), PadPaths.letterX),
    FaceButton(KeyEvent.KEYCODE_BUTTON_Y, Offset(1408.5f, 738.5f), PadPaths.letterY),
)

private val DPAD_ARMS = listOf(
    Triple(KeyEvent.KEYCODE_DPAD_LEFT, Offset(724.5f, 1082.5f), Size(78f, 64f)),
    Triple(KeyEvent.KEYCODE_DPAD_RIGHT, Offset(866.5f, 1082.5f), Size(78f, 64f)),
    Triple(KeyEvent.KEYCODE_DPAD_UP, Offset(802.5f, 1004.5f), Size(64f, 78f)),
    Triple(KeyEvent.KEYCODE_DPAD_DOWN, Offset(802.5f, 1146.5f), Size(64f, 78f)),
)

private object PadPaths {
    val leftTrigger = path(
        "M646.841 561.291c-6.836,-13.267 -13.71,-27.035 -19.341,-24.791 -23.442,-2.47 -51.738,13.529 -82,37 " +
            "-12.07,15.464 -19.594,33.672 -25.148,53.071 7.977,-13.824 18.396,-24.499 34.986,-30.019 23.271,-9.871 " +
            "55.969,-19.759 91.503,-35.261z",
    )
    val rightTrigger = path(
        "M1408.16 561.291c6.835,-13.267 13.71,-27.035 19.34,-24.791 23.442,-2.47 51.739,13.529 82,37 12.07,15.464 " +
            "19.594,33.672 25.149,53.071 -7.978,-13.824 -18.397,-24.499 -34.987,-30.019 -23.27,-9.871 -55.968,-19.759 " +
            "-91.502,-35.261z",
    )
    val leftBumper = path(
        "M845.501 573.5c-152.12,-51.86 -134.467,-33.154 -287.001,22 -28.5,12.5 -44.325,37.262 -56.146,60.955 " +
            "72.715,-15.652 145.431,-31.303 218.146,-46.955 19.657,-3.415 46.619,26.113 71.781,47.527 9.74,-23.509 " +
            "19.48,-47.018 29.22,-70.527 8,-4.333 15.999,-8.667 24,-13z",
    )
    val rightBumper = path(
        "M1209.5 573.5c152.119,-51.86 134.466,-33.154 287,22 28.5,12.5 44.326,37.262 56.146,60.955 -72.715," +
            "-15.652 -145.431,-31.303 -218.146,-46.955 -19.656,-3.415 -46.619,26.113 -71.781,47.527 -9.74,-23.509 " +
            "-19.479,-47.018 -29.219,-70.527 -8,-4.333 -16,-8.667 -24,-13z",
    )
    val body = path(
        "M1169.5 737.5c45.667,-38.333 83.333,-72.667 129,-111 17.721,-16.292 27.764,-18.325 36,-17 74.333,16 " +
            "148.667,32 223,48 21.544,7.396 34.369,31.51 47,56 60.416,193.717 127.677,383.857 149,598 5.803,175.234 " +
            "-49.643,275.848 -158,312 -54.36,-4.982 -121.818,-41.476 -272,-277 -4.5,-7 -11.5,-18.5 -33,-18 -176.565," +
            "-2.708 -349.435,-2.708 -525.999,0 -21.501,-0.5 -28.5,11 -33,18 -150.183,235.524 -217.641,272.018 " +
            "-272.001,277 -108.356,-36.152 -163.803,-136.766 -158,-312 21.324,-214.143 88.585,-404.283 149,-598 " +
            "12.631,-24.49 25.457,-48.604 47,-56 74.334,-16 148.667,-32 223,-48 8.236,-1.325 18.28,0.708 36,17 45.667," +
            "38.333 83.334,72.667 129,111 26.447,18.978 257.553,18.978 284,0z",
    )
    val top = path(
        "M1169.5 737.5c31.073,-26.824 62.146,-53.649 93.219,-80.473 -9.74,-23.509 -19.479,-47.018 -29.219,-70.527 " +
            "-8,-4.333 -16,-8.667 -24,-13 -122.218,1.91 -241.781,1.91 -363.999,0 -8.001,4.333 -16,8.667 -24,13 -9.74," +
            "23.509 -19.48,47.018 -29.22,70.527 31.073,26.824 62.146,53.649 93.219,80.473 30.017,19.994 253.983," +
            "19.994 284,0z",
    )
    val dpad = path(
        "M724.5,1146.5 L802.5,1146.5 L802.5,1224.5 L866.5,1224.5 L866.5,1146.5 L944.5,1146.5 L944.5,1082.5 L866.5," +
            "1082.5 L866.5,1004.5 L802.5,1004.5 L802.5,1082.5 L724.5,1082.5Z",
    )
    val letterA = path(
        "M1417.781 958.549l-18.601 0 -3.32 11.451 -13.774 0 19.03 -59 14.715 0 19.086 59 -13.775 0 -3.361 " +
            "-11.451zm-15.559 -10.539l12.516 0 -6.154 -21.133 -0.249 0 -6.113 21.133z",
    )
    val letterB = path(
        "M1489.708 867l0 -59 20.261 0c7.316,0 13.028,1.355 17.135,4.066 4.108,2.711 6.155,6.749 6.155,12.115 0," +
            "2.808 -0.65,5.297 -1.978,7.482 -1.327,2.185 -3.361,3.831 -6.127,4.938 3.458,0.788 6.017,2.365 7.663,4.73 " +
            "1.645,2.365 2.475,5.089 2.475,8.173 0,5.768 -1.936,10.124 -5.795,13.07 -3.859,2.946 -9.404,4.426 -16.61," +
            "4.426l-23.179 0zm13.733 -25.393l0 14.854 9.446 0c2.918,0 5.103,-0.581 6.555,-1.729 1.467,-1.148 2.2," +
            "-2.918 2.2,-5.311 0,-2.572 -0.636,-4.522 -1.895,-5.836 -1.245,-1.314 -3.278,-1.978 -6.099,-1.978l-10.207 " +
            "0zm0 -9.045l6.804 0c3.112,-0.055 5.436,-0.649 6.971,-1.797 1.549,-1.149 2.31,-2.822 2.31,-5.035 0,-2.503 " +
            "-0.775,-4.329 -2.352,-5.477 -1.562,-1.148 -3.969,-1.715 -7.205,-1.715l-6.528 0 0 14.024z",
    )
    val letterX = path(
        "M1304.189,827.902 L1313.926,808 L1329.72,808 L1312.819,837.251 L1331.02,867 L1314.41,867 L1304.355," +
            "846.697 L1294.314,867 L1278.506,867 L1295.85,837.251 L1278.949,808 L1294.633,808Z",
    )
    val letterY = path(
        "M1407.463,734.766 L1407.712,734.766 L1419.454,709 L1434.335,709 L1414.268,747.254 L1414.268,768 " +
            "L1400.617,768 L1400.617,746.563 L1380.964,709 L1395.763,709Z",
    )

    private fun path(data: String): Path = PathParser().parsePathString(data).toPath()
}
