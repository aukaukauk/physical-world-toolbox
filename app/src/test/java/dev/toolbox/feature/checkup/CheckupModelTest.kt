package dev.toolbox.feature.checkup

import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.settings.MemoryAppSettings
import dev.toolbox.core.settings.MemoryToolOptions
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.source.HardwareInventory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CheckupModelTest {

    private val everything = HardwareInventory.EVERYTHING.present
    private val main = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(main)

    @After
    fun tearDown() = Dispatchers.resetMain()

    // ── 报告 ──

    @Test
    fun `a phone with everything supports every tool`() {
        val report = buildCheckupReport(ToolCatalog, everything)
        assertEquals(ToolCatalog.all.size, report.totalTools)
        assertEquals(report.totalTools, report.supportedTools)
        assertTrue(report.unsupported.isEmpty())
        assertTrue(report.missing.isEmpty())
        assertTrue(report.groups.all { g -> g.presentCount == g.items.size })
    }

    @Test
    fun `groups keep their order and list only hardware some tool needs`() {
        val report = buildCheckupReport(ToolCatalog, everything)
        assertEquals(report.groups.map { it.group }, report.groups.map { it.group }.sortedBy { it.ordinal })
        val needed = ToolCatalog.all.flatMap { t -> t.requires.flatMap { it.anyOf } }.toSet()
        assertEquals(needed, report.groups.flatMap { g -> g.items.map { it.hardware } }.toSet())
        report.groups.forEach { g -> assertTrue(g.items.all { it.hardware.group == g.group }) }
    }

    @Test
    fun `missing hardware names the tools it blocks`() {
        val report = buildCheckupReport(ToolCatalog, everything - Hardware.CONSUMER_IR)
        val ir = report.missing.single()
        assertEquals(Hardware.CONSUMER_IR, ir.hardware)
        assertEquals(setOf(ToolId.IR_REMOTE, ToolId.IR_SHUTTER), ir.blocked.map { it.id }.toSet())
        assertEquals(ir.blocked, report.unsupported)
        assertEquals(report.totalTools - 2, report.supportedTools)
    }

    @Test
    fun `a missing alternative blocks nothing while the other one is there`() {
        // 水平仪要「重力或加速度计」
        val noGravity = buildCheckupReport(ToolCatalog, everything - Hardware.GRAVITY)
        val gravity = noGravity.missing.single { it.hardware == Hardware.GRAVITY }
        assertFalse(ToolId.LEVEL in gravity.blocked.map { it.id })
        assertFalse(ToolId.LEVEL in noGravity.unsupported.map { it.id })

        val neither = buildCheckupReport(ToolCatalog, everything - setOf(Hardware.GRAVITY, Hardware.ACCELEROMETER))
        assertTrue(ToolId.LEVEL in neither.unsupported.map { it.id })
        assertTrue(ToolId.LEVEL in neither.missing.single { it.hardware == Hardware.GRAVITY }.blocked.map { it.id })
    }

    @Test
    fun `an old system blocks the tools that need a newer one`() {
        val old = buildCheckupReport(ToolCatalog, everything, sdkInt = 31)
        assertEquals(listOf(ToolId.READER_PROBE), old.unsupported.map { it.id })
        assertEquals(mapOf(15 to listOf(ToolId.READER_PROBE)), old.tooOld.mapValues { (_, tools) -> tools.map { it.id } })
        assertFalse(HardwareInventory(everything, sdkInt = 34).supports(ToolCatalog[ToolId.READER_PROBE]))
        assertTrue(HardwareInventory(everything, sdkInt = 35).supports(ToolCatalog[ToolId.READER_PROBE]))
        // 硬件也没有的，按缺硬件说
        val neither = buildCheckupReport(ToolCatalog, everything - Hardware.NFC, sdkInt = 31)
        assertTrue(neither.tooOld.isEmpty())
        assertTrue(ToolId.READER_PROBE in neither.unsupported.map { it.id })
    }

    @Test
    fun `the checkup itself needs no hardware`() {
        assertTrue(ToolCatalog[ToolId.HARDWARE_CHECK].isSupportedOn(emptySet()))
    }

    // ── 首次启动流程 ──

    private fun onboarding(settings: MemoryAppSettings = MemoryAppSettings(onboarded = false)) =
        OnboardingViewModel(ToolCatalog, HardwareInventory.EVERYTHING, settings, stepMillis = 100)

    @Test
    fun `checking reveals one group at a time and ends on the report`() = runTest(main) {
        val vm = onboarding()
        val groups = vm.state.value.report.groups.size
        assertEquals(OnboardingPhase.INTRO, vm.state.value.phase)
        vm.start()
        assertEquals(OnboardingPhase.CHECKING, vm.state.value.phase)
        assertEquals(0, vm.state.value.checkedGroups)
        advanceTimeBy(101)
        assertEquals(1, vm.state.value.checkedGroups)
        advanceTimeBy(100L * (groups - 1))
        assertEquals(groups, vm.state.value.checkedGroups)
        assertEquals(OnboardingPhase.CHECKING, vm.state.value.phase)
        advanceUntilIdle()
        assertEquals(OnboardingPhase.REPORT, vm.state.value.phase)
    }

    @Test
    fun `starting twice does not restart the checkup`() = runTest(main) {
        val vm = onboarding()
        vm.start()
        advanceTimeBy(250)
        val seen = vm.state.value.checkedGroups
        vm.start()
        assertEquals(seen, vm.state.value.checkedGroups)
        advanceUntilIdle()
        vm.start()
        assertEquals(OnboardingPhase.REPORT, vm.state.value.phase)
    }

    @Test
    fun `finishing is remembered`() = runTest(main) {
        val settings = MemoryAppSettings(onboarded = false)
        val vm = onboarding(settings)
        assertFalse(settings.onboarded)
        vm.finish()
        assertTrue(settings.onboarded)
    }

    // ── 图标格子 ──

    @Test
    fun `every hardware that tools need has a cell, except computed and vendor sensors`() {
        val used = buildCheckupReport(ToolCatalog, everything).groups.flatMap { it.items }.map { it.hardware }.toSet()
        val shown = HardwareCell.entries.flatMap { it.anyOf }.toSet()
        val folded = setOf(
            Hardware.LINEAR_ACCELERATION, Hardware.GRAVITY, Hardware.ROTATION_VECTOR, Hardware.VENDOR_SENSORS, Hardware.NFC_HCE,
        )
        assertEquals(emptySet<Hardware>(), used - shown - folded)
        assertEquals("没有工具用到的硬件不该占一格", emptySet<Hardware>(), shown - used)
    }

    @Test
    fun `a cell counts as present when any of its hardware is`() {
        val cells = buildCheckupReport(ToolCatalog, setOf(Hardware.BLUETOOTH_LE)).cells().toMap()
        assertEquals(true, cells[HardwareCell.BLUETOOTH])
        assertEquals(false, cells[HardwareCell.NFC])
        assertEquals(HardwareCell.entries.toSet(), cells.keys)
    }

    @Test
    fun `missing hardware comes last, each part in the declared order`() {
        val present = everything - setOf(Hardware.BAROMETER, Hardware.NFC)
        val cells = buildCheckupReport(ToolCatalog, present).cells()
        val missing = listOf(HardwareCell.BAROMETER, HardwareCell.NFC)
        assertEquals(HardwareCell.entries - missing.toSet() + missing, cells.map { it.first })
        assertEquals(missing, cells.filterNot { it.second }.map { it.first })
    }

    // ── 硬件 / 声音 ──

    private fun page(hardware: Set<Hardware>, options: ToolOptions) =
        CheckupViewModel(ToolCatalog, HardwareInventory(hardware), options)

    @Test
    fun `the last tab is remembered`() {
        val options = MemoryToolOptions()
        assertEquals(CheckupTab.HARDWARE, page(everything, options).tab.value)
        page(everything, options).selectTab(CheckupTab.SOUND)
        assertEquals(CheckupTab.SOUND, page(everything, options).tab.value)
    }

    @Test
    fun `without a microphone or speaker there is no sound tab`() {
        val options = MemoryToolOptions()
        page(everything, options).selectTab(CheckupTab.SOUND)
        for (lacking in listOf(Hardware.MICROPHONE, Hardware.SPEAKER)) {
            val vm = page(everything - lacking, options)
            assertFalse(vm.hasSound)
            assertEquals(CheckupTab.HARDWARE, vm.tab.value)
        }
    }
}
