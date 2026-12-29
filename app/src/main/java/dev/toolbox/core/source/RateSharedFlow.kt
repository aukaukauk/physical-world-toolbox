package dev.toolbox.core.source

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 每个订阅者各要一个采样间隔、硬件只开一份的热流：按所有订阅者里最快（间隔最短）的那个打开硬件。
 *
 * - 订阅者用 [at] 订阅，说明自己要多快的读数。收到的读数可能比要的快（别人要得更快），不会更慢。
 * - 最快的要求变了（工具页关了、只剩列表页；或者列表页上又打开了详情页），按新间隔重新打开硬件：
 *   先开新的，等它来了第一条再关旧的，读数不断，也不重复。共享的流不中断，订阅者照常收，replay 的最近一条也还在。
 * - 没打开的不会自己再试：要求变了，或者调了 [retry] 才重开，订阅者不用重新订阅。
 * - 其余约定和 [shareWhileForeground] 一样：没有订阅者立即关闭，不在前台关闭，新订阅者先拿到最近一条。
 *
 * 纯 Kotlin，不碰 Android：[open] 在测试里换成假的。
 *
 * @param isNewer 第一条读数是不是比第二条新。换间隔时新旧两份会收到同样的读数，靠它跳过已经发过的；平时不用。
 * @param open 按给定间隔（微秒）打开硬件的冷流：订阅时注册、取消时注销。换间隔时有一小会儿两份同时开着。
 *   打不开就让流直接结束，旧的那份也会跟着关掉。
 * @param onStop 所有订阅者都走了、或者 app 退到后台、硬件关掉之后调用（换间隔时不调用）。
 */
