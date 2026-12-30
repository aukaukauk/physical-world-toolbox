package dev.toolbox.feature.records

import android.hardware.Sensor
import android.os.SystemClock
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SensorTypes
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.record.RecordedSource
import dev.toolbox.core.record.RowThrottle
import dev.toolbox.core.record.SourceRow
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.source.DataSources
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.Reading
import dev.toolbox.core.source.ReportingMode
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorSource
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.SensorThread
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.audio.MicrophoneSource
import dev.toolbox.core.source.battery.BatterySource
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import dev.toolbox.core.source.gnss.GnssSnapshot
import dev.toolbox.core.source.location.LocationFix
import dev.toolbox.feature.altitude.AltitudeRecording
import dev.toolbox.feature.altitude.BaroMath
import dev.toolbox.feature.altitude.ReferenceStore
import dev.toolbox.feature.battery.BatteryRecording
import dev.toolbox.feature.cellsignal.CellRecording
import dev.toolbox.feature.colortemp.CctSensorReader
import dev.toolbox.feature.colortemp.CctSensorRecording
import dev.toolbox.feature.datasource.radio.BluetoothRecording
import dev.toolbox.feature.datasource.radio.WifiDetailRecording
import dev.toolbox.feature.gmeter.GMeterRecording
import dev.toolbox.feature.light.LightRecording
import dev.toolbox.feature.light.LightSide
import dev.toolbox.feature.sky.SkyRecording
import dev.toolbox.feature.sound.SoundAnalyzer
import dev.toolbox.feature.sound.SoundCalibration
import dev.toolbox.feature.sound.SoundMath
import dev.toolbox.feature.sound.SoundRecording
import dev.toolbox.feature.spectrum.SpectrumAnalyzer
import dev.toolbox.feature.spectrum.SpectrumRecordRows
import dev.toolbox.feature.spectrum.SpectrumRecording
import dev.toolbox.feature.vibration.VibrationAnalyzer
import dev.toolbox.feature.vibration.VibrationRecording
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 能在后台录的工具：一直在量一个数的。只发出的、点一下量一次的、要开相机的不在里面（相机在后台会被系统关掉）。 */
object RecordableTools {

    private val ALL = listOf(
        ToolId.LIGHT_METER, ToolId.COLOR_TEMPERATURE, ToolId.LASER_DISTANCE,
        ToolId.SOUND_LEVEL, ToolId.SPECTRUM,
        ToolId.G_METER, ToolId.ATTITUDE, ToolId.VIBRATION_SPECTRUM, ToolId.PEDOMETER, ToolId.LEVEL, ToolId.GYRO_ANGLE,
        ToolId.COMPASS, ToolId.ALTITUDE_PRESSURE, ToolId.GPS, ToolId.SPEEDOMETER, ToolId.SKY_VIEW,
        ToolId.CELLULAR, ToolId.WIFI_SIGNAL, ToolId.BLE_SCAN,
        ToolId.BATTERY,
    )

    /** 本机能录的，按目录里的分类和先后。 */
    fun on(hardware: HardwareInventory): List<ToolId> = ALL.filter { id ->
        when (id) {
            // 没有后置色温传感器的手机用相机量，后台录不了
            ToolId.COLOR_TEMPERATURE -> hardware.backCct != null
            ToolId.LASER_DISTANCE -> hardware.tof != null
            else -> hardware.supports(ToolCatalog[id])
        }
    }

    /** 录它要的权限；不要权限的为 null。蜂窝的信号强度不要权限，给了精确位置才有小区那两列。 */
    fun permission(id: ToolId): AppPermission? = when (id) {
        ToolId.SOUND_LEVEL, ToolId.SPECTRUM -> AppPermission.MICROPHONE
        ToolId.GPS, ToolId.SPEEDOMETER, ToolId.SKY_VIEW -> AppPermission.LOCATION_PRECISE
        ToolId.PEDOMETER -> AppPermission.ACTIVITY_RECOGNITION
        ToolId.BLE_SCAN -> AppPermission.NEARBY_DEVICES
        else -> null
    }
}

