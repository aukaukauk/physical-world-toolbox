package dev.toolbox.feature.usb

import android.app.PendingIntent
import androidx.lifecycle.viewModelScope
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Test

/** 后台任务按指定顺序放行，设备和时钟都是假的。 */
@OptIn(ExperimentalCoroutinesApi::class)
class UsbLifecycleTest {
    private val main = UnconfinedTestDispatcher()

    private class Port : SerialPort {
        lateinit var receive: (ByteArray) -> Unit
        lateinit var error: () -> Unit
        var closed = false
        lateinit var coding: LineCoding
        var returnSize: Int? = null
        val sent = mutableListOf<String>()
        override fun start(onData: (ByteArray, Int) -> Unit, onError: () -> Unit) {
            receive = { onData(it, it.size) }
            error = onError
        }
        override fun write(bytes: ByteArray): Int {
            sent += bytes.decodeToString().trim()
            return returnSize ?: bytes.size
        }
        override fun setLineCoding(coding: LineCoding): Boolean {
            this.coding = coding
            return true
        }
        override fun close() { closed = true }
    }

    private class Device(val name: String) : UsbAttachment {
        val port = Port()
        var beforeDelivery: () -> Unit = {}
        override val snapshot = UsbDeviceSnapshot(
            name, 3, 4, 0, 0, 0, hasPermission = true,
            interfaces = listOf(
                UsbInterfaceInfo(0, 0, 2, 2, 0),
                UsbInterfaceInfo(1, 0, 10, 0, 0, endpoints = listOf(
                    EndpointDescriptor(0x02, 2, 64, 0), EndpointDescriptor(0x82, 2, 64, 0),
                )),
            ),
        )
        override fun permission(intent: PendingIntent) = error("不用申请授权")
        override fun details() = UsbDetails(serial = name)
        override fun open(coding: LineCoding): CdcAcmPort.OpenResult {
            port.coding = coding
            beforeDelivery()
            return CdcAcmPort.OpenResult.Opened(port)
        }
    }

    private inner class Case {
        val a = Device("a")
        val b = Device("b")
        var devices = listOf(a, b)
        private val tasks = ArrayDeque<Runnable>()
        private val io = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        }
        val vm = UsbViewModel({ devices }, null, true, io = io, elapsed = { main.scheduler.currentTime })
        fun first() = tasks.removeFirst().run()
        fun last() = tasks.removeLast().run()
        fun drain(reverse: Boolean = false) {
            var n = 0
            while (tasks.isNotEmpty()) {
                check(n++ < 200)
                if (reverse) last() else first()
            }
        }
        fun connected() {
            drain()
            vm.openSerial()
            drain()
            check(vm.state.value.serial == SerialStatus.Open)
        }
        fun finish() {
            vm.onBackground()
            drain()
            vm.viewModelScope.cancel()
        }
    }

    private fun expect(expected: String, actual: String) = assertEquals(expected, actual)

    @Test fun ordering() {
        Dispatchers.setMain(main)
        try {
            Case().apply {
                first()
                vm.select("b")
                drain()
                expect("usbDetails selected=b result=b", "usbDetails selected=${vm.state.value.selected} result=${vm.state.value.details?.serial}")
                finish()
            }
            Case().apply {
                drain()
                a.beforeDelivery = {
                    devices = listOf(b)
                    vm.refresh()
                    last()
                }
                vm.openSerial()
                drain()
                expect("usbDetach selected=b status=Lost closed=true", "usbDetach selected=${vm.state.value.selected} status=${vm.state.value.serial} closed=${a.port.closed}")
                finish()
            }
            Case().apply {
                drain()
                vm.openSerial()
                vm.setCoding(LineCoding(9600))
                drain()
                expect("usbCoding ui=9600 port=9600", "usbCoding ui=${vm.state.value.settings.coding.baudRate} port=${a.port.coding.baudRate}")
                finish()
            }
            Case().apply {
                connected()
                vm.send("A")
                vm.send("B")
                vm.send("C")
                drain(reverse = true)
                expect("usbOrder transmitted=[A, B, C]", "usbOrder transmitted=${a.port.sent}")
                finish()
            }
            Case().apply {
                connected()
                vm.send("old")
                vm.select("b")
                vm.openSerial()
                drain(reverse = true)
                a.port.receive("old".toByteArray())
                b.port.receive("B".toByteArray())
                main.scheduler.advanceTimeBy(80)
                val t = vm.terminal.value
                expect("usbLate rx=1 tx=0 text=B", "usbLate rx=${t.rxBytes} tx=${t.txBytes} text=${t.lines.last().text}")
                finish()
            }
            Case().apply {
                connected()
                a.port.returnSize = 2
                vm.send("abc")
                drain()
                val t = vm.terminal.value
                expect("usbPartial tx=2 error=WRITE_FAILED", "usbPartial tx=${t.txBytes} error=${t.lines.last().event}")
                finish()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
