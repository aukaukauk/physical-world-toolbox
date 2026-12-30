package dev.toolbox.feature.barcode

import dev.toolbox.core.settings.MemoryToolOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BarcodeViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(): BarcodeViewModel {
        val vm = BarcodeViewModel(compute = dispatcher)
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        return vm
    }

    @Test
    fun `remembers the kind and the level but not the text`() = runTest(dispatcher) {
        val options = MemoryToolOptions()
        BarcodeViewModel(dispatcher, options).run {
            selectKind(CodeKind.WIFI)
            selectLevel(QrLevel.H)
            setSsid("cafe")
        }
        assertEquals(BarcodeInputs(kind = CodeKind.WIFI, level = QrLevel.H), BarcodeViewModel(dispatcher, options).state.value.inputs)
    }

    @Test
    fun `starts on text showing the sample code`() = runTest(dispatcher) {
        val vm = viewModel()
        val state = vm.state.value
        assertEquals(CodeKind.TEXT, state.inputs.kind)
        // 输入框是空的，编进码里的是示例内容
        assertEquals("", state.inputs.text)
        assertEquals(BarcodeMath.SAMPLE_TEXT, state.shown.text)
        assertTrue(state.result is CodeResult.Qr)
        assertTrue(state.valid)
        assertFalse(state.fullscreen)
    }

    @Test
    fun `opening the page shows the first code once and keeps it`() = runTest(dispatcher) {
        val vm = BarcodeViewModel(compute = dispatcher)
        val seen = mutableListOf<BarcodeUiState>()
        backgroundScope.launch(dispatcher) { vm.state.collect { seen += it } }
        assertEquals(1, seen.size)
        // 换走再换回来，内容没变，还是那一份
        vm.selectKind(CodeKind.WIFI)
        assertTrue(vm.state.value.result !== seen.first().result)
        vm.selectKind(CodeKind.TEXT)
        assertSame(seen.first().result, vm.state.value.result)
    }

    @Test
    fun `every kind has a sample until something is typed`() = runTest(dispatcher) {
        val vm = viewModel()
        for (kind in CodeKind.entries) {
            vm.selectKind(kind)
            assertTrue("$kind", vm.state.value.valid)
        }
        vm.selectKind(CodeKind.CODE128)
        assertEquals(BarcodeMath.SAMPLE_CODE128, (vm.state.value.result as CodeResult.Linear).text)
        vm.setCode128("ABC")
        assertEquals("ABC", (vm.state.value.result as CodeResult.Linear).text)
        // 删光以后回到示例
        vm.setCode128("")
        assertEquals(BarcodeMath.SAMPLE_CODE128, (vm.state.value.result as CodeResult.Linear).text)
    }

    @Test
    fun `result follows the inputs`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.selectKind(CodeKind.WIFI)
        vm.setSsid("Home")
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_NO_PASSWORD), vm.state.value.result)
        vm.selectSecurity(WifiSecurity.OPEN)
        assertTrue(vm.state.value.result is CodeResult.Qr)
        vm.selectKind(CodeKind.EAN13)
        assertEquals(BarcodeMath.SAMPLE_EAN, (vm.state.value.result as CodeResult.Linear).text)
        vm.setEan("６９０１２３４５６７８９")
        assertEquals("690123456789", vm.state.value.inputs.ean)
        assertEquals("6901234567892", (vm.state.value.result as CodeResult.Linear).text)
    }

    @Test
    fun `switching kind keeps what was typed for each kind`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.selectKind(CodeKind.TEXT)
        vm.setText("hello")
        vm.selectKind(CodeKind.CODE128)
        vm.setCode128("ABC")
        vm.selectKind(CodeKind.TEXT)
        assertEquals("hello", vm.state.value.inputs.text)
        assertEquals("ABC", vm.state.value.inputs.code128)
        assertTrue(vm.state.value.result is CodeResult.Qr)
    }

    @Test
    fun `fullscreen only with a valid code`() = runTest(dispatcher) {
        val vm = viewModel()
        // 只有空白字符：不算没填，也生成不了
        vm.setText("   ")
        vm.setFullscreen(true)
        assertFalse(vm.state.value.fullscreen)
        vm.setText("hello")
        vm.setFullscreen(true)
        assertTrue(vm.state.value.fullscreen)
        vm.setFullscreen(false)
        assertFalse(vm.state.value.fullscreen)
    }

    @Test
    fun `changing the content leaves fullscreen, pushing the same value does not`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.selectKind(CodeKind.TEXT)
        vm.setText("hello")
        vm.setFullscreen(true)
        // 输入框重建时会把原值再推一遍
        vm.setText("hello")
        assertTrue(vm.state.value.fullscreen)
        vm.setText("hello!")
        assertFalse(vm.state.value.fullscreen)
    }

    @Test
    fun `fullscreen drops when the content becomes invalid`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.selectKind(CodeKind.TEXT)
        vm.setText("hello")
        vm.setFullscreen(true)
        vm.setText(" ")
        vm.setFullscreen(true)
        assertFalse(vm.state.value.fullscreen)
        assertFalse(vm.state.value.valid)
    }

    @Test
    fun `fullscreen waits for the requested payload and never exposes the previous code`() = runTest(dispatcher) {
        val vm = BarcodeViewModel(compute = StandardTestDispatcher(testScheduler))
        val shown = mutableListOf<String>()
        backgroundScope.launch(dispatcher) { vm.state.collect { if (it.fullscreen) shown += it.shown.text } }
        vm.setText("旧")
        runCurrent()
        assertEquals("旧", vm.state.value.shown.text)

        vm.setText("新")
        vm.setFullscreen(true)
        assertFalse(vm.state.value.fullscreen)
        runCurrent()
        assertEquals(listOf("新"), shown)

        vm.setText(" ")
        vm.setFullscreen(true)
        runCurrent()
        assertFalse(vm.state.value.fullscreen)
        assertEquals(listOf("新"), shown)

        vm.setText("第三次")
        vm.setFullscreen(true)
        vm.setFullscreen(false)
        runCurrent()
        assertFalse(vm.state.value.fullscreen)
        assertEquals(listOf("新"), shown)
    }

    @Test
    fun `level changes the qr code`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.selectKind(CodeKind.TEXT)
        vm.setText("https://example.com/some/longer/path?with=query")
        vm.selectLevel(QrLevel.L)
        val low = (vm.state.value.result as CodeResult.Qr).version
        vm.selectLevel(QrLevel.H)
        val high = (vm.state.value.result as CodeResult.Qr).version
        assertTrue(high > low)
    }
}
