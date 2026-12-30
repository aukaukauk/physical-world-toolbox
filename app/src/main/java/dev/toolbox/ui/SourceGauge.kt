package dev.toolbox.ui

import android.hardware.Sensor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.toolbox.core.catalog.CctValues
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.TofValues
import dev.toolbox.core.source.MOTION_PX_PER_DP
import dev.toolbox.core.source.VISIBLE_STEP_PIXELS
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.drawCapsule
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * 数据源的小仪表：每种传感器一个，画在圆底上，跟着读数动（小球往下坠的方向、指针、亮起来的格数）。
 * 列表里 42 dp，详情页主区里 76 dp，画的是同一个东西。
 *
 * 读数是数据源的原始数组：传感器是 `values`，麦克风是一个 dBFS，Wi-Fi、蜂窝是一个 dBm，
 * GNSS 原始观测量是条数，电池是电量百分比。
 */
enum class SourceGauge {
    ACCELERATION, ROTATION, MAGNETIC, LIGHT, COLOR_TEMPERATURE, PRESSURE, SOUND, SATELLITES, CELLULAR, WIFI,
    LINEAR, GRAVITY, ORIENTATION, PROXIMITY, LASER, STEPS, BATTERY, BLUETOOTH, VENDOR,

    /** 只在发生某件事时报一次的（显著运动、拿起）：不动。 */
    EVENT,

    /** 其余的单个数（温度、湿度、铰链角度）：不动。 */
    VALUE,
    ;

    /** 读数隔一阵才变一次的（计步、接近、电量、信号、卫星数）：变的时候图形要自己走过去。 */
    val sparse: Boolean get() = this in setOf(PROXIMITY, STEPS, BATTERY, CELLULAR, WIFI, SATELLITES)

    companion object {
        fun of(id: DataSourceId): SourceGauge = when (id) {
            DataSourceId.MICROPHONE -> SOUND
            DataSourceId.GNSS, DataSourceId.GNSS_MEASUREMENTS -> SATELLITES
            DataSourceId.CELLULAR -> CELLULAR
            DataSourceId.WIFI -> WIFI
            DataSourceId.BLUETOOTH -> BLUETOOTH
            DataSourceId.BATTERY -> BATTERY
            DataSourceId.VENDOR_SENSORS -> VENDOR
            else -> SensorTypes.typeOf(id)?.let(::of) ?: VALUE
        }

        fun of(key: SourceKey): SourceGauge = when (key) {
            is SourceKey.Builtin -> of(key.id)
            is SourceKey.Sensor -> of(key.type)
        }

        /** 清单里的一个传感器：认得的厂商私有类型按字符串类型，其余按编号。 */
        fun of(type: Int, stringType: String): SourceGauge = when {
            !SensorTypes.isVendorType(type) -> of(type)
            stringType == SensorTypes.BACK_LIGHT -> LIGHT
            stringType == SensorTypes.BACK_CCT -> COLOR_TEMPERATURE
            stringType == SensorTypes.TOF -> LASER
            else -> VENDOR
        }

        /** 按传感器类型。未校准的和校准过的用同一个。 */
        fun of(type: Int): SourceGauge = when (type) {
            Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_ACCELEROMETER_UNCALIBRATED,
            SensorTypes.TYPE_ACCELEROMETER_LIMITED_AXES, SensorTypes.TYPE_ACCELEROMETER_LIMITED_AXES_UNCALIBRATED,
            -> ACCELERATION
            Sensor.TYPE_GYROSCOPE, Sensor.TYPE_GYROSCOPE_UNCALIBRATED,
            SensorTypes.TYPE_GYROSCOPE_LIMITED_AXES, SensorTypes.TYPE_GYROSCOPE_LIMITED_AXES_UNCALIBRATED,
            -> ROTATION
            Sensor.TYPE_MAGNETIC_FIELD, Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> MAGNETIC
            Sensor.TYPE_LIGHT -> LIGHT
            Sensor.TYPE_PRESSURE -> PRESSURE
            Sensor.TYPE_LINEAR_ACCELERATION -> LINEAR
            Sensor.TYPE_GRAVITY -> GRAVITY
            Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_GAME_ROTATION_VECTOR, Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
            -> ORIENTATION
            Sensor.TYPE_PROXIMITY -> PROXIMITY
            Sensor.TYPE_STEP_COUNTER, Sensor.TYPE_STEP_DETECTOR -> STEPS
            Sensor.TYPE_AMBIENT_TEMPERATURE, Sensor.TYPE_RELATIVE_HUMIDITY, Sensor.TYPE_HEART_RATE,
            SensorTypes.TYPE_HINGE_ANGLE, SensorTypes.TYPE_HEADING,
            -> VALUE
            else -> if (SensorTypes.isVendorType(type)) VENDOR else EVENT
        }
    }
}

