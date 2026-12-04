package dev.toolbox.feature.uwb

import androidx.core.uwb.UwbManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 不能测的机器上不碰 UWB 接口：不建 UwbManager、不申请权限。 */
@OptIn(ExperimentalCoroutinesApi::class)
class UwbViewModelTest {

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    private var created = 0
    private val factory: () -> UwbManager = {
        created++
        error("不该建 UwbManager")
    }

    @Test
    fun `android 11 is too old`() {
        val vm = UwbViewModel(factory, hardwarePresent = true, sdkInt = 30)
        assertEquals(UwbSupport.TOO_OLD, vm.state.value.support)
        assertFalse(vm.usable)
        vm.setActive(true)
        vm.start("C3D4")
        assertEquals(0, created)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun `no hardware`() {
        val vm = UwbViewModel(factory, hardwarePresent = false, sdkInt = 34)
        assertEquals(UwbSupport.NO_HARDWARE, vm.state.value.support)
        assertFalse(vm.usable)
        vm.setActive(true)
        assertEquals(0, created)
    }

    @Test
    fun `supported device waits for permission before touching uwb`() {
        val vm = UwbViewModel(factory, hardwarePresent = true, sdkInt = 31)
        assertTrue(vm.usable)
        assertEquals(UwbSupport.CHECKING, vm.state.value.support)
        assertFalse(vm.state.value.canStart)
        assertEquals(0, created)
    }
}
