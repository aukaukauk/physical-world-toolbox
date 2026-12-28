package dev.toolbox.feature.noiserng

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.int
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.LIST_REFRESH_HZ
import dev.toolbox.core.source.SensorReading
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.audio.AudioFrame
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.core.source.perFrame
import dev.toolbox.core.stateInScreen
import java.security.SecureRandom
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 麦克风：读数、状态、打不开后重试。 */
class MicInput(val readings: Flow<AudioFrame>, val status: StateFlow<MicStatus>, val retry: () -> Unit)

/** 一个运动传感器或气压计：读数（已按 200 Hz 订阅）、状态、系统报的分辨率。 */
class SensorInput(val readings: Flow<SensorReading>, val status: StateFlow<SensorStatus>, val resolution: Float)

/** 页面上的选择和输入框内容。 */
data class NoiseSettings(
    val mode: NoiseMode = NoiseMode.COIN,
    /** 下标对应 [DICE_FACES]；默认 D6。 */
    val diceKind: Int = 1,
    val diceCount: Int = 1,
    val minText: String = "1",
    val maxText: String = "100",
    /** 下标对应 [HEX_SIZES]；默认 32 字节。 */
    val hexSize: Int = 1,
    val listText: String = "",
    val view: BitViewKind = BitViewKind.RAW,
    /** 原始位、纠偏后看哪个源；不在运行时退回第一个在运行的。 */
    val viewSource: NoiseSource? = null,
)

/** 麦克风开关的几样状态，合在一起交给归约。 */
data class MicControl(val present: Boolean, val wanted: Boolean, val permitted: Boolean, val status: MicStatus)

/** 熵源卡里一行的状态（引擎状态再合并权限、开关、硬件、打不开）。 */
enum class SourceStatus { COUNTING, HEALTH_FAILED, OFF, ABSENT, UNAVAILABLE, PREPARING, LOW_ENTROPY, SILENT, FROZEN, OBSERVING }

/** 麦克风那一行右下角的按钮。 */
enum class MicButton { USE, DONT_USE, STOP, RETRY }

/** 主读数区左上角的总状态。 */
enum class OverallStatus { HEALTH_FAILED, BUFFER_FULL, COUNTING, PREPARING, LOW_ENTROPY }

/** 主读数区结果下面那一行。 */
sealed interface PanelHint {
    data class Pending(val shortfall: Int) : PanelHint

    /**
     * 没有源在计入、缓冲也空了。[suggestMic]：叫人打开麦克风有没有用（本机有、而且还没开）；
     * 已经开着（安静时一样会「熵不够」）或者本机没有时，只叫人把手机拿在手里。
     */
    data class Starved(val suggestMic: Boolean) : PanelHint

    data class Last(val number: Int, val bitsUsed: Long, val rejections: Int) : PanelHint

    data object Idle : PanelHint
}

/**
 * 熵源卡的一行。
 *
 * @property share 本源已计入占全部已计入的比例（贡献条）。
 * @property micSource 麦克风正在用的音源；不是麦克风或没在录时为 null。
 * @property clipPercent 削波跳过的样本超过 1% 时的百分比。
 */
data class SourceRow(
    val source: NoiseSource,
    val status: SourceStatus,
    val estimateMilli: Int?,
    val noise: Double?,
    val creditedBits: Long,
    val share: Float,
    val micSource: MicAudioSource?,
    val clipPercent: Int?,
    val frozenLanes: Int,
)

/** 流程卡五步右边的数。 */
data class ChainCounts(val symbols: Long, val failedSources: Int, val creditedBits: Long, val blocks: Long, val usedBits: Long)

