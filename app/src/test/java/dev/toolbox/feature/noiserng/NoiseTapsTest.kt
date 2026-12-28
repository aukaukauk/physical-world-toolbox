package dev.toolbox.feature.noiserng

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class NoiseTapsTest {

    @Test
    fun `every int16 survives the float round trip`() {
        for (s in -32768..32767) {
            assertEquals(s, MicTap.toInt16(s / 32768f))
        }
    }

    @Test
    fun `symbol is the low two bits in two's complement`() {
        assertEquals(3, MicTap.symbolOf(-1))
        assertEquals(2, MicTap.symbolOf(-2))
        assertEquals(0, MicTap.symbolOf(-32768))
        assertEquals(1, MicTap.symbolOf(5))
    }

    /** 样本值就是全局序号，取到的计数就是取到的序号。 */
    private fun taken(frames: List<Int>): List<Int> {
        val tap = MicTap()
        val out = mutableListOf<Int>()
        var index = 0
        for (size in frames) {
            val frame = FloatArray(size) { ((index + it) % 30000) / 32768f }
            index += size
            tap.tap(frame) { _, count -> out += count }
        }
        return out
    }

    @Test
    fun `phase carries across frames`() {
        assertEquals((0 until 30 step 4).toList(), taken(listOf(10, 10, 10)))
        val mixed = listOf(960, 882, 960, 882)
        assertEquals((0 until mixed.sum() step 4).toList(), taken(mixed))
    }

    @Test
    fun `clipped samples are skipped`() {
        val out = mutableListOf<Int>()
        // 取到的四个位置：削波、普通、负向削波、普通
        val frame = FloatArray(16) { i -> if (i % 8 != 0) 7 / 32768f else if (i == 0) 32767 / 32768f else -1f }
        MicTap().tap(frame) { _, count -> out += count }
        assertEquals(listOf(7, 7), out)
    }

    @Test
    fun `camera symbols are differences of separate frame pairs`() {
        val n = NoiseParams.CAMERA_GRID * NoiseParams.CAMERA_GRID
        val tap = CameraTap()
        val out = mutableListOf<Int>()
        fun frame(v: Int) = ByteArray(n) { v.toByte() }
        tap.tap(frame(100)) { out += it }
        assertTrue(out.isEmpty())
        tap.tap(frame(203)) { out += it }
        assertEquals(List(n) { 3 }, out)
        out.clear()
        // 第三帧开始新的一组，不和第二帧相减；过曝的点跳过
        tap.tap(frame(201)) { out += it }
        assertTrue(out.isEmpty())
        tap.tap(frame(255)) { out += it }
        assertTrue(out.isEmpty())
    }

    private val q = 0.0023942017

    private fun grid(offset: Double = 0.0): DoubleArray {
        val r = Random(1)
        return DoubleArray(NoiseParams.STEP_TRAINING) { q * (4000 + r.nextInt(32) + offset) }
    }

    @Test
    fun `values on an even grid are recognised with the right step`() {
        val values = grid()
        val result = QuantStep.detect(values, 0f)
        assertTrue(result is StepResult.OnGrid)
        result as StepResult.OnGrid
        assertTrue(abs(result.q - q) / q < 1e-6)
        assertEquals(values.min(), result.x0, 0.0)
    }

    @Test
    fun `an offset grid is still a grid`() {
        val result = QuantStep.detect(grid(0.37), 0f)
        assertTrue(result is StepResult.OnGrid)
        assertTrue(abs((result as StepResult.OnGrid).q - q) / q < 1e-6)
    }

    @Test
    fun `a soft iron mix of two axes is off grid`() {
        val r = Random(1)
        val values = DoubleArray(NoiseParams.STEP_TRAINING) { 0.98 * q * (4000 + r.nextInt(32)) + 0.05 * q * r.nextInt(32) }
        assertTrue(QuantStep.detect(values, q.toFloat()) is StepResult.OffGrid)
    }

    @Test
    fun `constant values are frozen`() {
        assertEquals(StepResult.Frozen, QuantStep.detect(DoubleArray(NoiseParams.STEP_TRAINING) { 9.80665 }, 0f))
    }

    @Test
    fun `float rounded readings still land on the grid`() {
        val r = Random(3)
        val values = DoubleArray(NoiseParams.STEP_TRAINING) { (q * (4000 + r.nextInt(-12, 13))).toFloat().toDouble() }
        val result = QuantStep.detect(values, 0f)
        assertTrue(result is StepResult.OnGrid)
        assertTrue(abs((result as StepResult.OnGrid).q - q) / q < 1e-4)
    }

    /** 训练用的读数：x、y 在格子上变，z 恒定。 */
    private fun train(tap: SensorTap) {
        for (i in 0 until NoiseParams.STEP_TRAINING) {
            tap.tap(floatArrayOf((q * (4000 + i % 7)).toFloat(), (q * (2000 + (i * 3) % 5)).toFloat(), 1f)) { _, _, _ ->
                error("识别期间不出符号")
            }
        }
    }

    @Test
    fun `sensor tap trains then emits one bit per moving axis`() {
        val tap = SensorTap(3, 0f)
        assertNull(tap.steps)
        train(tap)
        val steps = tap.steps!!
        assertTrue(steps[0] is StepResult.OnGrid)
        assertTrue(steps[1] is StepResult.OnGrid)
        assertEquals(StepResult.Frozen, steps[2])
        assertFalse(tap.frozen)

        val lanes = mutableListOf<Int>()
        val reading = floatArrayOf((q * 4003).toFloat(), (q * 2001).toFloat(), 1f)
        tap.tap(reading) { lane, bit, count ->
            lanes += lane
            assertEquals((count and 1L).toInt(), bit)
        }
        assertEquals(listOf(0, 1), lanes)
        // 逐位相同的下一条整条丢掉
        tap.tap(reading.copyOf()) { _, _, _ -> error("重复的读数不出符号") }
        tap.tap(floatArrayOf((q * 4004).toFloat(), (q * 2001).toFloat(), 1f)) { lane, _, _ -> lanes += lane }
        assertEquals(listOf(0, 1, 0, 1), lanes)
    }

    @Test
    fun `counts are relative to the lowest training value`() {
        val tap = SensorTap(1, 0f)
        for (i in 0 until NoiseParams.STEP_TRAINING) tap.tap(floatArrayOf((q * (4000 + i % 5)).toFloat())) { _, _, _ -> }
        val counts = mutableListOf<Long>()
        // 最后一条训练读数是 4000：先给一条不同的，免得被当成重复丢掉
        for (n in listOf(4001, 4000, 4004, 4003)) tap.tap(floatArrayOf((q * n).toFloat())) { _, _, c -> counts += c }
        assertEquals(listOf(1L, 0L, 4L, 3L), counts)
    }

    @Test
    fun `a sensor that never changes is frozen and retrains when it moves`() {
        val tap = SensorTap(1, 0f)
        repeat(NoiseParams.STEP_TRAINING) { tap.tap(floatArrayOf(1013.25f)) { _, _, _ -> error("不变的传感器不出符号") } }
        assertTrue(tap.frozen)
        tap.tap(floatArrayOf(1013.25f)) { _, _, _ -> error("不变的传感器不出符号") }
        assertTrue(tap.frozen)
        tap.tap(floatArrayOf(1013.26f)) { _, _, _ -> error("重新识别期间不出符号") }
        assertNull(tap.steps)
        assertFalse(tap.frozen)
    }

    @Test
    fun `a constant axis that starts moving makes the whole sensor retrain`() {
        val tap = SensorTap(3, 0f)
        train(tap)
        assertEquals(StepResult.Frozen, tap.steps!![2])
        // z 只差一个 ulp：还算同一个值，x、y 照常出位
        val lanes = mutableListOf<Int>()
        tap.tap(floatArrayOf((q * 4003).toFloat(), (q * 2001).toFloat(), Math.nextUp(1f))) { lane, _, _ -> lanes += lane }
        assertEquals(listOf(0, 1), lanes)
        // z 真的变了：三轴一起重新识别，这一条算新一轮的第一条
        tap.tap(floatArrayOf((q * 4004).toFloat(), (q * 2002).toFloat(), (q * 420).toFloat())) { _, _, _ ->
            error("重新识别期间不出符号")
        }
        assertNull(tap.steps)
        for (i in 1 until NoiseParams.STEP_TRAINING) {
            val reading = floatArrayOf((q * (4000 + i % 7)).toFloat(), (q * (2000 + (i * 3) % 5)).toFloat(), (q * (418 + i % 3)).toFloat())
            tap.tap(reading) { _, _, _ -> error("识别期间不出符号") }
        }
        assertTrue(tap.steps!!.all { it is StepResult.OnGrid })
    }
}
