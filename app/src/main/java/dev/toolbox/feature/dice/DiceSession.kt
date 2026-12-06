package dev.toolbox.feature.dice

import androidx.annotation.StringRes
import dev.toolbox.R

/** 骰子这一页在哪一步。 */
enum class DicePhase {
    /** 等着摇或点按钮。 */
    IDLE,

    /** 正在摇：数字乱跳。 */
    SHAKING,

    /** 摇完或点了按钮：数字越跳越慢，停下才出结果。 */
    TUMBLING,

    /** 出了结果。 */
    SETTLED,
}

/**
 * 历史里的一次。
 *
 * @property number 本次打开（或上次清空）以来的第几次。
 */
data class DiceRoll(val number: Int, val kind: DieKind, val faces: List<Int>) {
    /** 历史这一行右边写什么：硬币是正面 / 反面，骰子是点数之和；没有点数时为 null。 */
    fun historyValue(): DiceValue? {
        if (faces.isEmpty()) return null
        return if (kind == DieKind.COIN) {
            DiceValue.Face(DiceUiState.coinFace(faces.first()))
        } else {
            DiceValue.Number(DiceMath.total(faces).toString())
        }
    }

    /** 几个骰子时，标签下面写各自的点数「4 + 2」；一个骰子、硬币时为 null。 */
    fun historyDetail(): String? = if (faces.size > 1) DiceMath.formatTerms(faces) else null
}

/** 一次结果的写法：要取字符串资源的（正面 / 反面），或者直接是数字。 */
sealed interface DiceValue {
    data class Face(@StringRes val res: Int) : DiceValue

    data class Number(val text: String) : DiceValue
}

/**
 * 由操作和摇动事件推动的那部分状态。纯数据，每个操作返回新的一份；[DiceRoller] 只负责按时间调用。
 *
 * @property count 选的个数；硬币时不用它（固定一个），换回骰子时还是原来的数。
 * @property faces 正在显示的点数：滚动中是乱跳的数，出结果后是结果；还没掷、刚换了种类时为 null。
 * @property history 最新的在前，最多 [MAX_HISTORY] 条。
 * @property rollCount 出了几次结果，清空时归零。
 * @property intensity 最近一次摇动的力度（m/s²）；点按钮掷的为 null。
 * @property tumbleMillis 最近一次滚了多久；减少动态效果时不滚，为 null。
 * @property resultNumber 最近一次结果是第几次（和历史里的编号一样）；还没出结果、换了种类或个数、清空以后为 null。
 */
data class DiceSession(
    val kind: DieKind = DieKind.D6,
    val count: Int = 1,
    val phase: DicePhase = DicePhase.IDLE,
    val faces: List<Int>? = null,
    val history: List<DiceRoll> = emptyList(),
    val rollCount: Int = 0,
    val intensity: Float? = null,
    val tumbleMillis: Long? = null,
    val resultNumber: Int? = null,
) {
    /** 这一次实际掷几个。 */
    val effectiveCount: Int get() = if (kind == DieKind.COIN) 1 else count

    fun shaking(): DiceSession = copy(phase = DicePhase.SHAKING)

    fun showing(faces: List<Int>): DiceSession = copy(faces = faces)

    fun tumbling(intensity: Float?, tumbleMillis: Long?): DiceSession =
        copy(phase = DicePhase.TUMBLING, intensity = intensity, tumbleMillis = tumbleMillis)

    /** 出结果：记进历史。 */
    fun settled(faces: List<Int>): DiceSession {
        val roll = DiceRoll(rollCount + 1, kind, faces)
        return copy(
            phase = DicePhase.SETTLED,
            faces = faces,
            history = (listOf(roll) + history).take(MAX_HISTORY),
            rollCount = rollCount + 1,
            resultNumber = roll.number,
        )
    }

    /** 摇到一半断了、换了种类或个数：回到等着摇，不留乱跳到一半的数。 */
    fun idle(): DiceSession = copy(phase = DicePhase.IDLE, faces = null, resultNumber = null)

    fun withKind(kind: DieKind): DiceSession = if (kind == this.kind) this else copy(kind = kind).idle()

    fun withCount(count: Int): DiceSession {
        if (this.kind == DieKind.COIN) return this
        val clamped = count.coerceIn(1, DiceMath.MAX_COUNT)
        return if (clamped == this.count) this else copy(count = clamped).idle()
    }

    /**
     * 清空历史和次数；正在滚的照常滚完。读数区的结果留着，但不再带第几次：
     * 已掷归零了，编号对不上；而且清空后下一次又是第 1 次，要是还带着，点数一样时念的话也一样。
     */
    fun cleared(): DiceSession = copy(history = emptyList(), rollCount = 0, resultNumber = null)

    companion object {
        const val MAX_HISTORY = 50
    }
}