/** 页面的全部状态。 */
data class NoiseRngUiState(
    /** 麦克风、加速度计、陀螺仪、磁力计至少有一样。 */
    val supported: Boolean,
    val overall: OverallStatus,
    val countingSources: Int,
    val settings: NoiseSettings,
    /** 当前玩法最近一次的结果。 */
    val result: DrawResult?,
    val pending: Boolean,
    val shortfall: Int,
    val hint: PanelHint,
    val availableBits: Int,
    val rate: Double?,
    val blocks: Long,
    val range: RangeInput,
    val pickList: PickList,
    val inputValid: Boolean,
    val rows: List<SourceRow>,
    val mic: MicControl,
    val bitView: BitView,
    /** 原始位、纠偏后可以选的源（正在运行的）。 */
    val viewSources: List<NoiseSource>,
    val viewSource: NoiseSource?,
    val chain: ChainCounts,
    val history: List<DrawResult>,
    /** 点「复制」时写进剪贴板的文字；当前结果不能复制时为 null。 */
    val copyText: String?,
    /** 复制的是十六进制：剪贴板标敏感。 */
    val copySensitive: Boolean,
    val copied: Boolean,
) {
    /** 主按钮可以点：支持，并且在等位（点了是取消）或输入合法。 */
    val primaryEnabled: Boolean get() = supported && (pending || inputValid)
}

/** 界面状态归约：纯函数，单元测试覆盖。 */
object NoiseRngReducer {
    fun reduce(
        snapshot: NoiseSnapshot,
        settings: NoiseSettings,
        draws: DrawState,
        mic: MicControl,
        sensorStatuses: Map<NoiseSource, SensorStatus>,
        copied: Boolean,
    ): NoiseRngUiState {
        val total = snapshot.creditedMilli
        val rows = NoiseSource.entries.map { row(it, snapshot, mic, sensorStatuses, total) }
        val countable = rows.filter { it.source.counts }
        val counting = countable.count { it.status == SourceStatus.COUNTING }
        val active = countable.filter { it.status !in INACTIVE }
        val overall = when {
            countable.any { it.status == SourceStatus.HEALTH_FAILED } -> OverallStatus.HEALTH_FAILED
            snapshot.bufferFull -> OverallStatus.BUFFER_FULL
            counting > 0 -> OverallStatus.COUNTING
            active.isNotEmpty() && active.all { it.status == SourceStatus.PREPARING } -> OverallStatus.PREPARING
            else -> OverallStatus.LOW_ENTROPY
        }
        val result = draws.history.firstOrNull { it.mode == settings.mode }
        val pending = draws.pending != null
        val hint = when {
            pending -> PanelHint.Pending(draws.shortfall)
            counting == 0 && snapshot.availableBits == 0 && overall != OverallStatus.PREPARING ->
                PanelHint.Starved(suggestMic = mic.present && !(mic.wanted && mic.permitted))
            result != null -> PanelHint.Last(result.number, result.bitsUsed, result.rejections)
            else -> PanelHint.Idle
        }
        val range = NoiseFormat.checkRange(settings.minText, settings.maxText)
        val pickList = NoiseFormat.parseList(settings.listText)
        val viewSources = snapshot.viewSources
        val viewSource = viewSourceOf(settings.viewSource, viewSources)
        return NoiseRngUiState(
            supported = mic.present || NoiseSource.entries.any { it != NoiseSource.MIC && it.counts && it in snapshot.sources },
            overall = overall,
            countingSources = counting,
            settings = settings,
            result = result,
            pending = pending,
            shortfall = draws.shortfall,
            hint = hint,
            availableBits = snapshot.availableBits,
            rate = snapshot.rateBitsPerSecond,
            blocks = snapshot.blocks,
            range = range,
            pickList = pickList,
            inputValid = request(settings) != null,
            rows = rows,
            mic = mic,
            // 引擎按同样的选择算好的那一份；刚换了选择、新快照还没到的那一下仍是上一份
            bitView = snapshot.bitView,
            viewSources = viewSources,
            viewSource = viewSource,
            chain = ChainCounts(
                symbols = snapshot.symbols,
                failedSources = rows.count { it.status == SourceStatus.HEALTH_FAILED },
                creditedBits = total / 1000,
                blocks = snapshot.blocks,
                usedBits = snapshot.usedBits,
            ),
            history = draws.history,
            copyText = result?.let(::copyText),
            copySensitive = result?.mode == NoiseMode.HEX,
            copied = copied,
        )
    }

