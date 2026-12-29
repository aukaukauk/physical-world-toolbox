package dev.toolbox.feature.colorpick

import dev.toolbox.core.camera.Rgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenColorViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class Store(var calibration: LampCalibration? = null) : LampCalibrationStore {
        override fun load() = calibration
        override fun save(calibration: LampCalibration) {
            this.calibration = calibration
        }
    }

    private val measured = mutableListOf<Rgb>()
    private val light = MutableSharedFlow<LightSample?>(extraBufferCapacity = 16)

    /** 和距离传感器一样：一订阅就给现在的，之后变了才给。 */
    private val near = MutableStateFlow(false)

    private fun TestScope.viewModel(store: Store, near: Flow<Boolean> = emptyFlow()) =
        ScreenColorViewModel(light, near, store, measured::add, { currentTime }, dispatcher)

    /** 三种光一样强、漏一半的假屏幕：[reflect] 是灰度反射率，房间全黑。 */
    private fun TestScope.shine(vm: ScreenColorViewModel, reflect: Float, millis: Long, power: Float = 1f) {
        repeat((millis / 75).toInt()) {
            val on = when (vm.state.value.lamp) {
                Lamp.WHITE -> floatArrayOf(1f, 1f, 1f)
                Lamp.BLACK -> floatArrayOf(0f, 0f, 0f)
                Lamp.RED -> floatArrayOf(1f, 0f, 0f)
                Lamp.GREEN -> floatArrayOf(0f, 1f, 0f)
                Lamp.BLUE -> floatArrayOf(0f, 0f, 1f)
            }
            advanceTimeBy(75)
            val values = FloatArray(CHANNELS) { c -> 5f + (0..2).sumOf { l -> (RESPONSE[c][l] * on[l] * power * (0.5f + reflect)).toDouble() }.toFloat() }
            light.tryEmit(LightSample(currentTime, values))
            runCurrent()
        }
    }

    /** 换上反射率是 [reflect] 的东西（0 是拿开），距离传感器跟着变。 */
    private fun TestScope.put(vm: ScreenColorViewModel, reflect: Float, millis: Long) {
        near.value = reflect > 0
        shine(vm, reflect, millis)
    }

    /** 校准，测出一个颜色，停在结果上。 */
    private fun TestScope.measureFirst(vm: ScreenColorViewModel) {
        put(vm, 0f, 4_000)
        put(vm, 1f, 3_000)
        put(vm, 0f, 2_500)
        put(vm, 0.5f, 2_600)
        put(vm, 0f, 2_500)
        assertEquals(LampStep.REST, vm.state.value.step)
    }

    @Test
    fun `calibration and result are saved and the result opens the page`() = runTest(dispatcher) {
        val store = Store()
        val vm = viewModel(store)
        assertFalse(vm.state.value.lampOn)
        vm.open()
        assertTrue(vm.state.value.lampOn)
        val job = launch { vm.run() }
        runCurrent()
        assertFalse(vm.state.value.calibrated)
        shine(vm, 0f, 4_000)
        assertEquals(LampStep.WAIT_PAPER, vm.state.value.step)
        shine(vm, 1f, 3_000)
        assertTrue(vm.state.value.calibrated)
        assertTrue(store.calibration != null)
        shine(vm, 0f, 1_500)
        assertNull(vm.state.value.color)
        assertTrue(vm.state.value.lampOn)
        shine(vm, 0.5f, 2_600)
        val color = vm.state.value.color!!
        assertTrue(color.hex, color.r in 186..190 && color.g in 186..190 && color.b in 186..190)
        assertEquals(LampStep.SHOW, vm.state.value.step)
        // 核对过亮度才记进历史
        assertTrue(measured.isEmpty())
        shine(vm, 0f, 2_500)
        assertEquals(listOf(color), measured)
        assertFalse(vm.state.value.lampOn)
        assertTrue(vm.state.value.hasResult)
        vm.show(Rgb(1, 2, 3))
        assertEquals(Rgb(1, 2, 3), vm.state.value.color)
        // 再测时按返回：回到上一个颜色，不退回相机
        vm.again()
        assertTrue(vm.state.value.lampOn)
        vm.rest()
        assertTrue(vm.state.value.open)
        assertFalse(vm.state.value.lampOn)
        // 切去相机再切回来：马上开始测
        vm.close()
        assertFalse(vm.state.value.hasResult)
        vm.open()
        assertEquals(LampStep.WARMUP, vm.state.value.step)
        assertTrue(vm.state.value.lampOn)
        job.cancel()
    }

    @Test
    fun `a colour voided by a brightness change goes back and is not kept`() = runTest(dispatcher) {
        val vm = viewModel(Store())
        vm.open()
        val job = launch { vm.run() }
        shine(vm, 0f, 4_000)
        shine(vm, 1f, 3_000)
        shine(vm, 0f, 2_500)
        shine(vm, 0.5f, 2_600)
        shine(vm, 0f, 2_500)
        val first = vm.state.value.color!!
        vm.again()
        shine(vm, 0f, 2_000)
        assertEquals(LampStep.READY, vm.state.value.step)
        // 贴上来的同时屏幕暗了
        shine(vm, 0.3f, 2_600, power = 0.86f)
        assertEquals(LampStep.SHOW, vm.state.value.step)
        assertTrue(vm.state.value.color != first)
        shine(vm, 0f, 2_500, power = 0.86f)
        assertTrue(vm.state.value.shifted)
        assertTrue(vm.state.value.lampOn)
        assertEquals(first, vm.state.value.color)
        assertEquals(listOf(first), measured)
        // 颜色还铺着就切去相机：照样记下来
        shine(vm, 0.3f, 2_600, power = 0.86f)
        assertEquals(LampStep.SHOW, vm.state.value.step)
        vm.close()
        assertEquals(2, measured.size)
        job.cancel()
    }

    @Test
    fun `both sensors are closed on the result and opened again to measure`() = runTest(dispatcher) {
        val vm = viewModel(Store(), near)
        fun listeners() = listOf(light.subscriptionCount.value, near.subscriptionCount.value)
        vm.open()
        var job = launch { vm.run() }
        runCurrent()
        assertEquals(listOf(1, 1), listeners())
        measureFirst(vm)
        assertEquals(listOf(0, 0), listeners())
        // 停多久都不算「没有读数」；切走再回来还停在结果上，也不打开
        advanceTimeBy(20_000)
        job.cancel()
        job = launch { vm.run() }
        advanceTimeBy(20_000)
        assertFalse(vm.state.value.unreadable)
        assertEquals(listOf(0, 0), listeners())
        // 再测一个：传感器刚打开、还没有读数时不报错，之后和没关过一样快，颜色也对
        vm.again()
        advanceTimeBy(250)
        assertFalse(vm.state.value.unreadable)
        put(vm, 0f, 1_250)
        assertEquals(listOf(1, 1), listeners())
        assertEquals(LampStep.READY, vm.state.value.step)
        put(vm, 0.3f, 2_600)
        assertEquals(LampStep.SHOW, vm.state.value.step)
        val color = vm.state.value.color!!
        assertTrue(color.hex, color.r in 147..151 && color.g in 147..151 && color.b in 147..151)
        put(vm, 0f, 2_500)
        assertEquals(2, measured.size)
        assertEquals(listOf(0, 0), listeners())
        // 重新校准
        vm.recalibrate()
        put(vm, 0f, 4_000)
        assertEquals(LampStep.WAIT_PAPER, vm.state.value.step)
        assertEquals(listOf(1, 1), listeners())
        job.cancel()
    }

    @Test
    fun `what the proximity sensor said before it was closed is not used again`() = runTest(dispatcher) {
        var late = 0L
        val vm = viewModel(Store(), flow { delay(late); emitAll(near) })
        vm.open()
        val job = launch { vm.run() }
        measureFirst(vm)
        // 这次打开以后 1.5 秒才报，量亮度要等它
        late = 1_500
        vm.again()
        put(vm, 0f, 1_425)
        assertEquals(LampStep.GAUGE, vm.state.value.step)
        put(vm, 0f, 300)
        assertEquals(LampStep.READY, vm.state.value.step)
        job.cancel()
    }

    @Test
    fun `backing out before the first colour returns to the camera`() = runTest(dispatcher) {
        val vm = viewModel(Store())
        vm.open()
        val job = launch { vm.run() }
        shine(vm, 0f, 4_000)
        vm.rest()
        assertFalse(vm.state.value.open)
        assertFalse(vm.state.value.lampOn)
        job.cancel()
    }

    @Test
    fun `a silent or unknown sensor is reported and recovers`() = runTest(dispatcher) {
        val vm = viewModel(Store())
        val job = launch { vm.run() }
        advanceTimeBy(3_000)
        assertFalse(vm.state.value.unreadable)
        advanceTimeBy(2_000)
        assertTrue(vm.state.value.unreadable)
        shine(vm, 0f, 300)
        assertFalse(vm.state.value.unreadable)
        light.tryEmit(null)
        runCurrent()
        assertTrue(vm.state.value.unreadable)
        job.cancel()
    }

    private companion object {
        val RESPONSE = arrayOf(
            floatArrayOf(60f, 520f, 90f),
            floatArrayOf(400f, 110f, 30f),
            floatArrayOf(20f, 60f, 330f),
            floatArrayOf(300f, 330f, 260f),
        )
    }
}
