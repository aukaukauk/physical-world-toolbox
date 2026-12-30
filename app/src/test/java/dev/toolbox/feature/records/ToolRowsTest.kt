package dev.toolbox.feature.records

import dev.toolbox.core.record.SourceRow
import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.location.GnssLocation
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRowsTest {
    private val second = 1_000_000_000L

    private fun reading(nanos: Long, vararg values: Float) = SensorReading(values, nanos, SensorAccuracy.HIGH, null)

    private fun rows(flow: Flow<SourceRow>): List<DoubleArray> = runBlocking { flow.toList().map { it.values } }

    /** 绕 x 轴抬起顶边 [degrees] 度时的旋转向量。 */
    private fun pitched(degrees: Double) = reading(1, sin(degrees * PI / 360).toFloat(), 0f, 0f, cos(degrees * PI / 360).toFloat())

    @Test fun attitudeIsRawAndBlankNearVertical() {
        val tilted = ToolRows.attitude(pitched(30.0)).values
        assertEquals(30.0, tilted[0], 0.01)
        assertEquals(0.0, tilted[1], 0.01)
        assertEquals(0.0, tilted[2], 0.01)
        val upright = ToolRows.attitude(pitched(89.0)).values
        assertEquals(89.0, upright[0], 0.05)
        assertTrue(upright[1].isNaN() && upright[2].isNaN())
        assertTrue(ToolRows.attitude(reading(1, Float.NaN, 0f, 0f)).values.all { it.isNaN() })
    }

    @Test fun compassCarriesTheLatestField() {
        val turns = flow {
            delay(100)
            emit(reading(5, 0f, 0f, 0f, 1f))
        }
        val row = rows(ToolRows.compass(turns, flowOf(reading(1, 30f, 0f, 40f))) { _, field -> field?.get(0) }).single()
        assertEquals(listOf(30.0, 50.0), row.toList())
        val none = rows(ToolRows.compass(flowOf(reading(5, 0f, 0f, 0f, 1f)), emptyFlow()) { _, _ -> null }).single()
        assertTrue(none.all { it.isNaN() })
    }

    @Test fun levelGivesTheEdgeOnlyWhenStanding() {
        val lying = reading(1, 0f, 0f, 9.81f)
        val leaning = reading(2, sin(5 * PI / 180).toFloat(), cos(5 * PI / 180).toFloat(), 0f)
        val sideways = reading(3, 1f, 0f, 0f)
        val (flat, standing, side) = rows(ToolRows.level(listOf(lying, leaning, sideways).asFlow()))
        assertEquals(0.0, flat[0], 0.01)
        assertTrue(flat[3].isNaN())
        assertEquals(90.0, standing[0], 0.01)
        assertEquals(5.0, standing[3], 0.01)
        // 横过来立着，下边照样是平的
        assertEquals(0.0, side[3], 0.01)
    }

    @Test fun gyroAngleAddsUpFromTheStart() {
        // 每秒转 90°，转一秒
        val turning = (0..100).map { reading(second + it * second / 100, 0f, 0f, (PI / 2).toFloat()) }
        val angles = rows(ToolRows.gyroAngle(turning.asFlow())).map { it[0] }
        assertEquals(0.0, angles.first(), 1e-6)
        assertEquals(90.0, angles.last(), 0.5)
    }

    @Test fun replayDoesNotChangeTheGyroZero() {
        val old = reading(second - 90_000_000L, 0f, 0f, 4f)
        val start = reading(second, 0f, 0f, 0f)
        val next = reading(second + 10_000_000L, 0f, 0f, 0f)
        val from = rows(ToolRows.gyroAngle(flowOf(old, start, next), second))
        assertEquals(listOf(0.0, 0.0), from.map { it[0] })
        assertEquals(0.0, rows(ToolRows.gyroAngle(flowOf(old, next), second)).single()[0], 0.0)
    }

    @Test fun gyroDoesNotClaimTheSameReferenceAfterAnInterruption() {
        val timestamps = listOf(0L, 250_000_000L, 500_000_001L, 510_000_001L, 505_000_001L)
        val samples = rows(ToolRows.gyroAngle(timestamps.map { reading(it + second, 0f, 0f, 1f) }.asFlow()))
        assertTrue(samples.all { it.size == ToolRows.GYRO_ANGLE.size })
        assertEquals(listOf(1.0, 1.0, 2.0, 2.0, 3.0), samples.map { it.last() })
        assertTrue(samples[1][0] > 14.0)
        assertEquals(0.0, samples[2][0], 0.0)
        assertEquals(0.0, samples[4][0], 0.0)
    }

    @Test fun stepsAreCountedFromTheStart() = runBlocking {
        val now = AtomicLong(second)
        val counter = flow {
            emit(reading(1, 5_000f))
            emit(reading(2, 5_012f))
            delay(60_000)
        }
        val row = ToolRows.steps(counter, null, { true }, { now.addAndGet(second) }).take(1).toList().single()
        assertEquals(12.0, row.values[0], 0.0)
    }

    @Test fun replayBeforeStepsRecordingCannotSetTheCadence() = runTest {
        var now = 10 * second
        val counter = flowOf(reading(now, 500f))
        val detector = flow {
            now += 1_000_000L
            emit(reading(second, 1f))
            now = 15 * second
        }
        val row = ToolRows.steps(counter, detector, { true }, { now }).take(1).toList().single()
        assertTrue(row.values.contentEquals(doubleArrayOf(0.0, 0.0)))
    }

    @Test fun unreliableDistancesAreLeftBlank() {
        fun tof(distance: Float, sigma: Float) = ToolRows.distance(reading(1, distance, 0f, distance - 3, distance + 3, 0f, sigma)).values
        assertEquals(500.0, tof(500f, 1f)[0], 0.0)
        assertTrue(tof(500f, 9f)[0].isNaN())
        assertEquals(9.0, tof(500f, 9f)[1], 0.0)
        assertTrue(ToolRows.distance(reading(1, 5f)).values.all { it.isNaN() })
    }

    private fun fix(nanos: Long) = GnssLocation(
        latitude = 12.5, longitude = 34.5, accuracyMeters = 4f, altitudeMeters = 20.0, verticalAccuracyMeters = null,
        mslAltitudeMeters = 10.0, mslAltitudeAccuracyMeters = null, speedMetersPerSecond = 1.5f, speedAccuracyMetersPerSecond = null,
        bearingDegrees = null, bearingAccuracyDegrees = null, provider = "gps", timeMillis = 0, timestampNanos = nanos,
    )

    @Test fun gpsRowsLeaveMissingValuesBlank() {
        val row = ToolRows.gps(fix(1), null)
        assertEquals(ToolRows.GPS.size, row.size)
        assertEquals(listOf(12.5, 34.5, 10.0, 20.0, 4.0), row.take(5))
        assertEquals(1.5, row[6], 0.0)
        assertTrue(listOf(5, 7, 8, 9).all { row[it].isNaN() })
        assertTrue(ToolRows.gps(null, null).all { it.isNaN() })
    }

    @Test fun horizontalSpeedHasAnExplicitSegmentEvenWithoutAPressureSensor() = runTest {
        var now = second
        val input = flow {
            emit(fix(now))
            delay(500L)
            now = 4 * second
            delay(1000L)
            now = 5 * second
            emit(fix(now))
        }
        val received = ToolRows.speed(input, null) { now }.take(3).toList()
        assertTrue(received.all { it.values.size == ToolRows.SPEED.size })
        assertEquals(listOf(1.0, 0.0, 2.0), received.map { it.values.last() })
        assertTrue(received[1].values.dropLast(1).all { it.isNaN() })
    }

    @Test fun aLostSignalLeavesEmptyRowsAndTimeNeverRunsBackwards() = runBlocking {
        // 每看一次钟过三秒：第一秒就已经两秒多没有定位
        val now = AtomicLong(0)
        val fixes = flow {
            delay(1_500)
            emit(fix(1))
        }
        val rows = ToolRows.gps(fixes, null) { now.addAndGet(3 * second) }.take(2).toList()
        assertTrue(rows[0].values.all { it.isNaN() })
        assertEquals(12.5, rows[1].values[0], 0.0)
        assertTrue(rows[1].timestampNanos >= rows[0].timestampNanos)
    }

    @Test fun auxiliaryStreamsExpireWithoutDroppingTheMainMeasurement() = runTest {
        val data = flowOf(reading(second, 1000f), reading(2 * second, 999.9f), reading(3 * second, 999.8f))
        val primary = flow {
            delay(5)
            emit(fix(3 * second))
            emit(fix(60 * second))
        }
        val samples = ToolRows.speed(primary, data) { 60 * second }.take(2).toList()
        assertTrue(samples.first().values[6].isFinite())
        assertTrue(samples.last().values[6].isNaN())
        assertEquals(1.5, samples.last().values[0], 0.0)
        val lost = ToolRows.speed(primary, data, available = { false }) { 60 * second }.take(2).toList()
        assertTrue(lost.all { it.values[6].isNaN() })
        val turns = flow {
            delay(5)
            emit(reading(3 * second, 8f))
            emit(reading(60 * second, 9f))
        }
        val field = flowOf(reading(3 * second, 30f, 0f, 40f))
        val independent = ToolRows.compass(turns, field) { v, _ -> v[0] }.toList()
        assertEquals(50.0, independent.first().values[1], 0.0)
        assertEquals(9.0, independent.last().values[0], 0.0)
        assertTrue(independent.last().values[1].isNaN())
        val fallback = ToolRows.compass(turns, field) { _, v -> v?.first() }.toList()
        assertTrue(fallback.last().values.all { it.isNaN() })
        val holds = ToolRows.compass(turns, field, onChange = true) { _, v -> v?.first() }.toList()
        assertEquals(30.0, holds.last().values[0], 0.0)
        val failed = ToolRows.compass(turns, field, onChange = true, available = { false }) { _, v -> v?.first() }.toList()
        assertTrue(failed.all { row -> row.values.all { it.isNaN() } })
    }

    @Test fun altitudeUsesTheSavedReference() {
        val row = rows(ToolRows.altitude(flowOf(reading(1, 1000f)), qnhHpa = 1000.0)).single()
        assertEquals(1000.0, row[0], 0.0)
        assertEquals(0.0, row[1], 0.01)
        assertEquals(1000.0, row[2], 0.0)
    }

    @Test fun levelsOfAWindowAreAveragedByEnergyAndThePeakIsKept() {
        val window = LevelWindow(means = setOf(2), peak = 1, peakHz = 0, any = 4)
        window.add(doubleArrayOf(440.0, 70.0, 80.0, 1.0, 1.0))
        window.add(doubleArrayOf(100.0, 50.0, 60.0, 2.0, 0.0))
        window.add(doubleArrayOf(Double.NaN, Double.NaN, Double.NaN, 3.0, 0.0))
        val out = DoubleArray(6) { Double.NaN }
        window.take(out, 1)
        assertEquals(440.0, out[1], 0.0)
        assertEquals(70.0, out[2], 0.0)
        // 80 dB 和 60 dB 一样久：比 80 低 3 dB，不是 70
        assertEquals(77.03, out[3], 0.01)
        assertEquals(3.0, out[4], 0.0)
        assertEquals(1.0, out[5], 0.0)

        // 下一段从头算；没有读数的一段留空
        val empty = DoubleArray(5) { Double.NaN }
        window.take(empty, 0)
        assertTrue(empty.all { it.isNaN() })
        window.add(doubleArrayOf(200.0, 40.0, 40.0, 4.0, 0.0))
        window.take(empty, 0)
        assertEquals(listOf(200.0, 40.0, 4.0, 0.0), listOf(empty[0], empty[1], empty[3], empty[4]))
        assertEquals(40.0, empty[2], 1e-9)
    }
}