    /** 不在采集的几种：不算进「都在准备」。 */
    private val INACTIVE = setOf(SourceStatus.OFF, SourceStatus.ABSENT, SourceStatus.UNAVAILABLE)

    private fun row(
        source: NoiseSource,
        snapshot: NoiseSnapshot,
        mic: MicControl,
        sensorStatuses: Map<NoiseSource, SensorStatus>,
        totalMilli: Long,
    ): SourceRow {
        val s = snapshot.sources[source]
        val status = when {
            s == null -> SourceStatus.ABSENT
            source == NoiseSource.MIC && !(mic.wanted && mic.permitted) -> SourceStatus.OFF
            source == NoiseSource.MIC && mic.status is MicStatus.Failed -> SourceStatus.UNAVAILABLE
            source != NoiseSource.MIC && sensorStatuses[source] is SensorStatus.Unavailable -> SourceStatus.UNAVAILABLE
            else -> engineStatus(s)
        }
        val credited = s?.creditedMilli ?: 0L
        val running = mic.status as? MicStatus.Running
        return SourceRow(
            source = source,
            status = status,
            estimateMilli = s?.estimateMilli,
            noise = s?.noise,
            creditedBits = credited / 1000,
            share = if (totalMilli > 0) (credited.toDouble() / totalMilli).toFloat() else 0f,
            micSource = if (source == NoiseSource.MIC && status != SourceStatus.OFF) running?.source else null,
            clipPercent = s?.clipShare?.takeIf { it > CLIP_NOTICE }?.let { (it * 100).roundToInt() },
            frozenLanes = s?.frozenLanes ?: 0,
        )
    }

    private fun engineStatus(s: SourceSnapshot): SourceStatus {
        if (!s.running) return SourceStatus.PREPARING
        return when (s.state) {
            EngineSourceState.PREPARING -> SourceStatus.PREPARING
            EngineSourceState.COUNTING -> SourceStatus.COUNTING
            EngineSourceState.LOW_ENTROPY -> SourceStatus.LOW_ENTROPY
            EngineSourceState.HEALTH_FAILED -> SourceStatus.HEALTH_FAILED
            EngineSourceState.SILENT -> SourceStatus.SILENT
            EngineSourceState.FROZEN -> SourceStatus.FROZEN
            EngineSourceState.OBSERVING -> SourceStatus.OBSERVING
        }
    }

    /**
     * 麦克风那一行的按钮。[asking] 是「点了使用麦克风、正在等权限」（面板显示权限提示）。
     * 本机没有麦克风时没有按钮。
     */
    fun micButton(mic: MicControl, asking: Boolean): MicButton? = when {
        !mic.present -> null
        asking -> MicButton.DONT_USE
        mic.wanted && mic.permitted && mic.status is MicStatus.Failed -> MicButton.RETRY
        mic.wanted && mic.permitted -> MicButton.STOP
        else -> MicButton.USE
    }

    /** 按当前设置要抽什么；输入不合法时为 null。 */
    fun request(settings: NoiseSettings): DrawRequest? = when (settings.mode) {
        NoiseMode.COIN -> DrawRequest.Coin
        NoiseMode.DICE -> DrawRequest.Dice(
            DICE_FACES[settings.diceKind.coerceIn(DICE_FACES.indices)],
            settings.diceCount.coerceIn(1, NoiseParams.DICE_MAX),
        )
        NoiseMode.INTEGER -> when (val r = NoiseFormat.checkRange(settings.minText, settings.maxText)) {
            is RangeInput.Valid -> DrawRequest.Integer(r.min, r.max)
            is RangeInput.Invalid -> null
        }
        NoiseMode.HEX -> DrawRequest.Hex(HEX_SIZES[settings.hexSize.coerceIn(HEX_SIZES.indices)])
        NoiseMode.PICK -> NoiseFormat.parseList(settings.listText).items.takeIf { it.isNotEmpty() }?.let { DrawRequest.Pick(it) }
    }

