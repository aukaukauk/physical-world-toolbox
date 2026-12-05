package dev.toolbox.feature.beacon

import dev.toolbox.core.bleperipheral.AdvertiseFailure
import dev.toolbox.core.bleperipheral.AdvertiseInterval
import dev.toolbox.core.bleperipheral.AdvertiseSpec
import dev.toolbox.core.bleperipheral.AdvertiseTxPower
import dev.toolbox.core.bleperipheral.AdvertiserState
import dev.toolbox.core.bleperipheral.PeripheralAdvertiser
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.iBeaconOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class BeaconViewModelTest {

    /** 记下调用的假广播器；[startResult] 决定开始以后进哪个状态。 */
    private class FakeAdvertiser : PeripheralAdvertiser {
        val mutable = MutableStateFlow<AdvertiserState>(AdvertiserState.Idle)
        override val state: StateFlow<AdvertiserState> = mutable
        val started = mutableListOf<AdvertiseSpec>()
        var stops = 0
        var bluetoothOffs = 0
        var startResult: AdvertiserState = AdvertiserState.Advertising(sinceMillis = 1_000, txPowerDbm = -7)

        override fun start(spec: AdvertiseSpec) {
            started += spec
            mutable.value = startResult
        }

        override fun update(data: BleAdData) = Unit

        override fun resume() = Unit

        override fun stop() {
            stops++
            mutable.value = AdvertiserState.Idle
        }

        override fun onBluetoothOff() {
            bluetoothOffs++
            mutable.value = AdvertiserState.Idle
        }
    }

    private class MemoryStore(var saved: BeaconDraft? = null) : BeaconStore {
        var saves = 0
        override fun load(): BeaconDraft? = saved

        override fun save(draft: BeaconDraft) {
            saves++
            saved = draft
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val advertiser = FakeAdvertiser()
    private var bluetooth = true
    private var now = 1_000L

    private val stored = BeaconDraft(
        uuid = "01234567-89AB-CDEF-0123-456789ABCDEF",
        major = "258",
        minor = "65534",
        namespace = "00112233445566778899",
        instance = "AABBCCDDEEFF",
        payload = "01 02",
    )

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.viewModel(store: BeaconStore = MemoryStore(stored), hasBle: Boolean = true): BeaconViewModel {
        val vm = BeaconViewModel(
            advertiser = advertiser,
            store = store,
            hasBle = hasBle,
            bluetoothOn = { bluetooth },
            io = dispatcher,
            clock = { now },
            random = Random(3),
        )
        backgroundScope.launch(dispatcher) { vm.state.collect {} }
        vm.setPermissionReady(true)
        return vm
    }

    @Test
    fun `saved draft is loaded and a first visit gets random content that is saved`() = runTest(dispatcher) {
        val vm = viewModel()
        assertTrue(vm.state.value.loaded)
        assertEquals(stored, vm.state.value.draft)
        assertEquals(1, vm.state.value.revision)

        val empty = MemoryStore()
        val fresh = viewModel(empty)
        val draft = fresh.state.value.draft
        assertEquals(36, draft.uuid.length)
        assertEquals(draft, empty.saved)
        assertTrue(fresh.state.value.plan is BeaconPlan.Ready)
    }

    @Test
    fun `toggle starts a non-connectable advertisement with the chosen steps`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.selectInterval(AdvertiseInterval.FAST)
        vm.selectTxPower(AdvertiseTxPower.ULTRA_LOW)
        vm.toggle()
        val spec = advertiser.started.single()
        assertFalse(spec.connectable)
        assertEquals(AdvertiseInterval.FAST, spec.interval)
        assertEquals(AdvertiseTxPower.ULTRA_LOW, spec.txPower)
        assertEquals(258, iBeaconOf(spec.data.manufacturerData.single())!!.major)
        assertTrue(vm.state.value.advertising)
        vm.toggle()
        assertEquals(1, advertiser.stops)
        assertEquals(AdvertiserState.Idle, vm.state.value.advertiser)
    }

    @Test
    fun `invalid content does not start`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setMajor("65536")
        assertTrue(vm.state.value.plan is BeaconPlan.Invalid)
        vm.toggle()
        assertTrue(advertiser.started.isEmpty())
    }

    @Test
    fun `bluetooth off does not start`() = runTest(dispatcher) {
        bluetooth = false
        val vm = viewModel()
        assertFalse(vm.state.value.bluetoothOn)
        vm.toggle()
        assertTrue(advertiser.started.isEmpty())
    }

    @Test
    fun `no permission or no BLE does not start`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setPermissionReady(false)
        vm.toggle()
        val absent = viewModel(hasBle = false)
        absent.toggle()
        assertTrue(advertiser.started.isEmpty())
        assertFalse(absent.state.value.present)
        assertFalse(absent.state.value.bluetoothOn)
    }

    @Test
    fun `bluetooth turned off while advertising resets the advertiser`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        assertTrue(vm.state.value.advertising)
        bluetooth = false
        advanceTimeBy(BeaconViewModel.BLUETOOTH_POLL_MILLIS + 1)
        runCurrent()
        assertEquals(1, advertiser.bluetoothOffs)
        assertFalse(vm.state.value.running)
        assertFalse(vm.state.value.bluetoothOn)
    }

    @Test
    fun `stop is idempotent and keeps a failure visible`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.stop()
        vm.stop()
        assertEquals(0, advertiser.stops)
        vm.toggle()
        vm.stop()
        vm.stop()
        assertEquals(1, advertiser.stops)
        assertEquals(AdvertiserState.Idle, vm.state.value.advertiser)

        advertiser.startResult = AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2)
        vm.toggle()
        vm.stop()
        assertEquals(AdvertiserState.Failed(AdvertiseFailure.TOO_MANY, 2), vm.state.value.advertiser)
    }

    @Test
    fun `losing the permission stops advertising`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        vm.setPermissionReady(false)
        assertEquals(1, advertiser.stops)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun `edits are saved and ignored while advertising`() = runTest(dispatcher) {
        val store = MemoryStore(stored)
        val vm = viewModel(store)
        vm.setMinor("7")
        assertEquals("7", store.saved!!.minor)
        vm.selectFormat(BeaconFormat.CUSTOM)
        assertEquals(BeaconFormat.CUSTOM, store.saved!!.format)
        vm.toggle()
        val saves = store.saves
        vm.setPayload("FF")
        vm.selectFormat(BeaconFormat.IBEACON)
        vm.stepMeasuredPower(-1)
        assertEquals(saves, store.saves)
        assertEquals(BeaconFormat.CUSTOM, vm.state.value.draft.format)
    }

    @Test
    fun `typing the same text again does not save`() = runTest(dispatcher) {
        val store = MemoryStore(stored)
        val vm = viewModel(store)
        vm.setMajor("258")
        assertEquals(0, store.saves)
    }

    @Test
    fun `regenerating rebuilds the fields and stepping is clamped`() = runTest(dispatcher) {
        val vm = viewModel()
        val before = vm.state.value
        vm.regenerateUuid()
        assertEquals(before.revision + 1, vm.state.value.revision)
        assertTrue(before.draft.uuid != vm.state.value.draft.uuid)
        vm.regenerateEddystone()
        assertEquals(before.revision + 2, vm.state.value.revision)
        // 打字不重建输入框
        vm.setMinor("9")
        assertEquals(before.revision + 2, vm.state.value.revision)
        repeat(200) { vm.stepMeasuredPower(1) }
        assertEquals(MEASURED_POWER_MAX, vm.state.value.draft.measuredPowerDbm)
        repeat(200) { vm.stepMeasuredPower(-1) }
        assertEquals(MEASURED_POWER_MIN, vm.state.value.draft.measuredPowerDbm)
    }

    @Test
    fun `input is filtered in the view model too`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.setUuid("abc-xyz")
        assertEquals("ABC-", vm.state.value.draft.uuid)
        vm.setCompanyId("0x004c")
        assertEquals("004C", vm.state.value.draft.companyId)
    }

    @Test
    fun `elapsed time counts while advertising and resets after`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        now = 4_500L
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(3, vm.state.value.elapsedSeconds)
        vm.toggle()
        assertEquals(0, vm.state.value.elapsedSeconds)
    }

    @Test
    fun `an unsupported chip blocks further starts`() = runTest(dispatcher) {
        advertiser.startResult = AdvertiserState.Failed(AdvertiseFailure.UNSUPPORTED, 5)
        val vm = viewModel()
        vm.toggle()
        assertTrue(vm.state.value.advertiserUnsupported)
        vm.toggle()
        assertEquals(1, advertiser.started.size)
    }

    @Test
    fun `a paused advertisement can be started again`() = runTest(dispatcher) {
        val vm = viewModel()
        vm.toggle()
        advertiser.mutable.value = AdvertiserState.Paused
        assertFalse(vm.state.value.running)
        vm.toggle()
        assertEquals(2, advertiser.started.size)
        assertNotNull(vm.state.value.advertiser as? AdvertiserState.Advertising)
    }
}
