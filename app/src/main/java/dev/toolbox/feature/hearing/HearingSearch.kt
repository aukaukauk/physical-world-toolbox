package dev.toolbox.feature.hearing

import dev.toolbox.core.fixed
import kotlin.math.exp

/** 一只耳朵（或双耳同时）测完的结果。 */
sealed interface HearingOutcome {
    /** 估出来的上限在最低的 8 kHz 以下。 */
    data object BelowFloor : HearingOutcome

    /** 能听到的上限约为 [hz]。[reachedCeiling] 为真表示到了测试上限：只能说「不低于 [hz]」。 */
    data class Limit(val hz: Int, val reachedCeiling: Boolean = false) : HearingOutcome
}

/** 一题的回答：选对了、选错了、说不知道。 */
enum class HearingReply { CORRECT, WRONG, UNSURE }

/** 答过的一题：放的频率和怎么答的。 */
data class HearingAnswer(val hz: Int, val reply: HearingReply)

/**
 * 二选一找听力上限（不可变，纯数据，每次作答返回新的一份）。
 *
 * 每题两段里只有一段有声音，选是哪一段，听不出可以说不知道。硬猜也有一半能蒙对，所以不能「答对就升、答错就降」：
 * 那样会一直往上飘。这里对每个可能的上限算出「给出这些答案的可能性有多大」（[HearingEstimate]），下一题放在上限
 * 有四成可能低于它的频率上（两种答案都有用，又不至于一直在猜），八成把握的范围窄到 [STOP_SPAN_HZ] 以内就结束，
 * 最多 [MAX_QUESTIONS] 题。模拟出来，听不出就说不知道的人一般十题左右、九成误差在 500 Hz 以内；
 * 每题都硬猜的人要二十多题、九成在 800 Hz 以内。
 *
 * @property answers 答过的每一题，按先后。
 * @property probeHz 现在要放的频率；结束后是最后一题的频率。
 * @property outcome 结束了才有。
 */
data class HearingSearch(
    val answers: List<HearingAnswer> = emptyList(),
    val probeHz: Int = FLOOR_HZ,
    val outcome: HearingOutcome? = null,
) {
    val finished: Boolean get() = outcome != null

    /** 工作区只记这个标记，不留问答列表。拷贝、恢复或回到旧题时会重新计算。 */
    internal val calculationKey = Any()

    /** 回答这一题。已经结束时原样返回。 */
    fun answer(reply: HearingReply): HearingSearch {
        if (finished) return this
        val all = answers + HearingAnswer(probeHz, reply)
        return HearingEstimate.advance(this, all)
    }

    internal fun decide(all: List<HearingAnswer>, estimate: HearingEstimate): HearingSearch {
        val sure = all.size >= MIN_QUESTIONS && estimate.quantile(0.9) - estimate.quantile(0.1) <= STOP_SPAN_HZ
        if (sure || all.size >= MAX_QUESTIONS) {
            val hz = estimate.quantile(0.5)
            return copy(
                answers = all,
                outcome = when {
                    hz < FLOOR_HZ -> HearingOutcome.BelowFloor
                    hz >= CEIL_HZ -> HearingOutcome.Limit(CEIL_HZ, reachedCeiling = true)
                    else -> HearingOutcome.Limit(hz)
                },
            )
        }
        return copy(answers = all, probeHz = estimate.quantile(PROBE_QUANTILE).coerceIn(FLOOR_HZ, CEIL_HZ))
    }

    companion object {
        /** 第一题从这里开始：绝大多数人听得见，先知道要听的是什么。 */
        const val FLOOR_HZ = 8_000

        /** 和声音发生器的上限一致。 */
        const val CEIL_HZ = 20_000
        const val MIN_QUESTIONS = 8
        const val MAX_QUESTIONS = 24
        const val STOP_SPAN_HZ = 800
        const val PROBE_QUANTILE = 0.4
    }
}

/**
 * 上限在各个频率上的可能性：[STEP_HZ] 一格，从比最低题低 1 kHz 到比最高题高 1 kHz（两头之外的人也要有地方落）。
 *
 * 开始时每一格一样可能，每答一题乘上「上限在这一格的人给出这个答案」的可能性。答对有多可信要看这个人听不出时
 * 是硬猜还是说不知道，这一点（[GUESSING]）和上限一起估：说过不知道的人，之后答对就更可能是真听见了。
 */
class HearingEstimate private constructor(private val weights: DoubleArray) {

    /** 上限不高于它的可能性达到 [q] 的那一格（Hz）。 */
    fun quantile(q: Double): Int {
        var sum = 0.0
        for (i in weights.indices) {
            sum += weights[i]
            if (sum >= q) return hzAt(i)
        }
        return hzAt(weights.lastIndex)
    }

