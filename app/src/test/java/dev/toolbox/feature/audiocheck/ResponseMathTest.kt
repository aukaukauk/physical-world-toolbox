package dev.toolbox.feature.audiocheck

import dev.toolbox.feature.actimer.AudioFilters
import dev.toolbox.feature.sound.Biquad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

class ResponseMathTest {

    // ── 合成「录音」：扫频经过要测的系统，往后挪 delay 秒，再加噪声 ──

    private fun sweep(rate: Int, seconds: Double = 6.2): DoubleArray {
        val gen = CheckSweepGenerator(rate)
        val n = (seconds * rate).roundToInt()
        val out = DoubleArray(n)
        val buf = FloatArray(441)
        var done = 0
        while (done < n) {
            val k = minOf(buf.size, n - done)
            gen.render(buf, k, done.toLong())
            for (i in 0 until k) out[done + i] = buf[i].toDouble()
            done += k
        }
        return out
    }

    private fun filtered(x: DoubleArray, filters: List<Biquad>): DoubleArray =
        DoubleArray(x.size) { i -> filters.fold(x[i]) { v, f -> f.process(v) } }

    private fun recording(
        rate: Int = 48_000,
        delay: Double = 0.123,
        sigma: Double = 0.0,
        system: (DoubleArray) -> DoubleArray,
    ): FloatArray {
        val played = system(sweep(rate))
        val shift = (delay * rate).roundToInt()
        val random = Random(1)
        return FloatArray(shift + played.size) { i ->
            val v = if (i >= shift) played[i - shift] else 0.0
            (v + if (sigma > 0) random.nextGaussian() * sigma else 0.0).toFloat()
        }
    }

    private fun analyze(rec: FloatArray, rate: Int = 48_000): ResponseOutcome {
        val analyzer = ResponseAnalyzer(rate)
        var i = 0
        while (!analyzer.done && i < rec.size) {
            val n = minOf(960, rec.size - i)
            analyzer.push(rec.copyOfRange(i, i + n))
            i += n
        }
        assertTrue("录音不够长", analyzer.done)
        return analyzer.finish()
    }

    private fun measured(outcome: ResponseOutcome): ResponseResult {
        assertTrue("应当测到：$outcome", outcome is ResponseOutcome.Measured)
        return (outcome as ResponseOutcome.Measured).result
    }

    /** 各段中心频率处的理论响应（dB），减去 12 个中频段理论值的中位数。 */
    private fun theory(filters: List<Biquad>, rate: Int): DoubleArray {
        val edges = ResponseMath.bandEdges()
        val centers = ResponseMath.centers(edges)
        val db = DoubleArray(centers.size) { b ->
            20 * log10(filters.fold(1.0) { g, f -> g * f.magnitude(2 * PI * centers[b] / rate) })
        }
        val mid = ResponseMath.median(ResponseMath.midBands(edges).map { db[it] })
        return DoubleArray(db.size) { db[it] - mid }
    }

    private fun assertNoNaN(result: ResponseResult) {
        result.bands.forEach {
            assertFalse(it.snrDb.isNaN())
            assertFalse(it.relativeDb?.isNaN() ?: false)
        }
        listOf(result.upperLimitHz, result.nearUltrasoundDb, result.highDb).forEach { assertFalse(it?.isNaN() ?: false) }
    }

    private fun assertFlat(result: ResponseResult, invalid: Set<Int> = emptySet(), label: String) {
        assertNoNaN(result)
        result.bands.forEachIndexed { b, band ->
            if (b in invalid) {
                assertFalse("$label 第 $b 段应当无效", band.valid)
            } else {
                assertTrue("$label 第 $b 段应当有效", band.valid)
                assertEquals("$label 第 $b 段", 0.0, band.relativeDb!!, 0.5)
            }
        }
    }

    // ── 频段 ──

    @Test
    fun `forty bands with twelve mid bands between 1 and 4 kHz`() {
        val edges = ResponseMath.bandEdges()
        assertEquals(41, edges.size)
        assertEquals((13..24).toList(), ResponseMath.midBands(edges).toList())
        val centers = ResponseMath.centers(edges)
        assertEquals(18_500.0, centers[38], 100.0)
        assertEquals(20_770.0, centers[39], 100.0)
    }

    // ── 整条链路 ──

    @Test
    fun `flat system reads flat with the time gate on`() {
        for (delay in listOf(0.123, 0.0, 0.9)) {
            val result = measured(analyze(recording(delay = delay) { x -> DoubleArray(x.size) { x[it] * 0.05 } }))
            assertTrue("延迟 $delay s 时应当用上时间门", result.gated)
            assertFlat(result, label = "延迟 $delay s")
        }
    }

