package dev.toolbox.feature.blescan.link

import dev.toolbox.core.gatt.GattBond
import dev.toolbox.core.gatt.GattCharacteristicInfo
import dev.toolbox.core.gatt.GattConnectionState
import dev.toolbox.core.gatt.GattLink
import dev.toolbox.core.gatt.GattPhy
import dev.toolbox.core.gatt.GattServiceInfo
import dev.toolbox.core.gatt.GattStatusException
import dev.toolbox.core.gatt.uuid16
import dev.toolbox.core.source.bluetooth.BleBytes
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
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
class LinkViewModelTest {
    private val heart = uuid16(0x180D)
    private val beat = uuid16(0x2A37)
    private val place = uuid16(0x2A38)
    private val switch = uuid16(0xFFF1)
    private val services = listOf(
        GattServiceInfo(heart, true, listOf(GattCharacteristicInfo(beat, 0x10, emptyList()), GattCharacteristicInfo(place, 0x02, emptyList()))),
        GattServiceInfo(uuid16(0xFFF0), true, listOf(GattCharacteristicInfo(switch, 0x0A, emptyList()))),
    )

    /** 假的连接：读到的是 [values] 里的值，写就改它，通知由测试发。 */
    private inner class FakeLink : GattLink {
        override val state = MutableStateFlow<GattConnectionState>(GattConnectionState.Disconnected(null, null))
        override val mtu = 23
        override val phy = MutableStateFlow<GattPhy?>(null)
        override val phyOptions = listOf(GattPhy.LE_1M, GattPhy.LE_2M)
        var connectFailure: Exception? = null
        var dropAtOnce = false
        val values = mutableMapOf(place to byteArrayOf(1), switch to byteArrayOf(0))
        val failures = mutableMapOf<UUID, Exception>()
        val written = mutableListOf<String>()
        val notified = MutableSharedFlow<ByteArray>(extraBufferCapacity = 16)
        var subscribers = 0
        var closed = false
        var paired = false

        override suspend fun connect(): List<GattServiceInfo> {
            connectFailure?.let { throw it }
            state.value = if (dropAtOnce) GattConnectionState.Disconnected(8, "") else GattConnectionState.Connected
            return services
        }

        override suspend fun read(service: UUID, characteristic: UUID, timeoutMs: Long, instance: Int?): ByteArray {
            failures[characteristic]?.let { throw it }
            return values.getValue(characteristic)
        }

        override suspend fun write(service: UUID, characteristic: UUID, value: ByteArray, withResponse: Boolean, timeoutMs: Long, instance: Int?) {
            written += BleBytes(value).hex()
            values[characteristic] = value
        }

        override fun notifications(service: UUID, characteristic: UUID, instance: Int?, onActive: () -> Unit): Flow<ByteArray> = notified
            .onStart {
                subscribers++
                onActive()
            }
            .onCompletion { subscribers-- }

        override suspend fun readDescriptor(service: UUID, characteristic: UUID, descriptor: UUID, timeoutMs: Long, instance: Int?) = ByteArray(0)
        override suspend fun readRssi(): Int = -60
        override suspend fun requestMtu(mtu: Int): Int = 247
        override fun refreshPhy() {
            phy.value = GattPhy.LE_1M
        }

        override fun requestPhy(target: GattPhy) {
            phy.value = target
        }

        override fun bond(): GattBond = if (paired) GattBond.PAIRED else GattBond.NONE
        override fun pair(): Boolean {
            paired = true
            return true
        }

        override fun close() {
            closed = true
        }
    }

    private val dispatcher = UnconfinedTestDispatcher()
    private val links = mutableListOf<FakeLink>()
    private var bluetooth = true
    private var prepare: (FakeLink) -> Unit = {}
    private val link get() = links.last()

    private fun model() = LinkViewModel("心率带", { FakeLink().also { prepare(it); links += it } }, { bluetooth }, dispatcher) { 0 }

