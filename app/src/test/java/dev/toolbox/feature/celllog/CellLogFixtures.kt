package dev.toolbox.feature.celllog

import dev.toolbox.core.source.cellular.CellConnection
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal

/** 测试用的小区、位置。 */
internal object CellLogFixtures {
    const val LAT0 = 39.9
    const val LON0 = 116.4

    /** 纬度一度约这么多米（够测试用）。 */
    private const val METERS_PER_DEG_LAT = 111_320.0

    /** 往北 [meters] 米的纬度。 */
    fun north(meters: Double): Double = LAT0 + meters / METERS_PER_DEG_LAT

    fun lte(
        cellId: Long? = 123_456_789L,
        dbm: Int? = -97,
        ta: Int? = null,
        registered: Boolean = true,
        mcc: String? = "460",
        mnc: String? = "00",
        pci: Int? = 214,
        channel: Int? = 1300,
        tac: Int? = 21514,
    ) = CellIdentityInfo(
        rat = CellRat.LTE,
        registered = registered,
        pci = pci,
        channel = channel,
        cellId = cellId,
        areaCode = tac,
        mcc = mcc,
        mnc = mnc,
        signal = CellSignal(CellRat.LTE, dbm, timingAdvance = ta),
        connection = if (registered) CellConnection.PRIMARY else CellConnection.NONE,
    )

    fun gsm(cellId: Long? = 4321L, lac: Int? = 9876) = CellIdentityInfo(
        rat = CellRat.GSM,
        registered = true,
        pci = 12,
        channel = 60,
        cellId = cellId,
        areaCode = lac,
        mcc = "460",
        mnc = "00",
        signal = CellSignal(CellRat.GSM, -80),
    )

    fun location(northMeters: Double = 0.0, ageMillis: Long = 1_000, accuracy: Float? = 8f) =
        LogLocation(north(northMeters), LON0, accuracy, ageMillis)

    fun loggedLte(
        cellId: Long = 123_456_789L,
        points: List<CellPoint> = emptyList(),
        lastSeen: Long = 0L,
        firstSeen: Long = lastSeen,
        bestDbm: Int? = -97,
        operator: String? = "中国移动",
        band: String? = "B3",
        rat: CellRat = CellRat.LTE,
        mnc: String = "00",
    ) = LoggedCell(
        rat = rat,
        mcc = "460",
        mnc = mnc,
        cellId = cellId,
        areaCode = 21514,
        pci = 214,
        channel = 1300,
        band = band,
        operator = operator,
        served = true,
        firstSeenMillis = firstSeen,
        lastSeenMillis = lastSeen,
        visits = 1,
        bestDbm = bestDbm,
        points = points,
    )

    fun point(northMeters: Double, dbm: Int?, ta: Int? = null, time: Long = 0L) =
        CellPoint(north(northMeters), LON0, 8, dbm, ta, time)

    fun bookOf(vararg cells: LoggedCell) = CellLogBook(cells.associateBy { it.key })
}
