package dev.toolbox.feature.ruler

import dev.toolbox.core.settings.MemoryToolOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RulerViewModelTest {

    private class MemoryStore(initial: Map<String, Float> = emptyMap()) : RulerCalibrationStore {
        val saved = initial.toMutableMap()
        override fun load(): Map<String, Float> = saved.toMap()
        override fun save(displayKey: String, pxPerMm: Float?) {
            if (pxPerMm == null) saved.remove(displayKey) else saved[displayKey] = pxPerMm
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()

    /** 每毫米 16 像素；直尺区 1600 像素（100 mm）。 */
    private val display = RulerDisplay(406.4f, 406.4f, 420, 1080, 2400)
    private val usablePx = 1600f

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(store: RulerCalibrationStore): RulerViewModel {
        val vm = RulerViewModel(store, io = dispatcher)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.onDisplay(display)
        return vm
    }

    @Test
    fun `opens in the unit used last time`() = runTest(dispatcher) {
        val options = MemoryToolOptions()
        RulerViewModel(MemoryStore(), io = dispatcher, options = options).selectUnit(RulerUnit.entries.last())
        // 还没有人订阅时的第一份状态就要对，转场里画的是它
        assertEquals(RulerUnit.entries.last(), RulerViewModel(MemoryStore(), io = dispatcher, options = options).state.value.unit)
    }

    @Test
    fun `no scale until the display is known`() = runTest(dispatcher) {
        val vm = RulerViewModel(MemoryStore(), io = dispatcher)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        assertNull(vm.state.value.scale)
        vm.onDisplay(display)
        assertEquals(ScaleSource.SYSTEM, vm.state.value.scale!!.source)
    }

    @Test
    fun `a stored calibration is used for the matching display only`() = runTest(dispatcher) {
        val vm = viewModel(MemoryStore(mapOf("1080x2400" to 16.4f, "1440x3200" to 20f)))
        assertEquals(16.4f, vm.state.value.scale!!.pxPerMm, 1e-5f)
        assertEquals(ScaleSource.CALIBRATED, vm.state.value.scale!!.source)
        // 换到没校准过的分辨率
        vm.onDisplay(display.copy(widthPx = 720, heightPx = 1600))
        assertEquals(ScaleSource.SYSTEM, vm.state.value.scale!!.source)
    }

    @Test
    fun `calibrating with a card saves pixels per millimetre for this display`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(store)
        vm.startCalibration(usablePx)
        val draft = vm.state.value.calibration!!
        // 100 mm 的直尺区放得下长边；横线先放在照系统值算的位置
        assertEquals(CalibrationReference.CARD_LONG, draft.reference)
        assertEquals(85.6f * 16f, draft.linePx, 1e-2f)

        vm.nudgeCalibrationLine(+34, usablePx)
        vm.saveCalibration()
        val expected = (85.6f * 16f + 34f) / 85.6f
        assertNull(vm.state.value.calibration)
        assertEquals(expected, store.saved["1080x2400"]!!, 1e-4f)
        assertEquals(ScaleSource.CALIBRATED, vm.state.value.scale!!.source)
        assertEquals(expected, vm.state.value.scale!!.pxPerMm, 1e-4f)
    }

    @Test
    fun `an implausible calibration is not saved`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(store)
        vm.startCalibration(usablePx)
        vm.setCalibrationLine(200f)
        vm.saveCalibration()
        val draft = vm.state.value.calibration
        assertNotNull(draft)
        assertTrue(draft!!.rejected)
        assertTrue(store.saved.isEmpty())
        // 一动横线提示就消失
        vm.nudgeCalibrationLine(1, usablePx)
        assertFalse(vm.state.value.calibration!!.rejected)
    }

    @Test
    fun `custom length keeps the ratio already lined up`() = runTest(dispatcher) {
        val vm = viewModel(MemoryStore())
        vm.startCalibration(usablePx)
        vm.selectReference(CalibrationReference.CUSTOM, usablePx)
        val before = vm.state.value.calibration!!
        assertEquals(50f, before.customMm, 0f)
        assertEquals(800f, before.linePx, 1e-3f)
        vm.stepCustomLength(+2, usablePx)
        val after = vm.state.value.calibration!!
        assertEquals(51f, after.customMm, 0f)
        assertEquals(before.pxPerMm, after.pxPerMm, 1e-4f)
    }

    @Test
    fun `small screens default to a reference that fits`() = runTest(dispatcher) {
        val vm = viewModel(MemoryStore())
        vm.startCalibration(1000f)
        assertEquals(CalibrationReference.CARD_SHORT, vm.state.value.calibration!!.reference)
        vm.cancelCalibration()
        vm.startCalibration(600f)
        val draft = vm.state.value.calibration!!
        assertEquals(CalibrationReference.CUSTOM, draft.reference)
        // 600 像素约 37.5 mm，留余量后取整厘米
        assertEquals(30f, draft.customMm, 0f)
    }

    @Test
    fun `reset goes back to the reported density`() = runTest(dispatcher) {
        val store = MemoryStore(mapOf("1080x2400" to 16.4f))
        val vm = viewModel(store)
        vm.resetCalibration()
        assertTrue(store.saved.isEmpty())
        assertEquals(ScaleSource.SYSTEM, vm.state.value.scale!!.source)
    }

    @Test
    fun `the cursor stays put while locked or calibrating`() = runTest(dispatcher) {
        val vm = viewModel(MemoryStore())
        vm.setCursor(72.5f)
        assertEquals(72.5f, vm.state.value.cursorMm, 0f)
        vm.toggleLock()
        vm.setCursor(10f)
        assertEquals(72.5f, vm.state.value.cursorMm, 0f)
        vm.toggleLock()
        vm.setCursor(-5f)
        assertEquals(0f, vm.state.value.cursorMm, 0f)
        vm.startCalibration(usablePx)
        vm.setCursor(30f)
        assertEquals(0f, vm.state.value.cursorMm, 0f)
        // 开始校准会解锁；校准时不能锁
        vm.toggleLock()
        assertFalse(vm.state.value.locked)
    }
}
