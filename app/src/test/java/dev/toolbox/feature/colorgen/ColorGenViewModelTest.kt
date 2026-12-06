package dev.toolbox.feature.colorgen

import dev.toolbox.core.camera.Rgb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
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
class ColorGenViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val yellow = Rgb(0xE8, 0xD3, 0x97)

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun startsWithTheGivenColor() {
        val vm = ColorGenViewModel(yellow)
        val s = vm.state.value
        assertEquals(yellow, s.color)
        // 光的黄色不在十二个常用色里
        assertEquals(-1, s.presetIndex)
        assertNull(s.brightness)
        assertFalse(s.copied)
        assertNull(s.pasteProblem)
    }

    @Test
    fun presetsAndDirectColors() {
        val vm = ColorGenViewModel(yellow)
        vm.selectPreset(3)
        assertEquals(ColorGenMath.PRESETS[3], vm.state.value.color)
        vm.setColor(Rgb(1, 2, 3))
        assertEquals(Rgb(1, 2, 3), vm.state.value.color)
    }

    @Test
    fun pasteRecognizedColor() = runTest(dispatcher) {
        val vm = ColorGenViewModel(yellow)
        vm.paste(" #ff3b30 ")
        assertEquals(Rgb(0xFF, 0x3B, 0x30), vm.state.value.color)
        assertNull(vm.state.value.pasteProblem)
        vm.paste("rgb(10, 20, 30)")
        assertEquals(Rgb(10, 20, 30), vm.state.value.color)
    }

    @Test
    fun pasteUnrecognizedKeepsColorAndHintsForTwoSeconds() = runTest(dispatcher) {
        val vm = ColorGenViewModel(yellow)
        vm.paste("not a color")
        assertEquals(yellow, vm.state.value.color)
        assertEquals(PasteProblem.NOT_COLOR, vm.state.value.pasteProblem)
        advanceTimeBy(ColorGenViewModel.NOTICE_MILLIS - 1)
        runCurrent()
        assertEquals(PasteProblem.NOT_COLOR, vm.state.value.pasteProblem)
        advanceTimeBy(1)
        runCurrent()
        assertNull(vm.state.value.pasteProblem)
    }

    @Test
    fun pasteOutOfRangeIsNotAColor() = runTest(dispatcher) {
        val vm = ColorGenViewModel(yellow)
        vm.paste("256, 0, 0")
        assertEquals(yellow, vm.state.value.color)
        assertEquals(PasteProblem.NOT_COLOR, vm.state.value.pasteProblem)
    }

    @Test
    fun pasteEmptyClipboard() = runTest(dispatcher) {
        val vm = ColorGenViewModel(yellow)
        vm.paste(null)
        assertEquals(PasteProblem.EMPTY, vm.state.value.pasteProblem)
        vm.paste("  \n")
        assertEquals(PasteProblem.EMPTY, vm.state.value.pasteProblem)
        assertEquals(yellow, vm.state.value.color)
    }

    @Test
    fun successfulPasteClearsEarlierHint() = runTest(dispatcher) {
        val vm = ColorGenViewModel(yellow)
        vm.paste("???")
        assertEquals(PasteProblem.NOT_COLOR, vm.state.value.pasteProblem)
        vm.paste("#000")
        assertNull(vm.state.value.pasteProblem)
        assertEquals(Rgb(0, 0, 0), vm.state.value.color)
        // 之前那次的计时不会在之后把新的提示提前收掉
        advanceTimeBy(ColorGenViewModel.NOTICE_MILLIS / 2)
        vm.paste("???")
        advanceTimeBy(ColorGenViewModel.NOTICE_MILLIS / 2 + 1)
        runCurrent()
        assertEquals(PasteProblem.NOT_COLOR, vm.state.value.pasteProblem)
    }

    @Test
    fun copiedShowsForTwoSeconds() = runTest(dispatcher) {
        val vm = ColorGenViewModel(yellow)
        vm.onCopied()
        assertTrue(vm.state.value.copied)
        advanceTimeBy(ColorGenViewModel.NOTICE_MILLIS + 1)
        runCurrent()
        assertFalse(vm.state.value.copied)
    }
}