class RateSharedFlow<T : Any>(
    foreground: StateFlow<Boolean>,
    scope: CoroutineScope,
    private val isNewer: (reading: T, than: T) -> Boolean,
    onStop: () -> Unit = {},
    private val open: (periodMicros: Int) -> Flow<T>,
) {
    /**
     * @property periods 当前每个订阅者要的间隔（可以重复）。
     * @property retries 调过几次 [retry]。
     */
    private data class Requests(val periods: List<Int> = emptyList(), val retries: Int = 0)

    private val requests = MutableStateFlow(Requests())

    private val shared: SharedFlow<T> = hardwareReadings()
        .onCompletion { onStop() }
        .shareWhileForeground(foreground, scope)

    /** 按 [periodMicros]（微秒）订阅：收集期间算一个要求，取消后撤掉。 */
    fun at(periodMicros: Int): Flow<T> {
        require(periodMicros >= 0) { "采样间隔不能为负" }
        return flow {
            // 先登记再订阅：共享流启动时就按包括自己在内的最快要求打开硬件，不会先按慢的开一下
            requests.update { it.copy(periods = it.periods + periodMicros) }
            try {
                emitAll(shared)
            } finally {
                requests.update { it.copy(periods = it.periods - periodMicros) }
            }
        }
    }

    /** 上次没打开（[open] 的流自己结束了）、现在还有人要：再开一次。开着的不动。 */
    fun retry() = requests.update { it.copy(retries = it.retries + 1) }

    /**
     * 硬件的读数，一份接一份地发：前一份到头了才轮到下一份。
     *
     * 往外发的只有这一个循环，所以两份同时开着也不会乱序，和协程跑在哪几条线程上没有关系。开、关、换都由
     * [followRequests] 管，读数不经过它：从硬件的缓冲直接到这里，中间没有别的通道，不多切一次线程。
     */
    private fun hardwareReadings(): Flow<T> = flow {
        coroutineScope {
            val turns = Channel<Turn<T>>(Channel.UNLIMITED)
            followRequests(turns)
            var last: T? = null
            for (turn in turns) {
                // 停过再开的不和停之前比：有的传感器一注册就补发时间没变的旧读数，那条也要发出去
                if (!turn.takesOver) last = null
                // 前一份发到了哪一条：新的里面跳过它和更早的。来了更新的就不再比，
                // 精度变化补发的那条时间和上一条一样，不是重复
                var sent = last
                var reading = turn.first
                val readings = turn.readings.iterator()
                while (true) {
                    if (reading != null && (sent == null || isNewer(reading, sent))) {
                        sent = null
                        last = reading
                        emit(reading)
                    }
                    val more = try {
                        readings.hasNext()
                    } catch (_: CancellationException) {
                        // 这一份被关掉了，关之前收到的都已经发完，轮到下一份；整个流被取消的话在这里照常退出
                        ensureActive()
                        false
                    }
                    if (!more) break
                    reading = readings.next()
                }
            }
        }
    }

    /** 跟着最快的要求（没人要时是 null）打开、关闭、更换硬件；该轮到哪一份发了就排进 [turns]。 */
    private fun CoroutineScope.followRequests(turns: SendChannel<Turn<T>>) = launch {
        var current: Opened<T>? = null
        requests.map { it.periods.minOrNull() to it.retries }.distinctUntilChanged().collectLatest { (period, _) ->
            // 自己结束了的（注册失败）不算开着，要求变了、要重试时重新开
            val old = current?.takeIf { it.job.isActive }
            when {
                period == null -> old?.close()
                old == null -> {
                    current = start(period).also { turns.trySend(Turn(it.readings)) }
                }
                // 换到一半又换了回来：原来那份一直开着，不重开
                period == old.periodMicros -> Unit
                else -> {
                    val new = start(period)
                    val first = try {
                        withTimeoutOrNull(HANDOVER_TIMEOUT_MILLIS) { new.readings.receiveCatching() }
                    } catch (e: CancellationException) {
                        // 等的时候要求又变了：这一份不要了，旧的接着发。它要是没打开，旧的也关掉，和下面一样
                        new.close()
                        if (new.failed) old.close()
                        throw e
                    }
                    // 来了第一条，或者等够了，就换过去。剩下的情况是没打开：旧的也照样关掉，不留一份没人知道的
                    if (first == null || first.isSuccess) {
                        current = new
                        turns.trySend(Turn(new.readings, first?.getOrNull(), takesOver = true))
                    }
                    old.close()
                }
            }
        }
    }

    private fun CoroutineScope.start(periodMicros: Int): Opened<T> {
        val job = Job(coroutineContext.job)
        val readings = open(periodMicros).produceIn(this + job)
        job.complete() // 硬件自己结束时它也跟着结束；在那之前取消它就是关掉这一份
        return Opened(periodMicros, readings, job)
    }

    /** 打开着的一份硬件。 */
    private class Opened<T>(val periodMicros: Int, val readings: ReceiveChannel<T>, val job: Job) {
        /** 是自己结束的：没打开（注册失败、没有权限）。被 [close] 关掉的不算。 */
        val failed: Boolean get() = readings.tryReceive().let { it.isClosed && it.exceptionOrNull() == null }

        /**
         * 关掉，等它注销完。取消的是 [job] 而不是通道，已经收到的读数还留在 [readings] 里，发完才到头。
         * 等的时候要求又变了也要等完，这样最多同时开着两份。
         */
        suspend fun close() = withContext(NonCancellable) { job.cancelAndJoin() }
    }

    /**
     * 轮到一份硬件往外发。
     *
     * @property first 等它的第一条读数时已经取出来的那条。
     * @property takesOver 接着前一份发；false 是从头开始。
     */
    private class Turn<T>(val readings: ReceiveChannel<T>, val first: T? = null, val takesOver: Boolean = false)
}

/**
 * 换间隔时最多等新的那份多久（毫秒）来第一条。连续上报的传感器注册后很快就有读数，慢的也就一秒一条；
 * 过了还没来，多半是「变了才报」而读数没变，再等也一样。等的时候旧的照常在发，只是开着两份多耗一点电。
 */
internal const val HANDOVER_TIMEOUT_MILLIS = 1_000L