/**
 * 画一个小仪表。[values] 在绘制阶段读，读数来了只重画这一块；没有读数时（null）画静止的样子，
 * 第一个读数来了从静止的样子走过去，读数没了再走回来。装饰，读屏跳过。
 *
 * @param present 有没有读数，在绘制以外读；默认看 [values]。
 * @param disc 圆底的颜色：列表里是分类色，彩色主区上是半透明的白。
 */
@Composable
fun LiveGauge(
    gauge: SourceGauge,
    values: () -> FloatArray?,
    disc: Color,
    modifier: Modifier = Modifier,
    present: () -> Boolean = { GaugeMath.drawable(values()) != null },
) {
    val pen = GaugePen(ink = ToolboxTheme.colors.ink, light = ToolboxTheme.colors.card)
    val path = remember { Path() }
    val last = remember(gauge) { LastReading() }
    val currentPresent by rememberUpdatedState(present)
    val here by rememberStructure(gauge) { currentPresent() }
    val part = animateFloatAsState(if (here) 1f else 0f, ToolboxTheme.motion.arrive(), label = "gauge")
    LiveCanvas(modifier.size(42.dp).clearAndSetSemantics { }) {
        drawCircle(disc)
        GaugeMath.drawable(values())?.let { last.values = it }
        drawGauge(gauge, last.values.takeIf { part.value > 0f }, part.value, pen, path)
    }
}

/** 最近一次的读数：读数没了以后，图形从它走回静止的样子。只在绘制时用。 */
private class LastReading {
    var values: FloatArray? = null
}

private class GaugePen(val ink: Color, val light: Color)

/**
 * 画布按 48 × 48 的稿子画，圆心在正中。画法变了，[GaugeMath.motion] 要跟着改。
 *
 * @param part 从静止的样子往读数 [v] 走了几成，1 就是读数的样子。
 */
