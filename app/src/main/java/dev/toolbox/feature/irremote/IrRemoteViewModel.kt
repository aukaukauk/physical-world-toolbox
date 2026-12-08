package dev.toolbox.feature.irremote

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.toolbox.core.ir.IrEncoder
import dev.toolbox.core.ir.IrKey
import dev.toolbox.core.ir.IrPattern
import dev.toolbox.core.ir.IrProfiles
import dev.toolbox.core.ir.IrProtocol
import dev.toolbox.core.ir.IrRemoteProfile
import dev.toolbox.core.ir.IrTransmitter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 码从哪来：内置键表、导入的遥控器文件、按协议填的自定义码、Pronto 码。顺序就是页面上来源切换的顺序。
 * 「导入」这一来源的状态和发射在 `feature/irlibrary` 的 ViewModel 里，这里只记住选的是它。
 */
enum class IrMode { REMOTE, LIBRARY, CUSTOM, PRONTO }

/**
 * 红外遥控的界面状态（纯数据，预览里直接构造）。派生的东西（面板布局、能不能发、解析结果）都由这些字段算出来。
 *
 * @property hasEmitter 本机有没有红外发射头。
 * @property carrierRanges 发射头公布的载波频段（Hz）；没有发射头或系统没公布时为空。
 * @property sendingKey 正在发的遥控器按键（面板上那一格闪一下）。
 * @property sending 正在发射（任何一种发法）。
 * @property failure 上一次发射失败时系统给的原因。
 * @property prontoRevision Pronto 文字被页面以外改了（填入示例）时加一，输入框据此重建。
 */
data class IrRemoteUiState(
    val hasEmitter: Boolean = true,
    val carrierRanges: List<IntRange> = emptyList(),
    val mode: IrMode = IrMode.REMOTE,
    val profileIndex: Int = 0,
    val custom: CustomCodeInput = CustomCodeInput(),
    val prontoText: String = "",
    val prontoRevision: Int = 0,
    val sendingKey: IrKey? = null,
    val sending: Boolean = false,
    val failure: String? = null,
) {
    val profile: IrRemoteProfile get() = IrProfiles.all[profileIndex.coerceIn(0, IrProfiles.all.lastIndex)]
    val layout: RemoteLayout by lazy { remoteLayout(profile) }
    val profileCarriers: List<Int> by lazy { profileCarriers(profile) }

    /** 当前键表发不出去的原因（按它用到的每个载波各看一次）；能发时为 null。 */
    val remoteBlock: SendBlock? by lazy {
        profile.keys.values.mapNotNull { encodeOrNull(it) }
            .distinctBy { it.carrierHz }
            .firstNotNullOfOrNull { planSend(it, hasEmitter, carrierRanges).second }
    }

    val customPattern: IrPattern? by lazy { custom.code?.let { encodeOrNull(it) } }
    val customPlan: Pair<SendPlan?, SendBlock?>? by lazy { customPattern?.let { planSend(it, hasEmitter, carrierRanges) } }

    val pronto: ProntoResult by lazy { checkPronto(prontoText) }
    val prontoPlan: Pair<SendPlan?, SendBlock?>? by lazy {
        (pronto as? ProntoResult.Ok)?.let { planSend(it.pattern, hasEmitter, carrierRanges) }
    }

    /** 自定义码 / Pronto 页的「发送」能不能点。 */
    val canSendOnce: Boolean
        get() = when (mode) {
            IrMode.REMOTE, IrMode.LIBRARY -> false
            IrMode.CUSTOM -> customPlan?.first != null
            IrMode.PRONTO -> prontoPlan?.first != null
        }
}

/**
 * 红外遥控。发射走 [IrTransmitter]（`TRANSMIT_IR` 是普通权限，不用运行时申请）。
 * 所有发射排进一个串行队列（[SerialQueue]），每次按下的时序见 [runPress]。
 * 页面离开、退到后台时页面调用 [stopAll]：停掉正在发的、清空排队的。
 */
class IrRemoteViewModel(context: Context) : ViewModel() {

    private val transmitter = IrTransmitter(context.applicationContext)

    private val _state = MutableStateFlow(
        IrRemoteUiState(hasEmitter = transmitter.hasEmitter, carrierRanges = transmitter.carrierRanges),
    )
    val state: StateFlow<IrRemoteUiState> = _state.asStateFlow()

    private class PressJob(val frames: PressFrames, val key: IrKey?, phase: PressPhase) {
        val phase = MutableStateFlow(phase)
    }

    /** 还按着的那一次按下；没有按着时为 null。 */
    private var held: PressJob? = null

    /** RC5 / RC6 的翻转位，每次新按下翻转。 */
    private var toggle = false

