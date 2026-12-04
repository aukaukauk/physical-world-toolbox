package dev.toolbox.core.gatt

import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GattQueueTest {
    private val attribute = Attribute(uuid16(0x180f), uuid16(0x2a19))
    private val read = GattOperation(GattAction.READ, attribute)
    private val write = GattOperation(GattAction.WRITE, attribute)

    @Test fun permissionsPropertiesAndCccdAreIndependentOfAndroid() {
        assertTrue(gattPermissions(30).isEmpty())
        assertEquals(listOf("android.permission.BLUETOOTH_CONNECT"), gattPermissions(31))
        assertEquals(gattPermissions(31), gattPermissions(37))
        for ((mask, bit) in listOf(2 to 0, 8 to 1, 4 to 2, 16 to 3, 32 to 4)) {
            val info = GattCharacteristicInfo(attribute.characteristic, mask, emptyList())
            assertEquals(List(5) { it == bit }, listOf(info.canRead, info.canWrite, info.canWriteNoResponse, info.canNotify, info.canIndicate))
        }
        // Bluetooth Core Vol 3 Part G §3.3.3.3，开启通知为 0001，指示为 0002，小端序。
        assertArrayEquals(byteArrayOf(1, 0), cccdValue(0x30, true))
        assertArrayEquals(byteArrayOf(2, 0), cccdValue(0x20, true))
        assertArrayEquals(byteArrayOf(0, 0), cccdValue(0x20, false))
        assertThrows(IllegalArgumentException::class.java) { cccdValue(2, true) }
        assertTrue(statusReason(133).contains("协议栈"))
    }

    @Test fun callbackMustMatchOperationAndAttributeAndOnlyOneStarts() = runTest {
        val queue = GattQueue { error("意外放弃连接") }
        val starts = mutableListOf<GattOperation>()
        fun start(op: GattOperation) = starts.add(op)
        val first = async(start = CoroutineStart.UNDISPATCHED) { queue.execute(read) { start(read) } }
        val second = async(start = CoroutineStart.UNDISPATCHED) { queue.execute(write) { start(write) } }
        assertEquals(listOf(read), starts)
        queue.complete(read.copy(attribute = Attribute(attribute.service, uuid16(0x2a00))), GattReply(0))
        queue.complete(write, GattReply(0))
        assertFalse(first.isCompleted)
        queue.complete(read, GattReply(0, byteArrayOf(84)))
        assertArrayEquals(byteArrayOf(84), first.await().value)
        testScheduler.runCurrent()
        assertEquals(listOf(read, write), starts)
        queue.complete(write, GattReply(0))
        assertEquals(0, second.await().status)
    }

    @Test fun timeoutInvalidatesConnectionBeforeNextOperationStarts() = runTest {
        var released = false
        val queue = GattQueue { released = true }
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { queue.execute(read, timeoutMs = 40) { true } }.exceptionOrNull()
        }
        val next = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { queue.execute(read) { error("失效的连接不可继续使用") } }.exceptionOrNull()
        }
        assertTrue(first.await() is TimeoutCancellationException)
        assertTrue(released)
        queue.complete(read, GattReply(0))
        assertTrue(next.await() is IOException)
    }

    @Test fun cancellingWhileQueuedDoesNotCancelFirstRequest() = runTest {
        var releases = 0
        val queue = GattQueue { releases++ }
        val first = async(start = CoroutineStart.UNDISPATCHED) { queue.execute(read) { true } }
        val waiting = launch(start = CoroutineStart.UNDISPATCHED) { queue.execute(write) { error("已取消") } }
        waiting.cancelAndJoin()
        queue.complete(read, GattReply(0))
        first.await()
        assertEquals(0, releases)
        val active = launch(start = CoroutineStart.UNDISPATCHED) { queue.execute(write) { true } }
        active.cancelAndJoin()
        assertEquals(1, releases)
    }

    @Test fun initiationErrorsAndRejectedRepliesReleaseTheQueue() = runTest {
        val queue = GattQueue { error("请求失败无需拆除连接") }
        assertTrue(runCatching { queue.execute(read) { false } }.exceptionOrNull() is IOException)
        val denied = runCatching { queue.execute(read) { queue.complete(read, GattReply(2)); true } }.exceptionOrNull()
        assertTrue(denied?.message.orEmpty().contains("禁止读取"))
        assertNull(runCatching { queue.execute(read) { queue.complete(read, GattReply(0)); true } }.exceptionOrNull())
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { queue.execute(read) { true } }.exceptionOrNull()
        }
        queue.close("主动关闭")
        assertEquals("主动关闭", waiting.await()?.message)
    }

    @Test fun rejectedReplyCarriesItsStatusCode() = runTest {
        val queue = GattQueue { error("被拒绝的请求无需拆除连接") }
        val failure = runCatching { queue.execute(read) { queue.complete(read, GattReply(5)); true } }.exceptionOrNull()
        assertTrue(failure is GattStatusException)
        assertEquals(5, (failure as GattStatusException).status)
        assertEquals(statusReason(5), failure.message)
        val rssi = GattOperation(GattAction.RSSI)
        val reply = queue.execute(rssi) { queue.complete(rssi, GattReply(0, rssi = -61)); true }
        assertEquals(-61, reply.rssi)
    }
}
