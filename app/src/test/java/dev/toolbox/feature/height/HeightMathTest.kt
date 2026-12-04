package dev.toolbox.feature.height

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class HeightMathTest {

    private val g = 9.81

    /** 手机平举、顶边抬起 [pitch]°，再绕顶边方向（机身 Y 轴）转了 [roll]°。 */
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

    @Test
    fun `edge aim reads the pitch of the top edge`() {
        assertEquals(0f, HeightMath.elevation(edgeGravity(0.0), AimMode.EDGE)!!, 1e-3f)
        assertEquals(30f, HeightMath.elevation(edgeGravity(30.0), AimMode.EDGE)!!, 1e-3f)
        assertEquals(-12f, HeightMath.elevation(edgeGravity(-12.0), AimMode.EDGE)!!, 1e-3f)
        // 手机绕瞄准线歪着拿不影响仰角
        assertEquals(30f, HeightMath.elevation(edgeGravity(30.0, roll = 25.0), AimMode.EDGE)!!, 1e-3f)
    }

    @Test
    fun `camera aim reads the pitch of the lens axis`() {
        // 竖直立着拿：镜头水平
        assertEquals(0f, HeightMath.elevation(cameraGravity(0.0), AimMode.CAMERA)!!, 1e-3f)
        assertEquals(35f, HeightMath.elevation(cameraGravity(35.0), AimMode.CAMERA)!!, 1e-3f)
        assertEquals(-8f, HeightMath.elevation(cameraGravity(-8.0), AimMode.CAMERA)!!, 1e-3f)
        // 横着拿也一样
        assertEquals(35f, HeightMath.elevation(cameraGravity(35.0, roll = 90.0), AimMode.CAMERA)!!, 1e-3f)
        // 平放（屏幕朝上）时镜头朝下：−90°
        assertEquals(-90f, HeightMath.elevation(floatArrayOf(0f, 0f, 9.81f), AimMode.CAMERA)!!, 1e-3f)
    }

    @Test
    fun `invalid gravity gives no angle`() {
        assertNull(HeightMath.elevation(floatArrayOf(0f, 0f, 0f), AimMode.EDGE))
        assertNull(HeightMath.elevation(floatArrayOf(Float.NaN, 9.8f, 0f), AimMode.CAMERA))
    }

    @Test
    fun `eye level method adds the eye height`() {
        // 20 m 外，仰角 30°，眼高 1.5 m：20 × tan30° + 1.5 = 13.05 m
        assertEquals(13.047f, HeightMath.heightEyeLevel(20f, 30f, 1.5f)!!, 1e-3f)
        // 仰角 45°：高度 = 距离 + 眼高
        assertEquals(11.5f, HeightMath.heightEyeLevel(10f, 45f, 1.5f)!!, 1e-4f)
        // 物体比眼睛矮一点（小俯角）也能算
        assertEquals(0.452f, HeightMath.heightEyeLevel(20f, -3f, 1.5f)!!, 1e-3f)
    }

    @Test
    fun `eye level method refuses nonsense`() {
        assertNull(HeightMath.heightEyeLevel(20f, 81f, 1.5f))
        assertNull(HeightMath.heightEyeLevel(20f, -10f, 1.5f))
        assertNull(HeightMath.heightEyeLevel(0f, 30f, 1.5f))
        assertNull(HeightMath.heightEyeLevel(20f, Float.NaN, 1.5f))
        assertNull(HeightMath.heightEyeLevel(20f, 30f, -1f))
    }

    @Test
    fun `two angle method needs no eye height`() {
        // 顶部仰角 30°、底部俯角 5°：20 × (tan30° + tan5°) = 13.30 m
        assertEquals(13.297f, HeightMath.heightTwoAngles(20f, 30f, -5f)!!, 1e-3f)
        // 站在坡下：底部也在眼睛上方
        assertEquals(20f * (0.57735f - 0.17633f), HeightMath.heightTwoAngles(20f, 30f, 10f)!!, 1e-3f)
        // 两次瞄准顺序反了：顶部不比底部高
        assertNull(HeightMath.heightTwoAngles(20f, -5f, 30f))
        assertNull(HeightMath.heightTwoAngles(20f, 30f, 30f))
        assertNull(HeightMath.heightTwoAngles(20f, 85f, 0f))
    }

    @Test
    fun `error sensitivity grows with the angle`() {
        // tan 26.57° = 0.5：距离差 1 m，高度差 0.5 m
        assertEquals(0.5f, HeightMath.perMeterOfDistance(26.565f)!!, 1e-4f)
        assertEquals(0.6648f, HeightMath.perMeterOfDistance(30f, -5f)!!, 1e-3f)
        // 角度差 1°：20 m 外水平瞄准约 0.35 m，45° 时翻倍
        assertEquals(0.349f, HeightMath.perDegreeOfAngle(20f, 0f)!!, 1e-3f)
        assertEquals(0.698f, HeightMath.perDegreeOfAngle(20f, 45f)!!, 1e-3f)
        assertNull(HeightMath.perDegreeOfAngle(20f, 85f))
        assertTrue(HeightMath.isSteep(72f))
        assertTrue(HeightMath.isSteep(-72f))
        assertFalse(HeightMath.isSteep(60f))
        assertTrue(HeightMath.usableAngle(-80f))
        assertFalse(HeightMath.usableAngle(80.1f))
    }

    @Test
    fun `steady angle averages the window before the press`() {
        // 每 10 ms 一条：按下前在 9.5°–10.5° 之间晃，按下后手机被压到 20°
        val samples = (0 until 100).map { i ->
            val wobble = if (i % 2 == 0) 0.5 else -0.5
            val pitch = if (i < 60) 10.0 + wobble else 20.0
            GravitySample(i * 10_000_000L, edgeGravity(pitch))
        }
        val r = HeightMath.steadyAngle(samples, 0L, 590_000_000L, AimMode.EDGE)!!
        assertEquals(10f, r.degrees, 1e-3f)
        assertEquals(0.5f, r.spread, 1e-3f)
        // 窗口外的读数不算；太少不给
        assertNull(HeightMath.steadyAngle(samples, 0L, 30_000_000L, AimMode.EDGE))
        assertNull(HeightMath.steadyAngle(emptyList(), 0L, Long.MAX_VALUE, AimMode.EDGE))
    }

    @Test
    fun `distance steps are finer below ten metres`() {
        assertEquals(21f, HeightMath.stepDistance(20f, 1), 0f)
        assertEquals(10f, HeightMath.stepDistance(9.5f, 1), 0f)
        assertEquals(11f, HeightMath.stepDistance(10f, 1), 0f)
        assertEquals(9.5f, HeightMath.stepDistance(10f, -1), 0f)
        assertEquals(10f, HeightMath.stepDistance(11f, -1), 0f)
        assertEquals(8f, HeightMath.stepDistance(12f, -6), 0f)
        assertEquals(HeightMath.MIN_DISTANCE, HeightMath.stepDistance(2f, -1), 0f)
        assertEquals(HeightMath.MAX_DISTANCE, HeightMath.stepDistance(200f, 1), 0f)
    }

    @Test
    fun `eye height steps by five centimetres`() {
        assertEquals(1.55f, HeightMath.stepEyeHeight(1.5f, 1), 1e-6f)
        assertEquals(1.35f, HeightMath.stepEyeHeight(1.5f, -3), 1e-6f)
        assertEquals(HeightMath.MIN_EYE_HEIGHT, HeightMath.stepEyeHeight(1.5f, -40), 0f)
        assertEquals(HeightMath.MAX_EYE_HEIGHT, HeightMath.stepEyeHeight(2.45f, 3), 0f)
    }

    @Test
    fun `formatting`() {
        assertEquals("13.0", HeightMath.formatHeight(13.047f))
        assertEquals("—", HeightMath.formatHeight(null))
        assertEquals("20", HeightMath.formatDistance(20f))
        assertEquals("7.5", HeightMath.formatDistance(7.5f))
        assertEquals("1.50", HeightMath.formatEyeHeight(1.5f))
        assertEquals("12.3", HeightMath.formatAngle(-12.34f))
        assertEquals("0.0", HeightMath.formatAngle(-0.04f))
        assertEquals("—", HeightMath.formatAngle(Float.NaN))
        assertEquals("0.49", HeightMath.formatSensitivity(0.494f))
        assertEquals("12.3", HeightMath.formatSensitivity(12.34f))
    }

    @Test
    fun `gravity buffer keeps the latest readings and copies them`() {
        val buffer = GravityBuffer(capacity = 3)
        val values = floatArrayOf(0f, 9.8f, 0f)
        for (i in 1..5) buffer.add(i.toLong(), values)
        buffer.add(6L, floatArrayOf(1f, 2f))
        values[1] = 0f
        val snapshot = buffer.snapshot()
        assertEquals(listOf(3L, 4L, 5L), snapshot.map { it.nanos })
        assertEquals(9.8f, snapshot.last().values[1], 0f)
        buffer.clear()
        assertTrue(buffer.snapshot().isEmpty())
    }

    @Test
    fun `ui state walks through the steps`() {
        val eye = HeightUiState(distance = 20f, eyeHeight = 1.5f, liveAngle = 30f)
        assertEquals(HeightStep.AIM_TOP, eye.step)
        // 还没记录时高度跟着手机走
        assertEquals(13.047f, eye.height!!, 1e-3f)
        val done = eye.copy(top = RecordedAngle(30f), liveAngle = 5f)
        assertEquals(HeightStep.DONE, done.step)
        assertEquals(13.047f, done.height!!, 1e-3f)

        val two = HeightUiState(method = HeightMethod.TWO_ANGLES, distance = 20f, liveAngle = -5f)
        assertEquals(HeightStep.AIM_BASE, two.step)
        // 瞄底部时还没有顶部角，不给高度
        assertNull(two.topAngle)
        assertNull(two.height)
        val aimingTop = two.copy(base = RecordedAngle(-5f), liveAngle = 30f)
        assertEquals(HeightStep.AIM_TOP, aimingTop.step)
        assertEquals(13.297f, aimingTop.height!!, 1e-3f)
    }

    @Test
    fun `ui state flags unusable angles and shaky records`() {
        assertFalse(HeightUiState(liveAngle = 85f).canRecord)
        assertFalse(HeightUiState(liveAngle = null).canRecord)
        assertTrue(HeightUiState(liveAngle = 40f).canRecord)
        // 记完以后随时能重测
        assertTrue(HeightUiState(liveAngle = null, top = RecordedAngle(30f)).canRecord)
        assertTrue(HeightUiState(top = RecordedAngle(30f, spread = 0.8f)).unsteady)
        assertFalse(HeightUiState(top = RecordedAngle(30f, spread = 0.2f)).unsteady)
    }
}