    @Test
    fun `a long playback delay drops only the top two bands`() {
        val result = measured(analyze(recording(delay = 1.2) { x -> DoubleArray(x.size) { x[it] * 0.05 } }))
        assertTrue(result.gated)
        assertFlat(result, invalid = setOf(38, 39), label = "延迟 1.2 s")
    }

    @Test
    fun `flat system at 44_1 kHz loses only the top band`() {
        val rate = 44_100
        val result = measured(analyze(recording(rate = rate) { x -> DoubleArray(x.size) { x[it] * 0.05 } }, rate))
        assertFlat(result, invalid = setOf(39), label = "44.1 kHz")
    }

    @Test
    fun `filtered system follows the theoretical response`() {
        val rate = 48_000
        val make = { listOf(AudioFilters.highPass(600.0, rate), AudioFilters.lowPass(9_000.0, rate)) }
        val result = measured(analyze(recording(sigma = 0.0005) { filtered(it, make()) }))
        val expected = theory(make(), rate)
        assertNoNaN(result)
        result.bands.forEachIndexed { b, band ->
            assertTrue("第 $b 段应当有效", band.valid)
            if (band.snrDb >= 15) {
                val tolerance = if (band.centerHz < 16_000) 1.0 else 2.5
                assertEquals("第 $b 段（${band.centerHz.roundToInt()} Hz）", expected[b], band.relativeDb!!, tolerance)
            }
        }
    }

    @Test
    fun `loud noise invalidates only the top band`() {
        val rate = 48_000
        val make = { listOf(AudioFilters.highPass(600.0, rate), AudioFilters.lowPass(9_000.0, rate)) }
        val result = measured(analyze(recording(sigma = 0.02) { filtered(it, make()) }))
        val expected = theory(make(), rate)
        assertNoNaN(result)
        result.bands.forEachIndexed { b, band ->
            if (b == 39) {
                assertFalse("最高一段应当无效", band.valid)
            } else {
                assertTrue("第 $b 段应当有效", band.valid)
                if (band.snrDb >= 15) assertEquals("第 $b 段", expected[b], band.relativeDb!!, 1.0)
            }
        }
    }

    @Test
    fun `the time gate keeps distortion harmonics out of the high bands`() {
        val rate = 48_000
        val make = { listOf(AudioFilters.highPass(600.0, rate)) + AudioFilters.lowPass4(9_000.0, rate) }
        val result = measured(
            analyze(
                recording(sigma = 0.0003) { x ->
                    val v = filtered(x, make())
                    DoubleArray(v.size) { v[it] + 0.3 * v[it] * v[it] }
                },
            ),
        )
        val expected = theory(make(), rate)
        assertTrue(result.gated)
        assertNoNaN(result)
        result.bands.forEachIndexed { b, band ->
            if (!band.valid || band.snrDb < 15) return@forEachIndexed
            when {
                band.centerHz < 16_000 -> assertEquals("第 $b 段", expected[b], band.relativeDb!!, 1.5)
                band.centerHz < 19_000 -> assertEquals("第 $b 段", expected[b], band.relativeDb!!, 3.0)
            }
        }
        val at16k5 = result.bands[37]
        assertEquals(16_500.0, at16k5.centerHz, 100.0)
        assertTrue("16.5 kHz 一段读 ${at16k5.relativeDb}", at16k5.relativeDb!! < -30)
    }

    @Test
    fun `a burst of other noise falls back to whole-signal sums`() {
        val rate = 48_000
        val rec = recording(sigma = 0.0005) { x -> DoubleArray(x.size) { x[it] * 0.01 } }
        val burst = Random(9)
        for (i in (5.0 * rate).toInt() until (5.1 * rate).toInt()) rec[i] += (burst.nextGaussian() * 0.5).toFloat()
        val result = measured(analyze(rec))
        assertFalse(result.gated)
        assertNoNaN(result)
    }

    @Test
    fun `noise or silence alone is not heard`() {
        val random = Random(1)
        val noise = FloatArray((6.2 * 48_000).toInt()) { (random.nextGaussian() * 0.003).toFloat() }
        assertEquals(ResponseOutcome.NotHeard, analyze(noise))
        assertEquals(ResponseOutcome.NotHeard, analyze(FloatArray((6.2 * 48_000).toInt())))
    }

    // ── 估延迟 ──

