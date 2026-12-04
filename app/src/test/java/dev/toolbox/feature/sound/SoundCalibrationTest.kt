package dev.toolbox.feature.sound

import dev.toolbox.core.source.audio.MicAudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** 校准偏移：参照 − 测得、夹在 ±15 dB、按音源分别保存、重启后还在、作用到读数和统计上。 */
class SoundCalibrationTest {

    private val un = MicAudioSource.UNPROCESSED
    private val vr = MicAudioSource.VOICE_RECOGNITION

    // ---- 偏移的计算 ----

    @Test
    fun offsetIsReferenceMinusMeasured() {
        // 手机读 64.5、手表读 61：读数要调低 3.5
        assertEquals(-3.5f, CalibrationMath.offsetFromReference(61f, 64.5f), 0f)
        assertEquals(3.2f, CalibrationMath.offsetFromReference(65.2f, 62f), 0f)
        assertEquals(-12.5f, CalibrationMath.offsetFromReference(61f, 73.5f), 0f)
        assertEquals(0f, CalibrationMath.offsetFromReference(70f, 70f), 0f)
    }

    @Test
    fun offsetIsRoundedToATenth() {
        assertEquals(-12.5f, CalibrationMath.offsetFromReference(61f, 73.53f), 0f)
        assertEquals(2.6f, CalibrationMath.offsetFromReference(64.6f, 61.96f), 0f)
    }

    @Test
    fun offsetIsClampedToFifteenDb() {
        assertEquals(15f, CalibrationMath.MAX_OFFSET_DB, 0f)
        // 差 17.5 dB（多半是摆放不同）：只设到 −15
        assertEquals(-15f, CalibrationMath.offsetFromReference(61f, 78.5f), 0f)
        assertEquals(-15f, CalibrationMath.offsetFromReference(40f, 80f), 0f)
        assertEquals(15f, CalibrationMath.offsetFromReference(90f, 60f), 0f)
        assertEquals(-15f, CalibrationMath.clampOffset(-15.04f), 0f)
        assertEquals(14.9f, CalibrationMath.clampOffset(14.94f), 0f)
        assertTrue(CalibrationMath.exceedsLimit(61f, 78.5f))
        assertTrue(CalibrationMath.exceedsLimit(76f, 60.9f))
        assertFalse(CalibrationMath.exceedsLimit(75f, 60f))
        assertFalse(CalibrationMath.exceedsLimit(61f, 64.5f))
    }

    @Test
    fun nonFiniteOffsetsMeanUncalibrated() {
        assertEquals(0f, CalibrationMath.clampOffset(Float.NaN), 0f)
        assertEquals(0f, CalibrationMath.clampOffset(Float.POSITIVE_INFINITY), 0f)
        assertEquals(0f, CalibrationMath.offsetFromReference(60f, Float.NaN), 0f)
    }

    // ---- 参照读数的输入 ----

    @Test
    fun referenceInputAcceptsNumbersInRange() {
        assertEquals(61f, CalibrationMath.parseReference("61")!!, 0f)
        assertEquals(61.5f, CalibrationMath.parseReference(" 61.5 ")!!, 0f)
        assertEquals(61.5f, CalibrationMath.parseReference("61,5")!!, 0f)
        assertNull(CalibrationMath.parseReference(""))
        assertNull(CalibrationMath.parseReference("."))
        assertNull(CalibrationMath.parseReference("abc"))
        assertNull(CalibrationMath.parseReference("19.9"))
        assertNull(CalibrationMath.parseReference("140.1"))
        assertEquals(140f, CalibrationMath.parseReference("140")!!, 0f)
    }

    @Test
    fun referenceInputKeepsDigitsAndOneDecimal() {
        assertEquals("61.5", CalibrationMath.sanitizeReferenceInput("61.5"))
        assertEquals("61.5", CalibrationMath.sanitizeReferenceInput("61,5"))
        assertEquals("61.0", CalibrationMath.sanitizeReferenceInput("61.05"))
        // 整数第 4 位、小数第 2 位都丢掉
        assertEquals("123.5", CalibrationMath.sanitizeReferenceInput("1234.56"))
        assertEquals("61.5", CalibrationMath.sanitizeReferenceInput("61..5"))
        assertEquals("615", CalibrationMath.sanitizeReferenceInput("6-1 5 dB"))
        assertEquals("", CalibrationMath.sanitizeReferenceInput("−"))
    }