/**
 * 每个工具在后台录什么。列和工具页自己录的一样（页面上没有录制按钮的见 [ToolRows]），都不经过页面。
 *
 * @param lightOptions 照度计上次选的是哪一面。
 */
class ToolRecordings(
    private val sources: DataSources,
    private val sound: SoundCalibration,
    private val reference: ReferenceStore,
    private val lightOptions: ToolOptions,
) {
    private val hardware get() = sources.hardware
    private val clock = SystemClock::elapsedRealtimeNanos

    /** 本机没有它要的传感器时为 null。 */
    suspend fun of(tool: ToolId, interval: RecordInterval): RecordedSource? = when (tool) {
        ToolId.LIGHT_METER -> light(interval)
        ToolId.COLOR_TEMPERATURE -> hardware.backCct?.let { sources.sensor(it.key) }?.let { s ->
            sensor(tool, s, CctSensorRecording.COLUMNS) { start -> colorTemperature(s.during(interval, start)) }
        }
        ToolId.LASER_DISTANCE -> hardware.tof?.let { sources.sensor(it.key) }?.let { s ->
            sensor(tool, s, ToolRows.DISTANCE) { start -> s.during(interval, start).map(ToolRows::distance) }
        }
        ToolId.SOUND_LEVEL -> sources.microphone?.let { mic ->
            microphone(tool, mic, SoundRecording.COLUMNS, LevelWindow(means = setOf(0))) { start -> level(mic, start) }
        }
        ToolId.SPECTRUM -> sources.microphone?.let { mic ->
            val levels = setOf(SpectrumRecording.TOTAL_DB) + SpectrumRecording.OCTAVE_CENTERS_HZ.indices.map { i -> SpectrumRecording.FIRST_OCTAVE + i }
            val window = LevelWindow(levels, SpectrumRecording.PEAK_DB, SpectrumRecording.PEAK_HZ, SpectrumRecording.CLIPPED)
            microphone(tool, mic, SpectrumRecording.COLUMNS, window) { start -> spectrum(mic, start) }
        }
        ToolId.G_METER -> sources.sensor(DataSourceId.ACCELEROMETER)?.let { s ->
            sensor(tool, s, GMeterRecording.COLUMNS) { start ->
                s.during(interval, start).rows(GMeterRecording.COLUMNS) { r, out -> GMeterRecording.fill(r.values, s.info.maximumRange, out) }
            }
        }
        ToolId.ATTITUDE -> sources.sensor(DataSourceId.ROTATION_VECTOR)?.let { s ->
            sensor(tool, s, ToolRows.ATTITUDE) { start -> s.during(interval, start).map(ToolRows::attitude) }
        }
        ToolId.VIBRATION_SPECTRUM -> sources.sensor(DataSourceId.ACCELEROMETER)?.let { s ->
            sensor(tool, s, VibrationRecording.COLUMNS) { start -> vibration(s, start) }
        }
        ToolId.PEDOMETER -> steps()
        ToolId.LEVEL -> (sources.sensor(DataSourceId.GRAVITY) ?: sources.sensor(DataSourceId.ACCELEROMETER))?.let { s ->
            sensor(tool, s, ToolRows.LEVEL) { start -> ToolRows.level(s.during(interval, start)) }
        }
        // 角度是一条一条累加出来的，记得再稀也要按平时的快慢读
        ToolId.GYRO_ANGLE -> sources.sensor(DataSourceId.GYROSCOPE)?.let { s ->
            sensor(tool, s, ToolRows.GYRO_ANGLE) { start -> ToolRows.gyroAngle(s.readings, start).flowOn(SensorThread.dispatcher) }
        }
        ToolId.COMPASS -> compass(interval)
        ToolId.ALTITUDE_PRESSURE -> sources.sensor(DataSourceId.PRESSURE)?.let { s ->
            val qnh = seaLevelHpa()
            sensor(tool, s, AltitudeRecording.COLUMNS) { start -> ToolRows.altitude(s.during(interval, start, SLOWEST_PRESSURE_MICROS), qnh) }
        }
        ToolId.GPS -> RecordedSource(
            DataSourceId.GNSS.key, ToolRows.GPS,
            { start -> ToolRows.gps(sources.location.gnssLocations.since(start), sources.gnssStatus?.readings?.since(start), clock) },
            tool = tool,
        )
        ToolId.SPEEDOMETER -> {
            val pressure = sources.sensor(DataSourceId.PRESSURE)
            RecordedSource(
                DataSourceId.GNSS.key, ToolRows.SPEED,
                { start ->
                    ToolRows.speed(
                        sources.location.gnssLocations.since(start), pressure?.during(interval, start, SLOWEST_PRESSURE_MICROS),
                        available = { pressure?.status?.value == SensorStatus.Listening }, clock = clock,
                    )
                },
                tool = tool, others = setOfNotNull(pressure?.key),
            )
        }
        ToolId.SKY_VIEW -> sources.gnssStatus?.let { gnss ->
            RecordedSource(gnss.key, SkyRecording.COLUMNS, { start -> sky(gnss.readings.since(start), sources.location.gnssFixes.since(start)) }, tool = tool)
        }
        ToolId.CELLULAR -> cells()
        ToolId.WIFI_SIGNAL -> sources.wifi?.let { wifi ->
            val rows = wifi.readings.map { r -> row(r.timestampNanos, WifiDetailRecording.COLUMNS) { WifiDetailRecording.fill(r, it) } }
            RecordedSource(wifi.key, WifiDetailRecording.COLUMNS, { rows }, tool = tool)
        }
        ToolId.BLE_SCAN -> sources.bluetooth?.let { scan ->
            RecordedSource(
                scan.key, BluetoothRecording.COLUMNS,
                { start ->
                    scan.readings.since(start).mapNotNull { s ->
                        if (BluetoothRecording.stopsRecording(s.state)) null else row(s.timestampNanos, BluetoothRecording.COLUMNS) { BluetoothRecording.fill(s, it) }
                    }
                },
                lost = scan.readings.map { BluetoothRecording.stopsRecording(it.state) },
                tool = tool,
            )
        }
        ToolId.BATTERY -> sources.battery?.let { b -> RecordedSource(b.key, BatteryRecording.COLUMNS, { start -> battery(b, start) }, tool = tool) }
        else -> null
    }

    /** 哪一面跟着照度计页上次选的。 */
    private fun light(interval: RecordInterval): RecordedSource? {
        val back = hardware.backLight?.takeIf { lightOptions.choice(OptionKey.SIDE, LightSide.FRONT) == LightSide.BACK }?.let { sources.sensor(it.key) }
        val source = back ?: sources.sensor(DataSourceId.LIGHT) ?: return null
        val columns = LightRecording.columns(if (back != null) LightSide.BACK else LightSide.FRONT)
        return sensor(ToolId.LIGHT_METER, source, columns) { start ->
            source.during(interval, start).rows(columns) { r, out -> LightRecording.fill(out, r.x) }
        }
    }

    private fun compass(interval: RecordInterval): RecordedSource? {
        val magnetic = sources.sensor(DataSourceId.MAGNETIC_FIELD) ?: return null
        val rotation = sources.sensor(DataSourceId.ROTATION_VECTOR)
        val source = rotation ?: sources.sensor(DataSourceId.ACCELEROMETER) ?: return null
        return sensor(ToolId.COMPASS, source, ToolRows.COMPASS, others = setOf(magnetic.key)) { start ->
            ToolRows.compass(
                source.during(interval, start), magnetic.during(interval, start),
                onChange = magnetic.reportsOnChange, available = { magnetic.status.value == SensorStatus.Listening },
            ) { values, field ->
                if (rotation != null) HeadingMath.fromRotationVector(values) else field?.let { HeadingMath.fromAccelerometerAndMagnetometer(values, it) }
            }
        }
    }

    private fun steps(): RecordedSource? {
        val counter = sources.sensor(DataSourceId.STEP_COUNTER) ?: return null
        val detector = hardware.sensors.firstOrNull { it.type == Sensor.TYPE_STEP_DETECTOR && it.isDefault }?.let { sources.sensor(it.key) }
        return sensor(ToolId.PEDOMETER, counter, ToolRows.STEPS, others = setOfNotNull(detector?.key)) { start ->
            // 计步器的累计值可作起始基准，单步事件只能取本次激活以后的。
            ToolRows.steps(counter.readings, detector?.readings, alive = { counter.status.value !is SensorStatus.Unavailable }, clock, start)
        }
    }

    private fun cells(): RecordedSource? {
        val cellular = sources.cellular ?: return null
        val rows = channelFlow {
            val cells = AtomicReference<SimCellsSnapshot?>()
            // 没有精确位置权限时它自己就结束了
            launch { cellular.simCells.collect(cells::set) }
            cellular.readings.collect { send(SourceRow(it.timestampNanos, CellRecording.row(it, cells.get()))) }
        }
        return RecordedSource(cellular.key, CellRecording.COLUMNS, { rows }, onChange = true, tool = ToolId.CELLULAR)
    }

    private fun colorTemperature(readings: Flow<SensorReading>): Flow<SourceRow> = flow {
        val reader = CctSensorReader()
        readings.collect { r ->
            val sample = reader.read(r.values) ?: return@collect
            emit(row(r.timestampNanos, CctSensorRecording.COLUMNS) { CctSensorRecording.fill(it, sample) })
        }
    }

    private fun level(mic: MicrophoneSource, start: Long): Flow<SourceRow> {
        return flow {
            val analyzer = SoundAnalyzer()
            analyzer.spectrumWanted = false
            mic.readings.since(start).collect { frame ->
                val offset = sound.offset(frame.audioSource)
                analyzer.userCalibrationDb = offset
                val result = analyzer.process(frame.samples, frame.sampleRateHz, frame.audioSource, frame.timestampNanos) ?: return@collect
                emit(SourceRow(frame.timestampNanos, doubleArrayOf(result.levelDb?.toDouble() ?: Double.NaN, offset.toDouble())))
            }
        }.flowOn(Dispatchers.Default)
    }

    private fun spectrum(mic: MicrophoneSource, start: Long): Flow<SourceRow> {
        return flow {
            val analyzer = SpectrumAnalyzer()
            val rows = SpectrumRecordRows()
            mic.readings.since(start).collect { frame ->
                val offset = SoundMath.splOffset(frame.audioSource) + sound.offset(frame.audioSource)
                analyzer.process(frame.samples, frame.sampleRateHz, offset, frame.timestampNanos) ?: return@collect
                val ready = rows.add(
                    analyzer.lastFramePower, frame.samples.size, frame.sampleRateHz, analyzer.currentBinHz, offset, analyzer.lastFrameClipped,
                )
                if (ready) emit(SourceRow(frame.timestampNanos, rows.row.copyOf()))
            }
        }.flowOn(Dispatchers.Default)
    }

    /** 和振动分析页的「标准」档一样：每秒 200 条进缓冲，每四分之一秒分析一次。 */
    private fun vibration(source: SensorSource, start: Long): Flow<SourceRow> = channelFlow {
        val analyzer = VibrationAnalyzer()
        val newest = AtomicLong()
        launch(SensorThread.dispatcher) {
            source.readings(VIBRATION_PERIOD_MICROS).since(start).collect {
                analyzer.add(it.timestampNanos, it.values)
                newest.set(it.timestampNanos)
            }
        }
        var analysed = 0L
        while (true) {
            delay(VIBRATION_ROW_MILLIS)
            // 传感器断了以后缓冲里还是旧的，不能接着写
            val now = newest.get()
            if (now == analysed) continue
            analysed = now
            val spectrum = analyzer.analyze() ?: continue
            send(row(clock(), VibrationRecording.COLUMNS) { VibrationRecording.fill(spectrum, it) })
        }
    }.flowOn(Dispatchers.Default)

    private fun sky(snapshots: Flow<GnssSnapshot>, fixes: Flow<LocationFix>): Flow<SourceRow> = channelFlow {
        val fix = AtomicReference<LocationFix?>()
        launch { fixes.collect(fix::set) }
        snapshots.withEmptyRows(clock, { it.timestampNanos }) { s ->
            DoubleArray(SkyRecording.COLUMNS.size).also { SkyRecording.fill(s, fix.get(), it) }
        }.collect(::send)
    }

    private fun battery(source: BatterySource, start: Long): Flow<SourceRow> = flow {
        val throttle = RowThrottle(BatteryRecording.MIN_ROW_INTERVAL_NANOS)
        source.readings.since(start).collect { r ->
            if (throttle.tryPass(r.timestampNanos)) emit(row(r.timestampNanos, BatteryRecording.COLUMNS) { BatteryRecording.fill(r, it) })
        }
    }

    /** 海拔页上次校准的海平面气压；没校准过、放得太久的按标准大气。 */
    private suspend fun seaLevelHpa(): Double =
        withContext(Dispatchers.IO) { reference.load() }?.takeUnless { it.isOutdated(System.currentTimeMillis()) }?.qnhHpa ?: BaroMath.STANDARD_HPA

    private fun sensor(
        tool: ToolId,
        source: SensorSource,
        columns: List<RecordColumn>,
        others: Set<SourceKey> = emptySet(),
        rows: (Long) -> Flow<SourceRow>,
    ): RecordedSource = RecordedSource(
        source.key, columns, rows,
        onChange = source.reportsOnChange && tool != ToolId.PEDOMETER,
        steady = source.reportsSteadily,
        lost = source.lost,
        reopen = source::retry,
        tool = tool,
        others = others,
    )

    private suspend fun microphone(
        tool: ToolId,
        mic: MicrophoneSource,
        columns: List<RecordColumn>,
        window: LevelWindow,
        rows: (Long) -> Flow<SourceRow>,
    ): RecordedSource {
        withContext(Dispatchers.IO) { sound.load() }
        return RecordedSource(mic.key, columns, rows, steady = true, window = window, lost = mic.lost, reopen = mic::retry, tool = tool)
    }

    private fun Flow<SensorReading>.rows(columns: List<RecordColumn>, fill: (SensorReading, DoubleArray) -> Unit): Flow<SourceRow> =
        map { r -> row(r.timestampNanos, columns) { fill(r, it) } }

    private companion object {
        /** 垂直速度由几秒里的气压算出来，读得再稀就算不准了。 */
        const val SLOWEST_PRESSURE_MICROS = 500_000

        const val VIBRATION_PERIOD_MICROS = 5_000
        const val VIBRATION_ROW_MILLIS = 250L

        inline fun row(nanos: Long, columns: List<RecordColumn>, fill: (DoubleArray) -> Unit) = SourceRow(nanos, DoubleArray(columns.size).also(fill))
    }
}

