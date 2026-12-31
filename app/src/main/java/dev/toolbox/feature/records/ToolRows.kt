package dev.toolbox.feature.records

import dev.toolbox.core.catalog.TofValues
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.measure.Pose
import dev.toolbox.core.measure.PoseFusion
import dev.toolbox.core.measure.Rotation
import dev.toolbox.core.measure.TiltMath
import dev.toolbox.core.measure.TurnAxis
import dev.toolbox.core.record.FAST_ROW_INTERVAL_NANOS
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RowThrottle
import dev.toolbox.core.record.RowWindow
import dev.toolbox.core.record.SourceRow
import dev.toolbox.core.source.MotionSample
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.add
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.core.tr
import dev.toolbox.feature.altitude.AltitudeRecording
import dev.toolbox.feature.altitude.BaroMath
import dev.toolbox.feature.altitude.VerticalSpeedEstimator
import dev.toolbox.feature.attitude.AttitudeMath
import dev.toolbox.feature.level.LevelMode
import dev.toolbox.feature.level.UprightMath
import dev.toolbox.feature.sky.SkyMath
import dev.toolbox.feature.speed.SpeedRecording
import dev.toolbox.feature.steps.StepTracker
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/**
 * 页面上没有录制按钮的工具，在「新录制」里录什么：列，和读数怎么变成一行。都是没有平滑过的原值。
 * 有录制按钮的工具用它们自己的那一份（`XxxRecording`）。不碰 Android，单元测试覆盖。
 */
internal object ToolRows {

    val ATTITUDE: List<RecordColumn> get() = listOf(
        RecordColumn("pitch", tr("俯仰（顶边抬起为正）", "Pitch (top edge up is positive)"), "°"),
        RecordColumn("roll", tr("横滚（手机接近竖直时留空）", "Roll (blank when the phone is near vertical)"), "°"),
        RecordColumn("heading", tr("航向（磁北起顺时针；手机接近竖直时留空）", "Heading (clockwise from magnetic north; blank when the phone is near vertical)"), "°"),
    )

    val COMPASS: List<RecordColumn> get() = listOf(
        RecordColumn("azimuth", tr("方位（磁北起顺时针；手机竖直时留空）", "Azimuth (clockwise from magnetic north; blank when the phone is vertical)"), "°"),
        RecordColumn("field", tr("磁场强度", "Magnetic field strength"), "µT"),
    )

    val LEVEL: List<RecordColumn> get() = listOf(
        RecordColumn("tilt", tr("倾斜角（屏幕和水平面的夹角，0 平放、90 竖直、180 朝下）", "Tilt (angle between screen and horizontal, 0 flat, 90 vertical, 180 face down)"), "°"),
        RecordColumn("tilt_x", tr("左右倾角（右边高为正）", "Left–right tilt (right side up is positive)"), "°"),
        RecordColumn("tilt_y", tr("前后倾角（顶边高为正）", "Front–back tilt (top edge up is positive)"), "°"),
        RecordColumn("edge", tr("立放时下边的坡度（右边高为正；平放时留空）", "Slope of the lower edge when upright (right side up is positive; blank when flat)"), "°"),
    )

    val GYRO_ANGLE: List<RecordColumn> get() = listOf(
        RecordColumn("angle_x", tr("绕左右方向的轴转过的角度（从开始录制时算起，0–180）", "Left–right axis rotation (from the start of recording, 0–180)"), "°"),
        RecordColumn("angle_y", tr("绕上下方向的轴转过的角度（从开始录制时算起，0–180）", "Up–down axis rotation (from the start of recording, 0–180)"), "°"),
        RecordColumn("angle_z", tr("绕垂直于屏幕的轴转过的角度（从开始录制时算起，0–180）", "Screen-normal axis rotation (from the start of recording, 0–180)"), "°"),
    )

    val STEPS: List<RecordColumn> get() = listOf(
        RecordColumn("steps", tr("步数（从开始录制算起）", "Steps (from the start of recording)"), tr("步", "steps")),
        RecordColumn("cadence", tr("步频（最近 20 秒）", "Cadence (last 20 s)"), tr("步/分", "steps/min")),
    )

