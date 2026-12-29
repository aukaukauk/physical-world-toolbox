package dev.toolbox.feature.checkup

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import dev.toolbox.ui.components.circle
import dev.toolbox.ui.components.icon
import dev.toolbox.ui.components.roundRect

/** 体检页里数据源图标没有的那些硬件。画法和 `SourceIcons` 一样：24 × 24、线宽 2.2、圆头圆角。 */
internal object HardwareIcons {
    private const val W = 2.2f

    /** 扬声器：喇叭加两道声波。 */
    val Speaker: ImageVector by lazy {
        icon("HardwareSpeaker", dx = -0.21f) {
            stroke(W) {
                moveTo(3.5f, 9.5f); lineTo(7f, 9.5f); lineTo(12f, 5.2f); lineTo(12f, 18.8f); lineTo(7f, 14.5f); lineTo(3.5f, 14.5f)
                close()
                moveTo(15.8f, 9f)
                arcTo(4.4f, 4.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 15.8f, y1 = 15f)
                moveTo(18.6f, 6.2f)
                arcTo(8.4f, 8.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 18.6f, y1 = 17.8f)
            }
        }
    }

    /** 振动马达：手机两边各一道折线。 */
    val Vibrator: ImageVector by lazy {
        icon("HardwareVibrator") {
            stroke(W) {
                roundRect(8f, 4f, 8f, 16f, 2.2f)
                moveTo(3f, 8.5f); lineTo(4.8f, 10.8f); lineTo(3f, 13.2f); lineTo(4.8f, 15.5f)
                moveTo(21f, 8.5f); lineTo(19.2f, 10.8f); lineTo(21f, 13.2f); lineTo(19.2f, 15.5f)
            }
        }
    }

    val Camera: ImageVector by lazy {
        icon("HardwareCamera", dy = -0.63f) {
            stroke(W) {
                roundRect(3f, 7f, 18f, 12.5f, 3f)
                circle(12f, 13.2f, 3.3f)
                moveTo(8.6f, 7f); lineTo(10f, 4.5f); lineTo(14f, 4.5f); lineTo(15.4f, 7f)
            }
        }
    }

    /** 激光测距：两面墙之间一根双向箭头。 */
    val LaserRange: ImageVector by lazy {
        icon("HardwareLaserRange") {
            stroke(W) {
                moveTo(3f, 5f); lineTo(3f, 19f)
                moveTo(21f, 5f); lineTo(21f, 19f)
                spanArrow(6.8f, 17.2f, 12f, 3f)
            }
        }
    }

    /** NFC：一点向右发出三道弧。 */
    val Nfc: ImageVector by lazy {
        icon("HardwareNfc", dx = -0.25f) {
            stroke(W) {
                moveTo(5f, 9f)
                arcTo(6f, 6f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 5f, y1 = 15f)
                moveTo(10f, 6.2f)
                arcTo(11f, 11f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 10f, y1 = 17.8f)
                moveTo(15f, 3.4f)
                arcTo(16f, 16f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 15f, y1 = 20.6f)
            }
        }
    }

    /** 红外发射头：遥控器顶上两道弧。 */
    val Infrared: ImageVector by lazy {
        icon("HardwareInfrared", dy = 0.63f) {
            fill { circle(12f, 14f, 1.4f) }
            stroke(W) {
                roundRect(8f, 10f, 8f, 11.5f, 2.4f)
                moveTo(8.8f, 6.8f)
                arcTo(4.6f, 4.6f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 15.2f, y1 = 6.8f)
                moveTo(5.8f, 3.8f)
                arcTo(8.8f, 8.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 18.2f, y1 = 3.8f)
            }
        }
    }

    /** USB：正面看的 C 口。 */
    val Usb: ImageVector by lazy {
        icon("HardwareUsb") {
            stroke(W) {
                roundRect(2f, 7.4f, 20f, 9.2f, 4.6f)
                moveTo(7f, 12f); lineTo(17f, 12f)
            }
        }
    }

    /** Wi-Fi 测距：两道弧，下面一根双向箭头。 */
    val WifiRange: ImageVector by lazy {
        icon("HardwareWifiRange", dy = -1.52f) {
            fill { circle(12f, 12.6f, 1.6f) }
            stroke(W) {
                moveTo(4.8f, 7.4f)
                arcTo(10.4f, 10.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 19.2f, y1 = 7.4f)
                moveTo(8.2f, 9.8f)
                arcTo(5.4f, 5.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 15.8f, y1 = 9.8f)
                spanArrow(3.5f, 20.5f, 19f, 2.4f)
            }
        }
    }

    private fun PathBuilder.spanArrow(left: Float, right: Float, y: Float, head: Float) {
        moveTo(left, y); lineTo(right, y)
        moveTo(left + head, y - head); lineTo(left, y); lineTo(left + head, y + head)
        moveTo(right - head, y - head); lineTo(right, y); lineTo(right - head, y + head)
    }
}