    companion object {
        const val STEP_HZ = 100
        private const val LOW_HZ = HearingSearch.FLOOR_HZ - 1_000
        private const val HIGH_HZ = HearingSearch.CEIL_HZ + 1_000

        /** 听得见到听不见不是一刀切：频率差这么多时答对的可能性明显变化。 */
        private const val SLOPE_HZ = 200.0

        /** 听得见也会按错、说不知道的比例。留一点余地，失误一次不会把结果拉偏很多。 */
        private const val LAPSE = 0.03
        private const val HESITATE = 0.05

        /** 听不出时有多大比例会硬猜，和一开始觉得各有多可能：没说过不知道之前，当作基本都在猜。 */
        private val GUESSING = doubleArrayOf(0.04, 0.25, 0.5, 0.75, 0.98)
        private val GUESSING_PRIOR = doubleArrayOf(0.05, 0.05, 0.05, 0.05, 0.8)

        private fun hzAt(index: Int) = LOW_HZ + index * STEP_HZ

        /** 上限为 [limitHz]、听不出时有 [guessing] 的比例会硬猜的人，在 [hz] 这一题给出 [reply] 的可能性。 */
        fun chance(reply: HearingReply, hz: Int, limitHz: Int, guessing: Double): Double {
            return chance(reply, audibility(hz - limitHz), guessing)
        }

        private fun audibility(differenceHz: Int) = 1 / (1 + exp(differenceHz / SLOPE_HZ))

        private fun chance(reply: HearingReply, heard: Double, guessing: Double): Double {
            val lucky = (1 - heard) * guessing / 2
            return when (reply) {
                HearingReply.CORRECT -> heard * (1 - LAPSE - HESITATE) + lucky
                HearingReply.WRONG -> heard * LAPSE + lucky
                HearingReply.UNSURE -> heard * HESITATE + (1 - heard) * (1 - guessing)
            }
        }

        private const val COUNT = (HIGH_HZ - LOW_HZ) / STEP_HZ + 1
        private val initial = DoubleArray(COUNT * GUESSING.size) { GUESSING_PRIOR[it % GUESSING.size] }

        // 可能性只和两频率之差有关。同一题所有网格点、每种猜测比例的因子放成连续一段。
        // 正式题目都落在 100 Hz 的网格上，外部传来的非网格数据仍按原式计算。
        private val factors by lazy {
            val shifts = (HearingSearch.CEIL_HZ - HearingSearch.FLOOR_HZ) / STEP_HZ
            val heard = DoubleArray(COUNT + shifts) { audibility(HearingSearch.CEIL_HZ - hzAt(it)) }
            Array(HearingReply.entries.size) { r ->
                DoubleArray(heard.size * GUESSING.size) { at ->
                    chance(HearingReply.entries[r], heard[at / GUESSING.size], GUESSING[at % GUESSING.size])
                }
            }
        }

        private fun DoubleArray.include(answer: HearingAnswer) {
            val hz = answer.hz
            if (hz in HearingSearch.FLOOR_HZ..HearingSearch.CEIL_HZ && (HearingSearch.CEIL_HZ - hz) % STEP_HZ == 0) {
                val f = factors[answer.reply.ordinal]
                val base = (HearingSearch.CEIL_HZ - hz) / STEP_HZ * GUESSING.size
                for (i in indices) this[i] *= f[base + i]
            } else {
                for (i in indices) this[i] *= chance(answer.reply, hz, hzAt(i / GUESSING.size), GUESSING[i % GUESSING.size])
            }
        }

        /** 一次作答只多乘最后一题。不提前归一化，连浮点运算的次序也一样。 */
        private class Calculation {
            var lastKey: Any? = null
            val joint = initial.copyOf()
            val estimate = HearingEstimate(DoubleArray(COUNT))
        }

        private val local = ThreadLocal.withInitial { Calculation() }

        internal fun advance(current: HearingSearch, all: List<HearingAnswer>): HearingSearch {
            val work = checkNotNull(local.get())
            val continuing = work.lastKey === current.calculationKey
            work.lastKey = null
            if (continuing) {
                work.joint.include(all.last())
            } else {
                initial.copyInto(work.joint)
                for (answer in all) work.joint.include(answer)
            }
            fill(work.joint, work.estimate.weights)
            // 临时数组不随结果带出去，工作区也不持有问答记录。
            val next = current.decide(all, work.estimate)
            if (!next.finished) work.lastKey = next.calculationKey
            return next
        }

        fun of(answers: List<HearingAnswer>): HearingEstimate {
            val work = checkNotNull(local.get())
            work.lastKey = null
            initial.copyInto(work.joint)
            for (answer in answers) work.joint.include(answer)
            return HearingEstimate(DoubleArray(COUNT).also { fill(work.joint, it) })
        }

        private fun fill(values: DoubleArray, weights: DoubleArray) {
            weights.fill(0.0)
            for (i in weights.indices) {
                val base = i * GUESSING.size
                for (k in GUESSING.indices) weights[i] += values[base + k]
            }
            val total = weights.sum()
            for (i in weights.indices) weights[i] /= total
        }
    }
}

/** 频率、结果的显示文字。 */
object HearingFormat {

    /** 赫兹 → 千赫，一位小数：「15.5」「16.0」。题和结果都在 100 Hz 的格子上，写出来就是准的。 */
    fun khz(hz: Int): String = fixed(hz / 1000.0, 1)

    /** 结果的读数：「16.0」；到了测试上限是「≥ 20.0」；8 kHz 以下为 null（界面上是「—」）。 */
    fun outcome(outcome: HearingOutcome?): String? = when (outcome) {
        null, HearingOutcome.BelowFloor -> null
        is HearingOutcome.Limit -> if (outcome.reachedCeiling) "≥ ${khz(outcome.hz)}" else khz(outcome.hz)
    }
}
