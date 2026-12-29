package dev.toolbox.feature.colorpick

import androidx.lifecycle.ViewModel
import dev.toolbox.core.camera.Rgb
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 贴屏取色的界面状态。
 *
 * @property open 切到了「贴屏」；false 时在用相机，下面的都不看。
 * @property wide 换灯时整屏一起变，不是只变摄像头周围一圈。
 * @property calibrated 做过校准；没做过时先带着做一遍。
 * @property dim 屏幕太暗，测不了。
 * @property shifted 刚才测的时候屏幕亮度变了，那个颜色作废，要再测一次。
 * @property unreadable 光线传感器没有读数，或者格式认不出来。
 * @property color 正在看的颜色：刚测出来的，或从历史里点开的。
 * @property shots 测出过几次颜色，每测一次加一。
 */
internal data class ScreenColorUiState(
    val open: Boolean = false,
    val step: LampStep = LampStep.WARMUP,
    val lamp: Lamp = Lamp.WHITE,
    val wide: Boolean = false,
    val calibrated: Boolean = true,
    val loose: Boolean = false,
    val occupied: Boolean = false,
    val dim: Boolean = false,
    val shifted: Boolean = false,
    val unreadable: Boolean = false,
    val color: Rgb? = null,
    val shots: Int = 0,
) {
    /** 屏幕现在当灯用（白屏、暗一下、颜色铺满），不是在看结果。 */
    val lampOn: Boolean get() = open && (step != LampStep.REST || color == null)

    /** 有颜色可看：页面换成贴屏的色卡。还没测出来时页面照旧是相机那一套，被整屏的光盖着。 */
    val hasResult: Boolean get() = open && color != null
}

/**
 * 取色仪的「贴屏」。切过来（[ScreenColorUiState.open]）并且页面在前台时调 [run]，读数喂给 [LampEngine]，屏幕照 [ScreenColorUiState.lamp] 亮。全部在主线程上。
 *
 * @param light 光线传感器的四路读数；认不出格式的发 null。本机没有这种传感器时整个是 null。
 * @param near 有没有东西挨着屏幕上沿；没有距离传感器时是空的流。
 * @param onMeasured 测出一个颜色，亮度也核对过了：记进和相机共用的历史。
 * @param clock 和读数时间同一个钟，毫秒。
 */
internal class ScreenColorViewModel(
    private val light: Flow<LightSample?>?,
    private val near: Flow<Boolean>,
    private val store: LampCalibrationStore,
    private val onMeasured: (Rgb) -> Unit,
    private val clock: () -> Long,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val _state = MutableStateFlow(ScreenColorUiState())
    val state: StateFlow<ScreenColorUiState> = _state.asStateFlow()

    /** 本机能不能贴屏取色。 */
    val available: Boolean = light != null

    private var engine: LampEngine? = null
    private var saved: LampCalibration? = null
    private var lastSample = 0L

    /** 刚测出来、还没核对完亮度的颜色，和它之前的那个。 */
    private var pending: Rgb? = null
    private var before: Rgb? = null

    /**
     * 切到「贴屏」、页面在前台时一直挂着；取消时停。
     * 看结果时用不到读数，两颗传感器都关掉。点「再测一个」「重新校准」时再打开，那时本来就要先等屏幕亮起来（[LampStep.WARMUP]）。
     */
    suspend fun run() {
        val engine = engine ?: load()
        lastSample = clock()
        engine.resume(clock())
        publish()
        _state.map { it.step != LampStep.REST }.distinctUntilChanged().collectLatest { measuring ->
            if (measuring) listen(engine)
        }
    }

    /** 打开传感器，读数喂给 [engine]；没有读数时也按时推着它走。取消时关掉。 */
    private suspend fun listen(engine: LampEngine) = coroutineScope {
        // 关着的那段时间不算「没有读数」
        lastSample = clock()
        engine.reopened(clock())
        launch {
            light?.collect { sample ->
                val now = clock()
                if (sample == null) {
                    _state.update { it.copy(unreadable = true) }
                } else {
                    lastSample = now
                    engine.onSample(sample, now)
                    publish()
                }
            }
        }
        launch {
            near.collect {
                engine.onNear(it, clock())
                publish()
            }
        }
        while (true) {
            delay(TICK_MILLIS)
            val now = clock()
            engine.onTime(now)
            publish()
            if (now - lastSample > SILENT_MILLIS) _state.update { it.copy(unreadable = true) }
        }
    }

    private suspend fun load(): LampEngine {
        val calibration = withContext(ioDispatcher) { store.load() }
        saved = calibration
        return LampEngine(calibration).also { engine = it }
    }

    /** 切到「贴屏」，马上开始测。 */
    fun open() {
        _state.update { it.copy(open = true, unreadable = false) }
        act { it.start(clock()) }
    }

    /** 切回相机。 */
    fun close() {
        keep()
        _state.update { it.copy(open = false) }
    }

    /** 屏幕亮度刚被动过（下拉通知栏调了亮度，又回来）：重新量。 */
    fun relight() {
        if (_state.value.open) act { it.resume(clock()) }
    }

    fun again() = act { it.again(clock()) }

    /** 不测了，回去看上一个颜色；一个都没测过就回到相机。 */
    fun rest() {
        act { it.rest(clock()) }
        if (_state.value.color == null) close()
    }

    fun measureNow() = act { it.measureNow(clock()) }

    fun recalibrate() = act { it.recalibrate(clock()) }

    private inline fun act(block: (LampEngine) -> Unit) {
        engine?.let {
            block(it)
            publish()
        }
    }

    private fun publish() {
        val e = engine ?: return
        val old = _state.value
        val fresh = e.result?.takeIf { e.shots != old.shots }?.let(::reflectanceToRgb)
        if (fresh != null) {
            before = old.color
            pending = fresh
        }
        val voided = pending != null && e.shifted
        if (voided) pending = null
        _state.update {
            it.copy(
                step = e.step,
                lamp = e.lamp,
                wide = e.wide,
                calibrated = e.calibration != null,
                loose = e.loose,
                occupied = e.occupied,
                dim = e.dim,
                unreadable = it.unreadable && clock() - lastSample > TICK_MILLIS * 5,
                shifted = e.shifted,
                color = if (voided) before else fresh ?: it.color,
                shots = e.shots,
            )
        }
        if (e.step != LampStep.SHOW && e.step != LampStep.CHECK) keep()
        e.calibration?.takeIf { it !== saved }?.let {
            saved = it
            store.save(it)
        }
    }

    /** 颜色核对完了，记进历史。 */
    private fun keep() {
        pending?.let(onMeasured)
        pending = null
    }

    /** 从历史里点开一个颜色。 */
    fun show(color: Rgb) = _state.update { it.copy(color = color) }

    private companion object {
        const val TICK_MILLIS = 100L

        /** 这么久没有读数就告诉用户；传感器平时每 0.3 秒左右送来一批。 */
        const val SILENT_MILLIS = 4_000L
    }
}
