package dev.toolbox.feature.friction

import androidx.annotation.StringRes
import dev.toolbox.R

/** 页面在哪一步。 */
enum class FrictionStage {
    /** 没在测。 */
    IDLE,

    /** 在抬板子，等它滑。 */
    LIFTING,
}

/**
 * 历史里的一次结果。
 *
 * @property number 本次打开页面以来的第几次。
 * @property kineticMu 动摩擦（参考）；没测出时为 null。
 */
data class FrictionRecord(
    val number: Int,
    val angleDeg: Double,
    val mu: Double,
    val kineticMu: Double? = null,
    val fast: Boolean = false,
    val manual: Boolean = false,
)

/** 最近一次抬高的结局。 */
sealed interface FrictionOutcome {
    data class Locked(val record: FrictionRecord) : FrictionOutcome

    data object TooSteep : FrictionOutcome

    data object NotFlat : FrictionOutcome
}

/**
 * 抬高中给界面的数：已经过了显示回差，直接格式化。
 *
 * @property mu 倾角对应的 tan θ（「现在滑就是这个数」）。
 */
data class FrictionLive(val angleDeg: Double, val mu: Double, val liftRate: Double?, val sliding: Boolean)

/** 一句带参数的界面文字：资源 id 和已经格式化好的参数。 */
data class FrictionText(@StringRes val res: Int, val args: List<String> = emptyList())

/**
 * 页面上由用户操作和检测事件推动的那部分状态。纯数据，每个操作返回新的一份；ViewModel 只负责 `update`。
 *
 * @property history 最新的在前，最多 [MAX_HISTORY] 条。
 * @property outcome 最近一次抬高的结局；开始新的一次、停止、清空时清掉。
 */
data class FrictionSession(
    val stage: FrictionStage = FrictionStage.IDLE,
    val history: List<FrictionRecord> = emptyList(),
    val outcome: FrictionOutcome? = null,
) {
    /** 主按钮：没在测时开始（清掉上一次的结局），抬高中停止。 */
    fun toggle(): FrictionSession = when (stage) {
        FrictionStage.IDLE -> copy(stage = FrictionStage.LIFTING, outcome = null)
        FrictionStage.LIFTING -> stop()
    }

    /** 停止（离开页面、退到后台时也调用）：抬高中就回到没在测，不留结局。 */
    fun stop(): FrictionSession = if (stage == FrictionStage.LIFTING) copy(stage = FrictionStage.IDLE, outcome = null) else this

    /** 清空历史；抬高中不清（按钮也换成了手动锁定）。 */
    fun clear(): FrictionSession = if (stage == FrictionStage.LIFTING) this else copy(history = emptyList(), outcome = null)

    /** 检测器报了事件：一次抬高只出一个结局，之后回到没在测。已经不在抬高中（刚停止）的事件不算。 */
    fun onEvent(event: SlipEvent): FrictionSession {
        if (stage != FrictionStage.LIFTING) return this
        val outcome = when (event) {
            is SlipEvent.Locked -> FrictionOutcome.Locked(
                FrictionRecord(
                    number = (history.firstOrNull()?.number ?: 0) + 1,
                    angleDeg = event.angleDeg,
                    mu = event.mu,
                    kineticMu = event.kineticMu,
                    fast = event.fast,
                    manual = event.manual,
                ),
            )
            SlipEvent.TooSteep -> FrictionOutcome.TooSteep
            SlipEvent.NotFlat -> FrictionOutcome.NotFlat
        }
        val newHistory = if (outcome is FrictionOutcome.Locked) (listOf(outcome.record) + history).take(MAX_HISTORY) else history
        return copy(stage = FrictionStage.IDLE, history = newHistory, outcome = outcome)
    }

    companion object {
        const val MAX_HISTORY = 50
    }
}

/**
 * 摩擦系数的界面状态。
 *
 * @property available 本机有加速度计。
 * @property live 抬高中的实时数；没在抬、或第一条读数还没来时为 null。
 * @property failure 抬高中加速度计读不到数。
 */