    @Test
    fun referenceSteppersDoNotDrift() {
        var v = 59.9f
        repeat(10) { v = CalibrationMath.stepReference(v, CalibrationMath.REFERENCE_FINE_STEP_DB) }
        assertEquals(60.9f, v, 0f)
        repeat(3) { v = CalibrationMath.stepReference(v, -CalibrationMath.REFERENCE_COARSE_STEP_DB) }
        assertEquals(57.9f, v, 0f)
        // 夹在输入范围里
        assertEquals(20f, CalibrationMath.stepReference(20.05f, -1f), 0f)
        assertEquals(140f, CalibrationMath.stepReference(139.5f, 1f), 0f)
        // 初始值：测得的读数取到 0.1
        assertEquals(62.4f, CalibrationMath.initialReference(62.437f), 0f)
        assertEquals(20f, CalibrationMath.initialReference(Float.NaN), 0f)
    }

    // ---- 按音源保存 ----

    @Test
    fun offsetsAreKeptPerSource() {
        val store = InMemoryCalibrationStore()
        val calibration = SoundCalibration(store).apply { load() }
        calibration.set(un, -2.5f)
        assertEquals(-2.5f, calibration.offset(un), 0f)
        // 另一个音源不受影响：「未处理」打不开、退回「语音识别」时不能用「未处理」的偏移
        assertEquals(0f, calibration.offset(vr), 0f)
        calibration.set(vr, 1.5f)
        assertEquals(mapOf(un to -2.5f, vr to 1.5f), calibration.offsets.value)
        assertEquals(mapOf(un to -2.5f, vr to 1.5f), store.saved)
    }

    @Test
    fun offsetsSurviveARestart() {
        val store = InMemoryCalibrationStore()
        SoundCalibration(store).apply {
            load()
            set(un, -12.5f)
        }
        // 重启：新的对象、同一个存储
        val again = SoundCalibration(store)
        assertFalse(again.loaded.value)
        assertEquals(0f, again.offset(un), 0f)
        again.load()
        assertTrue(again.loaded.value)
        assertEquals(-12.5f, again.offset(un), 0f)
        assertEquals(0f, again.offset(vr), 0f)
    }

    @Test
    fun storedValuesOutsideTheRangeAreClampedOnLoad() {
        val calibration = SoundCalibration(InMemoryCalibrationStore(mapOf(un to -22f, vr to Float.NaN)))
        calibration.load()
        assertEquals(-15f, calibration.offset(un), 0f)
        assertEquals(0f, calibration.offset(vr), 0f)
        assertEquals(mapOf(un to -15f), calibration.offsets.value)
    }

    @Test
    fun setClampsToFifteen() {
        val store = InMemoryCalibrationStore()
        val calibration = SoundCalibration(store).apply { load() }
        assertEquals(-15f, calibration.set(un, -17.5f), 0f)
        assertEquals(-15f, store.saved[un]!!, 0f)
        assertEquals(15f, calibration.set(un, 40f), 0f)
    }

    @Test
    fun nudgeStepsHalfADecibelAndStopsAtTheLimit() {
        val calibration = SoundCalibration(InMemoryCalibrationStore()).apply { load() }
        calibration.set(un, -14.2f)
        assertEquals(-14.7f, calibration.nudge(un, -CalibrationMath.FINE_STEP_DB), 0f)
        assertEquals(-15f, calibration.nudge(un, -CalibrationMath.FINE_STEP_DB), 0f)
        assertEquals(-15f, calibration.nudge(un, -CalibrationMath.FINE_STEP_DB), 0f)
        repeat(4) { calibration.nudge(un, CalibrationMath.FINE_STEP_DB) }
        assertEquals(-13f, calibration.offset(un), 0f)
        // 微调只动这个音源
        assertEquals(0f, calibration.offset(vr), 0f)
    }

