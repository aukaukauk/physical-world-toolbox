package dev.toolbox.feature.cellsignal

import dev.toolbox.R
import dev.toolbox.core.source.cellular.CellConnection
import dev.toolbox.core.source.cellular.CellDisplayReading
import dev.toolbox.core.source.cellular.CellDisplayUnavailable
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularMath
import dev.toolbox.core.source.cellular.SimCells
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CellIconModelTest {

    private val lteSignal = CellSignal(CellRat.LTE, -97, -11, 14, cqi = 11)
    private val nrSignal = CellSignal(CellRat.NR, -88, -10, 20, cqi = 9)

    private fun row(rat: CellRat, role: CellRole, bandwidthKhz: Int? = null) =
        CellRow(key = "$rat:$role:$bandwidthKhz", role = role, rat = rat, bandwidthKhz = bandwidthKhz)

    private fun sim(slot: Int, data: Boolean, rows: List<CellRow>) = SimSection(slot, null, data, true, rows)

    private fun display(network: Int, override: Int) = CellDisplayReading(network, override, timestampNanos = 1L)

    private fun unavailable(reason: CellDisplayUnavailable) = CellDisplayReading(unavailable = reason, timestampNanos = 1L)

    // ── 图标类型 ──

    @Test
    fun `icon kind follows the override first then the network type`() {
        assertEquals(IconKind.FIVE_G, iconKind(13, 3))
        assertEquals(IconKind.FIVE_G_PLUS, iconKind(13, 5))
        assertEquals(IconKind.FIVE_G_PLUS, iconKind(13, 4))
        assertEquals(IconKind.LTE_CA, iconKind(13, 1))
        assertEquals(IconKind.LTE_ADVANCED_PRO, iconKind(13, 2))
        assertEquals(IconKind.FIVE_G, iconKind(20, 0))
        assertEquals(IconKind.LTE, iconKind(13, 0))
        assertEquals(IconKind.LTE, iconKind(19, 0))
        assertEquals(IconKind.THREE_G, iconKind(15, 0))
        assertEquals(IconKind.THREE_G, iconKind(17, 0))
        assertEquals(IconKind.TWO_G, iconKind(2, 0))
        assertEquals(IconKind.TWO_G, iconKind(16, 0))
        assertEquals(IconKind.WIFI_CALLING, iconKind(18, 0))
        assertEquals(IconKind.UNKNOWN, iconKind(0, 0))
        assertEquals(IconKind.LTE, iconKind(13, 99))
    }

    @Test
    fun `network type maps to the rat the data actually uses`() {
        assertEquals(CellRat.NR, networkRat(20))
        assertEquals(CellRat.LTE, networkRat(13))
        assertEquals(CellRat.LTE, networkRat(19))
        assertEquals(CellRat.WCDMA, networkRat(3))
        assertEquals(CellRat.WCDMA, networkRat(15))
        assertEquals(CellRat.TDSCDMA, networkRat(17))
        assertEquals(CellRat.GSM, networkRat(16))
        assertEquals(CellRat.GSM, networkRat(2))
        assertEquals(CellRat.CDMA, networkRat(4))
        assertEquals(CellRat.CDMA, networkRat(14))
        assertNull(networkRat(0))
        assertNull(networkRat(18))
    }

    // ── 结论 ──

    @Test
    fun `verdict separates SA from NSA with and without an NR carrier`() {
        assertEquals(IconVerdict.SA, iconVerdict(20, 0, NrLink.NONE))
        assertEquals(IconVerdict.SA, iconVerdict(20, 5, NrLink.NONE))
        assertEquals(IconVerdict.NSA_WITH_NR, iconVerdict(13, 3, NrLink.MEASURED))
        assertEquals(IconVerdict.NSA_WITH_NR, iconVerdict(13, 5, NrLink.SECONDARY_CELL))
        assertEquals(IconVerdict.NSA_WITHOUT_NR, iconVerdict(13, 3, NrLink.NONE))
        assertEquals(IconVerdict.LTE_CA, iconVerdict(13, 1, NrLink.NONE))
        assertEquals(IconVerdict.LTE_ADVANCED_PRO, iconVerdict(13, 2, NrLink.NONE))
        assertEquals(IconVerdict.AS_SHOWN, iconVerdict(13, 0, NrLink.NONE))
        assertEquals(IconVerdict.AS_SHOWN, iconVerdict(0, 3, NrLink.NONE))
    }

    // ── 5G 载波 ──

    @Test
    fun `nr link prefers a serving NR cell on the data sim`() {
        val lteOnly = listOf(row(CellRat.LTE, CellRole.SERVING))
        assertEquals(NrLink.NONE, nrLink(listOf(lteSignal), lteOnly))
        assertEquals(NrLink.MEASURED, nrLink(listOf(lteSignal, nrSignal), lteOnly))
        assertEquals(
            NrLink.SECONDARY_CELL,
            nrLink(listOf(lteSignal), lteOnly + row(CellRat.NR, CellRole.SECONDARY)),
        )
        // NR 只是邻区不算
        assertEquals(NrLink.NONE, nrLink(listOf(lteSignal), lteOnly + row(CellRat.NR, CellRole.NEIGHBOR)))
    }

    @Test
    fun `nr cell on the other sim does not count`() {
        val sims = listOf(
            sim(0, data = true, rows = listOf(row(CellRat.LTE, CellRole.SERVING))),
            sim(1, data = false, rows = listOf(row(CellRat.NR, CellRole.SERVING))),
        )
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal), 0, 1L)
        val report = cellIconReport(display(13, 3), reading, sims)!!
        assertEquals(NrLink.NONE, report.nrLink)
        assertEquals(IconVerdict.NSA_WITHOUT_NR, report.verdict)
    }

    // ── 聚合载波 ──

    @Test
    fun `carriers come from service state then fall back to serving rows`() {
        val reported = carrierSummary(listOf(20_000, 20_000, 10_000), emptyList())!!
        assertEquals(3, reported.count)
        assertEquals(50_000, reported.totalKhz)
        assertTrue(reported.complete)

        val rows = listOf(
            row(CellRat.LTE, CellRole.SERVING, 20_000),
            row(CellRat.LTE, CellRole.SECONDARY),
            row(CellRat.LTE, CellRole.NEIGHBOR, 5_000),
        )
        val fallback = carrierSummary(emptyList(), rows)!!
        assertEquals(2, fallback.count)
        assertEquals(listOf(20_000), fallback.bandwidthsKhz)
        assertFalse(fallback.complete)

        assertNull(carrierSummary(emptyList(), listOf(row(CellRat.LTE, CellRole.NEIGHBOR))))
        assertNull(carrierSummary(emptyList(), emptyList()))
    }

    @Test
    fun `megahertz text keeps one decimal only when needed`() {
        assertEquals("20", mhzText(20_000))
        assertEquals("1.4", mhzText(1_400))
        assertEquals("100", mhzText(100_000))
        assertEquals("60", mhzText(60_000))
    }

    // ── 整张卡 ──

    @Test
    fun `report is null while waiting for the system`() {
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal), 0, 1L)
        assertNull(cellIconReport(null, reading, emptyList()))
    }

    @Test
    fun `nsa report shows the measured NR leg and cqi`() {
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal, nrSignal), 0, 1L, listOf(20_000, 100_000))
        val report = cellIconReport(display(13, 3), reading, emptyList())!!
        assertEquals(IconKind.FIVE_G, report.icon)
        assertEquals(13, report.networkType)
        assertEquals(IconVerdict.NSA_WITH_NR, report.verdict)
        assertEquals(NrLink.MEASURED, report.nrLink)
        assertEquals(nrSignal, report.nrSignal)
        assertEquals(CarrierSummary(2, listOf(20_000, 100_000)), report.carriers)
        assertEquals(11, report.cqi) // 主读数那一路（LTE）的
        assertTrue(report.showsNrLink)
    }

    @Test
    fun `nr carrier coming and going flips the verdict`() {
        val withNr = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal, nrSignal), 0, 1L)
        val withoutNr = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal), 0, 2L)
        val shown = display(13, 3)
        assertEquals(IconVerdict.NSA_WITH_NR, cellIconReport(shown, withNr, emptyList())!!.verdict)
        val idle = cellIconReport(shown, withoutNr, emptyList())!!
        assertEquals(IconVerdict.NSA_WITHOUT_NR, idle.verdict)
        assertEquals(NrLink.NONE, idle.nrLink)
        assertTrue(idle.showsNrLink) // 「这会儿没有」照样写出来
    }

    @Test
    fun `cqi falls back to the NR leg`() {
        val reading = CellularMath.reading(
            CellState.IN_SERVICE, listOf(lteSignal.copy(cqi = null), nrSignal), 0, 1L,
        )
        assertEquals(9, cellIconReport(display(13, 3), reading, emptyList())!!.cqi)
        val none = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal.copy(cqi = null)), 0, 1L)
        assertNull(cellIconReport(display(13, 0), none, emptyList())!!.cqi)
    }

    @Test
    fun `unavailable report keeps the rows that do not need the icon`() {
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal, nrSignal), 0, 1L)
        val report = cellIconReport(unavailable(CellDisplayUnavailable.OS_TOO_OLD), reading, emptyList())!!
        assertNull(report.icon)
        assertNull(report.networkType)
        assertNull(report.verdict)
        assertEquals(CellDisplayUnavailable.OS_TOO_OLD, report.unavailable)
        assertEquals(CellMode.NR_NSA, report.mode)
        assertEquals(NrLink.MEASURED, report.nrLink)
        assertEquals(11, report.cqi)
        assertTrue(report.showsNrLink)
    }

    @Test
    fun `unavailable report hides the nr row without any NR or on SA`() {
        val lteOnly = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal), 0, 1L)
        val denied = cellIconReport(unavailable(CellDisplayUnavailable.NEEDS_PHONE_PERMISSION), lteOnly, emptyList())!!
        assertEquals(CellDisplayUnavailable.NEEDS_PHONE_PERMISSION, denied.unavailable)
        assertEquals(CellMode.LTE, denied.mode)
        assertFalse(denied.showsNrLink)

        val sa = CellularMath.reading(CellState.IN_SERVICE, listOf(nrSignal), 0, 1L)
        val failed = cellIconReport(unavailable(CellDisplayUnavailable.FAILED), sa, emptyList())!!
        assertEquals(CellMode.NR_SA, failed.mode)
        assertFalse(failed.showsNrLink)
    }

    @Test
    fun `nr row is hidden for plain LTE and SA verdicts`() {
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal), 0, 1L)
        assertFalse(cellIconReport(display(13, 0), reading, emptyList())!!.showsNrLink)
        assertFalse(cellIconReport(display(13, 1), reading, emptyList())!!.showsNrLink)
        val sa = CellularMath.reading(CellState.IN_SERVICE, listOf(nrSignal), 0, 1L)
        assertFalse(cellIconReport(display(20, 0), sa, emptyList())!!.showsNrLink)
    }

    @Test
    fun `report without a reading still has an icon`() {
        val report = cellIconReport(display(13, 3), null, emptyList())!!
        assertEquals(IconKind.FIVE_G, report.icon)
        assertEquals(IconVerdict.NSA_WITHOUT_NR, report.verdict)
        assertNull(report.mode)
        assertNull(report.carriers)
        assertNull(report.cqi)
    }

    // ── 结论句和「数据实际走」 ──

    @Test
    fun `verdict is hidden when the icon or the data network is not recognised`() {
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal), 0, 1L)
        val wifiCalling = cellIconReport(display(18, 0), reading, emptyList())!!
        assertEquals(IconKind.WIFI_CALLING, wifiCalling.icon)
        assertEquals(IconVerdict.AS_SHOWN, wifiCalling.verdict)
        assertFalse(wifiCalling.showsVerdict)
        assertNull(wifiCalling.dataNetwork)

        val unknown = cellIconReport(display(0, 0), reading, emptyList())!!
        assertEquals(IconKind.UNKNOWN, unknown.icon)
        assertFalse(unknown.showsVerdict)

        // 覆盖类型认得、制式不认得：图标有字样，「数据实际走」是「—」，同样不写结论
        val overrideOnly = cellIconReport(display(0, 3), reading, emptyList())!!
        assertEquals(IconKind.FIVE_G, overrideOnly.icon)
        assertNull(overrideOnly.dataNetwork)
        assertFalse(overrideOnly.showsVerdict)
    }

    @Test
    fun `verdict shows when both sides are recognised`() {
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal), 0, 1L)
        assertTrue(cellIconReport(display(13, 0), reading, emptyList())!!.showsVerdict)
        assertTrue(cellIconReport(display(13, 3), reading, emptyList())!!.showsVerdict)
        assertTrue(cellIconReport(display(20, 0), reading, emptyList())!!.showsVerdict)
        assertFalse(cellIconReport(unavailable(CellDisplayUnavailable.OS_TOO_OLD), reading, emptyList())!!.showsVerdict)
    }

    @Test
    fun `data network uses the system rat when available`() {
        // 信号本身判断是 NSA，系统给的制式是 LTE：按系统的
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal, nrSignal), 0, 1L)
        assertEquals(CellMode.NR_NSA, reading.mode)
        val report = cellIconReport(display(13, 3), reading, emptyList())!!
        assertEquals(DataNetwork.ByRat(CellRat.LTE), report.dataNetwork)
        val sa = cellIconReport(display(20, 0), reading, emptyList())!!
        assertEquals(DataNetwork.ByRat(CellRat.NR), sa.dataNetwork)
    }

    @Test
    fun `data network falls back to the signal mode when the icon is unavailable`() {
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal, nrSignal), 0, 1L)
        val report = cellIconReport(unavailable(CellDisplayUnavailable.NEEDS_PHONE_PERMISSION), reading, emptyList())!!
        assertEquals(DataNetwork.ByMode(CellMode.NR_NSA), report.dataNetwork)
        assertNull(cellIconReport(unavailable(CellDisplayUnavailable.FAILED), null, emptyList())!!.dataNetwork)
    }

    // ── 接进页面状态 ──

    @Test
    fun `page state derives the icon report from the data sim`() {
        val reading = CellularMath.reading(CellState.IN_SERVICE, listOf(lteSignal), 0, 1L)
        val cells = SimCellsSnapshot(
            sims = listOf(
                SimCells(
                    0, 1, null, true,
                    listOf(
                        CellIdentityInfo(
                            CellRat.LTE, true, pci = 1, channel = 1300, bandwidthKhz = 20_000,
                            connection = CellConnection.PRIMARY,
                        ),
                        CellIdentityInfo(CellRat.NR, false, pci = 500, channel = 633_984, connection = CellConnection.SECONDARY),
                    ),
                    1L,
                ),
            ),
            locationOn = true,
            timestampNanos = 1L,
        )
        assertNull(buildCellState(true, reading, cells, emptyList()).icon)

        val state = buildCellState(true, reading, cells, emptyList(), display(13, 3))
        val icon = state.icon!!
        assertEquals(NrLink.SECONDARY_CELL, icon.nrLink)
        assertEquals(IconVerdict.NSA_WITH_NR, icon.verdict)
        // 服务状态没报带宽：按服务、辅小区两行数，带宽只有 LTE 报了
        assertEquals(CarrierSummary(2, listOf(20_000)), icon.carriers)
    }

    @Test
    fun `out of service reading leaves carriers and nr empty`() {
        val off = CellularMath.reading(CellState.NO_SERVICE, listOf(lteSignal, nrSignal), 0, 1L, listOf(20_000))
        val report = cellIconReport(display(13, 3), off, emptyList())!!
        assertEquals(NrLink.NONE, report.nrLink)
        assertNull(report.carriers)
        assertNull(report.cqi)
    }

    // ── 文案对照 ──

    @Test
    fun `every kind verdict and reason has text except unknown`() {
        IconKind.entries.forEach { kind ->
            if (kind == IconKind.UNKNOWN) assertNull(iconKindLabel(kind)) else assertNotNull(iconKindLabel(kind))
        }
        assertEquals(IconVerdict.entries.size, IconVerdict.entries.map(::verdictText).toSet().size)
        assertEquals(R.string.cellsignal_icon_unavailable_os, unavailableText(CellDisplayUnavailable.OS_TOO_OLD))
        assertEquals(
            CellDisplayUnavailable.entries.size,
            CellDisplayUnavailable.entries.map(::unavailableText).toSet().size,
        )
    }

    @Test
    fun `numbers and units are joined by a no-break space`() {
        // 单元测试的工作目录是 app 模块
        val xml = File("src/main/res/values/strings_cellsignal_icon.xml").readText()
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
        // 值右对齐，普通空格会让数字和单位在窄屏、大字号下拆到两行
        val loose = Regex("""(%\d\$[sd]|\d)[ \t](dBm|MHz|个)""").findAll(xml).map { it.value }.toList()
        assertEquals(emptyList<String>(), loose)
        assertTrue(xml.contains("%2\$s\\u00A0dBm"))
    }
}