/** 读数区下面那句说明。 */
sealed interface DiceNote {
    /** 一句固定的文字。 */
    data class Text(@StringRes val res: Int) : DiceNote

    /** 几个骰子各自的点数，「4 + 2 + 6」。 */
    data class Terms(val text: String) : DiceNote

    /** 一个骰子或硬币：写它的名字（「D6」「硬币」）。 */
    data class KindName(val kind: DieKind) : DiceNote
}

/**
 * 骰子页面的状态。
 *
 * @property available 本机有加速度计。
 * @property sensorFailed 加速度计读不到数：只能点按钮，面板不换。
 * @property resultNumber 见 [DiceSession.resultNumber]。
 */
data class DiceUiState(
    val available: Boolean = true,
    val kind: DieKind = DieKind.D6,
    val count: Int = 1,
    val phase: DicePhase = DicePhase.IDLE,
    val faces: List<Int>? = null,
    val history: List<DiceRoll> = emptyList(),
    val rollCount: Int = 0,
    val intensity: Float? = null,
    val tumbleMillis: Long? = null,
    val sensorFailed: Boolean = false,
    val resultNumber: Int? = null,
) {
    /** 数字正在乱跳（摇动中或滚动中）。 */
    val rolling: Boolean get() = phase == DicePhase.SHAKING || phase == DicePhase.TUMBLING

    val isCoin: Boolean get() = kind == DieKind.COIN

    /** 步进器显示的个数：硬币固定一个。 */
    val shownCount: Int get() = if (isCoin) 1 else count

    val canDecreaseCount: Boolean get() = !isCoin && count > 1

    val canIncreaseCount: Boolean get() = !isCoin && count < DiceMath.MAX_COUNT

    @StringRes
    fun statusLabel(): Int = when (phase) {
        DicePhase.IDLE -> if (sensorFailed) R.string.dice_status_tap else R.string.dice_status_idle
        DicePhase.SHAKING -> R.string.dice_status_shaking
        DicePhase.TUMBLING -> R.string.dice_status_tumbling
        DicePhase.SETTLED -> R.string.dice_status_result
    }

    /**
     * 读屏念结果时前面带的「第几次」；没在显示结果、清空后还留着上一个结果时为 null。
     * 同样的点数连着出（硬币约一半的时候）念的话也不一样，读屏才会再念一遍：
     * 减少动态效果时不经过「滚动中」，只靠结果本身变。
     */
    fun spokenNumber(): Int? = if (phase == DicePhase.SETTLED && !faces.isNullOrEmpty()) resultNumber else null

    fun note(): DiceNote {
        val f = faces
        return when (phase) {
            DicePhase.IDLE -> DiceNote.Text(if (sensorFailed) R.string.dice_hint_tap_only else R.string.dice_hint_idle)
            DicePhase.SHAKING -> DiceNote.Text(R.string.dice_hint_idle)
            DicePhase.TUMBLING -> DiceNote.Text(R.string.dice_hint_tumbling)
            DicePhase.SETTLED ->
                if (f != null && f.size > 1) DiceNote.Terms(DiceMath.formatTerms(f)) else DiceNote.KindName(kind)
        }
    }

    companion object {
        /** 硬币朝上那一面的名字。 */
        @StringRes
        fun coinFace(face: Int): Int = if (face == DiceMath.HEADS) R.string.dice_heads else R.string.dice_tails

        fun from(session: DiceSession, available: Boolean, sensorFailed: Boolean) = DiceUiState(
            available = available,
            kind = session.kind,
            count = session.count,
            phase = session.phase,
            faces = session.faces,
            history = session.history,
            rollCount = session.rollCount,
            intensity = session.intensity,
            tumbleMillis = session.tumbleMillis,
            sensorFailed = sensorFailed,
            resultNumber = session.resultNumber,
        )
    }
}