    @Test
    fun resetGoesBackToTheNominalOffset() {
        val store = InMemoryCalibrationStore()
        val calibration = SoundCalibration(store).apply { load() }
        calibration.set(un, -3f)
        calibration.set(vr, 2f)
        calibration.reset(un)
        assertEquals(0f, calibration.offset(un), 0f)
        assertEquals(mapOf(vr to 2f), calibration.offsets.value)
        // 恢复默认就是不存这一项
        assertEquals(mapOf(vr to 2f), store.saved)
    }

    @Test
    fun calibrateUsesTheNominalReadingSoRepeatingGivesTheSameOffset() {
        val calibration = SoundCalibration(InMemoryCalibrationStore()).apply { load() }
        // 只按标称灵敏度换算是 64.1，参照 61.0
        assertEquals(-3.1f, calibration.calibrate(un, 61f, 64.1f), 0f)
        // 再对比一次：测得的仍是标称口径，结果不叠加之前的偏移
        assertEquals(-3.1f, calibration.calibrate(un, 61f, 64.1f), 0f)
        assertEquals(-15f, calibration.calibrate(un, 40f, 64.1f), 0f)
    }

    @Test
    fun editsMadeBeforeLoadingWin() {
        val calibration = SoundCalibration(InMemoryCalibrationStore(mapOf(un to -4f, vr to 1f)))
        calibration.set(un, -2f)
        calibration.load()
        assertEquals(-2f, calibration.offset(un), 0f)
        assertEquals(1f, calibration.offset(vr), 0f)
    }

    // ---- 作用到读数上 ----

    private val rate = 48_000

    private fun sine(dbfs: Double, seconds: Double, startSample: Int = 0) =
        FloatArray((seconds * rate).roundToInt()) {
            (10.0.pow(dbfs / 20) * sqrt(2.0) * sin(2 * PI * 1000.0 * (startSample + it) / rate)).toFloat()
        }

    /** 像 ViewModel 一样：每帧之前按这一帧的音源取偏移。 */
    private fun SoundAnalyzer.feed(signal: FloatArray, source: MicAudioSource, calibration: SoundCalibration): SoundMeasurement {
        var last: SoundMeasurement? = null
        var i = 0
        while (i < signal.size) {
            val end = minOf(signal.size, i + rate / 50)
            userCalibrationDb = calibration.offset(source)
            last = process(signal.copyOfRange(i, end), rate, source) ?: last
            i = end
        }
        return last!!
    }

    @Test
    fun eachFrameUsesItsOwnSourcesOffset() {
        val calibration = SoundCalibration(InMemoryCalibrationStore(mapOf(un to -3f))).apply { load() }
        val tone = sine(-40.0, 0.5)
        val unprocessed = SoundAnalyzer().feed(tone, un, calibration)
        assertEquals(-40f + 129.99f - 3f, unprocessed.levelDb!!, 0.05f)
        // 退回「语音识别」：没校准过，只按它自己的标称偏移
        val fallback = SoundAnalyzer().feed(tone, vr, calibration)
        assertEquals(-40f + 112.35f, fallback.levelDb!!, 0.05f)
    }

    @Test
    fun calibrationShiftsReadingMinAvgMaxAndReferenceBucketTogether() {
        val calibration = SoundCalibration(InMemoryCalibrationStore()).apply { load() }
        val analyzer = SoundAnalyzer()
        // 未校准：−80 dBFS 读 49.99 dB(A)，落在「安静的办公室」一档
        val before = analyzer.feed(sine(-80.0, 1.0), un, calibration)
        val beforeLevel = before.levelDb!!
        assertEquals(49.99f, beforeLevel, 0.05f)
        assertEquals(2, SoundMath.referenceBucket(beforeLevel))
        calibration.set(un, -15f)
        val after = analyzer.feed(sine(-80.0, 0.02, startSample = rate), un, calibration)
        val afterLevel = after.levelDb!!
        assertEquals(beforeLevel - 15f, afterLevel, 0.05f)
        assertEquals(before.minDb - 15f, after.minDb, 0.05f)
        assertEquals(before.leqDb - 15f, after.leqDb, 0.05f)
        assertEquals(before.maxDb - 15f, after.maxDb, 0.05f)
        // 物理参照跟着读数走：34.99 落在「安静的卧室」
        assertEquals(1, SoundMath.referenceBucket(afterLevel))
    }
}
