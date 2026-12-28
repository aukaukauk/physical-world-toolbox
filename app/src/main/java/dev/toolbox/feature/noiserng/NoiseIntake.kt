package dev.toolbox.feature.noiserng

import dev.toolbox.core.source.SensorThread
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** 一条输入和它到达的时刻，一起交给 [NoiseEngine.accept]。 */
class TimedInput(val input: NoiseInput, val atNanos: Long)

/**
 * 各路传感器的读数，攒成一小批一小批的，给引擎用。
 *
 * - 只订阅引擎还要的源（[demand]）：块都满了就退订，没有别人在用的传感器随之关掉；抽走一次再订阅。
 * - 运动传感器一秒来一千多条，一条一条换到引擎的线程上，光叫醒线程就比算的还费。这里在读数到达的那条线程上当场记下时刻，
 *   攒 [BATCH_MILLIS] 再一起交。每条的先后和到达时刻都照原样，引擎算出来的和一条一条交一样。
 * - 为抽取采集时，到了最早能出结果的时候送一个 [NoiseInput.Tick]，之后每 [TICK_MILLIS] 一个：传感器都停了也能按时出结果。
 *   平时不送，没有数据时没有一条线程醒着。
 *
 * 每次收集都从头来，引擎要先 [NoiseEngine.restart]。
 *
 * @param on 读数在哪儿收。
 */
internal fun noiseIntake(
    sources: Map<NoiseSource, Flow<NoiseInput>>,
    demand: StateFlow<NoiseDemand>,
    clock: () -> Long,
    on: CoroutineDispatcher = SensorThread.dispatcher,
): Flow<List<TimedInput>> = channelFlow {
    var batch = ArrayList<TimedInput>()
    // 一批里来了第一条
    val begun = Channel<Unit>(Channel.CONFLATED)

    suspend fun deliver() {
        if (batch.isEmpty()) return
        val full = batch
        batch = ArrayList(full.size)
        send(full)
    }

    for ((source, readings) in sources) launch {
        demand.map { source in it.sources }.distinctUntilChanged().collectLatest { wanted ->
            if (wanted) readings.collect {
                batch.add(TimedInput(it, clock()))
                if (batch.size == 1) begun.trySend(Unit)
            }
        }
    }
    launch {
        demand.map { it.gathering }.distinctUntilChanged().collectLatest { gathering ->
            if (!gathering) return@collectLatest
            delay(EARLIEST_MILLIS)
            while (true) {
                batch.add(TimedInput(NoiseInput.Tick, clock()))
                deliver()
                delay(TICK_MILLIS)
            }
        }
    }
    while (true) {
        begun.receive()
        delay(BATCH_MILLIS)
        deliver()
    }
}
    // 本来就只有一条线程；单元测试里用的是线程池，限成一次一个，这一批才不用加锁
    .flowOn(on.limitedParallelism(1))

/** 一批攒多久。噪声格一秒最多换三十次，再短也看不出来。 */
private const val BATCH_MILLIS = 30L

/** 按下以后最早能出结果的时候。延时按整毫秒算，多等 1 ms，免得正好早了一点、又要等下一个。 */
private const val EARLIEST_MILLIS = NoiseParams.MIN_GATHER_NANOS / 1_000_000 + 1
private const val TICK_MILLIS = 50L
