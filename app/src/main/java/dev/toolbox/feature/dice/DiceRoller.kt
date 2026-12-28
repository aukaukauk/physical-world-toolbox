package dev.toolbox.feature.dice

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 把摇动事件和按钮变成「乱跳 → 越跳越慢 → 出结果」的节奏。乱跳和滚动各是 [scope] 里的一个协程，
 * 任何新的操作先取消正在进行的那个。所有方法都要在同一个线程（ViewModel 的主线程）上调。
 *
 * @param secureRandom 出结果用的随机数，`0 until bound` 均匀。正式运行时是 `SecureRandom::nextInt`。
 * @param animationRandom 乱跳的数用的随机数，只是动画，不影响结果。
 * @param onSettled 出结果那一刻调用（ViewModel 在这里设摇动的屏蔽期）。
 */
class DiceRoller(
    private val scope: CoroutineScope,
    private val secureRandom: (bound: Int) -> Int,
    private val animationRandom: (bound: Int) -> Int,
    private val onSettled: () -> Unit = {},
    initial: DiceSession = DiceSession(),
) {
    private val _session = MutableStateFlow(initial)
    val session: StateFlow<DiceSession> = _session.asStateFlow()

    // 不重放：没人收（页面在后台）时出的结果直接丢掉，回到前台不补一下触感
    private val _settled = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** 每出一次结果发一次，只给出结果那一刻正在收的人。 */
    val settled: SharedFlow<Unit> = _settled.asSharedFlow()

    private var job: Job? = null
    private var reducedMotion = false

    /** 系统开了「减少动态效果」：不乱跳、不滚，直接出结果。 */
    fun setReducedMotion(reduced: Boolean) {
        reducedMotion = reduced
    }

    fun onShake(event: ShakeEvent) {
        when (event) {
            ShakeEvent.Started -> startShaking()
            is ShakeEvent.Ended -> {
                // 换了种类、读数断了以后迟到的结束不算
                if (_session.value.phase == DicePhase.SHAKING) tumble(event.intensity, DiceMath.tumbleMillis(event.intensity))
            }
            ShakeEvent.Cancelled -> stopShaking()
        }
    }

    /** 「掷一次」按钮：固定滚最短的时间；正在摇、正在滚时从头再滚一次。 */
    fun rollNow() = tumble(null, DiceMath.MIN_TUMBLE_MILLIS)

    /** 读数停了（页面不可见、订阅结束）：正在摇的作废，滚动中的照常滚完。 */
    fun sensorStopped() = stopShaking()

    fun selectKind(kind: DieKind) {
        if (kind == _session.value.kind) return
        cancelJob()
        _session.update { it.withKind(kind) }
    }

    fun changeCount(delta: Int) {
        val current = _session.value
        val next = current.withCount(current.count + delta)
        if (next === current) return
        cancelJob()
        _session.value = next
    }

    fun clear() = _session.update { it.cleared() }

    private fun startShaking() {
        cancelJob()
        _session.update { it.shaking() }
        if (reducedMotion) return
        job = scope.launch {
            while (true) {
                scramble()
                delay(SHAKE_SCRAMBLE_MILLIS)
            }
        }
    }

    private fun stopShaking() {
        if (_session.value.phase != DicePhase.SHAKING) return
        cancelJob()
        _session.update { it.idle() }
    }

    private fun tumble(intensity: Float?, millis: Long) {
        cancelJob()
        if (reducedMotion) {
            _session.update { it.tumbling(intensity, null) }
            settle()
            return
        }
        _session.update { it.tumbling(intensity, millis) }
        val steps = DiceMath.tumbleSteps(millis)
        job = scope.launch {
            scramble()
            steps.forEachIndexed { index, step ->
                delay(step)
                if (index < steps.lastIndex) scramble()
            }
            job = null
            settle()
        }
    }

    /** 结果只从这里出，只用 [secureRandom]。 */
    private fun settle() {
        val s = _session.value
        val faces = DiceMath.roll(s.kind, s.effectiveCount, secureRandom).toList()
        _session.update { it.settled(faces) }
        onSettled()
        _settled.tryEmit(Unit)
    }

    /** 乱跳的数：普通随机数就够了，只是动画。 */
    private fun scramble() {
        val s = _session.value
        val faces = List(s.effectiveCount) { animationRandom(s.kind.sides) + 1 }
        _session.update { it.showing(faces) }
    }

    private fun cancelJob() {
        job?.cancel()
        job = null
    }

    companion object {
        /** 摇动中数字换得多快。 */
        const val SHAKE_SCRAMBLE_MILLIS = 80L
    }
}
