package dev.toolbox.feature.sextant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.cos
import kotlin.math.sin

class SextantMathTest {

    private val g = 9.81

    /** 手机平举、顶端抬起 [pitch]°，再绕长边方向（机身 Y 轴）转了 [roll]°。 */
    private fun edgeGravity(pitch: Double, roll: Double = 0.0): FloatArray {
        val p = Math.toRadians(pitch)
        val r = Math.toRadians(roll)
        return floatArrayOf((g * cos(p) * sin(r)).toFloat(), (g * sin(p)).toFloat(), (g * cos(p) * cos(r)).toFloat())
    }

    /** 手机竖拿、镜头（机身 −Z）抬起 [pitch]°，再绕镜头光轴转了 [roll]°（横拿是 90°）。 */
    private fun cameraGravity(pitch: Double, roll: Double = 0.0): FloatArray {
        val p = Math.toRadians(pitch)
        val r = Math.toRadians(roll)
        return floatArrayOf((g * cos(p) * sin(r)).toFloat(), (g * cos(p) * cos(r)).toFloat(), (-g * sin(p)).toFloat())
    }

    private fun utc(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, month - 1, day, hour, 0, 0)
        }.timeInMillis

    @Test
    fun `polaris is sighted along the long edge`() {
        assertEquals(0f, SextantMath.altitude(edgeGravity(0.0), SextantTarget.POLARIS)!!, 1e-3f)
        assertEquals(31.2f, SextantMath.altitude(edgeGravity(31.2), SextantTarget.POLARIS)!!, 1e-3f)
        // 手机绕瞄准线歪着拿不影响仰角
        assertEquals(31.2f, SextantMath.altitude(edgeGravity(31.2, roll = 25.0), SextantTarget.POLARIS)!!, 1e-3f)
        // 竖直朝天
        assertEquals(90f, SextantMath.altitude(floatArrayOf(0f, 9.81f, 0f), SextantTarget.POLARIS)!!, 1e-3f)
    }

    @Test
    fun `the sun is sighted through the back camera`() {
        // 竖直立着拿：镜头水平
        assertEquals(0f, SextantMath.altitude(cameraGravity(0.0), SextantTarget.NOON_SUN)!!, 1e-3f)
        assertEquals(58.5f, SextantMath.altitude(cameraGravity(58.5), SextantTarget.NOON_SUN)!!, 1e-3f)
        // 横着拿也一样
        assertEquals(58.5f, SextantMath.altitude(cameraGravity(58.5, roll = 90.0), SextantTarget.NOON_SUN)!!, 1e-3f)
        // 屏幕朝下平举时镜头朝天：90°
        assertEquals(90f, SextantMath.altitude(floatArrayOf(0f, 0f, -9.81f), SextantTarget.NOON_SUN)!!, 1e-3f)
    }

    @Test
    fun `invalid gravity gives no altitude`() {
        assertNull(SextantMath.altitude(floatArrayOf(0f, 0f, 0f), SextantTarget.POLARIS))
        assertNull(SextantMath.altitude(floatArrayOf(Float.NaN, 9.8f, 0f), SextantTarget.NOON_SUN))
    }

    @Test
    fun `refraction is half a degree at the horizon and fades with altitude`() {
        // 地平线上约 34′
        assertEquals(34.5f / 60f, SextantMath.refraction(0f), 0.02f)
        // 10° 时约 5.3′，45° 时约 1′
        assertEquals(5.3f / 60f, SextantMath.refraction(10f), 0.005f)
        assertEquals(1.0f / 60f, SextantMath.refraction(45f), 0.002f)
        assertEquals(0f, SextantMath.refraction(90f), 1e-3f)
        // 越高越小，永远不为负
        var last = Float.MAX_VALUE
        for (h in 0..90) {
            val r = SextantMath.refraction(h.toFloat())
            assertTrue("$h", r in 0f..last)
            last = r
        }
        // 地平线以下按地平线算
        assertEquals(SextantMath.refraction(0f), SextantMath.refraction(-5f), 0f)
    }

    @Test
    fun `latitude from polaris is its altitude less refraction`() {
        assertEquals(40f - SextantMath.refraction(40f), SextantMath.latitudeFromPolaris(40f)!!, 1e-5f)
        assertEquals(39.98f, SextantMath.latitudeFromPolaris(40f)!!, 0.01f)
        assertEquals(90f, SextantMath.latitudeFromPolaris(90f)!!, 1e-3f)
        // 在地平线以下：南半球看不到
        assertNull(SextantMath.latitudeFromPolaris(0f))
        assertNull(SextantMath.latitudeFromPolaris(-3f))
        assertNull(SextantMath.latitudeFromPolaris(Float.NaN))
    }

    @Test
    fun `latitude from the noon sun adds or subtracts the zenith distance`() {
        // 春分（赤纬 0°）太阳在南、正午仰角 50°：纬度 40°N（折光 0.014° 以内）
        assertEquals(40f, SextantMath.latitudeFromNoonSun(50f, 0f, SunSide.SOUTH)!!, 0.02f)
        // 夏至（赤纬 +23.44°）在北纬 31.2°：正午仰角 82.24°
        assertEquals(31.2f, SextantMath.latitudeFromNoonSun(82.24f, 23.44f, SunSide.SOUTH)!!, 0.01f)
        // 冬至（赤纬 −23.44°）在北纬 31.2°：正午仰角 35.36°
        assertEquals(31.2f, SextantMath.latitudeFromNoonSun(35.36f, -23.44f, SunSide.SOUTH)!!, 0.03f)
        // 夏至在北纬 10°：太阳在北边，正午仰角 76.56°
        assertEquals(10f, SextantMath.latitudeFromNoonSun(76.56f, 23.44f, SunSide.NORTH)!!, 0.01f)
        // 南半球：冬至在南纬 33.9°，太阳在北，正午仰角 79.54°
        assertEquals(-33.9f, SextantMath.latitudeFromNoonSun(79.54f, -23.44f, SunSide.NORTH)!!, 0.01f)
        // 太阳在头顶：纬度就是赤纬
        assertEquals(23.44f, SextantMath.latitudeFromNoonSun(90f, 23.44f, SunSide.SOUTH)!!, 1e-3f)
    }

    @Test
    fun `noon sun refuses nonsense`() {
        assertNull(SextantMath.latitudeFromNoonSun(0f, 0f, SunSide.SOUTH))
        assertNull(SextantMath.latitudeFromNoonSun(-4f, 10f, SunSide.SOUTH))
        assertNull(SextantMath.latitudeFromNoonSun(Float.NaN, 10f, SunSide.SOUTH))
        assertNull(SextantMath.latitudeFromNoonSun(40f, Float.NaN, SunSide.SOUTH))
        // 夏至太阳在南、仰角只有 10°：算出来超过北极
        assertNull(SextantMath.latitudeFromNoonSun(10f, 23.44f, SunSide.SOUTH))
        assertNull(SextantMath.latitudeFromNoonSun(10f, -23.44f, SunSide.NORTH))
    }

    @Test
    fun `sun declination follows the seasons`() {
        // 二分点附近接近 0°，二至点是 ±23.44°
        assertEquals(0f, SextantMath.sunDeclination(utc(2026, 3, 20, 14)), 0.1f)
        assertEquals(23.44f, SextantMath.sunDeclination(utc(2026, 6, 21)), 0.02f)
        assertEquals(0f, SextantMath.sunDeclination(utc(2026, 9, 23, 0)), 0.1f)
        assertEquals(-23.44f, SextantMath.sunDeclination(utc(2026, 12, 21, 20)), 0.02f)
        // 立夏前后在北，立冬前后在南
        assertTrue(SextantMath.sunDeclination(utc(2026, 5, 5)) > 15f)
        assertTrue(SextantMath.sunDeclination(utc(2026, 11, 7)) < -15f)
    }

    @Test
    fun `distance to the equator is rounded to ten kilometres`() {
        assertEquals(0, SextantMath.equatorKilometers(0f))
        assertEquals(5000, SextantMath.equatorKilometers(45f))
        assertEquals(5000, SextantMath.equatorKilometers(-45f))
        assertEquals(10010, SextantMath.equatorKilometers(90f))
        assertNull(SextantMath.equatorKilometers(null))
        assertNull(SextantMath.equatorKilometers(Float.NaN))
    }

    @Test
    fun `steady altitude averages the samples before the press`() {
        val samples = listOf(
            GravitySample(100, edgeGravity(30.0)),
            GravitySample(200, edgeGravity(30.4)),
            GravitySample(300, edgeGravity(29.6)),
            GravitySample(400, edgeGravity(30.2)),
            GravitySample(500, edgeGravity(29.8)),
            // 按下的那一下：不算
            GravitySample(600, edgeGravity(24.0)),
        )
        val steady = SextantMath.steadyAltitude(samples, 100, 500, SextantTarget.POLARIS)!!
        assertEquals(30f, steady, 1e-3f)
        // 读数太少：不算
        assertNull(SextantMath.steadyAltitude(samples, 300, 500, SextantTarget.POLARIS))
        assertNull(SextantMath.steadyAltitude(emptyList(), 0, 1000, SextantTarget.POLARIS))
    }

    @Test
    fun `gravity buffer keeps the newest samples`() {
        val buffer = GravityBuffer(capacity = 3)
        for (i in 1..5) buffer.add(i.toLong(), floatArrayOf(0f, i.toFloat(), 9f))
        assertEquals(listOf(3L, 4L, 5L), buffer.snapshot().map { it.nanos })
        // 不足三轴的读数不收
        buffer.add(6, floatArrayOf(1f, 2f))
        assertEquals(3, buffer.snapshot().size)
    }

    @Test
    fun `one degree of latitude is about 111 km`() {
        assertEquals(111.2f, SextantMath.kilometers(1f), 1e-3f)
        assertEquals(44.48f, SextantMath.kilometers(-0.4f), 1e-2f)
        assertEquals("44", SextantMath.formatKilometers(44.48f))
    }

    @Test
    fun `formats use one decimal and a real minus sign`() {
        assertEquals("31.2", SextantMath.formatLatitude(31.24f))
        // 南纬不带负号，由单位说明
        assertEquals("33.9", SextantMath.formatLatitude(-33.9f))
        assertEquals("—", SextantMath.formatLatitude(null))
        assertEquals("\u221223.4", SextantMath.formatSigned(-23.44f))
        assertEquals("23.4", SextantMath.formatSigned(23.44f))
        // 四舍五入到 0 时不留负号
        assertEquals("0.0", SextantMath.formatSigned(-0.04f))
        assertEquals("0.4", SextantMath.formatMagnitude(-0.4f))
        assertEquals("—", SextantMath.formatMagnitude(Float.NaN))
    }

    @Test
    fun `the layout part of the state ignores the live altitude`() {
        val a = SextantUiState(liveAltitude = 31.2f)
        assertEquals(a.frame, a.copy(liveAltitude = -4.7f).frame)
        assertTrue(a.frame.canRecord)
        assertFalse(a.frame == a.copy(liveAltitude = null).frame)
        // 记下的仰角算数：换了要重组
        assertFalse(a.frame == a.copy(recorded = 31.2f).frame)
        assertFalse(a.copy(recorded = 31.2f).frame == a.copy(recorded = 33f).frame)
        assertFalse(a.frame == a.copy(target = SextantTarget.NOON_SUN).frame)
    }

    @Test
    fun `window crosses page and ring boundaries without changing a retained result`() {
        val random = kotlin.random.Random(918)
        for (capacity in listOf(3, 31, 32, 33, 120, 256)) {
            val buffer = GravityBuffer(capacity)
            val history = mutableListOf<GravitySample>()
            var retained: List<GravitySample>? = null
            var retainedValues = emptyList<Float>()
            repeat(1_000) { k ->
                val time = k * 10_000L + if (k % 9 == 0) -30_000L else 0L
                val raw = edgeGravity(random.nextDouble(0.0, 90.0))
                history += GravitySample(time, raw.copyOf())
                buffer.add(time, raw)
                raw.fill(0f)
                if (k % 43 == 0) {
                    val from = time - 430_000L
                    val to = time - 20_000L
                    val reference = history.takeLast(capacity).filter { it.nanos in from..to }
                    val observed = buffer.snapshot(from, to)
                    assertEquals(reference.map { it.nanos }, observed.map { it.nanos })
                    assertEquals(reference.flatMap { it.values.toList() }, observed.flatMap { it.values.toList() })
                    for (target in SextantTarget.entries) {
                        val angles = reference.mapNotNull { SextantMath.altitude(it.values, target) }
                        val mean = if (angles.size >= SextantMath.MIN_STEADY_SAMPLES) angles.average().toFloat() else null
                        assertEquals(mean, SextantMath.steadyAltitude(observed, from, to, target))
                    }
                    if (retained == null && observed.isNotEmpty()) {
                        retained = observed
                        retainedValues = observed.flatMap { it.values.toList() }
                    }
                }
            }
            assertEquals(retainedValues, checkNotNull(retained).flatMap { it.values.toList() })
        }
    }

    @Test
    fun `a previous angle can stay on screen but is not a new observation`() {
        val waiting = SextantUiState(liveAltitude = 45f, waitingForReading = true)
        assertEquals(45f, waiting.altitude!!, 0f)
        assertFalse(waiting.canRecord)
        assertFalse(waiting.frame.canRecord)
        assertTrue(waiting.copy(waitingForReading = false).frame.canRecord)
        assertTrue(waiting.copy(recorded = 42f).canRecord)
    }
}