    val DISTANCE: List<RecordColumn> get() = listOf(
        RecordColumn("distance", tr("距离（误差过大的读数留空）", "Distance (blank when the error is too large)"), "mm"),
        RecordColumn("sigma", tr("传感器估计的误差", "Error estimated by the sensor"), "mm"),
    )

    // 经纬度的单位写在列名里：有单位的列先画成曲线，几个工具一起录时只画第一列，画经纬度没有意思
    val GPS: List<RecordColumn> get() = listOf(
        RecordColumn("latitude", tr("纬度（WGS84，°）", "Latitude (WGS84, °)"), null),
        RecordColumn("longitude", tr("经度（WGS84，°）", "Longitude (WGS84, °)"), null),
        RecordColumn("altitude_msl", tr("海拔（海平面起算；系统不提供时留空）", "Altitude (above mean sea level; blank if not provided by the system)"), "m"),
        RecordColumn("altitude", tr("椭球高（WGS84）", "Ellipsoidal height (WGS84)"), "m"),
        RecordColumn("accuracy", tr("水平精度（系统估计，68%）", "Horizontal accuracy (system estimate, 68%)"), "m"),
        RecordColumn("vertical_accuracy", tr("垂直精度（系统估计，68%）", "Vertical accuracy (system estimate, 68%)"), "m"),
        RecordColumn("speed", tr("速度", "Speed"), "m/s"),
        RecordColumn("bearing", tr("运动方向（真北起顺时针）", "Course (clockwise from true north)"), "°"),
        RecordColumn("used", tr("参与定位的卫星数", "Satellites used in fix"), tr("颗", "satellites")),
        RecordColumn("visible", tr("可见卫星数", "Satellites in view"), tr("颗", "satellites")),
    )

    fun attitude(r: SensorReading): SourceRow {
        val attitude = AttitudeMath.upVector(r.values)?.let { AttitudeMath.fromUp(it) }
        val flat = attitude != null && !AttitudeMath.isNearVertical(attitude.pitch)
        return row(r.timestampNanos, attitude?.pitch, attitude?.roll?.takeIf { flat }, if (flat) HeadingMath.fromRotationVector(r.values) else null)
    }

    /**
     * 每条朝向读数一行，带上手里最新的磁场。
     *
     * @param heading 一条朝向读数和当时的磁场（还没来过时是 null）→ 磁北方位。
     */
    fun compass(
        readings: Flow<SensorReading>,
        magnetic: Flow<SensorReading>,
        heading: (values: FloatArray, field: FloatArray?) -> Float?,
    ): Flow<SourceRow> = channelFlow {
        val field = AtomicReference<FloatArray?>()
        launch { magnetic.collect { field.set(it.values) } }
        readings.collect { r ->
            val now = field.get()
            send(row(r.timestampNanos, heading(r.values, now), now?.let(::length)))
        }
    }

    /** 重力方向 → 倾角。不带页面上的置零：那只在那次打开时有效。 */
    fun level(readings: Flow<SensorReading>): Flow<SourceRow> = flow {
        var mode = LevelMode.FLAT
        var top: Int? = null
        readings.collect { r ->
            val tilt = TiltMath.fromGravity(r.values)
            if (tilt == null) {
                emit(row(r.timestampNanos, null, null, null, null))
                return@collect
            }
            mode = UprightMath.mode(tilt.total, mode)
            val edge = if (mode == LevelMode.UPRIGHT) {
                val angle = UprightMath.angle(r.values)
                UprightMath.edge(angle, top).also { top = it }.let { UprightMath.wrap(angle - it * 90f) }
            } else {
                null
            }
            emit(row(r.timestampNanos, tilt.total, tilt.x, tilt.y, edge))
        }
    }

