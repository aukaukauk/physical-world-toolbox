package dev.toolbox.core.gatt

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GattSubscriptionsTest {
    private val target = Attribute(uuid16(0x180f), uuid16(0x2a19))

    @Test
    fun concurrentCollectorRetriesAfterFirstEnableIsRejected() = runTest {
        val calls = mutableListOf<Boolean>()
        val rejected = CompletableDeferred<Unit>()
        val subscriptions = GattSubscriptions({ _, enable ->
            calls.add(enable)
            if (calls.size == 1) {
                rejected.await()
                throw IOException("首次订阅被外设拒绝")
            }
        }, { throw AssertionError(it) })
        var failure: Throwable? = null
        var received: ByteArray? = null
        val first = launch { subscriptions.values(target).catch { failure = it }.collect { } }
        runCurrent()
        val second = launch { received = subscriptions.values(target).first() }
        runCurrent()
        assertEquals(listOf(true), calls)
        rejected.complete(Unit)
        runCurrent()
        assertEquals("首次订阅被外设拒绝", failure?.message)
        assertEquals(listOf(true, true), calls)
        subscriptions.changed(target, byteArrayOf(47))
        second.join()
        first.join()
        assertArrayEquals(byteArrayOf(47), received)
        assertEquals(listOf(true, true, false), calls)
    }

    @Test
    fun earlyNotificationCanFinishFirstCollectorBeforeCccdAcknowledgement() = runTest {
        val acknowledgement = CompletableDeferred<Unit>()
        val calls = mutableListOf<Boolean>()
        var enableFinished = false
        val subscriptions = GattSubscriptions({ _, enable ->
            calls.add(enable)
            if (enable) {
                try {
                    acknowledgement.await()
                } finally {
                    enableFinished = true
                }
            }
        }, { throw AssertionError(it) })
        var received: ByteArray? = null
        val collector = launch { received = subscriptions.values(target).first() }
        runCurrent()
        subscriptions.changed(target, byteArrayOf(19))
        runCurrent()
        assertTrue(!enableFinished)
        acknowledgement.complete(Unit)
        collector.join()
        assertArrayEquals(byteArrayOf(19), received)
        assertEquals(listOf(true, false), calls)
    }

    @Test
    fun missingDescriptorDoesNotDisableOrCloseOtherSubscriptions() = runTest {
        val missing = Attribute(uuid16(0x180d), uuid16(0x2a37))
        val calls = mutableListOf<Pair<Attribute, Boolean>>()
        val subscriptions = GattSubscriptions({ attribute, enable ->
            calls.add(attribute to enable)
            if (attribute == missing) throw IOException("缺少 CCCD")
        }, { throw AssertionError("错误地尝试停用未启用的订阅", it) })
        var received: ByteArray? = null
        val working = launch { received = subscriptions.values(target).first() }
        runCurrent()
        var failure: Throwable? = null
        subscriptions.values(missing).catch { failure = it }.collect { }
        assertEquals("缺少 CCCD", failure?.message)
        subscriptions.changed(target, byteArrayOf(82))
        working.join()
        assertArrayEquals(byteArrayOf(82), received)
        assertEquals(listOf(target to true, missing to true, target to false), calls)
    }

    @Test
    fun onActiveRunsAfterEnableIsAcknowledgedAndNotOnFailure() = runTest {
        val acknowledgement = CompletableDeferred<Unit>()
        val subscriptions = GattSubscriptions({ _, enable -> if (enable) acknowledgement.await() }, { throw AssertionError(it) })
        var active = 0
        val first = launch { subscriptions.values(target) { active++ }.collect { } }
        runCurrent()
        assertEquals(0, active)
        acknowledgement.complete(Unit)
        runCurrent()
        assertEquals(1, active)
        // 已由前一位收集者启用：第二位立即生效
        val second = launch { subscriptions.values(target) { active++ }.collect { } }
        runCurrent()
        assertEquals(2, active)
        first.cancelAndJoin()
        second.cancelAndJoin()

        val failing = GattSubscriptions({ _, _ -> throw IOException("缺少 CCCD") }, { throw AssertionError(it) })
        var failedActive = false
        val failure = runCatching { failing.values(target) { failedActive = true }.collect { } }.exceptionOrNull()
        assertEquals("缺少 CCCD", failure?.message)
        assertTrue(!failedActive)
    }

    @Test
    fun collectorsShareEnableAndDisconnectStopsWithoutWritingToClosedLink() = runTest {
        val calls = mutableListOf<Boolean>()
        val subscriptions = GattSubscriptions({ _, enable -> calls.add(enable) }, { throw AssertionError(it) })
        val first = launch { subscriptions.values(target).collect { } }
        var secondError: Throwable? = null
        val second = launch { subscriptions.values(target).catch { secondError = it }.collect { } }
        runCurrent()
        first.cancelAndJoin()
        assertEquals(listOf(true), calls)
        subscriptions.close("外设已断开")
        second.join()
        assertEquals("外设已断开", secondError?.message)
        assertTrue(runCatching { subscriptions.values(target).first() }.exceptionOrNull() is IOException)
        assertEquals(listOf(true), calls)
    }
}
