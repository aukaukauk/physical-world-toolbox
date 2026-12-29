package dev.toolbox.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 数据源图标，给数据源列表行（[DataSourceRow] 的 icon 参数）和以后的数据源页头部用。
 *
 * v2 稿的数据源列表每行只有一个分类色圆点，没有逐个数据源的图标；这一套是按稿里的线条语言补画的：
 * 画布 24 × 24、线宽 2.2、圆头圆角，和底部导航的图标一个粗细。按 20 dp 显示。
 * 页面里按数据源取图标用 `DataSourceId.icon`（`ui/CategoryStyle.kt`）。
 */
object SourceIcons {
    private const val W = 2.2f

    /** 加速度计：带箭头的三根坐标轴。 */
    val Accelerometer: ImageVector by lazy {
        icon("SourceAccelerometer", dx = 0.6f, dy = -0.6f) {
            stroke(W) {
                moveTo(8f, 16f); lineTo(8f, 4f)
                moveTo(5f, 7f); lineTo(8f, 4f); lineTo(11f, 7f)
                moveTo(8f, 16f); lineTo(20f, 16f)
                moveTo(17f, 13f); lineTo(20f, 16f); lineTo(17f, 19f)
                moveTo(8f, 16f); lineTo(4f, 20f)
            }
        }
    }

    /** 线性加速度：向右的箭头，后面拖两道速度线。 */
    val LinearAcceleration: ImageVector by lazy {
        icon("SourceLinearAcceleration", dx = 0.74f) {
            stroke(W) {
                moveTo(8f, 12f); lineTo(20f, 12f)
                moveTo(15f, 7f); lineTo(20f, 12f); lineTo(15f, 17f)
                moveTo(3f, 8f); lineTo(8f, 8f)
                moveTo(3f, 16f); lineTo(8f, 16f)
            }
        }
    }

    /** 重力：向下的箭头落到地面线上。 */
    val Gravity: ImageVector by lazy {
        icon("SourceGravity", dy = -0.44f) {
            stroke(W) {
                moveTo(12f, 3f); lineTo(12f, 15f)
                moveTo(7f, 10f); lineTo(12f, 15f); lineTo(17f, 10f)
                moveTo(4f, 20f); lineTo(20f, 20f)
            }
        }
    }

    /** 陀螺仪：带箭头的旋转弧，中心一个点。点和圆弧的圆心在画布正中，翘出去的箭头不算（按外框居中的话点会偏下）。 */
    val Gyroscope: ImageVector by lazy {
        icon("SourceGyroscope") {
            fill { circle(12f, 12f, 2.2f) }
            stroke(W) {
                moveTo(19.5f, 12f)
                arcTo(7.5f, 7.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 12f, y1 = 4.5f)
                moveTo(15f, 2.5f); lineTo(12f, 4.5f); lineTo(14.5f, 7.5f)
            }
        }
    }

    /** 旋转向量：球面加一条赤道和一条经线。 */
    val RotationVector: ImageVector by lazy {
        icon("SourceRotationVector") {
            stroke(W) {
                circle(12f, 12f, 8.5f)
                oval(12f, 12f, 8.5f, 3.2f)
                moveTo(12f, 3.5f); lineTo(12f, 20.5f)
            }
        }
    }

    /** 磁力计：马蹄形磁铁。 */
    val MagneticField: ImageVector by lazy {
        icon("SourceMagneticField", dy = 1.64f) {
            stroke(W) {
                moveTo(6f, 4f)
                lineTo(6f, 12f)
                arcTo(6f, 6f, 0f, isMoreThanHalf = false, isPositiveArc = false, x1 = 18f, y1 = 12f)
                lineTo(18f, 4f)
                moveTo(6f, 8f); lineTo(9f, 8f)
                moveTo(15f, 8f); lineTo(18f, 8f)
            }
        }
    }

    /** 光线：小太阳，八根光线。 */
    val Light: ImageVector by lazy {
        icon("SourceLight") {
            fill { circle(12f, 12f, 3.6f) }
            stroke(W) {
                val rays = listOf(0f to -1f, 0.707f to -0.707f, 1f to 0f, 0.707f to 0.707f, 0f to 1f, -0.707f to 0.707f, -1f to 0f, -0.707f to -0.707f)
                rays.forEach { (dx, dy) ->
                    moveTo(12f + dx * 6.5f, 12f + dy * 6.5f)
                    lineTo(12f + dx * 9f, 12f + dy * 9f)
                }
            }
        }
    }

    /** 气压计：表盘弧加一根指针。 */
    val Pressure: ImageVector by lazy {
        icon("SourcePressure", dy = -1.37f) {
            fill { circle(12f, 14f, 2f) }
            stroke(W) {
                moveTo(4.5f, 18.5f)
                arcTo(8.5f, 8.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = 19.5f, y1 = 18.5f)
                moveTo(12f, 14f); lineTo(16f, 9.5f)
            }
        }
    }

    /** 距离传感器：角落里的一点向外发出两道弧。 */
    val Proximity: ImageVector by lazy {
        icon("SourceProximity", dx = 0.14f, dy = -0.14f) {
            fill { circle(6f, 18f, 2.2f) }
            stroke(W) {
                moveTo(6f, 11f)
                arcTo(7f, 7f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 13f, y1 = 18f)
                moveTo(6f, 5f)
                arcTo(13f, 13f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 19f, y1 = 18f)
            }
        }
    }

