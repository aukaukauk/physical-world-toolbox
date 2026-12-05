package dev.toolbox.feature.jumprope

import androidx.annotation.StringRes
import dev.toolbox.R
import dev.toolbox.feature.steps.StepTracker

/** 一句带参数的界面文字：资源 id 和已经格式化好的参数。 */
data class JumpText(@StringRes val res: Int, val args: List<Any> = emptyList())

/**
 * 页面上由用户操作推动的那部分状态。纯数据，每个操作返回新的一份；ViewModel 只负责 `update`。
 *
 * 停止不清数：在口袋里误触到「停止」，点「继续」接着数。只有「清零」把数清掉，同时换一个新的 [epoch]，
 * 清零以前那一段还在路上的结果按 [epoch] 认出来丢掉。
 *
 * @property snapshot 最近一份计数结果；停止后继续显示这一份。
 */
data class JumpRopeSession(
    val counting: Boolean = false,
    val epoch: Int = 0,
    val snapshot: JumpSnapshot = JumpSnapshot.EMPTY,
) {
    /**
     * 主按钮：开始 / 继续 ↔ 停止。
     *
     * 继续时先把这一串的状态清掉：停下时留着的「在串里」要等订阅后第一条新读数才会被计数器判断为断了，
     * 在那之前界面会把旧的连跳和频率当成正在计数。停得不久、这一串其实还没断的，计数器下一份结果会把它接回来。
     */
    fun toggle(): JumpRopeSession =
        if (counting) {
            copy(counting = false)
        } else {
            copy(counting = true, snapshot = snapshot.copy(inRun = false, streak = 0, cadence = null))
        }

    /** 停止（离开页面、退到后台时也调用）；数留着。 */
    fun stop(): JumpRopeSession = if (counting) copy(counting = false) else this

    /** 计数中不能清零（按钮也是灰的）；没数过也不用清。 */
    val canClear: Boolean get() = !counting && snapshot.count > 0

    fun clear(): JumpRopeSession = if (canClear) copy(epoch = epoch + 1, snapshot = JumpSnapshot.EMPTY) else this

    /** 计数器出了新结果；清零以前那一段（[epoch] 对不上）的不算。 */
    fun onSnapshot(epoch: Int, snapshot: JumpSnapshot): JumpRopeSession =
        if (epoch != this.epoch || snapshot == this.snapshot) this else copy(snapshot = snapshot)
}

/**
 * 跳绳计数的界面状态。
 *
 * @property available 本机有加速度计。
 * @property failure 计数中加速度计读不到数。
 */
data class JumpRopeUiState(
    val available: Boolean = true,
    val counting: Boolean = false,
    val snapshot: JumpSnapshot = JumpSnapshot.EMPTY,
    val failure: Boolean = false,
    val sensitivity: Sensitivity = Sensitivity.MEDIUM,
) {
    /** 开始过、而且还有数（停止时没跳过一下等于没开始）。 */
    val started: Boolean get() = counting || snapshot.count > 0

    /** 主按钮上的字。 */
    @StringRes
    fun primaryLabel(): Int = when {
        counting -> R.string.jumprope_stop
        snapshot.count > 0 -> R.string.jumprope_resume
        else -> R.string.jumprope_start
    }

    /** 「清零」：不在计数而且有数时才可用。 */
    fun clearEnabled(): Boolean = !counting && snapshot.count > 0

    /** 读数区的状态标签。 */
    @StringRes
    fun statusLabel(): Int = when {
        counting && snapshot.inRun -> R.string.jumprope_status_counting
        counting -> R.string.jumprope_status_waiting
        snapshot.count > 0 -> R.string.jumprope_status_stopped
        else -> R.string.jumprope_status_idle
    }

    /** 读数区下面的一句说明。 */
    fun panelNote(): JumpText = when {
        counting && snapshot.inRun -> JumpText(R.string.jumprope_hint_counting, listOf(snapshot.streak, snapshot.best))
        // 停过一阵、这一串断了：前面的数还在，再连着跳 3 下接着数
        counting && snapshot.count > 0 -> JumpText(R.string.jumprope_hint_waiting_more)
        counting -> JumpText(R.string.jumprope_hint_waiting)
        snapshot.count > 0 -> JumpText(R.string.jumprope_hint_stopped, listOf(snapshot.count, snapshot.best))
        else -> JumpText(R.string.jumprope_hint_idle)
    }

    /** 主读数：次数；没开始时为 null（显示「—」）。 */
    fun heroValue(): String? = if (started) JumpRopeMath.formatCount(snapshot.count) else null

    /** 频率卡：当前这一串的频率；不在串里时为 null。 */
    fun cadenceValue(): String? = if (started) snapshot.cadence?.let(JumpRopeMath::formatCadence) else null

    /** 用时卡：只算连跳中的时间。 */
    fun durationValue(): String? = if (started) StepTracker.formatDuration(snapshot.activeNanos) else null

    /** 最多连跳卡。 */
    fun bestValue(): String? = if (started) JumpRopeMath.formatCount(snapshot.best) else null
}