    private val queue = SerialQueue<PressJob>(viewModelScope) { run(it) }

    // ── 遥控器 ──

    /**
     * 手指落在某个键上：排进队列，首帧等手指的结果再发（见 [runPress]）。
     * 松手调 [releaseKey]（点一下也算），手势被页面滚动抢走调 [cancelKey]。
     */
    fun pressKey(key: IrKey) {
        endHeld(PressPhase.RELEASED)
        val s = _state.value
        val code = s.profile.keys[key] ?: return
        if (code.protocol.usesToggle()) toggle = !toggle
        val first = encodeOrNull(code, toggle) ?: return
        val repeat = runCatching { IrEncoder.repeat(code, toggle) }.getOrNull() ?: return
        val plan = planSend(first, s.hasEmitter, s.carrierRanges).first ?: return
        val frames = PressFrames(
            first = plan.pattern,
            repeat = repeat.copy(carrierHz = plan.pattern.carrierHz),
            dedicatedRepeat = code.protocol.hasDedicatedRepeat(),
        )
        val job = PressJob(frames, key, PressPhase.HELD)
        if (queue.offer(job)) held = job
    }

    /** 松手：还没发首帧就立即发一帧（点一下），已经在重发就停。 */
    fun releaseKey() = endHeld(PressPhase.RELEASED)

    /** 手势被页面滚动抢走：还没发首帧就一帧不发，已经在重发就停。 */
    fun cancelKey() = endHeld(PressPhase.CANCELLED)

    private fun endHeld(phase: PressPhase) {
        held?.phase?.value = phase
        held = null
    }

    /** 读屏的「双击激活」：按一下就松开。 */
    fun tapKey(key: IrKey) {
        pressKey(key)
        releaseKey()
    }

    fun nextProfile() {
        stopAll()
        _state.update { it.copy(profileIndex = (it.profileIndex + 1) % IrProfiles.all.size) }
    }

    // ── 自定义码 / Pronto ──

    fun selectMode(mode: IrMode) {
        if (mode == _state.value.mode) return
        stopAll()
        _state.update { it.copy(mode = mode, failure = null) }
    }

    fun selectProtocol(protocol: IrProtocol) = _state.update { it.copy(custom = it.custom.copy(protocol = protocol)) }

    fun selectBase(base: NumberBase) = _state.update { it.copy(custom = it.custom.withBase(base)) }

    fun setAddress(text: String) = _state.update { it.copy(custom = it.custom.copy(address = text)) }

    fun setCommand(text: String) = _state.update { it.copy(custom = it.custom.copy(command = text)) }

    fun setProntoText(text: String) = _state.update { it.copy(prontoText = text) }

    fun fillProntoSample() = _state.update { it.copy(prontoText = samplePronto(), prontoRevision = it.prontoRevision + 1) }

    /** 自定义码 / Pronto 页的「发送」：发一次（不重复）。 */
    fun sendOnce() {
        val s = _state.value
        val plan = when (s.mode) {
            IrMode.REMOTE, IrMode.LIBRARY -> null
            IrMode.CUSTOM -> {
                val code = s.custom.code ?: return
                if (code.protocol.usesToggle()) toggle = !toggle
                encodeOrNull(code, toggle)?.let { planSend(it, s.hasEmitter, s.carrierRanges).first }
            }
            IrMode.PRONTO -> s.prontoPlan?.first
        } ?: return
        queue.offer(PressJob(PressFrames(plan.pattern, plan.pattern, dedicatedRepeat = false), key = null, PressPhase.RELEASED))
    }

    private suspend fun run(job: PressJob) {
        var started = false
        try {
            runPress(
                frames = job.frames,
                phase = job.phase,
                nowMillis = SystemClock::uptimeMillis,
                transmit = {
                    // 真的开始发才亮键：被滚动取消的按下不闪
                    if (!started) {
                        started = true
                        _state.update { s -> s.copy(sending = true, sendingKey = job.key, failure = null) }
                    }
                    transmitter.transmit(it)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // 系统拒绝（载波不支持、发射头忙、厂商实现抛错）：记下原因，后面排队的照常发
            Log.w(TAG, "transmit failed", e)
            _state.update { it.copy(failure = e.message ?: e.javaClass.simpleName) }
        } finally {
            _state.update { it.copy(sending = false, sendingKey = null) }
        }
    }

    /** 停掉正在发的、清空排队的。离开页面、退到后台、换键表、换发法时调用。 */
    fun stopAll() {
        endHeld(PressPhase.CANCELLED)
        queue.cancelAll()
        _state.update { it.copy(sending = false, sendingKey = null) }
    }

    private companion object {
        const val TAG = "IrRemote"
    }
}
