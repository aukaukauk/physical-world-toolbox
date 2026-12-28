package dev.toolbox.feature.dice

/** 骰子种类和面数。顺序和字符串数组 `dice_kinds`、`dice_kind_descriptions` 一一对应。 */
enum class DieKind(val sides: Int) {
    D4(4),
    D6(6),
    D8(8),
    D10(10),
    D12(12),
    D20(20),

    /** 百面骰：两颗十面骰，一颗管十位、一颗管个位；两颗都是 0 算 100。 */
    D100(100),
    ;

    /** 盘里画成几颗。 */
    val pieces: Int get() = if (this == D100) 2 else 1

    internal val shape: SolidShape
        get() = when (this) {
            D4 -> SolidShape.D4
            D6 -> SolidShape.D6
            D8 -> SolidShape.D8
            D10, D100 -> SolidShape.D10
            D12 -> SolidShape.D12
            D20 -> SolidShape.D20
        }
}

/** 几颗的点数怎么算成一个数。 */
enum class DicePick { SUM, HIGHEST, LOWEST }

/** 骰子的点数和写法。都是纯函数，不碰 Android。 */
object DiceMath {
    /** 盘里最多放几颗（百面骰算两颗）。 */
    const val MAX_PIECES = 12

    /** 加减的数最大到多少。 */
    const val MAX_MODIFIER = 99

    /** 摇得最猛时比点按钮多用多少力。 */
    const val MAX_STRENGTH = 1.5f

    /** 摇动力度每多 1 m/s² 多用多少力。 */
    private const val STRENGTH_PER_UNIT = 0.03f

    /**
     * 掷一颗：`random(面数) + 1`。
     *
     * [random] 必须在 `0 until bound` 里均匀取值；正式运行时传 `SecureRandom::nextInt`（它自己保证无偏，
     * 这里不再取模）。传感器读数不参与，摇得多猛都不影响每一面的概率。
     */
    fun roll(kind: DieKind, random: (bound: Int) -> Int): Int = random(kind.sides) + 1

    /** 摇完以后用多大的力掷出去：[ShakeDetector.SHAKE_ON] 时和点按钮一样。 */
    fun strength(intensity: Float): Float =
        (1f + (intensity - ShakeDetector.SHAKE_ON) * STRENGTH_PER_UNIT).coerceIn(1f, MAX_STRENGTH)

    /** 盘里第 [piece] 颗朝上的是几号面。百面骰的 0 写在 10 号面上。 */
    fun pieceNumber(kind: DieKind, face: Int, piece: Int): Int {
        if (kind != DieKind.D100) return face
        val digit = if (piece == 0) face / 10 % 10 else face % 10
        return if (digit == 0) 10 else digit
    }

    /** 盘里第 [piece] 颗的 [number] 号面上写什么。6 和 9 倒过来分不清，后面带一点。 */
    fun mark(kind: DieKind, piece: Int, number: Int): String = when {
        kind == DieKind.D100 && piece == 0 -> "${number % 10}0"
        kind == DieKind.D100 -> dotted(number % 10)
        kind.sides >= 9 -> dotted(number)
        else -> number.toString()
    }

    private fun dotted(number: Int) = if (number == 6 || number == 9) "$number." else number.toString()

    /** 算出来的数：先按 [pick] 取，再加 [modifier]；一颗都没有时为 null。 */
    fun total(faces: List<Int>, pick: DicePick, modifier: Int): Int? {
        if (faces.isEmpty()) return null
        val base = when (pick) {
            DicePick.SUM -> faces.sum()
            DicePick.HIGHEST -> faces.max()
            DicePick.LOWEST -> faces.min()
        }
        return base + modifier
    }

    /** 算进结果的是哪几颗；取最高、最低时一样大的只算第一颗。 */
    fun counted(faces: List<Int>, pick: DicePick): List<Boolean> = when (pick) {
        DicePick.SUM -> faces.map { true }
        DicePick.HIGHEST -> faces.indexOf(faces.maxOrNull()).let { best -> List(faces.size) { it == best } }
        DicePick.LOWEST -> faces.indexOf(faces.minOrNull()).let { best -> List(faces.size) { it == best } }
    }

    /** 盘里有什么：「2d6 + d8 + 4」。 */
    fun formula(kinds: List<DieKind>, modifier: Int): String {
        val terms = DieKind.entries.mapNotNull { kind ->
            val n = kinds.count { it == kind }
            val name = if (kind == DieKind.D100) "d%" else "d${kind.sides}"
            if (n == 0) null else if (n == 1) name else "$n$name"
        }
        val dice = terms.joinToString(" + ")
        return when {
            terms.isEmpty() || modifier == 0 -> dice
            modifier > 0 -> "$dice + $modifier"
            else -> "$dice $MINUS ${-modifier}"
        }
    }

    /** 加减的数：「+4」「0」「−2」。 */
    fun formatModifier(modifier: Int): String = when {
        modifier > 0 -> "+$modifier"
        modifier < 0 -> "$MINUS${-modifier}"
        else -> "0"
    }

    /** 结果可能是负的（「d4 − 10」）。 */
    fun formatTotal(total: Int): String = if (total < 0) "$MINUS${-total}" else total.toString()

    private const val MINUS = '\u2212'
}
