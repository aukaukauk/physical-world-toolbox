package dev.toolbox.feature.sound

import dev.toolbox.core.source.audio.MicAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 「对比」的 5 秒 LAeq：能量平均、按有效采样计时、倒计时、换音源从头来，以及整个对比流程。 */
class LeqCaptureTest {

    private val un = MicAudioSource.UNPROCESSED
    private val vr = MicAudioSource.VOICE_RECOGNITION

    /** 一帧（[samples] 个采样）均方为 [meanSquare] 的平方和。 */
    private fun LeqCapture.addFrame(meanSquare: Double, samples: Int = 960, rate: Int = 48_000, source: MicAudioSource = un) =
        add(meanSquare * samples, samples, rate, source)

    private fun dbToMeanSquare(db: Double) = 10.0.pow(db / 10)

    @Test
    fun steadyLevelGivesThatLevelAfterFiveSeconds() {
        val c = LeqCapture()
        repeat(249) { c.addFrame(dbToMeanSquare(-30.0)) }
        assertFalse(c.isComplete)
        c.addFrame(dbToMeanSquare(-30.0))
        // 48 kHz、每帧 960：正好 250 帧 = 5 秒
        assertTrue(c.isComplete)
        assertEquals(240_000L, c.samples)
        assertEquals(-30f, c.leqDbfs, 1e-4f)
        assertEquals(un, c.source)
    }

    @Test
    fun itIsAnEnergyAverageNotAnAverageOfDecibels() {
        val c = LeqCapture()
        repeat(125) { c.addFrame(dbToMeanSquare(-40.0)) }
        repeat(125) { c.addFrame(dbToMeanSquare(-20.0)) }
        assertTrue(c.isComplete)
        // 各 2.5 秒、相差 20 dB：比大的低 2.96 dB，不是 −30
        val expected = 10 * log10((dbToMeanSquare(-40.0) + dbToMeanSquare(-20.0)) / 2)
        assertEquals(expected.toFloat(), c.leqDbfs, 1e-4f)
        assertEquals(-22.96f, c.leqDbfs, 0.01f)
    }

    @Test
    fun countdownAndProgress() {
        val c = LeqCapture()
        assertEquals(0f, c.progress, 0f)
        assertEquals(5, c.secondsLeft)
        c.addFrame(1e-4)
        assertEquals(5, c.secondsLeft)
        repeat(49) { c.addFrame(1e-4) }
        // 1 秒后
        assertEquals(0.2f, c.progress, 1e-6f)
        assertEquals(4, c.secondsLeft)
        repeat(199) { c.addFrame(1e-4) }
        assertEquals(1, c.secondsLeft)
        c.addFrame(1e-4)
        assertEquals(0, c.secondsLeft)
        assertEquals(1f, c.progress, 0f)
    }

    @Test
    fun otherSampleRatesAndFrameSizes() {
        val c = LeqCapture()
        // 44.1 kHz、每帧 882：也是 250 帧
        repeat(249) { c.addFrame(1e-3, samples = 882, rate = 44_100) }
        assertFalse(c.isComplete)
        c.addFrame(1e-3, samples = 882, rate = 44_100)
        assertTrue(c.isComplete)
        assertEquals(-30f, c.leqDbfs, 1e-4f)
        // 帧长不整除时多出不到一帧，不截断
        val odd = LeqCapture()
        repeat(49) { odd.addFrame(1e-3, samples = 4_801) }
        assertFalse(odd.isComplete)
        odd.addFrame(1e-3, samples = 4_801)
        assertTrue(odd.isComplete)
    }

    @Test
    fun silentFramesDoNotCountAsTime() {
        val c = LeqCapture()
        repeat(100) { c.addFrame(1e-4) }
        val progress = c.progress
        // 数字静音（采样数 0）：不算时间，也不拉低平均
        repeat(100) { c.add(0.0, 0, 48_000, un) }
        assertEquals(progress, c.progress, 0f)
        repeat(150) { c.addFrame(1e-4) }
        assertTrue(c.isComplete)
        assertEquals(-40f, c.leqDbfs, 1e-4f)
    }

    @Test
    fun changingSourceStartsOver() {
        val c = LeqCapture()
        repeat(200) { c.addFrame(dbToMeanSquare(-20.0), source = un) }
        // 退回了另一个音源：灵敏度不同，前后不混在一起
        c.addFrame(dbToMeanSquare(-50.0), source = vr)
        assertEquals(vr, c.source)
        assertEquals(960L, c.samples)
        assertEquals(-50f, c.leqDbfs, 1e-4f)
        // 采样率变了也一样
        c.addFrame(dbToMeanSquare(-60.0), samples = 882, rate = 44_100, source = vr)
        assertEquals(882L, c.samples)
        assertEquals(-60f, c.leqDbfs, 1e-4f)
    }

    @Test
    fun framesAfterCompletionAreIgnored() {
        val c = LeqCapture()
        repeat(250) { c.addFrame(dbToMeanSquare(-30.0)) }
        c.addFrame(dbToMeanSquare(0.0))
        assertEquals(-30f, c.leqDbfs, 1e-4f)
        assertEquals(240_000L, c.samples)
    }

    @Test
    fun emptyCaptureHasNoLevel() {
        val c = LeqCapture()
        assertTrue(c.leqDbfs.isNaN())
        assertFalse(c.isComplete)
        c.add(Double.NaN, 960, 48_000, un)
        assertTrue(c.leqDbfs.isNaN())
    }

    // ---- 和分析器接起来 ----

    private val rate = 48_000