private fun DrawScope.drawGauge(gauge: SourceGauge, v: FloatArray?, part: Float, pen: GaugePen, path: Path) {
    val u = size.minDimension / 48f
    val ink = pen.ink
    val faint = ink.copy(alpha = 0.28f)
    fun at(x: Float, y: Float) = Offset(center.x + x * u, center.y + y * u)
    /** 静止时是 [rest]，有读数时是 [live]，中间按 [part]。 */
    fun from(rest: Float, live: (FloatArray) -> Float) = if (v == null) rest else rest + (live(v) - rest) * part
    /** 同上，方向（度）走近的那一边。 */
    fun turnFrom(rest: Float, live: (FloatArray) -> Float) = if (v == null) rest else GaugeMath.turn(rest, live(v), part)
    fun polar(degrees: Float, r: Float) = at(r * cos(degrees * RAD), r * sin(degrees * RAD))
    fun line(a: Offset, b: Offset, width: Float = 2.4f, color: Color = ink) = drawCapsule(color, a, b, width * u)
    fun ring(r: Float, width: Float, color: Color) = drawCircle(color, r * u, style = Stroke(width * u))
    fun arc(r: Float, start: Float, sweep: Float, width: Float, color: Color, c: Offset = center) =
        drawArc(color, start, sweep, false, Offset(c.x - r * u, c.y - r * u), Size(2 * r * u, 2 * r * u), style = Stroke(width * u, cap = StrokeCap.Round))

    when (gauge) {
        SourceGauge.ACCELERATION -> {
            // 圆心挂着的小球，往重力的方向坠；平放时停在正中
            val rest = Offset(6f, 12f)
            val b = if (v == null || v.size < 3) rest else lerp(rest, GaugeMath.fall(v[0], v[1], reach = 13.4f), part)
            ring(9f, 1.6f, faint)
            line(center, at(b.x, b.y))
            drawCircle(ink, 5f * u, at(b.x, b.y))
        }
        SourceGauge.ROTATION -> {
            ring(14f, 3.4f, ink.copy(alpha = 0.22f))
            arc(14f, -90f, from(GaugeMath.spin(null), GaugeMath::spin), 3.4f, ink)
            drawCircle(ink, 3.2f * u)
        }
        SourceGauge.MAGNETIC -> rotate(turnFrom(32f) { if (it.size < 3) 32f else atan2(it[0], it[1]) / RAD }) {
            fun half(tip: Float) = path.apply {
                reset()
                moveTo(center.x, center.y + tip * u)
                lineTo(center.x + 5.5f * u, center.y)
                lineTo(center.x - 5.5f * u, center.y)
                close()
            }
            drawPath(half(-16f), ink)
            drawPath(half(16f), pen.light)
        }
        SourceGauge.LIGHT -> {
            // 太阳：越亮，长起来的光芒越多
            val lit = from(5f) { GaugeMath.lightRays(it[0]) }
            drawCircle(ink, 6f * u)
            for (k in 0..7) line(polar(k * 45f, 10f), polar(k * 45f, 12f + 3.5f * (lit - k).coerceIn(0f, 1f)))
        }
        SourceGauge.COLOR_TEMPERATURE -> {
            // 温度计：色温越高，柱子越高
            val level = from(GaugeMath.colorTemperature(null), GaugeMath::colorTemperature)
            drawRoundRect(ink, at(-4.5f, -15f), Size(9 * u, 24 * u), CornerRadius(4.5f * u), style = Stroke(2.2f * u))
            drawCircle(ink, 7f * u, at(0f, 8.5f))
            line(at(0f, 4f), at(0f, 1f - 11f * level), 3.4f)
        }
        SourceGauge.PRESSURE -> {
            arc(14f, 150f, 240f, 3f, faint)
            line(center, polar(150f + 240f * from(0.6f) { GaugeMath.fraction(it[0], 950f, 1050f) }, 11.5f), 3f)
            drawCircle(ink, 3.4f * u)
        }
        SourceGauge.SOUND -> {
            val level = from(0.8f) { GaugeMath.fraction(it[0], -80f, -10f) }
            SOUND_BARS.forEachIndexed { k, h ->
                val x = (k - 2) * 6.4f
                val half = 0.4f + h * 0.94f * level
                line(at(x, -half), at(x, half), 3.4f)
            }
        }
        SourceGauge.SATELLITES -> {
            ring(14f, 1.6f, faint)
            ring(6.5f, 1.6f, faint)
            // 静止时六颗都亮，来了读数以后没收到的那几颗暗下去
            SATELLITES.forEachIndexed { k, (angle, r) ->
                val lit = from(1f) { if (k < it[0]) 1f else 0f }
                drawCircle(ink.copy(alpha = 0.28f + 0.72f * lit), 2.7f * u, polar(angle, r))
            }
        }
        SourceGauge.CELLULAR -> {
            val bars = from(0f) { GaugeMath.fraction(it[0], -120f, -80f) * 4f }
            for (k in 0..3) {
                val x = -10.5f + k * 7
                line(at(x, 10f), at(x, 4f - k * 5.2f), 4f, lit(ink, bars - k))
            }
        }
        SourceGauge.WIFI -> {
            val arcs = from(0f) { GaugeMath.fraction(it[0], -90f, -50f) * 3f }
            val base = at(0f, 10f)
            drawCircle(ink, 2.8f * u, base)
            for (k in 0..2) arc(8f + 6.5f * k, 225f, 90f, 3.2f, lit(ink, arcs - k), base)
        }
        SourceGauge.LINEAR -> {
            val (dir, long) = GaugeMath.push(null)
            val length = from(long) { GaugeMath.push(it).second }
            rotate(turnFrom(dir) { GaugeMath.push(it).first }) {
                val tip = -10f + length
                line(at(-11f, 0f), at(tip - 1f, 0f), 3f)
                line(at(tip - 7f, -6f), at(tip, 0f), 3f)
                line(at(tip - 7f, 6f), at(tip, 0f), 3f)
            }
        }
        SourceGauge.GRAVITY -> {
            // 指向地面的箭头；平放时地面在屏幕背后，箭头缩短
            val (angle, long) = GaugeMath.plumb(null)
            val half = from(long) { GaugeMath.plumb(it).second }
            rotate(turnFrom(angle) { GaugeMath.plumb(it).first }) {
                line(at(0f, -half), at(0f, half - 1f), 3f)
                line(at(-6f, half - 7f), at(0f, half), 3f)
                line(at(6f, half - 7f), at(0f, half), 3f)
            }
        }
        SourceGauge.ORIENTATION -> rotate(turnFrom(24f, GaugeMath::yaw)) {
            drawRoundRect(ink, at(-7f, -12f), Size(14 * u, 24 * u), CornerRadius(3.5f * u), style = Stroke(2.4f * u, join = StrokeJoin.Round))
            line(at(-2f, -8f), at(2f, -8f), 2f)
        }
        SourceGauge.PROXIMITY -> {
            // 左边是手机，右边是挡在前面的东西
            val x = from(10f) { -3f + 13f * GaugeMath.fraction(it[0], 0f, 5f) }
            line(at(-10f, -10f), at(-10f, 10f), 4f)
            line(at(x, -6f), at(x, 6f), 4f)
            for (k in 0..2) if (-4f + k * 4 < x - 3f) drawCircle(ink.copy(alpha = 0.4f), 1.6f * u, at(-4f + k * 4, 0f))
        }
        SourceGauge.LASER -> {
            // 左边发出一束光，打在右边的面上；越远光束越长
            val x = -2f + 14f * from(GaugeMath.laser(null), GaugeMath::laser)
            drawCircle(ink, 4.4f * u, at(-10f, 0f))
            line(at(-10f, 0f), at(x, 0f), 2f)
            line(at(x, -8f), at(x, 8f), 4f)
        }
        SourceGauge.STEPS -> {
            // 每走一步换一只脚在前
            val lead = from(GaugeMath.stride(null), GaugeMath::stride)
            drawOval(ink, at(-10f, -3f - 9f * lead), Size(8 * u, 13 * u))
            drawOval(ink, at(2f, -12f + 9f * lead), Size(8 * u, 13 * u))
        }
        SourceGauge.BATTERY -> {
            val level = from(0f) { GaugeMath.fraction(it[0], 0f, 100f) }
            drawRoundRect(ink, at(-8f, -10f), Size(16 * u, 23 * u), CornerRadius(4f * u), style = Stroke(2.4f * u))
            line(at(-3f, -14f), at(3f, -14f), 3f)
            val h = 16f * level
            if (h > 0.5f) drawRoundRect(ink, at(-4.6f, 9.5f - h), Size(9.2f * u, h * u), CornerRadius(1.6f * u))
        }
        SourceGauge.BLUETOOTH -> {
            path.reset()
            BLUETOOTH.forEachIndexed { i, (x, y) -> at(x, y).let { if (i == 0) path.moveTo(it.x, it.y) else path.lineTo(it.x, it.y) } }
            drawPath(path, ink, style = Stroke(2.8f * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        SourceGauge.VENDOR -> for (a in -1..1) for (b in -1..1) drawCircle(ink, 2.4f * u, at(a * 8f, b * 8f))
        SourceGauge.EVENT -> {
            drawCircle(ink, 3.6f * u)
            for (side in listOf(-45f, 135f)) {
                arc(8.5f, side, 90f, 2.4f, ink)
                arc(14f, side, 90f, 2.4f, faint)
            }
        }
        SourceGauge.VALUE -> {
            line(at(-12f, 7f), at(12f, 7f), 2.4f, faint)
            line(at(-11f, 2f), at(-4f, -4f), 3f)
            line(at(-4f, -4f), at(3f, 0f), 3f)
            line(at(3f, 0f), at(11f, -8f), 3f)
        }
    }
}

private const val RAD = (PI / 180).toFloat()

private val SOUND_BARS = floatArrayOf(5f, 11f, 16f, 8f, 4f)
private val SATELLITES = listOf(20f to 14f, 95f to 9f, 160f to 14f, 230f to 6f, 285f to 14f, 330f to 8f)
private val BLUETOOTH = listOf(-7f to -6.5f, 7f to 6.5f, 0f to 13f, 0f to -13f, 7f to -6.5f, -7f to 6.5f)

/** 亮了多少：1 是实的，0 是淡的，中间平滑过去。 */
private fun lit(ink: Color, amount: Float) = ink.copy(alpha = 0.22f + 0.78f * amount.coerceIn(0f, 1f))

/** 小仪表的换算。纯函数，单元测试覆盖。 */
internal object GaugeMath {

    /** 画得出来的读数；空的、含非有限值的当没有读数，画静止的样子。 */
    fun drawable(v: FloatArray?): FloatArray? = v?.takeIf { it.isNotEmpty() && it.all { x -> x.isFinite() } }

    fun fraction(v: Float, lo: Float, hi: Float): Float = ((v - lo) / (hi - lo)).coerceIn(0f, 1f)

    /** 从 [from] 转到 [to]（度），走近的那一边，转了 [part] 成时在哪。 */
    fun turn(from: Float, to: Float, part: Float): Float = from + ((to - from + 180f).mod(360f) - 180f) * part

    /**
     * 重力往屏幕的哪边拉（稿子的单位，x 往右、y 往下），竖着拿手机时是正下方 [reach] 远。
     * 加速度计静止时量到的是地面的反作用力，和重力的方向相反。
     */
    fun fall(ax: Float, ay: Float, reach: Float): Offset {
        val x = -ax / GRAVITY * reach
        val y = ay / GRAVITY * reach
        val length = hypot(x, y)
        val k = if (length > reach) reach / length else 1f
        return Offset(x * k, y * k)
    }

    /** 转得多快画多长的弧（度）；方向跟着绕 Z 轴的转向：逆时针转时弧往左长。 */
    fun spin(v: FloatArray?): Float {
        if (v == null || v.size < 3) return 64f
        val speed = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        val sweep = 8f + 322f * sqrt((speed / 6f).coerceIn(0f, 1f))
        return if (v[2] > 0.05f) -sweep else sweep
    }

    /** 八道光芒亮几道：对数刻度，1 万 lux 全亮，室内 300 lux 左右亮五道。 */
    fun lightRays(lux: Float): Float = (log10(1f + lux.coerceAtLeast(0f)) / 4f * 8f).coerceIn(0f, 8f)

    /** 色温计的柱子多高：按 mired 算，2000 K 是 0，10000 K 是 1，暖光那一段才分得开。 */
    fun kelvinLevel(kelvin: Float): Float = fraction(-1e6f / kelvin, -500f, -100f)

    /** 色温计画多高；没有读数、这会儿没测出来时停在中间。 */
    fun colorTemperature(v: FloatArray?): Float = v?.let { CctValues.kelvin(it.asList()) }?.let(::kelvinLevel) ?: 0.5f

    /** 激光的光束多长：3 m 是 1；按平方根算，近处动一点也看得出来。 */
    fun laserReach(mm: Float): Float = sqrt(fraction(mm, 0f, 3_000f))

    /** 激光画多长；没有读数、距离不可信时停在七成。 */
    fun laser(v: FloatArray?): Float = v?.let(TofValues::distanceMm)?.let(::laserReach) ?: 0.7f

    /** 重力的箭头：指向哪（度，0 是正下方）、半截多长。平放时没有方向，箭头最短。 */
    fun plumb(v: FloatArray?): Pair<Float, Float> {
        val b = if (v == null || v.size < 3) Offset(0f, 12f) else fall(v[0], v[1], reach = 12f)
        val length = hypot(b.x, b.y)
        return (if (length < 0.4f) 0f else atan2(-b.x, b.y) / RAD) to 5f + 7f * (length / 12f)
    }

    /** 左脚迈出去多少，0 到 1：每走一步换一只脚在前。 */
    fun stride(v: FloatArray?): Float = if (v == null) 1f else 0.5f + 0.5f * cos(v[0].mod(2f) * PI.toFloat())

    /** 线性加速度的箭头：指向哪（度，0 是右，顺时针）、多长。没在动时是一支短箭头朝右，动得越快越长、越照实际的方向指。 */
    fun push(v: FloatArray?): Pair<Float, Float> {
        if (v == null || v.size < 3) return 0f to 20f
        val planar = hypot(v[0], v[1])
        val trust = (planar / 0.8f).coerceIn(0f, 1f)
        val x = (1f - trust) * 4f + trust * v[0] / planar.coerceAtLeast(1e-4f) * 4f
        val y = -trust * v[1] / planar.coerceAtLeast(1e-4f) * 4f
        return atan2(y, x) / RAD to 13f + 9f * (planar / 6f).coerceIn(0f, 1f)
    }

    /** 四元数里绕竖直轴转了多少（度，屏幕上顺时针为正）。只报 x、y、z 时补出 w。 */
    fun yaw(v: FloatArray): Float {
        if (v.size < 3) return 0f
        val (x, y, z) = v
        val w = if (v.size >= 4) v[3] else sqrt((1f - x * x - y * y - z * z).coerceAtLeast(0f))
        return -atan2(2f * (w * z + x * y), 1f - 2f * (y * y + z * z)) / RAD
    }

    /**
     * 读数从 [a] 变成 [b]，仪表上挪得最多的那一处挪了多远（稿子的单位，边长 48），宁可估大；
     * 一下子出现、消失、亮起来的算无穷远。放着不动的手机读数还在末几位上晃，靠它认出画出来其实没变。
     */
    fun motion(gauge: SourceGauge, a: FloatArray?, b: FloatArray?): Float {
        val from = drawable(a)
        val to = drawable(b)
        if (gauge in STILL || from == null && to == null) return 0f
        if (from == null || to == null || from.size != to.size) return Float.POSITIVE_INFINITY
        if (from.contentEquals(to)) return 0f
        fun moved(range: Float, at: (FloatArray) -> Float) = range * abs(at(from) - at(to))
        return when (gauge) {
            SourceGauge.ACCELERATION ->
                if (from.size < 3) 0f else (fall(from[0], from[1], 13.4f) - fall(to[0], to[1], 13.4f)).getDistance()
            SourceGauge.ROTATION -> moved(15.7f * RAD, ::spin)
            SourceGauge.MAGNETIC ->
                if (from.size < 3) 0f else 16f * turned(atan2(from[0], from[1]) / RAD, atan2(to[0], to[1]) / RAD)
            SourceGauge.LIGHT -> moved(3.5f) { lightRays(it[0]) }
            SourceGauge.COLOR_TEMPERATURE -> moved(11f, ::colorTemperature)
            SourceGauge.PRESSURE -> moved(13f * 240f * RAD) { fraction(it[0], 950f, 1050f) }
            SourceGauge.SOUND -> moved(15.1f) { fraction(it[0], -80f, -10f) }
            SourceGauge.SATELLITES -> same((0..5).count { it < from[0] } == (0..5).count { it < to[0] })
            // 不挪位置，是一格从淡变实：一格算挪 20，深浅还没差到一级（1/255）就会重画
            SourceGauge.CELLULAR -> moved(20f * 4f) { fraction(it[0], -120f, -80f) }
            SourceGauge.WIFI -> moved(20f * 3f) { fraction(it[0], -90f, -50f) }
            SourceGauge.LINEAR -> arrow(13.5f, push(from), push(to))
            SourceGauge.GRAVITY -> arrow(13.5f, plumb(from), plumb(to))
            SourceGauge.ORIENTATION -> 15.5f * turned(yaw(from), yaw(to))
            SourceGauge.PROXIMITY -> {
                fun dots(v: FloatArray) = (0..2).count { -4f + it * 4 < -6f + 13f * fraction(v[0], 0f, 5f) }
                same(dots(from) == dots(to)) + moved(13f) { fraction(it[0], 0f, 5f) }
            }
            SourceGauge.LASER -> moved(14f, ::laser)
            // 按走了几步算：差两步的两头画出来一样，中间两只脚要换一轮
            SourceGauge.STEPS -> 9f * PI.toFloat() / 2f * abs(from[0] - to[0])
            SourceGauge.BATTERY -> {
                fun filled(v: FloatArray) = 16f * fraction(v[0], 0f, 100f) > 0.5f
                same(filled(from) == filled(to)) + moved(16f) { fraction(it[0], 0f, 100f) }
            }
            SourceGauge.BLUETOOTH, SourceGauge.VENDOR, SourceGauge.EVENT, SourceGauge.VALUE -> 0f
        }
    }

    /** 边长 [dp] 的仪表，读数从 [a] 变成 [b]，画面上挪了几个像素，见 [motion]。 */
    fun pixels(gauge: SourceGauge, a: FloatArray?, b: FloatArray?, dp: Float): Float = motion(gauge, a, b) * dp / 48f * MOTION_PX_PER_DP

    /** 边长 [dp] 的仪表，读数从 [a] 变成 [b]，画出来看不看得出两样。 */
    fun looksSame(gauge: SourceGauge, a: FloatArray?, b: FloatArray?, dp: Float): Boolean = pixels(gauge, a, b, dp) < VISIBLE_STEP_PIXELS

    private fun same(yes: Boolean) = if (yes) 0f else Float.POSITIVE_INFINITY

    /** 两个方向（度）差多少弧度，按近的那一边。 */
    private fun turned(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return (if (d > 180f) 360f - d else d) * RAD
    }

    /** 从正中指出去的箭头（方向、长短）：尖上转过的弧长，加上伸缩的。[reach] 是尖离中心最远多少。 */
    private fun arrow(reach: Float, a: Pair<Float, Float>, b: Pair<Float, Float>): Float =
        reach * turned(a.first, b.first) + abs(a.second - b.second)

    /** 有没有读数都画一个样子的。 */
    private val STILL = setOf(SourceGauge.BLUETOOTH, SourceGauge.VENDOR, SourceGauge.EVENT, SourceGauge.VALUE)

    private const val GRAVITY = 9.81f
}

/**
 * 列表里的小仪表跟着读数走，中间补上每一帧：列表的读数一秒只来十次左右，直接画会一顿一顿的。
 * 只在画面上往读数靠，不改读数本身，旁边的数字不经过这里。
 *
 * 各走各的：哪一格的图形动了只重画哪一格；离读数只差看不出来的一点就算走到了，手机放着不动时大多数格子不用画。
 * 挪得慢的时候也不逐帧画，见 [pauseNanos]：放着不动的手机，读数的噪声也够让几格一直挪零点几个像素。
 *
 * @param gauges 各格画的是哪种仪表，看不看得出来按它算；不在里面的，读数差一点点也照样走。
 */
@Stable
class GaugeGlide<K : Any> internal constructor(private val gauges: Map<K, SourceGauge> = emptyMap()) {

    /** 一格。[now] 走到哪了，[shown] 是最近一次画出来的样子，[frame] 每画一次加一。 */
    private class Spot(target: FloatArray) {
        var now = target.copyOf()
        var shown = target.copyOf()
        var frame by mutableIntStateOf(0)

        /** 真的画出来的是第几次；一直落在 [frame] 后面说明这一格不在屏幕上。 */
        var drawn = -1
        var unseen = 0
    }

    private val spots = HashMap<K, Spot>()

    /** 有读数的格子多了、少了就加一：没有读数的格子靠它知道读数来了。 */
    private var members by mutableIntStateOf(0)

    /** [key] 有没有读数。不算画过，不影响认哪些格子在屏幕外。 */
    fun has(key: K): Boolean {
        members
        return key in spots
    }

    /** 走完最近这一步，剩下的路里最长的一条还有几个像素。 */
    private var farthest = 0f

    /** [key] 这一帧画在哪；还没有时为 null。在绘制阶段调。 */
    fun at(key: K): FloatArray? {
        members
        val spot = spots[key] ?: return null
        spot.drawn = spot.frame
        return spot.shown
    }

    /**
     * 往 [targets] 走 [seconds] 秒的距离。读数没了的去掉，数组长度变了的直接换过去。
     *
     * @return 还有没有要动的；全都走到了（差得看不出来也算）是 false，可以不再要下一帧。
     */
    internal fun step(targets: Map<K, FloatArray>, seconds: Float): Boolean {
        var joined = spots.keys.retainAll(targets.keys)
        var moved = false
        farthest = 0f
        val k = 1f - exp(-seconds / TIME_CONSTANT_SECONDS)
        for ((key, target) in targets) {
            val spot = spots[key]
            if (spot == null) {
                spots[key] = Spot(target)
                joined = true
                continue
            }
            spot.unseen = if (spot.drawn == spot.frame) 0 else spot.unseen + 1
            val gap = if (spot.now.size == target.size) pixels(key, spot.shown, target) else Float.POSITIVE_INFINITY
            if (gap < VISIBLE_STEP_PIXELS) {
                // 画出来没有区别：位置跟过去，不重画。比的是画着的样子，一点点挪远了还是会画
                target.copyInto(spot.now)
                continue
            }
            if (spot.now.size != target.size || spot.unseen > OFF_SCREEN_STEPS) {
                spot.now = target.copyOf()
                spot.shown = target.copyOf()
                // 滚到屏幕外的直接到位，不为它要下一帧；滚回来时画的就是最新的样子
                if (spot.unseen > OFF_SCREEN_STEPS) continue
            } else {
                glide(spot.now, target, k)
                spot.now.copyInto(spot.shown)
                farthest = maxOf(farthest, gap * (1f - k))
            }
            spot.frame++
            moved = true
        }
        if (joined) members++
        return moved || joined
    }

    /**
     * 走完一步以后隔多久再走下一步。挪得快时是 0，每一帧都画；剩的路短时隔到一步还能挪 [STEP_PIXELS] 为止，
     * 中间那些帧画了也看不出来。最多隔 [LONGEST_PAUSE_SECONDS]。
     */
    internal fun pauseNanos(): Long {
        val seconds = if (farthest <= STEP_PIXELS) LONGEST_PAUSE_SECONDS else -TIME_CONSTANT_SECONDS * ln(1f - STEP_PIXELS / farthest)
        return (seconds.coerceAtMost(LONGEST_PAUSE_SECONDS) * 1e9f).toLong()
    }

    private fun pixels(key: K, shown: FloatArray, target: FloatArray): Float {
        val gauge = gauges[key] ?: return if (shown.contentEquals(target)) 0f else Float.POSITIVE_INFINITY
        return GaugeMath.pixels(gauge, shown, target, LIST_DP)
    }

    /** [now] 往 [target] 走 [k] 成。 */
    private fun glide(now: FloatArray, target: FloatArray, k: Float) {
        if (now.size in 4..5) turnTowards(now, target)
        for (i in target.indices) {
            val d = target[i] - now[i]
            val near = !d.isFinite() || abs(d) < 1e-4f * (1f + abs(target[i]))
            now[i] = if (near) target[i] else now[i] + d * k
        }
    }

    /** 四元数取反还是同一个朝向：离目标远的那一个先反过来，不然中间会多转一圈。 */
    private fun turnTowards(now: FloatArray, target: FloatArray) {
        var dot = 0f
        for (i in 0 until 4) dot += now[i] * target[i]
        if (dot < 0f) for (i in 0 until 4) now[i] = -now[i]
    }

    private companion object {
        const val TIME_CONSTANT_SECONDS = 0.09f

        /** 列表里的小仪表多大。 */
        const val LIST_DP = 42f

        /** 一步最多挪这么多像素，再大就要逐帧画。 */
        const val STEP_PIXELS = 0.5f

        /** 约 30 次/秒。 */
        const val LONGEST_PAUSE_SECONDS = 0.030f

        /** 连着这么多步都没画出来，就当它滚到屏幕外了。 */
        const val OFF_SCREEN_STEPS = 4
    }
}

/** 比要画的那一帧早这么多醒来。 */
private const val FRAME_LEAD_NANOS = 5_000_000L

/**
 * 页面可见、[running] 时（在一小块里读，变了不让调用它的页面重组）跟着读数走，走到了就停，等下一批读数；减少动态效果时一步到位。
 *
 * @param gauges 各格画的是哪种仪表，见 [GaugeGlide]。
 */
@Composable
fun <K : Any> rememberGaugeGlide(
    running: () -> Boolean,
    gauges: Map<K, SourceGauge> = emptyMap(),
    values: () -> Map<K, FloatArray>,
): GaugeGlide<K> {
    // 一开始就停在现在的读数上：还没轮到它走的时候（页面正在收回）也有图可看
    val glide = remember(gauges) { GaugeGlide(gauges).also { it.step(Snapshot.withoutReadObservation(values), 0f) } }
    RunGlide(glide, running, values)
    return glide
}

@Composable
private fun <K : Any> RunGlide(glide: GaugeGlide<K>, running: () -> Boolean, values: () -> Map<K, FloatArray>) {
    val current by rememberUpdatedState(values)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val instant = ToolboxTheme.motion.reduced
    if (running()) {
        LaunchedEffect(glide, lifecycle, instant) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var last = 0L
                snapshotFlow { current() }.collectLatest { targets ->
                    // 先走 0 秒，看看有没有哪一格要动：都停着时不用要下一帧
                    var moving = glide.step(targets, 0f)
                    // 刚来读数时不歇：旁边的数字反正要画这一帧
                    var pause = 0L
                    while (moving) {
                        val rest = last + pause - FRAME_LEAD_NANOS - System.nanoTime()
                        if (pause > 0 && rest > 0) delay(rest / 1_000_000)
                        moving = withFrameNanos { now ->
                            // 停过一阵以后从一帧的距离重新走起
                            val seconds = if (instant) Float.MAX_VALUE else ((now - last) / 1e9f).coerceAtMost(1f / 30)
                            last = now
                            glide.step(targets, seconds)
                        }
                        pause = glide.pauseNanos()
                    }
                }
            }
        }
    }
}

@Preview(name = "数据源小仪表", widthDp = 390, heightDp = 300)
@Composable
private fun SourceGaugesPreview() = ToolboxTheme(reducedMotion = true) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SourceGauge.entries.forEach { LiveGauge(it, { null }, ToolboxTheme.categories.motion.container, Modifier.size(64.dp)) }
    }
}