    /** 每秒最多 100 行。 */
    fun gyroAngle(samples: Flow<MotionSample>): Flow<SourceRow> = flow {
        val fusion = PoseFusion()
        val throttle = RowThrottle(FAST_ROW_INTERVAL_NANOS)
        var from: Pose? = null
        samples.collect { s ->
            val pose = fusion.add(s) ?: return@collect
            val start = from?.takeIf { it.generation == pose.generation } ?: pose.also { from = it }
            if (throttle.tryPass(s.reading.timestampNanos)) {
                val (x, y, z) = TurnAxis.entries.map { abs(Rotation.turnDegrees(start.measured, pose.measured, it)) }
                emit(row(s.reading.timestampNanos, x, y, z))
            }
        }
    }

    /**
     * 每秒一行：站着不动时计步器不报，步频却在往下掉。计步器还没报过时没有行，断着（[alive] 为假）时也没有。
     *
     * @param clock `elapsedRealtimeNanos`。
     */
    fun steps(counter: Flow<SensorReading>, detector: Flow<SensorReading>?, alive: () -> Boolean, clock: () -> Long): Flow<SourceRow> = channelFlow {
        val tracker = StepTracker()
        // 两个传感器和每秒一次的，不在同一条协程里
        val lock = Any()
        synchronized(lock) { tracker.activate(clock()) }
        launch { counter.collect { r -> synchronized(lock) { tracker.onCounter(r.values[0], clock()) } } }
        if (detector != null) launch { detector.collect { synchronized(lock) { tracker.onDetector(clock()) } } }
        while (true) {
            delay(SECOND_MILLIS)
            val now = clock()
            val s = synchronized(lock) { tracker.snapshot(now) }
            if (s.hasReading && alive()) send(row(now, s.steps.toFloat(), s.cadence))
        }
    }

    fun distance(r: SensorReading): SourceRow {
        val sample = TofValues.parse(r.values)
        return row(r.timestampNanos, sample?.takeIf { it.reliable }?.distanceMm, sample?.sigmaMm)
    }

    fun gps(fixes: Flow<GnssLocation>, snapshots: Flow<GnssSnapshot>?, clock: () -> Long): Flow<SourceRow> = channelFlow {
        val sky = AtomicReference<GnssSnapshot?>()
        if (snapshots != null) launch { snapshots.collect(sky::set) }
        fixes.withEmptyRows(clock, { it.timestampNanos }) { fix -> gps(fix, sky.get()) }.collect(::send)
    }

    /** 没有定位时卫星数照记，看得出是在搜星还是没有信号。 */
    fun gps(fix: GnssLocation?, snapshot: GnssSnapshot?): DoubleArray {
        val visible = snapshot?.let { SkyMath.visibleSatellites(it.satellites) }
        return doubleArrayOf(
            fix?.latitude.orNaN(),
            fix?.longitude.orNaN(),
            fix?.mslAltitudeMeters.orNaN(),
            fix?.altitudeMeters.orNaN(),
            fix?.accuracyMeters.orNaN(),
            fix?.verticalAccuracyMeters.orNaN(),
            fix?.speedMetersPerSecond.orNaN(),
            fix?.bearingDegrees.orNaN(),
            visible?.let(SkyMath::usedCount).orNaN(),
            visible?.size.orNaN(),
        )
    }

    /** 速度表的一行带着气压计算的垂直速度；没有气压计时 [pressure] 为 null。 */
    fun speed(fixes: Flow<GnssLocation>, pressure: Flow<SensorReading>?, clock: () -> Long): Flow<SourceRow> = channelFlow {
        val vertical = AtomicReference<Double?>()
        if (pressure != null) {
            launch {
                val estimator = VerticalSpeedEstimator()
                pressure.collect { vertical.set(verticalSpeed(estimator, it)) }
            }
        }
        fixes.withEmptyRows(clock, { it.timestampNanos }) { fix ->
            DoubleArray(SpeedRecording.COLUMNS.size).also { SpeedRecording.fill(fix, vertical.get(), it) }
        }.collect(::send)
    }

