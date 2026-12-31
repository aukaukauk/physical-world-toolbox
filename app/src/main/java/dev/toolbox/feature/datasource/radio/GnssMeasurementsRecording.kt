package dev.toolbox.feature.datasource.radio

import android.location.GnssStatus
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.gnss.AdrState
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.adrStateOf
import dev.toolbox.core.source.gnss.agcL1Db
import dev.toolbox.core.source.gnss.agcL5Db
import dev.toolbox.core.source.gnss.dualFrequencyCount
import dev.toolbox.core.tr

/**
 * GNSS 原始观测量页录什么：每个历元（约每秒一次）一行摘要，不录每颗卫星每个频点的明细。
 *
 * 数据源给的每条观测量只有星座、编号、载波频率、C/N0、伪距率、载波相位状态和 AGC（见 [GnssObservation]），
 * 没有伪距、载波相位的数值和接收机钟，所以这里也没有钟差一类的列。频段、双频、载波相位状态、AGC L1 的归类
 * 都用 `core/source/gnss/GnssMeasurementMath.kt` 里的函数，和页面一样。
 *
 * - 状态不是「正在收到观测量」时不能开始；录制中变成不支持、定位关了、没有权限时停止（数据源中断）。
 * - 超过 [EMPTY_ROW_AFTER_NANOS] 没有新的历元时，每秒补一行全空的（不知道有几条，不是 0 条）。
 * - 收到了历元、但一条观测量也没有时，条数是 0，C/N0 两格留空，AGC 照样记（它和有没有卫星无关）。
 */
internal object GnssMeasurementsRecording {
    val SOURCE_KEY: String = DataSourceId.GNSS_MEASUREMENTS.key.encode()

    /** 超过这么久没有新的历元，每秒补一行空的（多数芯片每秒一个历元，留出余量）。 */
    const val EMPTY_ROW_AFTER_NANOS = 2_000_000_000L

    /** 按星座分的条数，顺序和列一致（和卫星天空图的录制一样分五类）。 */
    private val CONSTELLATIONS = listOf(
        GnssStatus.CONSTELLATION_GPS,
        GnssStatus.CONSTELLATION_BEIDOU,
        GnssStatus.CONSTELLATION_GALILEO,
        GnssStatus.CONSTELLATION_GLONASS,
    )

    val COLUMNS: List<RecordColumn> get() = listOf(
        RecordColumn("observations", tr("这一历元的观测量条数（每颗卫星每个频点一条）", "Measurements in this epoch (one per satellite and frequency)"), tr("条", "count")),
        RecordColumn("satellites", tr("有观测量的卫星数（多频点算一颗）", "Satellites with measurements (multi-frequency counts as one)"), tr("颗", "satellites")),
        RecordColumn("gps", tr("GPS 观测量条数", "GPS measurements"), tr("条", "count")),
        RecordColumn("beidou", tr("北斗观测量条数", "BeiDou measurements"), tr("条", "count")),
        RecordColumn("galileo", tr("Galileo 观测量条数", "Galileo measurements"), tr("条", "count")),
        RecordColumn("glonass", tr("GLONASS 观测量条数", "GLONASS measurements"), tr("条", "count")),
        RecordColumn("other", tr("其他星座观测量条数（QZSS、NavIC、SBAS 等）", "Other constellations, measurements (QZSS, NavIC, SBAS etc.)"), tr("条", "count")),
        RecordColumn("dual_frequency", tr("双频卫星数（两个及以上频段都有观测量）", "Dual-frequency satellites (measurements in two or more bands)"), tr("颗", "satellites")),
        RecordColumn("cn0_mean", tr("所有观测量的平均载噪比 C/N0", "Mean C/N0 of all measurements"), "dB-Hz"),
        RecordColumn("cn0_max", tr("最高载噪比 C/N0", "Highest C/N0"), "dB-Hz"),
        RecordColumn("adr_valid", tr("载波相位有效的观测量条数", "Measurements with valid carrier phase"), tr("条", "count")),
        RecordColumn("adr_broken", tr("载波相位重置或周跳的观测量条数", "Measurements with carrier phase reset or cycle slip"), tr("条", "count")),
        RecordColumn("agc_l1", tr("L1 频点的自动增益 AGC（系统不报告时留空）", "AGC at L1 (blank if not reported)"), "dB"),
        RecordColumn("agc_l5", tr("L5 频点的自动增益 AGC（系统不报告时留空）", "AGC at L5 (blank if not reported)"), "dB"),
    )

    /** 把一个历元填进 [out]（长度等于 [COLUMNS]）；[snapshot] 为 null（断了）时整行留空。 */
    fun fill(snapshot: GnssMeasurementSnapshot?, out: DoubleArray) {
        out.fill(Double.NaN)
        if (snapshot == null) return
        val obs = snapshot.observations
        out[0] = obs.size.toDouble()
        out[1] = obs.mapTo(HashSet()) { it.constellationType to it.svid }.size.toDouble()
        val byType = obs.groupingBy { it.constellationType }.eachCount()
        CONSTELLATIONS.forEachIndexed { i, type -> out[2 + i] = (byType[type] ?: 0).toDouble() }
        out[6] = byType.filterKeys { it !in CONSTELLATIONS }.values.sum().toDouble()
        out[7] = dualFrequencyCount(obs).toDouble()
        val cn0 = obs.map { it.cn0DbHz }.filter { it.isFinite() }
        if (cn0.isNotEmpty()) {
            out[8] = cn0.average()
            out[9] = cn0.max()
        }
        val adr = obs.map { adrStateOf(it.adrState) }
        out[10] = adr.count { it == AdrState.VALID }.toDouble()
        out[11] = adr.count { it == AdrState.RESET || it == AdrState.CYCLE_SLIP }.toDouble()
        out[12] = agcL1Db(snapshot.agc, obs) ?: Double.NaN
        out[13] = agcL5Db(snapshot.agc, obs) ?: Double.NaN
    }

    /** 历元自带的时间最多比收到它的时刻早这么多，再早（或者在收到之后）就不可信。 */
    const val MAX_EPOCH_AGE_NANOS = 5_000_000_000L

    /**
     * 这一行用的时间：快照自带的时间（`GnssClock.elapsedRealtimeNanos`）落在收到前 [MAX_EPOCH_AGE_NANOS] 之内时用它，
     * 否则用收到的时刻 [nowNanos]。有的实现（模拟器上见过）给的值和 `SystemClock.elapsedRealtimeNanos` 对不上，
     * 照用的话录制器会把整行当成开始之前的旧数据丢掉。
     */
    fun epochTimestamp(snapshotNanos: Long, nowNanos: Long): Long =
        if (snapshotNanos <= nowNanos && nowNanos - snapshotNanos <= MAX_EPOCH_AGE_NANOS) snapshotNanos else nowNanos

    /** 这一秒要不要补一行空的：从没收到过历元，或者最近一次已经超过 [EMPTY_ROW_AFTER_NANOS]。 */
    fun needsEmptyRow(lastEpochNanos: Long?, nowNanos: Long): Boolean =
        lastEpochNanos == null || nowNanos - lastEpochNanos > EMPTY_ROW_AFTER_NANOS
}