    /** 麦克风：胶囊、托架和支杆。 */
    val Microphone: ImageVector by lazy {
        icon("SourceMicrophone") {
            stroke(W) {
                roundRect(9f, 3f, 6f, 11f, 3f)
                moveTo(5.5f, 11f)
                arcTo(6.5f, 6.5f, 0f, isMoreThanHalf = false, isPositiveArc = false, x1 = 18.5f, y1 = 11f)
                moveTo(12f, 17.5f); lineTo(12f, 21f)
            }
        }
    }

    /** GNSS：卫星，两块太阳能板夹着本体。 */
    val Gnss: ImageVector by lazy {
        icon("SourceGnss") {
            stroke(W) {
                roundRect(2.5f, 9f, 5.5f, 6f, 1f)
                roundRect(16f, 9f, 5.5f, 6f, 1f)
                moveTo(8f, 12f); lineTo(16f, 12f)
            }
            fill { circle(12f, 12f, 2.6f) }
        }
    }

    /** 蜂窝：由低到高四根信号柱。 */
    val Cellular: ImageVector by lazy {
        icon("SourceCellular", dx = -0.5f) {
            stroke(2.4f) {
                moveTo(5f, 19f); lineTo(5f, 16f)
                moveTo(10f, 19f); lineTo(10f, 12.5f)
                moveTo(15f, 19f); lineTo(15f, 9f)
                moveTo(20f, 19f); lineTo(20f, 5f)
            }
        }
    }

    /** Wi-Fi：三道弧加一个点。 */
    val Wifi: ImageVector by lazy {
        icon("SourceWifi", dy = 0.8f) {
            fill { circle(12f, 19f, 1.8f) }
            stroke(W) {
                moveTo(8.8f, 15.2f)
                arcTo(4.5f, 4.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 15.2f, y1 = 15.2f)
                moveTo(5.6f, 12f)
                arcTo(9f, 9f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 18.4f, y1 = 12f)
                moveTo(2.5f, 8.8f)
                arcTo(13.5f, 13.5f, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = 21.5f, y1 = 8.8f)
            }
        }
    }

    /** 蓝牙：符文形。 */
    val Bluetooth: ImageVector by lazy {
        icon("SourceBluetooth", dx = 0.13f) {
            stroke(W) {
                moveTo(6.5f, 7.5f)
                lineTo(17f, 16.5f)
                lineTo(12f, 21f)
                lineTo(12f, 3f)
                lineTo(17f, 7.5f)
                lineTo(6.5f, 16.5f)
            }
        }
    }

    /** 计步器：两只脚印。 */
    val StepCounter: ImageVector by lazy {
        icon("SourceStepCounter", dy = 0.5f) {
            fill {
                oval(8.5f, 8f, 3f, 4.5f)
                oval(15.5f, 15f, 3f, 4.5f)
            }
        }
    }

    /** 电池：横放的电池加正极。 */
    val Battery: ImageVector by lazy {
        icon("SourceBattery") {
            stroke(W) {
                roundRect(3f, 7f, 15f, 10f, 2.5f)
                moveTo(21f, 10.5f); lineTo(21f, 13.5f)
            }
            fill { roundRect(5.8f, 9.8f, 6f, 4.4f, 1f) }
        }
    }

    /** 通用传感器 / 厂商私有：芯片加引脚。没有专门图标的数据源都用它。 */
    val Sensor: ImageVector by lazy {
        icon("SourceSensor") {
            stroke(W) {
                roundRect(6f, 6f, 12f, 12f, 2.5f)
                moveTo(9.5f, 2.5f); lineTo(9.5f, 6f)
                moveTo(14.5f, 2.5f); lineTo(14.5f, 6f)
                moveTo(9.5f, 18f); lineTo(9.5f, 21.5f)
                moveTo(14.5f, 18f); lineTo(14.5f, 21.5f)
                moveTo(2.5f, 9.5f); lineTo(6f, 9.5f)
                moveTo(2.5f, 14.5f); lineTo(6f, 14.5f)
                moveTo(18f, 9.5f); lineTo(21.5f, 9.5f)
                moveTo(18f, 14.5f); lineTo(21.5f, 14.5f)
            }
        }
    }

    /** 全部图标，组件展示页和预览用。 */
    internal val all: List<Pair<String, ImageVector>>
        get() = listOf(
            "加速度计" to Accelerometer, "线性加速度" to LinearAcceleration, "重力" to Gravity,
            "陀螺仪" to Gyroscope, "旋转向量" to RotationVector, "磁力计" to MagneticField,
            "光线" to Light, "气压计" to Pressure, "距离" to Proximity, "麦克风" to Microphone,
            "GNSS" to Gnss, "蜂窝" to Cellular, "Wi-Fi" to Wifi, "蓝牙" to Bluetooth,
            "计步" to StepCounter, "电池" to Battery, "通用" to Sensor,
        )
}

@Preview(name = "数据源图标", backgroundColor = 0xFFF4F2EE, showBackground = true, widthDp = 360)
@Composable
private fun SourceIconsPreview() {
    ToolboxTheme(reducedMotion = true) {
        FlowRow(
            Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SourceIcons.all.forEach { (name, icon) ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier
                            .background(ToolboxTheme.colors.card, ToolboxTheme.shapes.row)
                            .padding(10.dp),
                    ) {
                        Icon(icon, null, tint = ToolboxTheme.colors.ink, modifier = Modifier.size(24.dp))
                    }
                    Text(name, style = ToolboxTheme.typography.labelSmall, color = ToolboxTheme.colors.inkSecondary)
                }
            }
        }
    }
}
