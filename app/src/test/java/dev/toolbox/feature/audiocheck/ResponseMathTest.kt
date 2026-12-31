package dev.toolbox.feature.audiocheck

import dev.toolbox.core.measure.median
import dev.toolbox.feature.actimer.AudioFilters
import dev.toolbox.feature.sound.Biquad
import dev.toolbox.feature.sound.Fft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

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

    /**
     * 理想低通（砖墙）：整段做 FFT，[cutoffHz] 以上的频点清零，再变回来。补零到 2 的幂，扫频后面本来就是静音，
     * 循环卷积绕回来的部分可以忽略。重采样、编解码里的数字滤波器就是这种段内陡降。
     */
    private fun brickWall(x: DoubleArray, cutoffHz: Double, rate: Int): DoubleArray {
        var n = 2
        while (n < x.size) n *= 2
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        x.copyInto(re)
        val fft = Fft(n)
        fft.transform(re, im)
        val cut = cutoffHz / rate * n
        for (k in 0 until n) {
            if (minOf(k, n - k) > cut) {
                re[k] = 0.0
                im[k] = 0.0
            }
        }
        // 逆变换：共轭、正变换、再共轭（实部不受影响），除以 n
        for (k in 0 until n) im[k] = -im[k]
        fft.transform(re, im)
        return DoubleArray(x.size) { re[it] / n }
    }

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
        val mid = median(ResponseMath.midBands(edges).map { db[it] })!!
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
        // 近超声那格只剩下面一段，标签跟着写到这一段的上沿
        val edges = ResponseMath.bandEdges()
        assertEquals(edges[38].toDouble() to edges[39].toDouble(), ResponseMath.nearUltrasoundSpan(result))
    }

    @Test
    fun `filtered system follows the theoretical response`() {
        val rate = 48_000
        val make = { listOf(AudioFilters.highPass(600.0, rate), lowPass(9_000.0, rate)) }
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
        val make = { listOf(AudioFilters.highPass(600.0, rate), lowPass(9_000.0, rate)) }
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
        val make = { listOf(AudioFilters.highPass(600.0, rate)) + lowPass4(9_000.0, rate) }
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
    fun `a brick wall inside a top band does not push the usable limit past it`() {
        // 频段读数是整段积分：截止点落在段内时整段照样可能达标，所以可用上限只能取那一段的下沿
        val rate = 48_000
        val edges = ResponseMath.bandEdges()
        for ((cutoff, band) in listOf(20_000.0 to 39, 19_700.0 to 39, 17_600.0 to 38)) {
            val result = measured(
                analyze(recording(sigma = 0.0005) { x -> brickWall(x, cutoff, rate).also { v -> v.indices.forEach { v[it] *= 0.05 } } }),
            )
            assertTrue("截止 $cutoff Hz", result.gated)
            assertNoNaN(result)
            val limit = result.upperLimitHz!!
            assertTrue("截止 $cutoff Hz 时可用上限读 $limit Hz", limit <= cutoff)
            assertEquals("截止 $cutoff Hz", edges[band].toDouble(), limit, 1.0)
            // 近超声那格标的范围就是读数用上的那几段：截止在最高一段以下时，最高一段没声、不算进去，范围也不写到 22 kHz
            val (low, high) = ResponseMath.nearUltrasoundSpan(result)
            assertEquals("截止 $cutoff Hz", edges[38].toDouble(), low, 1.0)
            assertEquals("截止 $cutoff Hz", edges[band + 1].toDouble(), high, 1.0)
            assertEquals(band == 39, result.bands[39].valid)
            val used = result.bands.subList(38, band + 1).map { 10.0.pow(it.relativeDb!! / 10) }
            assertEquals("截止 $cutoff Hz", 10 * log10(used.average()), result.nearUltrasoundDb!!, 1e-9)
        }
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

    /** 以 [hz] 为中心、和实际分段一样宽（约 1/6 倍频程）的一段。 */
    private fun band(hz: Double, db: Double?, valid: Boolean = true): BandLevel {
        val half = (ResponseMath.HIGH_HZ.toDouble() / ResponseMath.LOW_HZ).pow(0.5 / ResponseMath.BANDS)
        return BandLevel(hz / half, hz * half, db, 30.0, valid)
    }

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
        // 最高的达标频段是 12 kHz 那一段，可用上限取它的下沿
        assertEquals(bands[2].lowHz, result.upperLimitHz!!, 0.0)
        assertTrue(result.upperLimitHz < 12_000.0)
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
    fun `the near ultrasound label spans the bands it actually used`() {
        val edges = ResponseMath.bandEdges()
        val all = edges[38].toDouble() to edges[40].toDouble()
        // 还没测：按中心在 18–21 kHz 选中的两段，约 17.5–22 kHz
        assertEquals(all, ResponseMath.nearUltrasoundSpan(null))
        assertEquals("17.5", ResponseMath.formatKhz(all.first))
        assertEquals("22.0", ResponseMath.formatKhz(all.second))
        fun result(top: Boolean, nextToTop: Boolean): ResponseResult {
            val bands = List(40) { b ->
                val valid = when (b) {
                    38 -> nextToTop
                    39 -> top
                    else -> true
                }
                BandLevel(edges[b].toDouble(), edges[b + 1].toDouble(), 0.0, 30.0, valid)
            }
            return ResponseMath.summarize(bands, clipped = false, DelayEstimate(0, 12, true))
        }
        assertEquals(all, ResponseMath.nearUltrasoundSpan(result(top = true, nextToTop = true)))
        // 最高一段不出数（44.1 kHz 录音、太吵、没声）：只剩 17.5–19.6 kHz
        assertEquals(edges[38].toDouble() to edges[39].toDouble(), ResponseMath.nearUltrasoundSpan(result(top = false, nextToTop = true)))
        assertEquals(edges[39].toDouble() to edges[40].toDouble(), ResponseMath.nearUltrasoundSpan(result(top = true, nextToTop = false)))
        // 一段都没用上（读数「未测得」）：标回按中心选中的全部频段
        val none = result(top = false, nextToTop = false)
        assertNull(none.nearUltrasoundDb)
        assertEquals(all, ResponseMath.nearUltrasoundSpan(none))
    }

    @Test
    fun `the usable limit reads as a lower bound up to one band short`() {
        // 一直平到 22 kHz：最高一段 19.6–22.0 kHz 是 0 dB、有效，读数却是它的下沿，比实际低整整一段
        val edges = ResponseMath.bandEdges()
        val flat = List(40) { b -> BandLevel(edges[b].toDouble(), edges[b + 1].toDouble(), 0.0, 30.0, true) }
        val limit = ResponseMath.summarize(flat, clipped = false, DelayEstimate(0, 12, true)).upperLimitHz!!
        assertEquals(edges[39].toDouble(), limit, 0.0)
        assertEquals("19.6", ResponseMath.formatKhz(limit))
        // 一段约六分之一倍频程，最高那段约 2.4 kHz 宽
        assertEquals(1.0 / 6, log2(edges[40].toDouble() / edges[39].toDouble()), 0.005)
        assertEquals(2_400.0, edges[40].toDouble() - edges[39].toDouble(), 50.0)
        // 读数只是下限：说明卡要说出来
        val xml = File("src/main/res/values/strings_audiocheck.xml").readText()
        fun text(name: String) = Regex("""<string name="$name">(.*?)</string>""").find(xml)!!.groupValues[1]
        val principle = text("audiocheck_info_principle")
        assertTrue(principle, "保守值" in principle)
        assertTrue(principle, "实际可能略高" in principle.replace("\\u2060", ""))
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
        // 逐点核对：横坐标按频率、纵坐标按 −50…+10 dB 线性映射
        val expected = listOf(300.0 to -5.0, 400.0 to -3.0, 600.0 to 1.0)
        segments.flatten().zip(expected).forEach { (point, input) ->
            val (hz, db) = input
            assertEquals("$hz Hz 的横坐标", ResponseMath.plotX(hz), point.first, 1e-6f)
            assertEquals("$hz Hz 的纵坐标", ((db + 50) / 60).toFloat(), point.second, 1e-6f)
        }
    }

    @Test
    fun `the curve is carried to the edges only when it nearly reaches them`() {
        val near = listOf(listOf(0.02f to 0.4f, 0.5f to 0.8f), listOf(0.7f to 0.7f, 0.98f to 0.3f))
        assertEquals(
            listOf(listOf(0f to 0.4f, 0.02f to 0.4f, 0.5f to 0.8f), listOf(0.7f to 0.7f, 0.98f to 0.3f, 1f to 0.3f)),
            ResponseMath.reachEdges(near),
        )
        // 头尾的频段无效时不编出数据来
        val short = listOf(listOf(0.2f to 0.4f, 0.8f to 0.3f))
        assertEquals(short, ResponseMath.reachEdges(short))
        assertEquals(emptyList<Any>(), ResponseMath.reachEdges(emptyList()))
    }
}

/** 4 阶巴特沃斯低通：两节级联，各有各的 Q。 */
private fun lowPass4(cutoffHz: Double, sampleRateHz: Int): List<Biquad> = listOf(
    lowPass(cutoffHz, sampleRateHz, q = 0.5411961),
    lowPass(cutoffHz, sampleRateHz, q = 1.3065630),
)

/** 二阶低通，设计方法和 [AudioFilters.highPass] 一样。 */
private fun lowPass(cutoffHz: Double, sampleRateHz: Int, q: Double = AudioFilters.BUTTERWORTH2_Q): Biquad {
    val w0 = 2 * PI * cutoffHz / sampleRateHz
    val c = cos(w0)
    val alpha = sin(w0) / (2 * q)
    val a0 = 1 + alpha
    return Biquad(
        b0 = (1 - c) / 2 / a0,
        b1 = (1 - c) / a0,
        b2 = (1 - c) / 2 / a0,
        a1 = -2 * c / a0,
        a2 = (1 - alpha) / a0,
    )
}