    /** 能复制的结果（整数、十六进制、抽签）要写进剪贴板的文字；整数用 ASCII 负号，十六进制小写不带空格。 */
    fun copyText(result: DrawResult): String? = when (val r = result.request) {
        is DrawRequest.Integer -> result.values.first().toString()
        is DrawRequest.Hex -> NoiseFormat.hex(result.values)
        is DrawRequest.Pick -> r.items[result.values.first().toInt()]
        DrawRequest.Coin, is DrawRequest.Dice -> null
    }

    /** 削波超过这个比例才提示。 */
    private const val CLIP_NOTICE = 0.01
}

/**
 * 噪声随机数。页面可见时订阅麦克风（用户打开后）和各运动传感器、气压计，在一个单线程调度器上逐条交给
 * [NoiseEngine]；界面每秒最多 10 次拿快照（换了位图卡的选择时马上另拿一次）。缓冲、历史只在内存里，离开时清零。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NoiseRngViewModel(
    private val mic: MicInput?,
    private val sensors: Map<NoiseSource, SensorInput>,
    secureRandom: SecureRandom = SecureRandom(),
    private val clock: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {
    /** 引擎只在这上面碰：引擎的方法都不挂起，同一个单线程调度器上的调用天然串行，不用锁。 */
    private val engineContext = Dispatchers.Default.limitedParallelism(1, "noiserng-engine")

    private val draws = MutableStateFlow(DrawState.EMPTY)

    private val engine = NoiseEngine(
        sources = buildMap {
            if (mic != null) put(NoiseSource.MIC, 0f)
            sensors.forEach { (s, input) -> put(s, input.resolution) }
        },
        secureBytes = secureRandom::nextBytes,
        onDraw = { draws.value = it },
    )

    private val settings = MutableStateFlow(
        NoiseSettings().let {
            it.copy(
                mode = options.choice(OptionKey.MODE, it.mode),
                diceKind = options.int(OptionKey.KIND, it.diceKind, DICE_FACES.indices),
                diceCount = options.int(OptionKey.COUNT, it.diceCount, 1..NoiseParams.DICE_MAX),
                hexSize = options.int(OptionKey.HEX_SIZE, it.hexSize, HEX_SIZES.indices),
                view = options.choice(OptionKey.VIEW, it.view),
            )
        },
    )

    /** 用户在本页点了「使用麦克风」。默认关：已授权也要点一次。 */
    private val micWanted = MutableStateFlow(false)
    private val micPermitted = MutableStateFlow(false)
    private val copied = MutableStateFlow(false)
    private var copiedJob: Job? = null

    private val micInputs: Flow<NoiseInput> = combine(micWanted, micPermitted) { w, p -> w && p }
        .distinctUntilChanged()
        .flatMapLatest { on ->
            if (on && mic != null) mic.readings.map { NoiseInput.Mic(it.samples, it.timestampNanos) } else emptyFlow()
        }

    private val sensorInputs: List<Flow<NoiseInput>> = sensors.map { (s, input) ->
        input.readings.map { NoiseInput.Sensor(s, it.values, it.timestampNanos) }
    }

    /** 引擎收了新输入：每帧最多一次。 */
    private val inputTicks: Flow<Unit> = merge(micInputs, *sensorInputs.toTypedArray())
        .map { engine.accept(it) }
        .onStart {
            engine.restart(clock())
            emit(Unit)
        }
        .flowOn(engineContext)
        .perFrame(maxHz = LIST_REFRESH_HZ)

    /** 位图卡选的那一份：快照只算它。 */
    private val bitViewChoice: Flow<Pair<BitViewKind, NoiseSource?>> =
        settings.map { it.view to it.viewSource }.distinctUntilChanged()

    // 换了选择不等下一条输入，马上按新的选择再拿一次快照
    private val snapshots: Flow<NoiseSnapshot> = combine(inputTicks, bitViewChoice) { _, choice -> choice }
        .map { (view, source) -> withContext(engineContext) { engine.snapshot(clock(), view, source) } }

    private val micControl: Flow<MicControl> = combine(micWanted, micPermitted, mic?.status ?: flowOf(MicStatus.Idle)) { w, p, s ->
        MicControl(mic != null, w, p, s)
    }

    private val sensorStatuses: Flow<Map<NoiseSource, SensorStatus>> = if (sensors.isEmpty()) {
        flowOf(emptyMap())
    } else {
        combine(sensors.map { (s, input) -> input.status.map { s to it } }) { it.toMap() }
    }

    val state: StateFlow<NoiseRngUiState> = combine(
        snapshots,
        settings,
        draws,
        micControl,
        combine(sensorStatuses, copied) { s, c -> s to c },
    ) { snapshot, set, d, m, (statuses, c) ->
        NoiseRngReducer.reduce(snapshot, set, d, m, statuses, c)
    }.stateInScreen(
        viewModelScope,
        NoiseRngReducer.reduce(
            NoiseSnapshot.initial(engine.present),
            settings.value,
            DrawState.EMPTY,
            MicControl(mic != null, wanted = false, permitted = false, status = MicStatus.Idle),
            sensors.keys.associateWith { SensorStatus.Idle },
            copied = false,
        ),
    )

    fun setMode(index: Int) {
        val mode = NoiseMode.entries.getOrNull(index) ?: return
        settings.update { it.copy(mode = mode) }
        options.put(OptionKey.MODE, mode)
    }

    fun setDiceKind(index: Int) {
        if (index !in DICE_FACES.indices) return
        settings.update { it.copy(diceKind = index) }
        options.put(OptionKey.KIND, index)
    }

    fun changeDiceCount(delta: Int) {
        settings.update { it.copy(diceCount = (it.diceCount + delta).coerceIn(1, NoiseParams.DICE_MAX)) }
        options.put(OptionKey.COUNT, settings.value.diceCount)
    }

    fun setMinText(text: String) = settings.update { it.copy(minText = text) }

    fun setMaxText(text: String) = settings.update { it.copy(maxText = text) }

    fun setHexSize(index: Int) {
        if (index !in HEX_SIZES.indices) return
        settings.update { it.copy(hexSize = index) }
        options.put(OptionKey.HEX_SIZE, index)
    }

    fun setListText(text: String) = settings.update { it.copy(listText = text) }

    fun setView(index: Int) {
        val view = BitViewKind.entries.getOrNull(index) ?: return
        settings.update { it.copy(view = view) }
        options.put(OptionKey.VIEW, view)
    }

    fun setViewSource(source: NoiseSource) = settings.update { it.copy(viewSource = source) }

    /** 页面在权限到位 / 撤销时调用；撤销时麦克风一并关掉。 */
    fun setMicPermitted(permitted: Boolean) {
        micPermitted.value = permitted
        if (!permitted) setMicWanted(false)
    }

    /** 开关麦克风：麦克风那条流水线从头来（旧窗口作废，重放的旧帧不算）。 */
    fun setMicWanted(wanted: Boolean) {
        if (micWanted.value == wanted) return
        viewModelScope.launch(engineContext) { engine.resetSource(NoiseSource.MIC, clock()) }
        micWanted.value = wanted
    }

    fun retryMic() {
        mic?.retry?.invoke()
    }

    /** 主按钮：在等位时取消，否则按当前设置抽一次。 */
    fun onPrimary() {
        if (draws.value.pending != null) {
            viewModelScope.launch(engineContext) { engine.cancelDraw() }
            return
        }
        val request = NoiseRngReducer.request(settings.value) ?: return
        viewModelScope.launch(engineContext) { engine.draw(request) }
    }

    /** 复制后按钮显示「已复制」两秒。 */
    fun onCopied() {
        copiedJob?.cancel()
        copied.value = true
        copiedJob = viewModelScope.launch {
            delay(COPIED_MILLIS)
            copied.value = false
        }
    }

    override fun onCleared() {
        // viewModelScope 已经取消；另起一次，在引擎线程上清零（排在所有还没跑完的调用后面）
        CoroutineScope(engineContext).launch { engine.wipe() }
    }

    companion object {
        const val COPIED_MILLIS = 2_000L
    }
}
