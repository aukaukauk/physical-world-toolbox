package dev.toolbox.feature.datasource.radio

import android.location.GnssStatus
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.record.RecordColumn
import dev.toolbox.core.source.gnss.AdrState
import dev.toolbox.core.source.gnss.GnssAgc
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.adrStateOf
import dev.toolbox.core.source.gnss.agcL1Db
import dev.toolbox.core.source.gnss.bandOf
import dev.toolbox.core.source.gnss.dualFrequencyCount
import dev.toolbox.core.source.gnss.primaryFrequencyHz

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

    /** L5 这一档（1176.45 MHz）在各星座的频段名，见 `bandOf`。 */
    private val L5_BANDS = setOf("L5", "E5a", "B2a")

    val COLUMNS: List<RecordColumn> = listOf(
        RecordColumn("observations", "这一历元的观测量条数（每颗卫星每个频点一条）", "条"),
        RecordColumn("satellites", "有观测量的卫星数（多频点算一颗）", "颗"),
        RecordColumn("gps", "GPS 观测量条数", "条"),
        RecordColumn("beidou", "北斗观测量条数", "条"),
        RecordColumn("galileo", "Galileo 观测量条数", "条"),
        RecordColumn("glonass", "GLONASS 观测量条数", "条"),
        RecordColumn("other", "其他星座观测量条数（QZSS、NavIC、SBAS 等）", "条"),
        RecordColumn("dual_frequency", "双频卫星数（两个及以上频段都有观测量）", "颗"),
        RecordColumn("cn0_mean", "所有观测量的平均载噪比 C/N0", "dB-Hz"),
        RecordColumn("cn0_max", "最高载噪比 C/N0", "dB-Hz"),
        RecordColumn("adr_valid", "载波相位有效的观测量条数", "条"),
        RecordColumn("adr_broken", "载波相位重置或周跳的观测量条数", "条"),
        RecordColumn("agc_l1", "L1 频点的自动增益 AGC（系统不报告时留空）", "dB"),
        RecordColumn("agc_l5", "L5 频点的自动增益 AGC（系统不报告时留空）", "dB"),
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

    /**
     * L5 这一档的 AGC，取法和 [agcL1Db] 一样：Android 13 起用整个历元的列表，以前用各条观测量自己带的；
     * 先取 GPS 的，没有 GPS 时取这一档上任何星座的，几条取平均；都没有为 null。
     */
    fun agcL5Db(agc: List<GnssAgc>, observations: List<GnssObservation>): Double? {
        val levels = agc.ifEmpty {
            observations.mapNotNull { o ->
                o.agcDb?.let { GnssAgc(o.constellationType, o.carrierFrequencyHz ?: primaryFrequencyHz(o.constellationType), it) }
            }
        }.filter { it.levelDb.isFinite() && bandOf(it.constellationType, it.carrierFrequencyHz) in L5_BANDS }
        val gps = levels.filter { it.constellationType == GnssStatus.CONSTELLATION_GPS }
        val pick = gps.ifEmpty { levels }
        return if (pick.isEmpty()) null else pick.map { it.levelDb }.average()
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
