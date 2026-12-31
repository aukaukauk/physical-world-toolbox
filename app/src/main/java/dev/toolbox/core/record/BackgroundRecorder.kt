package dev.toolbox.core.record

import android.os.SystemClock
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import java.util.concurrent.atomic.AtomicLongArray
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 后台录制里的一个数据源。
 *
 * @property key 数据源对象自己的键（`DataSource.key`）：退到后台时按它留着硬件。
 * @property rows 它的读数，订阅时打开硬件。从头到尾只订阅一次，断了也不退订。
 * @property onChange 「变了才报」：一直没有新读数就是没变，每一行照写现在这个值；开始之前就有的那一条也算数。
 * @property steady 打开以后读数一定一直来（麦克风、加速度计）：来过又没了动静就算断，没报错也算。
 *   系统自己在后面重试、为了省电停了传感器，都不报错。不给 true 的只看 [lost]。
 * @property window 隔一段记一次时，这段里的读数怎么合成一行。
 * @property lost 现在读不读得到：断了是 true（麦克风被占用、传感器打不开），打开了是 false。断了以后怎么办见 [LossTiming]。
 * @property reopen 断了以后重开一次硬件，正在收的 [rows] 接着来。没断的时候调用应当什么也不做。
 *   不能靠退订、再订阅：别的页面也在收的话，共用的那份硬件不会重开，重新收到的第一条还是断开之前的。
 * @property tool 录的是哪个工具的读数；直接录数据源的为 null。
 * @property others [rows] 里还用到的数据源（速度表的气压计），一样要在后台留着。
 */
class RecordedSource(
    val key: SourceKey,
    val columns: List<RecordColumn>,
    val rows: Flow<SourceRow>,
    val onChange: Boolean = false,
    val steady: Boolean = false,
    val window: RowWindow = LatestWindow(keeps = onChange),
    val lost: Flow<Boolean> = emptyFlow(),
    val reopen: () -> Unit = {},
    val tool: ToolId? = null,
    val others: Set<SourceKey> = emptySet(),
)

/**
 * 数据源断了以后等多久、多久重开一次。单元测试里换成短的。
 *
 * @property retryMillis 每次重开之前等多久，后面的都按最后一个。
 * @property confirmMillis 断了这么久还没好，才算断。第一行也最多等各个数据源这么久。
 * @property giveUpMillis 全部断了，再过这么久还没有一个好的，就停止并保存。
 * @property steadyMillis 好了这么久以后再断的，重开从头算起；刚好又断的接着往后等，一开就断的不会整夜每秒开一次。
 */
class LossTiming(
    val retryMillis: List<Long> = listOf(1_000, 2_000, 5_000, 10_000, 30_000, 60_000),
    val confirmMillis: Long = 3_000,
    val giveUpMillis: Long = 600_000,
    val steadyMillis: Long = 60_000,
)

/** [BackgroundRecorder.start] 的结果。 */
enum class BackgroundStart {
    STARTED,

    /** 已经在录了，这次没有开始。 */
    BUSY,

    /** 建不了文件（存储满了、目录不可写），什么也没留下。 */
    FAILED,
}

/**
 * 录什么、怎么录。
 *
 * @property name 数据源的名字连起来（「气压计、光线」），用作标题和通知。
 * @property columns 整张表的列，顺序是各 [sources] 的列接起来；几个数据源时列标识不能重。
 * @property intervalMillis 多久记一次；0 是每条读数都记。
 * @property durationMillis 录多久自动停；null 不限。
 * @property usesMicrophone 用到麦克风：前台服务要声明这一种，不然退到后台就没有声音。
 * @property usesLocation 用到定位：同上。
 */
