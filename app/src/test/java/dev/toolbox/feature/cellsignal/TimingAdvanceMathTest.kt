package dev.toolbox.feature.cellsignal

import dev.toolbox.core.source.cellular.CellConnection
import dev.toolbox.core.source.cellular.CellIdentityInfo
import dev.toolbox.core.source.cellular.CellMode
import dev.toolbox.core.source.cellular.CellRat
import dev.toolbox.core.source.cellular.CellSignal
import dev.toolbox.core.source.cellular.CellState
import dev.toolbox.core.source.cellular.CellularMath
import dev.toolbox.core.source.cellular.CellularReading
import dev.toolbox.core.source.cellular.SimCells
import dev.toolbox.core.source.cellular.SimCellsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TimingAdvanceMathTest {

    private val sec = 1_000_000_000L
    private val now = 100 * sec

    /** 卡片主体按系统版本分支的地方只有 5G：Android 14 起 5G 也给 TA。 */
    private val sdk = 34

    private fun reading(
        vararg signals: CellSignal,
        ageSec: Long = 0,
        signalAgeSec: Long = ageSec,
        state: CellState = CellState.IN_SERVICE,
    ) = CellularReading(
        state = state,
        mode = CellMode.LTE,
        primary = signals.firstOrNull(),
        slotIndex = 0,
        timestampNanos = now - ageSec * sec,
        signals = signals.toList(),
        signalsNanos = now - signalAgeSec * sec,
    )

    private fun row(rat: CellRat, ta: Int?) = CellRow(key = "k", role = CellRole.SERVING, rat = rat, timingAdvance = ta)

    // ── 换算 ──

    @Test
    fun `distance follows the per rat step`() {
        assertEquals(936.84, TimingAdvanceMath.distanceMeters(CellRat.LTE, 12)!!, 0.01)
        assertEquals(0.0, TimingAdvanceMath.distanceMeters(CellRat.LTE, 0)!!, 0.0)
        assertEquals(100_085.7, TimingAdvanceMath.distanceMeters(CellRat.LTE, 1282)!!, 1.0)
        assertEquals(1660.38, TimingAdvanceMath.distanceMeters(CellRat.GSM, 3)!!, 0.01)
        assertNull(TimingAdvanceMath.distanceMeters(CellRat.NR, 37))
        assertNull(TimingAdvanceMath.distanceMeters(CellRat.WCDMA, 5))
    }

    @Test
    fun `steps match the 3gpp definitions`() {
        // LTE：16·Ts，Ts = 1/(15000×2048) s；GSM：48/13 µs；都取单程
        val c = 299_792_458.0
        assertEquals(c * 16 / (15_000.0 * 2048) / 2, TimingAdvanceMath.LTE_STEP_M, 0.01)
        assertEquals(c * 48e-6 / 13 / 2, TimingAdvanceMath.GSM_STEP_M, 0.01)
    }

    @Test
    fun `distance text rounds to 10 m below a kilometre`() {
        assertEquals(TaDistanceText("940", TaDistanceUnit.METER), TimingAdvanceMath.distanceText(936.84))
        assertEquals(TaDistanceText("80", TaDistanceUnit.METER), TimingAdvanceMath.distanceText(78.07))
        assertEquals(TaDistanceText("1.0", TaDistanceUnit.KILOMETER), TimingAdvanceMath.distanceText(999.9))
        assertEquals(TaDistanceText("2.3", TaDistanceUnit.KILOMETER), TimingAdvanceMath.distanceText(2345.0))
        assertEquals(TaDistanceText("0", TaDistanceUnit.METER), TimingAdvanceMath.distanceText(0.0))
    }

    @Test
    fun `hero reads below one step when ta is zero`() {
        val zero = TaReading(CellRat.LTE, 0, 0.0, null).hero
        assertEquals(TaHero(TaDistanceText("80", TaDistanceUnit.METER), below = true), zero)
        val gsmZero = TaReading(CellRat.GSM, 0, 0.0, null).hero
        assertEquals(TaHero(TaDistanceText("550", TaDistanceUnit.METER), below = true), gsmZero)
        val twelve = TaReading(CellRat.LTE, 12, 936.84, null).hero
        assertEquals(TaHero(TaDistanceText("940", TaDistanceUnit.METER), below = false), twelve)
        assertNull(TaReading(CellRat.NR, 37, null, 37).hero)
    }

    @Test
    fun `step and error are whole metres`() {
        val lte = TaReading(CellRat.LTE, 12, 936.84, null)
        assertEquals(78, lte.stepWholeMeters)
        assertEquals(39, lte.errorWholeMeters)
        val gsm = TaReading(CellRat.GSM, 3, 1660.38, null)
        assertEquals(553, gsm.stepWholeMeters)
        assertEquals(277, gsm.errorWholeMeters)
        assertNull(TaReading(CellRat.NR, 37, null, 37).stepWholeMeters)
        assertNull(TaReading(CellRat.NR, 37, null, 37).errorWholeMeters)
    }

    // ── 取哪一路 ──

    @Test
    fun `serving row wins over the signal callback`() {
        val ta = servingTa(reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12)), row(CellRat.LTE, 5), now)
        assertEquals(TaReading(CellRat.LTE, 5, 5 * TimingAdvanceMath.LTE_STEP_M, null), ta)
    }

    @Test
    fun `signal callback ta is used while fresh`() {
        val ta = servingTa(reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12), ageSec = 10), row(CellRat.LTE, null), now)!!
        assertEquals(CellRat.LTE, ta.rat)
        assertEquals(12, ta.value)
        assertEquals(936.84, ta.distanceMeters!!, 0.01)
        assertNull(ta.nrRaw)
    }

    @Test
    fun `stale signal callback ta is ignored`() {
        assertNull(servingTa(reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12), ageSec = 40), row(CellRat.LTE, null), now))
        // 刚好 30 秒还算
        assertNotNull(servingTa(reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12), ageSec = 30), null, now))
        // 不判过期（预览）
        assertNotNull(servingTa(reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12), ageSec = 400), null, null))
    }

    @Test
    fun `service state refresh does not revive an old signal ta`() {
        // 服务状态回调刚发了一条读数（时间戳是现在），带的还是 40 秒前信号回调留下的 TA
        val refreshed = reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12), ageSec = 0, signalAgeSec = 40)
        assertNull(servingTa(refreshed, row(CellRat.LTE, null), now))
        // 小区列表那一路不受影响
        assertEquals(5, servingTa(refreshed, row(CellRat.LTE, 5), now)?.value)
    }

    @Test
    fun `a cached signal replayed on entering the page keeps its old time`() {
        // 进页面时读到、登记时系统重放的是 40 秒前收到的那份：读数时间是现在，信号的时间按它自带的时间戳
        val signalsNanos = CellularMath.signalNanos(stampMillis = (now - 40 * sec) / 1_000_000L, cached = true, nowNanos = now)
        val replayed = CellularMath.reading(
            CellState.IN_SERVICE, listOf(CellSignal(CellRat.LTE, -97, timingAdvance = 12)), 0, now, emptyList(), signalsNanos,
        )
        assertNull(servingTa(replayed, row(CellRat.LTE, null), now))
        // Android 10 没有时间戳：缓存里来的不知道多旧，也不算
        val unknown = reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12)).copy(signalsNanos = CellularMath.SIGNAL_TIME_UNKNOWN)
        assertNull(servingTa(unknown, null, now))
        // 之后真的变了才报的一份（时间戳是 2 秒前）照常用
        val fresh = reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12))
            .copy(signalsNanos = CellularMath.signalNanos(stampMillis = (now - 2 * sec) / 1_000_000L, cached = false, nowNanos = now))
        assertEquals(12, servingTa(fresh, null, now)?.value)
    }

    @Test
    fun `signal time defaults to the reading time and passes through`() {
        val plain = CellularMath.reading(CellState.IN_SERVICE, listOf(CellSignal(CellRat.LTE, -97)), 0, now)
        assertEquals(now, plain.signalsNanos)
        val older = CellularMath.reading(CellState.IN_SERVICE, listOf(CellSignal(CellRat.LTE, -97)), 0, now, emptyList(), now - 40 * sec)
        assertEquals(now - 40 * sec, older.signalsNanos)
        assertEquals(now, older.timestampNanos)
    }

    @Test
    fun `nsa carries the nr raw value alongside lte`() {
        val r = reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12), CellSignal(CellRat.NR, -88, timingAdvance = 37))
        val ta = servingTa(r, null, now)!!
        assertEquals(CellRat.LTE, ta.rat)
        assertEquals(936.84, ta.distanceMeters!!, 0.01)
        assertEquals(37, ta.nrRaw)
    }

    @Test
    fun `nr only gives the raw value without distance`() {
        val ta = servingTa(reading(CellSignal(CellRat.NR, -88, timingAdvance = 37)), null, now)!!
        assertEquals(CellRat.NR, ta.rat)
        assertEquals(37, ta.value)
        assertNull(ta.distanceMeters)
        assertEquals(37, ta.nrRaw)
        // SA 时服务小区本身是 NR：它的 TA 也算 5G 原始值
        val fromRow = servingTa(reading(CellSignal(CellRat.NR, -88)), row(CellRat.NR, 40), now)!!
        assertEquals(TaReading(CellRat.NR, 40, null, 40), fromRow)
    }

    @Test
    fun `gsm ta converts too`() {
        val fromRow = servingTa(reading(CellSignal(CellRat.GSM, -80)), row(CellRat.GSM, 3), now)!!
        assertEquals(1660.38, fromRow.distanceMeters!!, 0.01)
        val fromSignal = servingTa(reading(CellSignal(CellRat.GSM, -80, timingAdvance = 2)), null, now)!!
        assertEquals(CellRat.GSM, fromSignal.rat)
        assertEquals(2, fromSignal.value)
    }

    @Test
    fun `nothing reported gives null`() {
        assertNull(servingTa(reading(CellSignal(CellRat.LTE, -97)), row(CellRat.LTE, null), now))
        assertNull(servingTa(null, null, now))
        // 不在服务中时信号回调那一路不算（这时页面也不显示这张卡）
        assertNull(servingTa(reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12), state = CellState.NO_SERVICE), null, now))
        // 其余制式的行不换算
        assertNull(servingTa(reading(CellSignal(CellRat.WCDMA, -90)), row(CellRat.WCDMA, 5), now))
    }

    // ── 进页面状态 ──

    @Test
    fun `page state picks up the serving cell ta and ages out the callback`() {
        val cells = SimCellsSnapshot(
            sims = listOf(
                SimCells(
                    slotIndex = 0, subscriptionId = 1, operatorName = null, isDataSim = true,
                    cells = listOf(
                        CellIdentityInfo(
                            CellRat.LTE, registered = true, pci = 1, channel = 1300,
                            signal = CellSignal(CellRat.LTE, -97, timingAdvance = 7), connection = CellConnection.PRIMARY,
                        ),
                    ),
                    updatedNanos = now,
                ),
            ),
            locationOn = true,
            timestampNanos = now,
        )
        val withRow = buildCellState(true, reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12)), cells, emptyList(), nowNanos = now)
        assertEquals(7, withRow.ta?.value)
        val callbackOnly = reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12), ageSec = 10)
        assertEquals(12, buildCellState(true, callbackOnly, null, emptyList(), nowNanos = now).ta?.value)
        assertNull(buildCellState(true, callbackOnly, null, emptyList(), nowNanos = now + 25 * sec).ta)
        // 不给时间（预览、现有调用）时不判过期
        assertEquals(12, buildCellState(true, callbackOnly, null, emptyList()).ta?.value)
    }

    // ── 卡片主体 ──

    @Test
    fun `card body follows the ta and the first reading`() {
        val lte = TaReading(CellRat.LTE, 12, 936.84, null)
        val nr = TaReading(CellRat.NR, 37, null, 37)
        val r = reading(CellSignal(CellRat.LTE, -97))
        assertEquals(TaBody.DISTANCE, taBody(CellSignalUiState(reading = r, ta = lte), sdk))
        assertEquals(TaBody.NR_ONLY, taBody(CellSignalUiState(reading = r, ta = nr), sdk))
        assertEquals(TaBody.WAITING, taBody(CellSignalUiState(reading = null, ta = null), sdk))
        assertEquals(TaBody.NONE, taBody(CellSignalUiState(reading = r, ta = null), sdk))
    }

    @Test
    fun `card body shows distance from the cell list before any signal reading`() {
        // 还没收到信号读数（页面状态是等待），小区列表里的服务小区已经有 TA
        val state = CellSignalUiState(reading = null, ta = servingTa(null, row(CellRat.LTE, 5), now))
        assertEquals(CellPageStatus.WAITING, state.status)
        assertEquals(TaBody.DISTANCE, taBody(state, sdk))
    }

    @Test
    fun `card body falls back to none when the ta goes away`() {
        val r = reading(CellSignal(CellRat.LTE, -97, timingAdvance = 12), ageSec = 10)
        val before = buildCellState(true, r, null, emptyList(), nowNanos = now)
        assertEquals(TaBody.DISTANCE, taBody(before, sdk))
        // 信号回调那一路过期：退回「没报」，不是等待
        val after = buildCellState(true, r, null, emptyList(), nowNanos = now + 25 * sec)
        assertEquals(TaBody.NONE, taBody(after, sdk))
    }

    @Test
    fun `card body says plainly when the network never reports a ta`() {
        for (rat in listOf(CellRat.WCDMA, CellRat.TDSCDMA, CellRat.CDMA)) {
            val state = CellSignalUiState(reading = reading(CellSignal(rat, -90)))
            assertEquals(rat.name, TaBody.UNSUPPORTED, taBody(state, sdkInt = 36))
        }
        // LTE、GSM 没报只是这会儿没有，照常给传数据的建议
        assertEquals(TaBody.NONE, taBody(CellSignalUiState(reading = reading(CellSignal(CellRat.GSM, -80))), sdkInt = 29))
        // 小区列表里有 TA 时照样显示距离
        val withRow = CellSignalUiState(reading = reading(CellSignal(CellRat.WCDMA, -90)), ta = servingTa(null, row(CellRat.LTE, 5), now))
        assertEquals(TaBody.DISTANCE, taBody(withRow, sdkInt = 36))
    }

    @Test
    fun `card body for 5g sa depends on the android version`() {
        val sa = CellSignalUiState(reading = reading(CellSignal(CellRat.NR, -88)))
        assertEquals(TaBody.NR_TOO_OLD, taBody(sa, sdkInt = 33))
        assertEquals(TaBody.NONE, taBody(sa, sdkInt = 34))
        // NSA 的主读数是 LTE 锚点：老系统上也照常
        val nsa = CellSignalUiState(reading = reading(CellSignal(CellRat.LTE, -97), CellSignal(CellRat.NR, -88)))
        assertEquals(TaBody.NONE, taBody(nsa, sdkInt = 30))
    }

    @Test
    fun `which rats report a ta`() {
        assertTrue(TimingAdvanceMath.reportsTa(CellRat.LTE, 29))
        assertTrue(TimingAdvanceMath.reportsTa(CellRat.GSM, 29))
        assertFalse(TimingAdvanceMath.reportsTa(CellRat.NR, 33))
        assertTrue(TimingAdvanceMath.reportsTa(CellRat.NR, 34))
        assertFalse(TimingAdvanceMath.reportsTa(CellRat.WCDMA, 36))
        assertFalse(TimingAdvanceMath.reportsTa(CellRat.TDSCDMA, 36))
        assertFalse(TimingAdvanceMath.reportsTa(CellRat.CDMA, 36))
    }

    // ── 文案 ──

    @Test
    fun `units stay with their numbers`() {
        val xml = File("src/main/res/values/strings_cellsignal_ta.xml").readText()
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
        val loose = Regex("""(%\d\$[sd]|\d)[ \t](m|km|米|公里)""").findAll(xml).map { it.value }.toList()
        assertEquals(emptyList<String>(), loose)
        assertTrue(xml.contains("%1\$s\\u00A0%2\$s"))
        assertTrue(xml.contains("78\\u00A0m"))
        assertFalse(xml.contains('\u00A0'))
    }
}