data class FrictionUiState(
    val available: Boolean = true,
    val stage: FrictionStage = FrictionStage.IDLE,
    val history: List<FrictionRecord> = emptyList(),
    val outcome: FrictionOutcome? = null,
    val live: FrictionLive? = null,
    val failure: Boolean = false,
    val sensitivity: Sensitivity = Sensitivity.MEDIUM,
) {
    val lifting: Boolean get() = stage == FrictionStage.LIFTING

    /**
     * 没在测时读数区、读数卡显示的那次结果：刚锁定的，或者（停止过、没有新结局时）历史里最近的一次。
     * 太陡、没放平时没有。
     */
    val shown: FrictionRecord?
        get() = when {
            lifting -> null
            outcome is FrictionOutcome.Locked -> outcome.record
            outcome == null -> history.firstOrNull()
            else -> null
        }

    /** 历史两条以上时的平均 μ。 */
    val average: Double?
        get() = if (history.size >= 2) FrictionMath.mean(history.map { it.mu }) else null

    /** 主按钮上的字。 */
    @StringRes
    fun primaryLabel(): Int = when {
        lifting -> R.string.friction_stop
        outcome is FrictionOutcome.Locked || outcome == FrictionOutcome.TooSteep -> R.string.friction_again
        else -> R.string.friction_start
    }

    /** 次按钮：抬高中是手动锁定，其余时候是清空。 */
    @StringRes
    fun secondaryLabel(): Int = if (lifting) R.string.friction_lock else R.string.friction_clear

    /** 手动锁定要先抬到能判的倾角；清空要有历史。 */
    fun secondaryEnabled(): Boolean =
        if (lifting) (live?.angleDeg ?: 0.0) >= SlipDetector.MIN_ANGLE_DEG else history.isNotEmpty()

    /** 读数区的状态标签。 */
    @StringRes
    fun statusLabel(): Int {
        if (lifting) {
            val l = live ?: return R.string.friction_status_starting
            return when {
                l.sliding -> R.string.friction_status_sliding
                l.angleDeg < SlipDetector.MIN_ANGLE_DEG -> R.string.friction_status_waiting
                else -> R.string.friction_status_lifting
            }
        }
        return when (outcome) {
            is FrictionOutcome.Locked -> R.string.friction_status_locked
            FrictionOutcome.TooSteep -> R.string.friction_status_too_steep
            FrictionOutcome.NotFlat -> R.string.friction_status_not_flat
            null -> if (history.isEmpty()) R.string.friction_status_idle else R.string.friction_status_last
        }
    }

    /** 主读数：抬高中是实时的 tan θ，没在测时是 [shown] 的 μ；都没有时为 null。 */
    fun heroValue(): String? = (if (lifting) live?.mu else shown?.mu)?.let(FrictionMath::formatMu)

    /** 倾角卡：抬高中是实时倾角，没在测时是那次结果的倾角。 */
    fun angleValue(): String? = (if (lifting) live?.angleDeg else shown?.angleDeg)?.let(FrictionMath::formatAngle)

    /** 抬升速度卡：只在抬高中有。 */
    fun rateValue(): String? = if (lifting) live?.liftRate?.let(FrictionMath::formatRate) else null

    /** 动摩擦卡：那次结果测出了才有。 */
    fun kineticValue(): String? = shown?.kineticMu?.let(FrictionMath::formatMu)

    /** 读数区下面的说明，可能是几句接在一起；滑动中没有。 */
    fun panelNotes(): List<FrictionText> {
        if (lifting) {
            val l = live ?: return emptyList()
            val rate = l.liftRate
            return when {
                l.sliding -> emptyList()
                l.angleDeg < SlipDetector.MIN_ANGLE_DEG || rate == null -> listOf(FrictionText(R.string.friction_hint_slowly))
                rate > SlipDetector.FAST_LIFT_DEG_S -> listOf(FrictionText(R.string.friction_hint_too_fast))
                else -> listOf(
                    FrictionText(R.string.friction_hint_lifting, listOf(FrictionMath.formatRate(rate))),
                    FrictionText(R.string.friction_hint_manual_how),
                )
            }
        }
        return when (val o = outcome) {
            is FrictionOutcome.Locked -> {
                val r = o.record
                if (r.manual) {
                    listOf(FrictionText(R.string.friction_hint_manual))
                } else {
                    listOfNotNull(
                        FrictionText(R.string.friction_hint_locked, listOf(FrictionMath.formatAngle(r.angleDeg))),
                        if (r.fast) FrictionText(R.string.friction_hint_fast) else null,
                    )
                }
            }
            FrictionOutcome.TooSteep -> listOf(FrictionText(R.string.friction_hint_too_steep))
            FrictionOutcome.NotFlat -> listOf(FrictionText(R.string.friction_hint_not_flat))
            null -> listOf(FrictionText(R.string.friction_hint_idle))
        }
    }
}
