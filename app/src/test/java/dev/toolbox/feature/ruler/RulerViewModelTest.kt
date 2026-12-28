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

    /** 每毫米 16 像素。 */
    private val display = RulerDisplay(406.4f, 406.4f, 420, 1080, 2400)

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
    fun `opens in the mode used last time`() = runTest(dispatcher) {
        val options = MemoryToolOptions()
        RulerViewModel(MemoryStore(), io = dispatcher, options = options).selectMode(RulerMode.CIRCLE)
        // 还没有人订阅时的第一份状态就要对，转场里画的是它
        assertEquals(RulerMode.CIRCLE, RulerViewModel(MemoryStore(), io = dispatcher, options = options).state.value.mode)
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
        // 没开始校准时拖不动
        vm.setDraft(17f)
        assertNull(vm.state.value.draftPxPerMm)
        vm.startCalibration()
        // 卡片框先按系统值画
        assertEquals(16f, vm.state.value.draftPxPerMm!!, 1e-5f)
        vm.setDraft(16.4f)
        assertTrue(store.saved.isEmpty())
        vm.saveCalibration()
        assertNull(vm.state.value.draftPxPerMm)
        assertEquals(16.4f, store.saved["1080x2400"]!!, 1e-5f)
        assertEquals(ScaleSource.CALIBRATED, vm.state.value.scale!!.source)
        assertEquals(16.4f, vm.state.value.scale!!.pxPerMm, 1e-5f)
    }

    @Test
    fun `whatever is dragged can be saved`() = runTest(dispatcher) {
        for (px in listOf(0f, 500f)) {
            val vm = viewModel(MemoryStore())
            vm.startCalibration()
            vm.setDraft(px)
            vm.saveCalibration()
            assertEquals("$px", ScaleSource.CALIBRATED, vm.state.value.scale!!.source)
        }
    }

    @Test
    fun `cancelling keeps the old scale`() = runTest(dispatcher) {
        val store = MemoryStore()
        val vm = viewModel(store)
        vm.startCalibration()
        vm.setDraft(18f)
        vm.cancelCalibration()
        assertNull(vm.state.value.draftPxPerMm)
        assertTrue(store.saved.isEmpty())
        assertEquals(16f, vm.state.value.scale!!.pxPerMm, 1e-5f)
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
    fun `the two lines never cross`() = runTest(dispatcher) {
        val vm = viewModel(MemoryStore())
        vm.moveEdge(RulerEdge.BOTTOM, 90f)
        vm.moveEdge(RulerEdge.TOP, 12f)
        assertEquals(78f, vm.state.value.lengthMm, 0f)
        vm.moveEdge(RulerEdge.TOP, 95f)
        assertEquals(90f, vm.state.value.topMm, 0f)
        assertEquals(0f, vm.state.value.lengthMm, 0f)
        vm.moveEdge(RulerEdge.TOP, -5f)
        assertEquals(0f, vm.state.value.topMm, 0f)
        vm.moveEdge(RulerEdge.TOP, 30f)
        vm.moveEdge(RulerEdge.BOTTOM, 10f)
        assertEquals(30f, vm.state.value.bottomMm, 0f)
        vm.moveEdge(RulerEdge.BOTTOM, Float.NaN)
        assertEquals(30f, vm.state.value.bottomMm, 0f)
    }

    @Test
    fun `length and circle keep their own readings`() = runTest(dispatcher) {
        val vm = viewModel(MemoryStore())
        vm.selectMode(RulerMode.CIRCLE)
        vm.setCircle(25f)
        assertEquals(50f, vm.state.value.lengthMm, 0f)
        vm.selectMode(RulerMode.LENGTH)
        assertEquals(25f, vm.state.value.circleMm, 0f)
        vm.setCircle(0f)
        assertEquals(RulerMath.MIN_CIRCLE_MM, vm.state.value.circleMm, 0f)
    }
}