    private fun ready(): LinkViewModel = model().apply {
        setPermission(true)
        setSettled(true)
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `connects once when everything is ready, then reads what can be read`() = runTest(dispatcher) {
        val vm = model()
        vm.setPermission(true)
        assertTrue(links.isEmpty())
        vm.setSettled(true)
        assertEquals(1, links.size)
        val st = vm.state.value
        assertEquals(LinkPhase.CONNECTED, st.phase)
        assertEquals(CharKey(0, 0), st.selected)
        assertEquals(247, st.mtu)
        assertEquals(-60, st.rssiDbm)
        assertEquals(GattPhy.LE_1M, st.phy)
        assertEquals("胸口", st.charState(CharKey(0, 1)).view?.main)
        assertEquals("00", st.charState(CharKey(1, 0)).view?.main)
        // 不自动订阅，也不自动写
        assertEquals(0, link.subscribers)
        assertTrue(link.written.isEmpty())
        vm.disconnect()
    }

    @Test
    fun `leaving the foreground disconnects and does not reconnect by itself`() = runTest(dispatcher) {
        val vm = ready()
        vm.onBackground()
        assertTrue(link.closed)
        assertEquals(DropKind.BACKGROUND, vm.state.value.drop?.kind)
        vm.onForeground()
        vm.pollBluetooth()
        assertEquals(1, links.size)
        // 读到的值还在，重新连上后选中的也不变
        assertEquals("胸口", vm.state.value.charState(CharKey(0, 1)).view?.main)
        vm.select(CharKey(0, 1))
        vm.reconnect()
        assertEquals(2, links.size)
        assertEquals(CharKey(0, 1), vm.state.value.selected)
        vm.disconnect()
    }

    @Test
    fun `subscribing collects values into the curve and stopping releases it`() = runTest(dispatcher) {
        val vm = ready()
        val key = CharKey(0, 0)
        vm.toggleSubscribe(key)
        assertEquals(SubState.ON, vm.state.value.charState(key).sub)
        link.notified.tryEmit(byteArrayOf(0, 70))
        link.notified.tryEmit(byteArrayOf(0, 71))
        assertEquals(listOf(70f, 71f), vm.state.value.charState(key).trace)
        vm.toggleSubscribe(key)
        assertEquals(0, link.subscribers)
        assertEquals(SubState.OFF, vm.state.value.charState(key).sub)
        vm.disconnect()
    }

    @Test
    fun `write sends exactly the bytes and shows what the device kept`() = runTest(dispatcher) {
        val vm = ready()
        vm.write(CharKey(1, 0), BleBytes(byteArrayOf(1, 2)))
        assertEquals(listOf("01 02"), link.written)
        assertEquals("01 02", vm.state.value.charState(CharKey(1, 0)).view?.main)
        assertTrue(vm.log.value.any { it.kind == LogKind.WRITTEN && it.detail == "01 02" })
        vm.disconnect()
    }

    @Test
    fun `a protected value reports pairing and the rest still gets read`() = runTest(dispatcher) {
        prepare = { it.failures[place] = GattStatusException(5) }
        val vm = ready()
        assertEquals(OpFailure.NEEDS_PAIRING, vm.state.value.charState(CharKey(0, 1)).error?.kind)
        assertEquals("00", vm.state.value.charState(CharKey(1, 0)).view?.main)
        link.failures.clear()
        vm.pair()
        assertEquals(GattBond.PAIRED, vm.state.value.bond)
        vm.read(CharKey(0, 1))
        assertNull(vm.state.value.charState(CharKey(0, 1)).error)
        vm.disconnect()
    }

    @Test
    fun `remote drop, bluetooth off and a failed connection say why`() = runTest(dispatcher) {
        val vm = ready()
        vm.toggleSubscribe(CharKey(0, 0))
        link.state.value = GattConnectionState.Disconnected(8, "")
        assertEquals(LinkPhase.DISCONNECTED, vm.state.value.phase)
        assertEquals(DropKind.OUT_OF_RANGE, vm.state.value.drop?.kind)
        assertEquals(SubState.OFF, vm.state.value.charState(CharKey(0, 0)).sub)
        assertTrue(link.closed)

        vm.reconnect()
        bluetooth = false
        vm.pollBluetooth()
        assertEquals(DropKind.BLUETOOTH_OFF, vm.state.value.drop?.kind)
        assertFalse(vm.state.value.bluetoothOn)

        bluetooth = true
        vm.pollBluetooth()
        prepare = {
            it.connectFailure = IOException("no")
            it.state.value = GattConnectionState.Disconnected(133, "")
        }
        vm.reconnect()
        assertEquals(LinkPhase.FAILED, vm.state.value.phase)
        assertEquals(LinkDrop(DropKind.OTHER, 133), vm.state.value.drop)
    }

    @Test
    fun `no bluetooth hardware never connects`() = runTest(dispatcher) {
        val vm = LinkViewModel(null, null, { true }, dispatcher) { 0 }
        vm.setPermission(true)
        vm.setSettled(true)
        assertFalse(vm.state.value.present)
        assertEquals(LinkPhase.IDLE, vm.state.value.phase)
    }

    @Test
    fun `a link lost right after connecting does not stay connected`() = runTest(dispatcher) {
        prepare = { it.dropAtOnce = true }
        val vm = ready()
        assertEquals(LinkPhase.DISCONNECTED, vm.state.value.phase)
        assertEquals(DropKind.OUT_OF_RANGE, vm.state.value.drop?.kind)
        assertTrue(link.closed)
    }
}