    fun altitude(readings: Flow<SensorReading>, qnhHpa: Double): Flow<SourceRow> = flow {
        val estimator = VerticalSpeedEstimator()
        readings.collect { r ->
            val out = DoubleArray(AltitudeRecording.COLUMNS.size)
            AltitudeRecording.fill(out, r.x.toDouble(), qnhHpa, verticalSpeed(estimator, r))
            emit(SourceRow(r.timestampNanos, out))
        }
    }

    private fun verticalSpeed(estimator: VerticalSpeedEstimator, r: SensorReading): Double? {
        val altitude = r.x.toDouble().takeIf { it.isFinite() && it > 0 }?.let { BaroMath.altitude(it) } ?: return estimator.value
        return estimator.update(r.timestampNanos, altitude)
    }

    private fun length(v: FloatArray): Float? =
        if (v.size < 3) null else sqrt(v[0].toDouble() * v[0] + v[1].toDouble() * v[1] + v[2].toDouble() * v[2]).toFloat()

    private fun row(nanos: Long, vararg values: Float?) = SourceRow(nanos, DoubleArray(values.size) { values[it].orNaN() })

    private fun Number?.orNaN(): Double = this?.toDouble()?.takeIf { it.isFinite() } ?: Double.NaN
}

/** 每秒一条的定位、卫星状态：来一条一行；超过两秒没有新的，每秒补一行（[row] 收到的是 null），看得出信号断在哪里。 */
internal fun <T> Flow<T>.withEmptyRows(clock: () -> Long, stamp: (T) -> Long, row: (T?) -> DoubleArray): Flow<SourceRow> = channelFlow {
    val heard = AtomicLong(clock())
    // 定位的时刻比收到它早一点，可能在刚补的那一行之前：行的时间不能往回走
    val filled = AtomicLong()
    launch {
        this@withEmptyRows.collect {
            heard.set(clock())
            send(SourceRow(maxOf(stamp(it), filled.get()), row(it)))
        }
    }
    while (true) {
        delay(SECOND_MILLIS)
        val now = clock()
        if (now - heard.get() > EMPTY_AFTER_NANOS) {
            filled.set(now)
            send(SourceRow(now, row(null)))
        }
    }
}

private const val SECOND_MILLIS = 1_000L
private const val EMPTY_AFTER_NANOS = 2_000_000_000L

/**
 * 隔一段记一次时，声级一类的列怎么合成一行：这段时间的声音都算进去，按能量平均，中间响过的不会漏。
 *
 * @param means 按能量平均的列（dB）。
 * @param peak 峰值所在的列（dB）：取这段里最高的那一行，连同它的频率列 [peakHz]。
 * @param any 有过一次就算有的列（削波）。其余的列取最新的。
 */
internal class LevelWindow(
    private val means: Set<Int>,
    private val peak: Int = -1,
    private val peakHz: Int = -1,
    private val any: Int = -1,
) : RowWindow {
    private var latest: DoubleArray? = null
    private var energy = DoubleArray(0)
    private var counts = IntArray(0)
    private var top = Double.NaN
    private var topHz = Double.NaN
    private var happened = 0.0

    override fun add(values: DoubleArray) {
        if (latest == null) {
            energy = DoubleArray(values.size)
            counts = IntArray(values.size)
            top = Double.NaN
            topHz = Double.NaN
            happened = 0.0
        }
        latest = values
        for (i in means) {
            if (values[i].isNaN()) continue
            energy[i] += 10.0.pow(values[i] / 10)
            counts[i]++
        }
        if (peak >= 0 && !values[peak].isNaN() && !(values[peak] <= top)) {
            top = values[peak]
            topHz = values[peakHz]
        }
        if (any >= 0) happened = maxOf(happened, values[any])
    }

    override fun take(out: DoubleArray, offset: Int) {
        val last = latest ?: return
        for (i in last.indices) {
            out[offset + i] = when (i) {
                in means -> if (counts[i] > 0) 10 * log10(energy[i] / counts[i]) else Double.NaN
                peak -> top
                peakHz -> topHz
                any -> happened
                else -> last[i]
            }
        }
        latest = null
    }
}
