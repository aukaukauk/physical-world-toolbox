package dev.toolbox

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 环境验证用的临时首页：显示光线传感器的实时读数，确认编译、安装、读传感器整条链路是通的。
 * 工具框架搭好后会被替换掉。
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { HelloScreen() }
    }
}

private val Ink = Color(0xFF14181F)
private val InkSecondary = Color(0xFF4A5464)
private val Background = Color(0xFFF2F4F7)
private val LightAndColor = Color(0xFFFFD23F)

@Composable
private fun HelloScreen() {
    val lux = rememberLightLux()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Background)
            .safeDrawingPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("工具箱", fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = Ink)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(LightAndColor, RoundedCornerShape(36.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("光线传感器", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Ink)
            Text(
                text = lux?.let { "%.0f".format(it) } ?: "—",
                fontSize = 96.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
            )
            Text(
                text = if (lux == null) "这台手机没有光线传感器，或还没有读数" else "lux",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
            )
        }
        Text("环境验证页，框架搭好后替换", fontSize = 13.sp, color = InkSecondary)
    }
}

/** 订阅光线传感器，页面离开时自动注销。没有该传感器时一直返回 null。 */
@Composable
private fun rememberLightLux(): Float? {
    val context = LocalContext.current
    var lux by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(context) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = manager.getDefaultSensor(Sensor.TYPE_LIGHT)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                lux = event.values[0]
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        if (sensor != null) {
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose { manager.unregisterListener(listener) }
    }
    return lux
}