/** 在读数改变积分、频谱、计时等状态之前丢掉旧帧。变了才报的传感器需要补当前值。 */
internal fun <T : Reading> Flow<T>.since(start: Long): Flow<T> = filter { it.timestampNanos >= start }

internal fun SensorSource.during(interval: RecordInterval, start: Long, slowestMicros: Int = Int.MAX_VALUE): Flow<SensorReading> {
    val stream = at(interval, slowestMicros)
    return if (reportsOnChange) stream else stream.since(start)
}

/** 按 [interval] 要多快读多快，见 [NewRecording.periodMicros]；最慢不慢过 [slowestMicros]。 */
internal fun SensorSource.at(interval: RecordInterval, slowestMicros: Int = Int.MAX_VALUE): Flow<SensorReading> =
    NewRecording.periodMicros(interval)?.let { readings(minOf(it, slowestMicros)) } ?: readings

internal val SensorSource.reportsOnChange: Boolean get() = info.reportingMode == ReportingMode.ON_CHANGE

/** 厂商私有的不敢说：登记成一直报的，也有变了才报的。 */
internal val SensorSource.reportsSteadily: Boolean
    get() = info.reportingMode == ReportingMode.CONTINUOUS && !SensorTypes.isVendorType(info.type)

internal val SensorSource.lost: Flow<Boolean>
    get() = status.mapNotNull {
        when (it) {
            is SensorStatus.Unavailable -> true
            SensorStatus.Listening -> false
            SensorStatus.Idle -> null
        }
    }

internal val MicrophoneSource.lost: Flow<Boolean>
    get() = status.mapNotNull {
        when (it) {
            is MicStatus.Failed -> true
            is MicStatus.Running -> false
            else -> null
        }
    }