class BackgroundPlan(
    val name: String,
    val sources: List<RecordedSource>,
    val columns: List<RecordColumn>,
    val intervalMillis: Long,
    val durationMillis: Long?,
    val usesMicrophone: Boolean,
    val usesLocation: Boolean = false,
) {
    /** 要在后台留着的硬件。 */
    val keys: Set<SourceKey> get() = sources.flatMapTo(HashSet()) { it.others + it.key }

    init {
        require(sources.isNotEmpty()) { "没有数据源" }
    }
}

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
 *
 * 数据源中途断了：隔一阵重开一次，别的照录，断开的那一段空着、记进元数据（[RecordMeta.gaps]）；
 * 全部断了、一直没好就停止并保存，原因记成 [RecordStopReason.SOURCE_LOST]。
 *
 * 系统可能把整个进程冻结几分钟，前台服务也拦不住：醒来以后数据源都还好好的，中间却什么都没有。这一段同样记进元数据。
 */
class BackgroundRecorder(
    store: () -> RecordStore,
    private val scope: CoroutineScope,
    private val live: LiveRecordings,
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val timing: LossTiming = LossTiming(),
) {
    private val recorder = Recorder(store, scope, scope, clock, wallClock)
    private val mutable = MutableStateFlow<BackgroundState?>(null)
    val state: StateFlow<BackgroundState?> = mutable.asStateFlow()

    /** 要停了，和为什么停。 */
    private val stopping = MutableStateFlow<StopCause?>(null)

    /** 开始录，等文件建好（或者建不了）才返回。等的人不等了，录制照样进行。 */
    suspend fun start(plan: BackgroundPlan): BackgroundStart {
        val state = BackgroundState(plan.name, wallClock(), plan.usesMicrophone)
        if (!mutable.compareAndSet(null, state)) return BackgroundStart.BUSY
        stopping.value = null
        val result = CompletableDeferred<BackgroundStart>()
        val recording = LiveRecording(plan.name, state.startedAtEpochMillis, plan.usesMicrophone, plan.usesLocation, onStop = { stop() })
        live.add(recording, plan.keys)
        scope.launch {
            try {
                recorder.start(
                    // 只录一个工具的，和在工具页上录的一样算
                    tool = plan.sources.singleOrNull()?.tool,
                    toolName = plan.name,
                    columns = plan.columns,
                    sourceKey = SourceKeys.encode(plan.sources.map { it.key }, plan.sources.map { it.tool }),
                )
                val begun = recorder.state.first { it is RecorderState.Recording || !it.isActive }
                if (begun is RecorderState.Recording) {
                    mutable.value = state.copy(recordId = begun.recordId)
                    live.started(recording, begun.recordId)
                    result.complete(BackgroundStart.STARTED)
                    run(plan)
                }
            } finally {
                live.remove(recording)
                mutable.value = null
                // 已经报过「开始了」的，这一句不起作用
                result.complete(BackgroundStart.FAILED)
            }
        }
        return result.await()
    }

    /** 停止并保存。 */
    fun stop(cause: StopCause = StopCause.USER) {
        stopping.compareAndSet(null, cause)
    }

    private suspend fun run(plan: BackgroundPlan) {
        val began = clock()
        val sources = plan.sources
        val every = plan.intervalMillis
        val mixer = RowMixer(sources.map { it.columns.size }, sources.map { it.window }) { t, values -> recorder.append(values, t) }
        // 各个数据源最近一次收到读数是什么时候，还没来过的是 0
        val heard = AtomicLongArray(sources.size)
        val someHeard = Job()
        val allHeard = Job()
        var waiting = sources.size
        // 读数最早算在哪一刻：开始录的时候，断过的是好了的时候
        val since = LongArray(sources.size) { began }
        // 现在断着的，和从什么时候起
        val down = HashMap<Int, Long>()
        val allDown = MutableStateFlow(false)
        suspend fun back(source: Int, at: Long) {
            if (down.remove(source) == null) return
            since[source] = at
            recorder.markGap(source, lost = false, at)
            allDown.value = false
        }
        // 各个数据源最近一条读数是哪一刻的，还没来过的是 0
        val latest = LongArray(sources.size)
        // 上一次到点（每条都记的是上一次 [Event.Beat]）是哪一刻，还没有过的是 0
        var ticked = 0L
        val stepMillis = if (every > 0) every else BEAT_MILLIS
        suspend fun missed(source: Int, from: Long, to: Long) {
            recorder.markGap(source, lost = true, from)
            recorder.markGap(source, lost = false, to)
        }

        /**
         * 又到点了，在 [at]：离上一次太久，就是进程被冻结过，中间没有行。不等各个数据源自己发现：
         * 醒来以后哪个先来了读数，哪个就看不出断过。
         * 每条都记、又一直在报的不在这里算：硬件可能替它攒着读数，按读数自己的时刻看隔了多久更准。
         */
        suspend fun beat(at: Long) {
            val before = ticked
            ticked = at
            val limit = (stepMillis + timing.confirmMillis) * NANOS_PER_MILLI
            if (before == 0L || at - before <= limit) return
            sources.forEachIndexed { i, source ->
                if (every > 0 && !source.onChange && at - latest[i] > limit) mixer.drop(i)
                if (i !in down && (every > 0 || !source.steady)) missed(i, before, at)
            }
        }
        // 每条都记的，读数先攒一小会儿再拼成行；后面一直没有新的（光线不变），攒够了也要写下去
        val unsettled = Channel<Unit>(Channel.CONFLATED)
        // 全部并进一条协程：行是按顺序拼的
        val events = channelFlow {
            sources.forEachIndexed { i, source ->
                launch { source.rows.collect { send(Event.Row(i, it)) } }
                launch {
                    watch(source, { heard.get(i) }) { lost, at -> send(if (lost) Event.Lost(i, at) else Event.Back(i, at)) }
                }
            }
            if (every > 0) {
                launch { tick(someHeard, allHeard, every) { send(Event.Tick(it)) } }
            } else {
                launch { tick(someHeard, allHeard, stepMillis) { send(Event.Beat(it)) } }
                launch {
                    while (true) {
                        unsettled.receive()
                        delay(SETTLE_MILLIS)
                        send(Event.Settle(clock()))
                    }
                }
            }
            launch { send(Event.Stop(stopping.filterNotNull().first())) }
            // 到了上限、写不下去：录制器自己已经停了
            launch {
                recorder.state.first { !it.isActive || it is RecorderState.Saving }
                send(Event.Stop(StopCause.LIMIT))
            }
            plan.durationMillis?.let {
                launch {
                    delay(it)
                    send(Event.Stop(StopCause.USER))
                }
            }
            launch {
                allDown.collectLatest { none ->
                    if (!none) return@collectLatest
                    // 从头到尾一条读数都没有：根本打不开，不用再等
                    if (someHeard.isCompleted) delay(timing.giveUpMillis)
                    send(Event.Stop(StopCause.SOURCE_LOST))
                }
            }
        }
        var cause = StopCause.USER
        events.takeWhile { event ->
            if (event is Event.Stop) cause = event.cause
            event !is Event.Stop
        }.collect { event ->
            when (event) {
                is Event.Row -> {
                    val i = event.source
                    // 时刻不会在将来：有一个对不上的，整个文件的时间都要跟着错
                    val t = minOf(event.row.timestampNanos, clock())
                    // 光线这样不变就不再报的，刚打开时先给的是以前的那一条，算在打开的那一刻；一直在报的，以前的不要
                    val onChange = sources[i].onChange
                    // 断着的来了读数就是好了
                    val lostAt = down[i]
                    if (lostAt != null) {
                        if (onChange) back(i, clock()) else if (t > lostAt) back(i, t)
                    } else if (every == 0L && sources[i].steady && latest[i] >= began && t - latest[i] > timing.confirmMillis * NANOS_PER_MILLI) {
                        missed(i, latest[i], t)
                    }
                    latest[i] = maxOf(latest[i], t)
                    if (t >= began || onChange) {
                        if (heard.getAndSet(i, clock()) == 0L) {
                            someHeard.complete()
                            if (--waiting == 0) allHeard.complete()
                        }
                        if (every > 0) {
                            mixer.collect(i, event.row.values)
                        } else {
                            mixer.add(i, maxOf(t, since[i]), event.row.values)
                            unsettled.trySend(Unit)
                        }
                    }
                }
                is Event.Tick -> {
                    beat(event.timestampNanos)
                    mixer.tick(event.timestampNanos)
                }
                is Event.Beat -> beat(event.timestampNanos)
                is Event.Settle -> mixer.settle(event.timestampNanos)
                // 刚说断了、又处理到一条更晚的读数：不算。真的断了，过一会儿还会再说
                is Event.Lost -> if (event.source !in down && heard.get(event.source) <= event.timestampNanos) {
                    down[event.source] = event.timestampNanos
                    mixer.lost(event.source)
                    recorder.markGap(event.source, lost = true, event.timestampNanos)
                    allDown.value = down.size == sources.size
                }
                is Event.Back -> back(event.source, event.timestampNanos)
                is Event.Stop -> Unit
            }
        }
        val end = clock()
        beat(end)
        mixer.finish(end)
        recorder.stop(cause)
        recorder.state.first { !it.isActive }
    }

    /**
     * 盯着一个数据源断没断（[RecordedSource.lost]）：断着的时候隔一阵重开一次，越隔越久。断了、好了都告诉 [tell]。
     *
     * 不是一收到「断了」就算断：刚开始录时先收到的是上次用完留下的状态，过一会儿才更新；说断了、读数（[lastHeard]）
     * 却还在来的也不算。要一连 [LossTiming.confirmMillis] 什么都没收到。
     *
     * 一直在报的数据源，说「打开了」不算好，来了读数才算（在 [run] 里）：麦克风可能每次都打得开、一读就出错，
     * 算成好了的话，全部断了多久就停的计时每次都从头来，整夜停不下来。也可能打开了就再没有动静，一样要算断。
     */
    private suspend fun watch(source: RecordedSource, lastHeard: () -> Long, tell: suspend (lost: Boolean, at: Long) -> Unit) {
        var tries = 0
        // 最近一次打开的时刻。打开以后来没来过读数和它比，不和断开的时刻比：断开前的最后一条，处理完往往已经在那之后了
        var openedAt = clock()
        var lostAt: Long? = null

        /**
         * 从 [from] 起一连 [LossTiming.confirmMillis] 没有读数，就是断了。已经打开了的（[opened]），来过读数就不用再看，
         * 除非它本来就该一直来（[RecordedSource.steady]）；还断着的一直看下去：中间漏过来一条，会被当成好了，之后又没有了的要重新算断。
         *
         * 本来就该一直来的，断开从最后一条读数算起：等到它报错，往往已经过了好几秒。
         * [from] 是 null：没断过、也还没来过读数。有的要好几秒才出第一条，先不算。
         */
        suspend fun confirm(from: Long?, opened: Boolean) {
            while (true) {
                val heard = lastHeard()
                if (opened && heard >= openedAt && !source.steady) return
                val quiet = if (from == null || source.steady && heard > 0) heard else maxOf(from, heard)
                val left = if (quiet == 0L) timing.confirmMillis else timing.confirmMillis - (clock() - quiet) / NANOS_PER_MILLI
                if (left <= 0) tell(true, quiet)
                delay(if (left > 0) left else timing.confirmMillis)
            }
        }
        source.lost.distinctUntilChanged().collectLatest { isLost ->
            val now = clock()
            if (!isLost) {
                openedAt = now
                when {
                    source.onChange -> tell(false, now)
                    source.steady || lostAt != null -> confirm(lostAt, opened = true)
                }
                return@collectLatest
            }
            if (now - openedAt > timing.steadyMillis * NANOS_PER_MILLI) tries = 0
            // 中间打开过、却一条读数都没来的，和上一次是同一次断开
            val from = lostAt?.takeUnless { source.onChange || lastHeard() >= openedAt } ?: now
            lostAt = from
            coroutineScope {
                launch { confirm(from, opened = false) }
                while (true) {
                    delay(timing.retryMillis[minOf(tries, timing.retryMillis.lastIndex)])
                    // 等完了才算一次：打开以后马上又断的，等到一半会从头再来
                    tries++
                    source.reopen()
                }
            }
        }
    }

    /**
     * 每 [everyMillis] 一次，按第一次的时刻对齐，不越走越慢。第一次等各个数据源都来过读数就记，不用等满一段；
     * 有一直不来的，最多等 [LossTiming.confirmMillis]。
     */
    private suspend fun tick(someHeard: Job, allHeard: Job, everyMillis: Long, emit: suspend (timestampNanos: Long) -> Unit) {
        delay(FIRST_TICK_MILLIS)
        withTimeoutOrNull(timing.confirmMillis - FIRST_TICK_MILLIS) { allHeard.join() }
        someHeard.join()
        val first = clock()
        emit(first)
        var n = 1L
        while (true) {
            val due = first + n * everyMillis * NANOS_PER_MILLI
            // 往上取整：少等不到一毫秒的话，要空转到点
            val wait = (due - clock() + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI
            if (wait > 0) delay(wait)
            val now = clock()
            if (now >= due) {
                emit(now)
                // 睡过了头：错过的几次不补
                n = (now - first) / (everyMillis * NANOS_PER_MILLI) + 1
            }
        }
    }

    private sealed interface Event {
        class Row(val source: Int, val row: SourceRow) : Event
        class Tick(val timestampNanos: Long) : Event

        /** 每条都记时按 [BEAT_MILLIS] 来一次，不写行，只用来发现进程被冻结过。 */
        class Beat(val timestampNanos: Long) : Event
        class Settle(val timestampNanos: Long) : Event
        class Lost(val source: Int, val timestampNanos: Long) : Event
        class Back(val source: Int, val timestampNanos: Long) : Event
        class Stop(val cause: StopCause) : Event
    }

    private companion object {
        const val FIRST_TICK_MILLIS = 500L
        const val BEAT_MILLIS = 1_000L
        const val NANOS_PER_MILLI = 1_000_000L

        /** 比 [RowMixer.SETTLE_NANOS] 多一点：最后一条往后挪过的，也写得下去。 */
        const val SETTLE_MILLIS = RowMixer.SETTLE_NANOS / NANOS_PER_MILLI + 25
    }
}

/**
 * 一条记录来自好几个数据源时，`RecordMeta.sourceKey` 里各个键用逗号隔开；录的是工具的读数时，键后面跟着「@工具」
 * （[SourceKey.encode] 里没有这两个符号）。
 */
object SourceKeys {
    fun encode(keys: List<SourceKey>, tools: List<ToolId?> = emptyList()): String =
        keys.withIndex().joinToString(",") { (i, key) -> key.encode() + tools.getOrNull(i)?.let { "@${it.name}" }.orEmpty() }

    /** 解析不了的略过。 */
    fun decode(text: String?): List<SourceKey> = parse(text).map { it.first }

    /** 和 [decode] 一一对应：各是哪个工具的读数，不是工具的为 null。 */
    fun tools(text: String?): List<ToolId?> = parse(text).map { it.second }

    private fun parse(text: String?): List<Pair<SourceKey, ToolId?>> = text.orEmpty().split(',').mapNotNull { part ->
        try {
            SourceKey.decode(part.substringBefore('@'))
        } catch (_: IllegalArgumentException) {
            null // 编码对得上、内容不合法（负的类型编号等）
        }?.let { key -> key to ToolId.entries.firstOrNull { it.name == part.substringAfter('@', "") } }
    }
}
