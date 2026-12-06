package dev.toolbox.feature.irlibrary

import dev.toolbox.ui.haptics.HapticKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class IrLibraryModelTest {

    private val nec = LibrarySignal("Power", SignalBody.Parsed("NEC", 4, 8))
    private val unknown = LibrarySignal("Input", SignalBody.Parsed("JVC", 3, 0x17))
    private val highCarrier = LibrarySignal("Old", SignalBody.Raw(455_000, listOf(500, 500, 500)))
    private val tooLong = LibrarySignal("AC", SignalBody.Raw(38_000, listOf(1_200_000, 1_000_000, 200_000)))
    private val only38 = listOf(38_000..38_000)

    private fun blocks(signals: List<LibrarySignal>, ranges: List<IntRange>, hasEmitter: Boolean = true) =
        signals.map { prepareSignal(it, hasEmitter, ranges).block }

    @Test
    fun `each cell gets the first reason it cannot be sent`() {
        assertEquals(
            listOf(null, CellBlock.UnknownProtocol("JVC"), CellBlock.Carrier(455_000), CellBlock.TooLong(2_400_000)),
            blocks(listOf(nec, unknown, highCarrier, tooLong), only38),
        )
    }

    @Test
    fun `without published ranges nothing can be confirmed`() {
        assertEquals(listOf<CellBlock?>(CellBlock.NoRanges), blocks(listOf(nec), emptyList()))
        assertEquals(listOf<CellBlock?>(CellBlock.NoEmitter), blocks(listOf(nec), only38, hasEmitter = false))
    }

    @Test
    fun `carriers outside the published ranges are blocked, close ones are moved`() {
        val sony = LibrarySignal("Sony", SignalBody.Parsed("SIRC", 1, 0x15))
        assertEquals(listOf<CellBlock?>(CellBlock.Carrier(40_000)), blocks(listOf(sony), only38))
        val rca = LibrarySignal("Rca", SignalBody.Parsed("RCA", 0xF, 0x54))
        assertEquals(listOf<CellBlock?>(CellBlock.Carrier(56_000)), blocks(listOf(rca), listOf(30_000..40_000)))
        // 38.4 kHz 的原始码差 1%，挪到 38 kHz 照发
        val near = prepareSignal(LibrarySignal("Near", SignalBody.Raw(38_400, listOf(500, 500))), true, only38)
        assertNull(near.block)
        assertEquals(38_000, near.sendPattern(false, true, only38)?.carrierHz)
    }

    @Test
    fun `IRDB values out of range are reported with the protocol name`() {
        val bad = LibrarySignal("Bad", SignalBody.Irdb("NEC1", 4, -1, 256))
        assertEquals(listOf<CellBlock?>(CellBlock.OutOfRange("NEC1")), blocks(listOf(bad), only38))
    }

    @Test
    fun `the most used protocol is shown, raw wins only when it is the majority`() {
        val samsung = LibrarySignal("S", SignalBody.Parsed("Samsung32", 7, 2))
        val raw = LibrarySignal("R", SignalBody.Raw(38_000, listOf(500, 500)))
        assertEquals("NEC", dominantProtocol(listOf(nec, nec.copy(body = SignalBody.Parsed("nec", 4, 9)), samsung, raw)))
        assertNull(dominantProtocol(listOf(raw, raw, nec)))
        assertEquals("NEC", dominantProtocol(listOf(raw, nec)))
        assertNull(dominantProtocol(emptyList()))
    }

    @Test
    fun `an open remote lists its carriers sorted and its blocked reasons with counts`() {
        val sony = LibrarySignal("Sony", SignalBody.Parsed("SIRC", 1, 0x15))
        val open = buildOpenRemote(
            RemoteEntry("r", "t", "f", 5, null),
            listOf(sony, nec, unknown, unknown, nec),
            hasEmitter = true,
            ranges = listOf(30_000..57_000),
        )
        assertEquals(listOf(38_000, 40_000), open.carriers)
        assertEquals(listOf(CellBlock.UnknownProtocol("JVC") to 2), open.blockSummary)
        assertEquals(2, open.blockedCount)
        assertEquals("NEC", open.protocol)
    }

    @Test
    fun `a remote whose file is gone opens empty and marked lost`() {
        val open = buildOpenRemote(RemoteEntry("r", "t", "f", 5, null), null, true, only38)
        assertTrue(open.lost)
        assertTrue(open.signals.isEmpty())
    }

    @Test
    fun `grid contents follow the tab`() {
        val signals = listOf(nec, unknown).map { prepareSignal(it, true, only38) }
        val macros = listOf(MacroSummary("开机", 1, 110, null))
        assertEquals(
            listOf(CellKey.Signal(0), CellKey.Signal(1)),
            gridCells(RemoteTab.KEYS, editing = false, signals, macros).map { it.key },
        )
        assertEquals(listOf(CellKey.Macro(0)), gridCells(RemoteTab.MACROS, editing = false, signals, macros).map { it.key })
        assertEquals(
            listOf(CellKey.Signal(0), CellKey.Signal(1)),
            gridCells(RemoteTab.MACROS, editing = true, signals, macros).map { it.key },
        )
        assertEquals(
            listOf(CellKey.Signal(0), CellKey.Signal(1), CellKey.Macro(0)),
            gridCells(RemoteTab.TIMER, editing = false, signals, macros).map { it.key },
        )
    }

    @Test
    fun `a macro with an unsendable step is marked by that step`() {
        val signals = listOf(nec, unknown).map { prepareSignal(it, true, only38) }
        val good = macroSummary(Macro("好", "r", listOf(MacroStep(0, 2, 500))), signals, true, only38)
        assertNull(good.block)
        assertEquals(110L + 200 + 110, good.estimatedMillis)
        val bad = macroSummary(Macro("坏", "r", listOf(MacroStep(0, 1, 500), MacroStep(1, 1, 500))), signals, true, only38)
        assertEquals(CellBlock.MacroStep(1), bad.block)
        assertNull(bad.estimatedMillis)
    }

    @Test
    fun `notices map to haptics`() {
        val imported = LibraryNotice.Imported("TV", 3, 0, emptyList(), false)
        val failed = LibraryNotice.ImportFailed(ImportFailure.EMPTY)
        assertEquals(HapticKind.CONFIRM, imported.haptic)
        assertEquals(HapticKind.REJECT, failed.haptic)
        assertNull(LibraryNotice.Deleted("TV").haptic)
        assertEquals(HapticKind.CONFIRM, noticeHaptic(0, 1, imported))
        assertEquals(HapticKind.REJECT, noticeHaptic(1, 2, failed))
        assertNull(noticeHaptic(2, 2, null))
        assertNull(noticeHaptic(1, 1, imported))
        // 同样的失败再来一次，序号变了，照样振
        assertEquals(HapticKind.REJECT, noticeHaptic(2, 3, failed))
    }

    @Test
    fun `every new notice bumps the sequence even when it repeats`() {
        val failed = LibraryNotice.ImportFailed(ImportFailure.NO_PICKER)
        val once = IrLibraryUiState().withNotice(failed)
        val twice = once.withNotice(failed)
        assertEquals(failed, twice.notice)
        assertNotEquals(once.noticeSeq, twice.noticeSeq)
    }

    @Test
    fun `tabs other than the current one are locked while busy`() {
        val idle = IrLibraryUiState(tab = RemoteTab.MACROS)
        assertTrue(idle.disabledTabs.isEmpty())
        val running = idle.copy(macroRun = MacroRun(0, 0, 3))
        assertEquals(setOf(RemoteTab.KEYS.ordinal, RemoteTab.TIMER.ordinal), running.disabledTabs)
        val counting = IrLibraryUiState(tab = RemoteTab.TIMER, timer = TimerState(target = CellKey.Signal(0), remainingMillis = 5_000))
        assertTrue(counting.busy)
        assertEquals(setOf(RemoteTab.KEYS.ordinal, RemoteTab.MACROS.ordinal), counting.disabledTabs)
    }

    @Test
    fun `the timer starts only with a sendable target`() {
        val open = buildOpenRemote(RemoteEntry("r", "t", "f", 2, null), listOf(nec, unknown), true, only38)
        val base = IrLibraryUiState(carrierRanges = only38, loaded = true, open = open, tab = RemoteTab.TIMER)
        assertFalse(base.canStartTimer)
        assertTrue(base.copy(timer = TimerState(target = CellKey.Signal(0))).canStartTimer)
        assertFalse(base.copy(timer = TimerState(target = CellKey.Signal(1))).canStartTimer)
        assertFalse(base.copy(timer = TimerState(target = CellKey.Signal(9))).canStartTimer)
        assertEquals(30, TimerState().minutes)
    }

    @Test
    fun `import is allowed once loaded, not while importing and not when full`() {
        assertFalse(IrLibraryUiState().canImport)
        assertTrue(IrLibraryUiState(loaded = true).canImport)
        assertFalse(IrLibraryUiState(loaded = true, importing = true).canImport)
        val full = LibraryIndex(remotes = List(MAX_REMOTES) { RemoteEntry("r$it", "t", "f", 1, null) })
        assertFalse(IrLibraryUiState(loaded = true, index = full).canImport)
    }

    @Test
    fun `counts and units are joined by a no-break space`() {
        // 单元测试的工作目录是 app 模块
        val xml = File("src/main/res/values/strings_irlibrary.xml").readText()
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), "")
        // 普通空格会让数字和量词在窄屏、大字号下拆到两行
        val loose = Regex("""(%\d\$[sd]|\d)[ \t](个|段|行|步|分|秒|KB|kHz)""").findAll(xml).map { it.value }.toList()
        assertEquals(emptyList<String>(), loose)
    }
}