    @Test
    fun `delay estimate takes the value most bands agree on`() {
        assertEquals(DelayEstimate(-18, 12, true), ResponseMath.estimateDelay(IntArray(12) { -18 }))
        assertEquals(
            DelayEstimate(-18, 6, true),
            ResponseMath.estimateDelay(intArrayOf(-18, -17, -19, -18, -18, -16, 40, 55, 70, 85, 100, 115)),
        )
        val split = ResponseMath.estimateDelay(intArrayOf(-18, -18, -17, -19, -18, 20, 35, 50, 65, 80, 95, 110))
        assertEquals(5, split.agree)
        assertFalse(split.gated)
        assertEquals(DelayEstimate(0, 0, false), ResponseMath.estimateDelay(IntArray(0)))
    }

    // ── 结论和分档 ──

    private fun band(hz: Double, db: Double?, valid: Boolean = true) = BandLevel(hz, db, 30.0, valid)

    @Test
    fun `summary picks the upper limit and power-averages the two ranges`() {
        val bands = listOf(
            band(1_000.0, 0.0),
            band(9_000.0, -10.0),
            band(12_000.0, -20.0),
            band(14_000.0, -19.0, valid = false),
            band(16_500.0, -21.0),
            band(18_500.0, -30.0),
            band(20_800.0, -40.0),
        )
        val result = ResponseMath.summarize(bands, clipped = true, DelayEstimate(-18, 12, true))
        assertEquals(12_000.0, result.upperLimitHz!!, 0.0)
        // 按功率平均：(0.1 + 0.01) / 2 → −12.6 dB
        assertEquals(10 * log10((0.1 + 0.01) / 2), result.highDb!!, 1e-9)
        assertEquals(10 * log10((0.001 + 0.0001) / 2), result.nearUltrasoundDb!!, 1e-9)
        assertTrue(result.clipped)
        assertTrue(result.gated)
    }

    @Test
    fun `nothing valid in a range gives no reading`() {
        val bands = listOf(band(1_000.0, -25.0), band(18_500.0, null, valid = false), band(20_800.0, -3.0, valid = false))
        val result = ResponseMath.summarize(bands, clipped = false, DelayEstimate(0, 3, false))
        assertNull(result.upperLimitHz)
        assertNull(result.nearUltrasoundDb)
        assertNull(result.highDb)
    }

    @Test
    fun `grades split at minus 20 and minus 35 dB`() {
        assertEquals(ResponseGrade.OK, ResponseMath.grade(-3.0))
        assertEquals(ResponseGrade.OK, ResponseMath.grade(-20.0))
        assertEquals(ResponseGrade.WEAK, ResponseMath.grade(-20.1))
        assertEquals(ResponseGrade.WEAK, ResponseMath.grade(-35.0))
        assertEquals(ResponseGrade.NONE, ResponseMath.grade(-35.1))
        assertEquals(ResponseGrade.UNKNOWN, ResponseMath.grade(null))
    }

    @Test
    fun `formatting uses a real minus sign and no-break spaces`() {
        assertEquals("−23 dB", ResponseMath.formatRelativeDb(-23.4))
        assertEquals("+2 dB", ResponseMath.formatRelativeDb(1.6))
        assertEquals("0 dB", ResponseMath.formatRelativeDb(-0.4))
        assertNull(ResponseMath.formatRelativeDb(null))
        assertNull(ResponseMath.formatRelativeDb(Double.NEGATIVE_INFINITY))
        assertEquals("18.5", ResponseMath.formatKhz(18_496.0))
        assertNull(ResponseMath.formatKhz(null))
    }

    @Test
    fun `plot breaks at invalid bands and clamps the level`() {
        assertEquals(0f, ResponseMath.plotX(220.0), 1e-6f)
        assertEquals(0.5f, ResponseMath.plotX(2_200.0), 1e-6f)
        assertEquals(1f, ResponseMath.plotX(22_000.0), 1e-6f)
        assertEquals(0f, ResponseMath.plotY(-80.0), 0f)
        assertEquals(1f, ResponseMath.plotY(20.0), 0f)
        assertEquals(50f / 60f, ResponseMath.plotY(0.0), 1e-6f)
        val segments = ResponseMath.plotSegments(
            listOf(band(300.0, -5.0), band(400.0, -3.0), band(500.0, null, valid = false), band(600.0, 1.0)),
        )
        assertEquals(listOf(2, 1), segments.map { it.size })
        assertTrue(segments.flatten().all { abs(it.second) <= 1f })
    }
}
