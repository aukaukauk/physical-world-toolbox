package dev.toolbox.feature.barcode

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
    fun `starts on wifi with nothing to show`() = runTest(dispatcher) {
        val vm = viewModel()
        val state = vm.state.value
        assertEquals(CodeKind.WIFI, state.inputs.kind)
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_NO_SSID), state.result)
        assertFalse(state.valid)
        assertFalse(state.fullscreen)
    }

    @Test
    fun `result follows the inputs`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setSsid("Home")
        assertEquals(CodeResult.Invalid(CodeIssue.WIFI_NO_PASSWORD), vm.state.value.result)
        vm.selectSecurity(WifiSecurity.OPEN)
        assertTrue(vm.state.value.result is CodeResult.Qr)
        vm.selectKind(CodeKind.EAN13)
        assertEquals(CodeResult.Invalid(CodeIssue.EMPTY), vm.state.value.result)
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
        vm.setFullscreen(true)
        assertFalse(vm.state.value.fullscreen)
        vm.selectKind(CodeKind.TEXT)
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
        vm.setText("")
        vm.setFullscreen(true)
        assertFalse(vm.state.value.fullscreen)
        assertFalse(vm.state.value.valid)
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
