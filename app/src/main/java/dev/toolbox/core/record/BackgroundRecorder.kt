package dev.toolbox.core.record

import android.os.SystemClock
import dev.toolbox.core.catalog.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * 后台录制里的一个数据源。
 *
 * @property key 数据源对象自己的键（`DataSource.key`）：退到后台时按它留着硬件。
 * @property rows 它的读数，订阅时打开硬件。
 * @property onChange 「变了才报」：一直没有新读数就是没变，每一行照写现在这个值；开始之前就有的那一条也算数。
 * @property window 隔一段记一次时，这段里的读数怎么合成一行。
 * @property lost 读不到了（麦克风被占用）。全部数据源都读不到时停止并保存。
 */
class RecordedSource(
    val key: SourceKey,
    val columns: List<RecordColumn>,
    val rows: Flow<SourceRow>,
    val onChange: Boolean = false,
    val window: RowWindow = LatestWindow(keeps = onChange),
    val lost: Flow<Unit> = emptyFlow(),
)

/**
 * 录什么、怎么录。
 *
 * @property name 数据源的名字连起来（「气压计、光线」），用作标题和通知。
 * @property columns 整张表的列，顺序是各 [sources] 的列接起来；几个数据源时列标识不能重。
 * @property intervalMillis 多久记一次；0 是每条读数都记。
 * @property durationMillis 录多久自动停；null 不限。
 * @property usesMicrophone 用到麦克风：前台服务要声明这一种，不然退到后台就没有声音。
 */
class BackgroundPlan(
    val name: String,
    val sources: List<RecordedSource>,
    val columns: List<RecordColumn>,
    val intervalMillis: Long,
    val durationMillis: Long?,
    val usesMicrophone: Boolean,
)

/**
 * 正在进行的后台录制。
 *
 * @property recordId 建好文件之后才有。
 */
data class BackgroundState(
    val name: String,
    val startedAtEpochMillis: Long,
    val usesMicrophone: Boolean,
    val recordId: String? = null,
)

/**
 * 「记录」页新建的录制，不属于哪个工具页，几个数据源可以录在一起。整个进程一个（在 `AppContainer` 里），一次只录一条。
 *
 * 它只管收读数、写文件；让系统在后台留着这个进程的是 [RecordingService]，开始时登记到 [LiveRecordings]。
 */
