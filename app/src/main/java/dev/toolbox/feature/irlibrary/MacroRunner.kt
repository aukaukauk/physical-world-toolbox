package dev.toolbox.feature.irlibrary

import dev.toolbox.core.ir.IrPattern
import dev.toolbox.feature.irremote.ceilMillis
import kotlinx.coroutines.delay
import java.util.Locale

// 宏：同一个遥控器里的几个键排成一串，一次发完。展开和时序都是纯函数，时间由调用方给。

/** 一个宏最多几步。 */
const val MAX_MACRO_STEPS = 16

/** 一个遥控器最多几个宏。 */
const val MAX_MACROS_PER_REMOTE = 10

/** 一步最多连发几次。 */
const val MAX_STEP_TIMES = 20

/** 宏名最多几个字。 */
const val MAX_MACRO_NAME = 20

/**
 * 每步发完等多久的档位（毫秒）。没有 0：原始码的末段常常是亮，两段之间不留静默会连成一个信号。
 */
val GAP_LADDER_MILLIS: List<Long> = listOf(300, 500, 1_000, 2_000, 3_000, 5_000, 8_000, 10_000)

/** 新加的一步默认等 500 毫秒。 */
const val DEFAULT_GAP_INDEX = 1

/** 同一步连发几次时，每两次之间固定等多久。 */
const val REPEAT_GAP_MILLIS = 200L

/** 展开后的一发：发什么、发完等多久。 */
data class MacroShot(val pattern: IrPattern, val waitAfterMillis: Long)

sealed interface MacroPlan {
    data class Ready(val shots: List<MacroShot>) : MacroPlan {
        /** 预计时长：各发的波形时长（向上取整到毫秒）加上中间的等待。 */
        val estimatedMillis: Long get() = shots.sumOf { ceilMillis(it.pattern.totalMicros) + it.waitAfterMillis }
    }

    /** 第 [stepIndex] 步（从 0 数）发不了，整个宏不能执行。 */
    data class Blocked(val stepIndex: Int) : MacroPlan
}

/**
 * 把宏展开成一串发射。[shotFor] 按信号下标给出这一发的波形（发不了给 null）；每一发都调一次，
 * 所以 RC5 / RC6 的翻转位可以在里面每发翻一次。同一步连发之间等 [REPEAT_GAP_MILLIS]，步与步之间等这一步的等待，
 * 最后一发后面不等。
 */
fun planMacro(steps: List<MacroStep>, shotFor: (signalIndex: Int) -> IrPattern?): MacroPlan {
    val shots = mutableListOf<MacroShot>()
    steps.forEachIndexed { i, step ->
        repeat(step.times) { n ->
            val pattern = shotFor(step.signalIndex) ?: return MacroPlan.Blocked(i)
            val wait = if (n < step.times - 1) REPEAT_GAP_MILLIS else step.gapMillis
            shots += MacroShot(pattern, wait)
        }
    }
    if (shots.isNotEmpty()) shots[shots.lastIndex] = shots.last().copy(waitAfterMillis = 0)
    return MacroPlan.Ready(shots)
}

/**
 * 逐个发射再等待。每发之前回报这是第几发（从 0 数）。取消靠协程取消（发到一半的那一段系统会发完）；
 * [transmit] 抛的异常原样抛出。
 */
suspend fun runSequence(shots: List<MacroShot>, transmit: suspend (IrPattern) -> Unit, onProgress: (index: Int) -> Unit) {
    for ((i, shot) in shots.withIndex()) {
        onProgress(i)
        transmit(shot.pattern)
        if (shot.waitAfterMillis > 0) delay(shot.waitAfterMillis)
    }
}

/** 等待时长写成秒：300 →「0.3」，1000 →「1」。 */
fun formatGapSeconds(millis: Long): String =
    if (millis % 1000 == 0L) (millis / 1000).toString() else String.format(Locale.ROOT, "%.1f", millis / 1000.0)

/** 宏的预计时长写成秒，一位小数，向上取到 0.1 秒：1030 →「1.1」。 */
fun formatEstimateSeconds(millis: Long): String {
    val tenths = (millis.coerceAtLeast(0) + 99) / 100
    return String.format(Locale.ROOT, "%d.%d", tenths / 10, tenths % 10)
}

/**
 * 正在编辑的宏。只能往后加、撤销最后一步；次数和等待只改最后一步。
 */
data class MacroDraft(val name: String = "", val steps: List<MacroStep> = emptyList()) {
    val canAdd: Boolean get() = steps.size < MAX_MACRO_STEPS
    val canSave: Boolean get() = name.isNotBlank() && steps.isNotEmpty()
    val last: MacroStep? get() = steps.lastOrNull()
    val lastGapIndex: Int get() = last?.let { GAP_LADDER_MILLIS.indexOf(it.gapMillis) }?.takeIf { it >= 0 } ?: DEFAULT_GAP_INDEX

    fun withName(text: String): MacroDraft = copy(name = text.take(MAX_MACRO_NAME))

    fun add(signalIndex: Int): MacroDraft =
        if (!canAdd) this else copy(steps = steps + MacroStep(signalIndex, 1, GAP_LADDER_MILLIS[DEFAULT_GAP_INDEX]))

    fun undo(): MacroDraft = copy(steps = steps.dropLast(1))

    /** 最后一步多发（[up]）或少发一次，夹在 1 到 [MAX_STEP_TIMES]。 */
    fun stepTimes(up: Boolean): MacroDraft {
        val step = last ?: return this
        val next = (step.times + if (up) 1 else -1).coerceIn(1, MAX_STEP_TIMES)
        return replaceLast(step.copy(times = next))
    }

    /** 最后一步发完多等（[up]）或少等一档，到头不动。 */
    fun stepGap(up: Boolean): MacroDraft {
        val step = last ?: return this
        val next = (lastGapIndex + if (up) 1 else -1).coerceIn(GAP_LADDER_MILLIS.indices)
        return replaceLast(step.copy(gapMillis = GAP_LADDER_MILLIS[next]))
    }

    private fun replaceLast(step: MacroStep) = copy(steps = steps.dropLast(1) + step)

    /** 存成宏；不能保存时为 null。 */
    fun toMacro(remoteId: String): Macro? = if (canSave) Macro(name.trim(), remoteId, steps) else null
}
