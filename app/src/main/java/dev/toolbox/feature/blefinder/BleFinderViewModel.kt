package dev.toolbox.feature.blefinder

import android.content.Context
import android.media.AudioAttributes
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.audio.AudioFocusMode
import dev.toolbox.core.audio.AudioLevel
import dev.toolbox.core.audio.AudioOutput
import dev.toolbox.core.audio.AudioOutputConfig
import dev.toolbox.core.settings.OptionKey
import dev.toolbox.core.settings.ToolOptions
import dev.toolbox.core.settings.choice
import dev.toolbox.core.settings.put
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.BluetoothScanSource
import dev.toolbox.core.stateInScreen
import dev.toolbox.feature.metronome.Accent
import dev.toolbox.feature.metronome.BeatVibrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 蓝牙寻物。
 *
 * - 扫描：「附近设备」权限到位（页面调 [setActive]）就订阅蓝牙扫描数据源的每秒快照，选设备和寻找都用它；
 *   不另开扫描（会和别的页面抢系统「30 秒 5 次」的额度）。离开页面、退到后台时扫描随数据源停止。
 * - 快照和用户操作合并成一条流按顺序交给 [FinderModel]，不会被两个线程同时改。
 * - 提示：寻找中、没按「暂停提示」、扫描在进行时（[feedbackLive]），[runFinderFeedback] 循环按最新的间隔触发嗒声（[FinderBeeper]）和振动
 *   （节拍器的 [BeatVibrator]）。声音不要音频焦点、和别的声音混放（和节拍器同一套配置），来一条通知不会把提示停掉。
 *   声音被系统停下（耳机拔出等）时不自动重开（扫描状态来回变也不开，[soundHeld]），页面说明原因，振动照常；
 *   按一次暂停 / 继续、换提示方式或重新选设备再试。
 * - [pauseFeedback] 由页面在退到后台、离开时调用（`AudioPageEffects`）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BleFinderViewModel(
    context: Context,
    private val source: BluetoothScanSource?,
    initialAddress: String?,
    hasSpeaker: Boolean,
    private val options: ToolOptions = ToolOptions.None,
) : ViewModel() {

    private val output = AudioOutput(
        context,
        AudioOutputConfig(focus = AudioFocusMode.NONE, contentType = AudioAttributes.CONTENT_TYPE_SONIFICATION),
    ).also { it.gain = AudioLevel.dbToGain(BEEP_LEVEL_DB) }
    private val beeper = FinderBeeper(output.sampleRate)
    private val vibrator = BeatVibrator(context)
    private val modes = availableModes(canVibrate = vibrator.available, canSound = hasSpeaker)

    private val active = MutableStateFlow(false)

    /** 最近一份快照的扫描状态（权限没了时为 null）。在合并后的那条流里写，提示的开关读。 */
    private val scan = MutableStateFlow<BleScanState?>(null)
    private val controls = MutableStateFlow(
        FinderControls(
            target = initialAddress,
            mode = defaultMode(vibrator.available, hasSpeaker).let { d -> options.choice(OptionKey.MODE, d).takeIf { it in modes } ?: d },
        ),
    )
    private val model = FinderModel(initialAddress)

    /** 声音被系统停下了（[systemStop]），用户操作以前不再开。 */
    private val soundHeld = MutableStateFlow(false)

    /** 最新的提示间隔，节拍循环读。在合并后的那条流里写。 */
    @Volatile
    private var interval: Int? = null

    /** 权限（Android 11 及以下还有定位开关）到位后由页面置 true。 */
    fun setActive(value: Boolean) {
        active.value = value
    }

    /** 在本页的列表里点了一台：开始找。 */
    fun pick(row: FinderPickRow) {
        controls.update { if (it.target != null) it else it.picked(row.address) }
        releaseSound()
    }

    /** 选设备时停止、重新开始扫描。 */
    fun toggleScanning() = controls.update { it.copy(scanning = !it.scanning) }

    /** 回到选设备（「更换设备」，目标是本页选的时候还有返回键）。 */
    fun backToPick() = controls.update { it.backToPick() }

    /** 改找「可能是它换了地址」的那一台。 */
    fun switchTo(row: FinderPickRow) = controls.update { if (it.target == null) it else it.switchedTo(row.address) }

    fun toggleFeedback() {
        controls.update { it.copy(feedbackOn = !it.feedbackOn) }
        releaseSound()
    }

    /** 暂停提示：退到后台、离开页面时也调用。 */
    fun pauseFeedback() {
        controls.update { it.paused() }
        output.stop()
    }

    fun setMode(mode: FinderMode) {
        controls.update { if (mode in modes) it.copy(mode = mode) else it }
        options.put(OptionKey.MODE, controls.value.mode)
        releaseSound()
    }

    /**
     * 用户操作过，声音可以再试。在改完开关之后调：先放开的话，按「暂停」的那一下会有一瞬间
     * 「提示开着、没被拦住」，声音又从扬声器出来。
     */
    private fun releaseSound() {
        soundHeld.value = false
    }

    private sealed interface Input {
        data class Controls(val value: FinderControls) : Input
        data class Snapshot(val value: BleScanSnapshot) : Input
        data object Reset : Input
    }

    private fun scanInputs(source: BluetoothScanSource): Flow<Input> =
        combine(active, controls.map { it.scanning }.distinctUntilChanged(), ::Pair).flatMapLatest { (on, scanning) ->
            when {
                !on -> flowOf<Input>(Input.Reset)
                // 停下：不订阅（扫描停止），也不清空，列表停在最后一份
                !scanning -> emptyFlow()
                else -> flow<Input> {
                    // 数据源会先重放上一份快照，太旧的（别的页面很久以前留下的）不要
                    val since = SystemClock.elapsedRealtimeNanos()
                    source.readings.filter { freshSnapshot(it.timestampNanos, since) }.collect { emit(Input.Snapshot(it)) }
                }
            }
        }

    /** 上一次交给 [model] 的操作。只在合并后的那条流里读写。 */
    private var applied = controls.value

    private fun reduce(input: Input): BleFinderUiState {
        when (input) {
            is Input.Snapshot -> model.onSnapshot(input.value)
            Input.Reset -> model.reset()
            is Input.Controls -> applied = input.value
        }
        val state = model.state(applied, present = true, modes = modes)
        interval = state.reading.intervalMillis.takeIf { state.seeking }
        scan.value = state.scan
        return state
    }

    val state: StateFlow<BleFinderUiState> = run {
        val core = if (source == null) {
            controls.map { BleFinderUiState(present = false, feedbackOn = it.feedbackOn, mode = it.mode, modes = modes) }
        } else {
            merge(controls.map { Input.Controls(it) }, scanInputs(source)).map(::reduce).flowOn(Dispatchers.Default)
        }
        combine(core, output.state, controls) { s, out, c -> s.copy(audioStop = audioStopShown(out, c.wantsSound)) }
    }.stateInScreen(
        viewModelScope,
        BleFinderUiState(
            present = source != null,
            stage = if (initialAddress == null) FinderStage.PICK else FinderStage.SEEK,
            mode = controls.value.mode,
            modes = modes,
        ),
    )

    init {
        // 提示的节拍：寻找中、提示开着、扫描在进行时一直跑（被权限或系统开关拦住时不空转）
        viewModelScope.launch {
            combine(controls, active, scan) { c, a, s -> feedbackLive(c, a, s) }.distinctUntilChanged().collectLatest { on ->
                if (on) {
                    runFinderFeedback(
                        interval = { interval },
                        mode = { controls.value.mode },
                        nowMillis = SystemClock::elapsedRealtime,
                        beep = beeper::trigger,
                        vibrate = { vibrator.pulse(Accent.NORMAL) },
                    )
                }
            }
        }
        // 声音被系统停下（耳机拔出等）：记住，扫描状态来回变时不自动重开
        viewModelScope.launch {
            output.state.collect { if (systemStop(it) != null) soundHeld.value = true }
        }
        // 声音输出：节拍循环在跑且要声音时开着（不响的时候放的是静音），否则关掉
        viewModelScope.launch {
            combine(controls, active, scan, soundHeld) { c, a, s, h -> soundLive(c, a, s, h) }.distinctUntilChanged().collect { on ->
                if (on) output.start(beeper) else output.stop()
            }
        }
    }

    override fun onCleared() {
        output.release()
        vibrator.cancel()
    }

    private companion object {
        /** 提示声的音量：固定 −6 dB，不给调。 */
        const val BEEP_LEVEL_DB = -6.0
    }
}