class BackgroundRecorder(
    store: () -> RecordStore,
    private val scope: CoroutineScope,
    private val live: LiveRecordings,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private val recorder = Recorder(store, scope, scope, clock, wallClock)
    private val mutable = MutableStateFlow<BackgroundState?>(null)
    val state: StateFlow<BackgroundState?> = mutable.asStateFlow()

    /** 要停了，和为什么停。 */
    private val stopping = MutableStateFlow<StopCause?>(null)

    /** 开始录。已经在录时什么也不做，返回 false。 */
    fun start(plan: BackgroundPlan): Boolean {
        val state = BackgroundState(plan.name, wallClock(), plan.usesMicrophone)
        if (plan.sources.isEmpty() || !mutable.compareAndSet(null, state)) return false
        stopping.value = null
        val recording = LiveRecording(plan.name, state.startedAtEpochMillis, plan.usesMicrophone, onStop = { stop() })
        live.add(recording, plan.sources.mapTo(HashSet()) { it.key })
        scope.launch {
            try {
                recorder.start(
                    tool = null,
                    toolName = plan.name,
                    columns = plan.columns,
                    sourceKey = SourceKeys.encode(plan.sources.map { it.key }),
                )
                val begun = recorder.state.first { it is RecorderState.Recording || !it.isActive }
                if (begun is RecorderState.Recording) {
                    mutable.value = state.copy(recordId = begun.recordId)
                    live.started(recording, begun.recordId)
                    run(plan)
                }
            } finally {
                live.remove(recording)
                mutable.value = null
            }
        }
        return true
    }

    /** 停止并保存。 */
    fun stop(cause: StopCause = StopCause.USER) {
        stopping.compareAndSet(null, cause)
    }

    private suspend fun run(plan: BackgroundPlan) {
        val began = clock()
        val mixer = RowMixer(plan.sources.map { it.columns.size }, plan.sources.map { it.window }) { t, values -> recorder.append(values, t) }
        val every = plan.intervalMillis
        val lost = HashSet<Int>()
        val readings = plan.sources.mapIndexed { i, source -> source.rows.map { Event.Row(i, it) } }
        val losses = plan.sources.mapIndexed { i, source -> source.lost.map { Event.Lost(i) } }
        val ticks = if (every > 0) ticks(began, every) else emptyFlow()
        val stops = listOf(
            stopping.filterNotNull().map { Event.Stop(it) },
            // 到了上限、写不下去：录制器自己已经停了
            recorder.state.filter { !it.isActive || it is RecorderState.Saving }.map { Event.Stop(StopCause.LIMIT) },
            flow {
                plan.durationMillis?.let {
                    delay(it)
                    emit(Event.Stop(StopCause.USER))
                }
            },
        )
        var cause = StopCause.USER
        // 全部并进一条协程：行是按顺序拼的
        (readings + losses + ticks + stops).merge().takeWhile { event ->
            if (event is Event.Stop) cause = event.cause
            event !is Event.Stop
        }.collect { event ->
            when (event) {
                // 开始之前就有的那一条：光线这样不变就不再报的，算在开始那一刻；一直在报的不要
                is Event.Row -> {
                    val row = event.row
                    val old = row.timestampNanos < began
                    when {
                        old && !plan.sources[event.source].onChange -> Unit
                        every > 0 -> mixer.collect(event.source, row.values)
                        else -> mixer.add(event.source, maxOf(row.timestampNanos, began), row.values)
                    }
                }
                is Event.Tick -> mixer.tick(event.timestampNanos)
                is Event.Lost -> {
                    lost += event.source
                    if (lost.size == plan.sources.size) stop(StopCause.SOURCE_LOST)
                }
                is Event.Stop -> Unit
            }
        }
        mixer.flush()
        recorder.stop(cause)
        recorder.state.first { !it.isActive }
    }

    /** 每 [everyMillis] 一次，按开始的时刻对齐，不越走越慢。第一次等读数来齐就记，不用等满一段。 */
    private fun ticks(began: Long, everyMillis: Long): Flow<Event> = flow {
        delay(FIRST_TICK_MILLIS)
        emit(Event.Tick(clock()))
        var n = 1L
        while (true) {
            val due = began + n * everyMillis * NANOS_PER_MILLI
            val wait = (due - clock()) / NANOS_PER_MILLI
            if (wait > 0) delay(wait)
            val now = clock()
            if (now >= due) {
                emit(Event.Tick(now))
                // 睡过了头：错过的几次不补
                n = (now - began) / (everyMillis * NANOS_PER_MILLI) + 1
            }
        }
    }

    private sealed interface Event {
        class Row(val source: Int, val row: SourceRow) : Event
        class Tick(val timestampNanos: Long) : Event
        class Lost(val source: Int) : Event
        class Stop(val cause: StopCause) : Event
    }

    private companion object {
        const val FIRST_TICK_MILLIS = 500L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

/** 一条记录来自好几个数据源时，`RecordMeta.sourceKey` 里各个键用逗号隔开（[SourceKey.encode] 里没有逗号）。 */
object SourceKeys {
    fun encode(keys: List<SourceKey>): String = keys.joinToString(",") { it.encode() }

    /** 解析不了的略过。 */
    fun decode(text: String?): List<SourceKey> = text.orEmpty().split(',').mapNotNull {
        try {
            SourceKey.decode(it)
        } catch (_: IllegalArgumentException) {
            null // 编码对得上、内容不合法（负的类型编号等）
        }
    }
}
