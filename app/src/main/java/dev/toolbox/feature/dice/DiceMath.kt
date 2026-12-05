package dev.toolbox.feature.dice

import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * 骰子种类和面数。顺序和字符串数组 `dice_kinds` 一一对应，界面按下标取名字。
 * 硬币按两面算：1 是正面，2 是反面。
 */
enum class DieKind(val sides: Int) {
    COIN(2),
    D4(4),
    D6(6),
    D8(8),
    D10(10),
    D12(12),
    D20(20),
    D100(100),
}

/** 骰子的出结果、滚动节奏和格式化。都是纯函数，不碰 Android。 */
object DiceMath {
    /** 标准重力加速度（m/s²），把摇动力度换成 g 用。 */
    const val G = 9.80665

    /** 一次最多掷几个。 */
    const val MAX_COUNT = 6

    /** 点按钮掷、摇得最轻时滚多久（毫秒）。 */
    const val MIN_TUMBLE_MILLIS = 600L

    /** 摇得再猛也只滚这么久（毫秒）。 */
    const val MAX_TUMBLE_MILLIS = 3000L

    /** 摇动力度每多 1 m/s² 多滚这么久（毫秒）。 */
    private const val TUMBLE_MILLIS_PER_UNIT = 120.0

    /** 滚动时第一次换面的间隔，之后每次乘 [TUMBLE_GROWTH]，最长 [TUMBLE_MAX_STEP_MILLIS]（毫秒）。 */
    const val TUMBLE_FIRST_STEP_MILLIS = 50L
    private const val TUMBLE_GROWTH = 1.25
    const val TUMBLE_MAX_STEP_MILLIS = 400L

    /** 硬币朝上的是正面。 */
    const val HEADS = 1

    /**
     * 掷 [count] 个 [kind]：每个是 `random(面数) + 1`。
     *
     * [random] 必须在 `0 until bound` 里均匀取值；正式运行时传 `SecureRandom::nextInt`（它自己保证无偏，
     * 这里不再取模）。传感器读数不参与，摇得多猛都不影响每一面的概率。
     */
    fun roll(kind: DieKind, count: Int, random: (bound: Int) -> Int): IntArray =
        IntArray(count) { random(kind.sides) + 1 }

    /**
     * 摇完以后滚多久（毫秒）：力度 [ShakeDetector.SHAKE_ON] 时最短，每多 1 m/s² 多 120 ms，夹在 0.6–3 秒。
     *
     * @param intensity 这次摇动的力度（m/s²），见 [ShakeEvent.Ended.intensity]。
     */
    fun tumbleMillis(intensity: Float): Long {
        val raw = MIN_TUMBLE_MILLIS + TUMBLE_MILLIS_PER_UNIT * (intensity - ShakeDetector.SHAKE_ON)
        return raw.roundToLong().coerceIn(MIN_TUMBLE_MILLIS, MAX_TUMBLE_MILLIS)
    }

    /**
     * 滚动中每一段的时长（毫秒），合起来正好是 [total]：从 [TUMBLE_FIRST_STEP_MILLIS] 起每段乘 1.25，
     * 最长 [TUMBLE_MAX_STEP_MILLIS]，数字越跳越慢。凑不满一整段的余数并进最后一段，
     * 所以最后一段可能比前一段长，但不会出现最后一下只闪几毫秒。每段末尾换一次面，最后一段末尾出结果。
     */
    fun tumbleSteps(total: Long): List<Long> {
        if (total <= 0) return emptyList()
        val steps = ArrayList<Long>()
        var sum = 0L
        var next = TUMBLE_FIRST_STEP_MILLIS.toDouble()
        while (true) {
            val step = min(next.roundToLong(), TUMBLE_MAX_STEP_MILLIS)
            if (sum + step > total) break
            steps += step
            sum += step
            next *= TUMBLE_GROWTH
        }
        val rest = total - sum
        if (rest > 0) {
            if (steps.isEmpty()) steps += rest else steps[steps.lastIndex] = steps.last() + rest
        }
        return steps
    }

    /** 点数之和。 */
    fun total(faces: List<Int>): Int = faces.sum()

    /** 各个骰子的点数「4 + 2 + 6」；一个时只有那个数。 */
    fun formatTerms(faces: List<Int>): String = faces.joinToString(" + ")

    /** 历史里的写法：多个「4 + 2 = 6」，一个只写点数。 */
    fun formatSum(faces: List<Int>): String =
        if (faces.size <= 1) total(faces).toString() else "${formatTerms(faces)} = ${total(faces)}"

    /** 摇动力度（m/s²）换成 g，一位小数。 */
    fun formatIntensityG(intensity: Float): String = String.format(Locale.ROOT, "%.1f", intensity / G)

    /** 滚动时长，秒，一位小数。 */
    fun formatSeconds(millis: Long): String = String.format(Locale.ROOT, "%.1f", millis / 1000.0)
}