    private fun sine(dbfs: Double, seconds: Double, startSample: Int = 0) =
        FloatArray((seconds * rate).roundToInt()) {
            (10.0.pow(dbfs / 20) * sqrt(2.0) * sin(2 * PI * 1000.0 * (startSample + it) / rate)).toFloat()
        }

    /** 像 ViewModel 一样：每帧 process 之后把这一帧的 A 计权能量交给对比。 */
    private fun feed(analyzer: SoundAnalyzer, compare: CompareController, signal: FloatArray, source: MicAudioSource = un) {
        var i = 0
        while (i < signal.size) {
            val end = minOf(signal.size, i + rate / 50)
            if (analyzer.process(signal.copyOfRange(i, end), rate, source) != null) {
                compare.onFrame(analyzer.lastFrameSumOfSquares, analyzer.lastFrameSamples, rate, source)
            }
            i = end
        }
    }

    @Test
    fun theAnalyzersFrameEnergyGivesTheSameLeqAsItsStatistics() {
        val analyzer = SoundAnalyzer()
        val capture = LeqCapture()
        val signal = sine(-35.0, 5.0)
        var last: SoundMeasurement? = null
        var i = 0
        while (i < signal.size) {
            last = analyzer.process(signal.copyOfRange(i, i + 960), rate, un) ?: last
            capture.add(analyzer.lastFrameSumOfSquares, analyzer.lastFrameSamples, rate, un)
            i += 960
        }
        assertTrue(capture.isComplete)
        assertEquals(-35f, capture.leqDbfs, 0.02f)
        // 和分析器从头算的 LAeq 完全一致（同一段、同样的能量）
        assertEquals(last!!.leqDb - SoundMath.splOffset(un), capture.leqDbfs, 1e-3f)
    }

    @Test
    fun silentFramesFromTheAnalyzerAddNothing() {
        val analyzer = SoundAnalyzer()
        assertTrue(analyzer.process(FloatArray(960), rate, un) != null)
        assertEquals(0, analyzer.lastFrameSamples)
        assertEquals(0.0, analyzer.lastFrameSumOfSquares, 0.0)
    }

    @Test
    fun compareMeasuresThenAsksForTheReference() {
        val analyzer = SoundAnalyzer()
        val compare = CompareController()
        assertEquals(CompareStep.Idle, compare.step.value)
        // 没在对比时不攒
        feed(analyzer, compare, sine(-40.0, 1.0))
        assertEquals(CompareStep.Idle, compare.step.value)

        compare.start()
        val start = compare.step.value as CompareStep.Measuring
        assertEquals(0f, start.progress, 0f)
        assertEquals(5, start.secondsLeft)
        feed(analyzer, compare, sine(-40.0, 2.0, startSample = rate))
        val mid = compare.step.value as CompareStep.Measuring
        assertEquals(0.4f, mid.progress, 1e-4f)
        assertEquals(3, mid.secondsLeft)
        feed(analyzer, compare, sine(-40.0, 3.0, startSample = 3 * rate))
        val entry = compare.step.value as CompareStep.Entry
        assertEquals(un, entry.source)
        assertEquals(-40f, entry.leqDbfs, 0.02f)
        // 标称口径：−40 dBFS + 129.99
        assertEquals(89.99f, entry.nominalDb, 0.02f)
        // 测完之后的帧不再改它
        feed(analyzer, compare, sine(-10.0, 1.0, startSample = 6 * rate))
        assertEquals(entry, compare.step.value)

        // 参照读 87.0：偏移 −3.0，之后同样的声音读 87.0
        val calibration = SoundCalibration(InMemoryCalibrationStore()).apply { load() }
        assertEquals(-3f, calibration.calibrate(entry.source, 87f, entry.nominalDb), 0f)
        compare.finish()
        assertEquals(CompareStep.Idle, compare.step.value)
        // 上面最后 1 秒是 −10 dBFS：换一个新的分析器看同样的 −40 dBFS 稳态
        val fresh = SoundAnalyzer().apply { userCalibrationDb = calibration.offset(un) }
        var level = 0f
        val tone = sine(-40.0, 1.0)
        for (i in tone.indices step 960) level = fresh.process(tone.copyOfRange(i, i + 960), rate, un)!!.levelDb!!
        assertEquals(87f, level, 0.05f)
    }

    @Test
    fun cancellingStopsTheCaptureAndLateFramesDoNotReviveIt() {
        val analyzer = SoundAnalyzer()
        val compare = CompareController()
        compare.start()
        feed(analyzer, compare, sine(-40.0, 1.0))
        assertTrue(compare.step.value is CompareStep.Measuring)
        compare.cancel()
        assertEquals(CompareStep.Idle, compare.step.value)
        feed(analyzer, compare, sine(-40.0, 5.0, startSample = rate))
        assertEquals(CompareStep.Idle, compare.step.value)
    }

    @Test
    fun startingAgainThrowsAwayTheOldCapture() {
        val analyzer = SoundAnalyzer()
        val compare = CompareController()
        compare.start()
        feed(analyzer, compare, sine(-20.0, 4.0))
        compare.start()
        val restarted = compare.step.value as CompareStep.Measuring
        assertEquals(0f, restarted.progress, 0f)
        // 新的一次只含之后的 5 秒（之前 4 秒的 −20 dBFS 不算进去）
        feed(analyzer, compare, sine(-50.0, 5.0, startSample = 4 * rate))
        val entry = compare.step.value as CompareStep.Entry
        // LAeq 用的是 A 计权后的采样平方，不经过 Fast 时间计权，前一段只通过 A 计权滤波器几毫秒的瞬态
        // 留下一点能量（大 30 dB 的声音，约 +0.1 dB）。要是把之前 4 秒算进去，会是 −23.5 左右
        assertEquals(-50f, entry.leqDbfs, 0.2f)
    }
}
