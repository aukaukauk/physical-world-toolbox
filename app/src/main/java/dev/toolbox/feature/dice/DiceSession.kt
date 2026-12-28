package dev.toolbox.feature.dice

/**
 * 盘里的一颗。
 *
 * @property face 点数；刚放上来还没掷过时为 null。
 * @property held 点过它，掷的时候留着不动。
 */
data class TrayDie(val id: Int, val kind: DieKind, val face: Int? = null, val held: Boolean = false)

/**
 * 掷出去的一把。点数在这一刻就定了，动画只负责滚到那一面。
 *
 * @property number 第几把，用来认出是不是新的一把。
 * @property angle 往哪个方向甩（弧度，y 向下）；为 null 时随便挑一个朝上的方向。
 * @property strength 用多大的力，1 是点按钮。
 */
data class DiceThrow(val number: Int, val angle: Float? = null, val strength: Float = 1f)

/** 骰子这一页在哪一步。 */
enum class DicePhase {
    /** 停着：有结果，或者还没掷。 */
    RESTING,

    /** 正在摇，骰子在盘里乱撞。 */
    SHAKING,

    /** 掷出去了，还没停。 */
    ROLLING,
}

/**
 * 骰子页的状态。纯数据，每个操作返回新的一份。
 *
 * @property lastThrow 最近掷的一把；还没掷过时为 null。
 */
data class DiceUiState(
    val dice: List<TrayDie> = emptyList(),
    val modifier: Int = 0,
    val pick: DicePick = DicePick.SUM,
    val phase: DicePhase = DicePhase.RESTING,
    val lastThrow: DiceThrow? = null,
    private val nextId: Int = dice.size,
) {
    private val pieces: Int get() = dice.sumOf { it.kind.pieces }

    /** 结果；还没掷、正在滚、刚放上一颗还没掷的时为 null。 */
    val total: Int?
        get() {
            if (phase != DicePhase.RESTING) return null
            val faces = dice.map { it.face ?: return null }
            return DiceMath.total(faces, pick, modifier)
        }

    /** 每颗算不算进结果；没有结果时都算。 */
    val counted: List<Boolean>
        get() = if (total == null) dice.map { true } else DiceMath.counted(dice.mapNotNull { it.face }, pick)

    val anyHeld: Boolean get() = dice.any { it.held }

    /** 有没有能掷的：盘是空的、每颗都留着时没有。 */
    val canRoll: Boolean get() = dice.any { !it.held }

    val canClear: Boolean get() = dice.isNotEmpty() || modifier != 0

    fun canAdd(kind: DieKind): Boolean = pieces + kind.pieces <= DiceMath.MAX_PIECES

    fun count(kind: DieKind): Int = dice.count { it.kind == kind }

    fun add(kind: DieKind): DiceUiState =
        if (canAdd(kind)) copy(dice = dice + TrayDie(nextId, kind), nextId = nextId + 1) else this

    fun remove(id: Int): DiceUiState = copy(dice = dice.filter { it.id != id })

    /** 点一颗骰子：留住，再点一下放开。没有点数的留不住，滚着的时候点不了。 */
    fun toggleHeld(id: Int): DiceUiState =
        if (phase != DicePhase.RESTING) this else copy(dice = dice.map { if (it.id == id && it.face != null) it.copy(held = !it.held) else it })

    fun changeModifier(delta: Int): DiceUiState =
        copy(modifier = (modifier + delta).coerceIn(-DiceMath.MAX_MODIFIER, DiceMath.MAX_MODIFIER))

    fun cleared(): DiceUiState = copy(dice = emptyList(), modifier = 0, phase = DicePhase.RESTING)

    fun shaking(): DiceUiState = if (canRoll) copy(phase = DicePhase.SHAKING) else this

    /** 摇到一半断了：回到停着，点数还是原来的。 */
    fun shakeCancelled(): DiceUiState = if (phase == DicePhase.SHAKING) copy(phase = DicePhase.RESTING) else this

    /** 掷出去：没留住的每颗换新点数。 */
    fun thrown(angle: Float?, strength: Float, random: (bound: Int) -> Int): DiceUiState {
        if (!canRoll) return this
        return copy(
            dice = dice.map { if (it.held) it else it.copy(face = DiceMath.roll(it.kind, random)) },
            phase = DicePhase.ROLLING,
            lastThrow = DiceThrow((lastThrow?.number ?: 0) + 1, angle, strength),
        )
    }

    /** 第 [number] 把停住了；早就换了新的一把时不算。 */
    fun stopped(number: Int): DiceUiState =
        if (phase == DicePhase.ROLLING && lastThrow?.number == number) copy(phase = DicePhase.RESTING) else this

    /** 每种几颗，存起来下次打开还是这些。 */
    fun savedDice(): String = DieKind.entries.joinToString(",") { count(it).toString() }

    companion object {
        /** 从 [savedDice] 读回来；认不出来时放两颗六面骰。 */
        fun restore(saved: String?, modifier: Int, pick: DicePick): DiceUiState {
            val counts = saved?.split(',')?.map { it.toIntOrNull()?.takeIf { n -> n >= 0 } }
            val kinds = if (counts != null && counts.size == DieKind.entries.size && null !in counts) {
                DieKind.entries.flatMapIndexed { i, kind -> List(minOf(counts[i] ?: 0, DiceMath.MAX_PIECES)) { kind } }
            } else {
                listOf(DieKind.D6, DieKind.D6)
            }
            val start = DiceUiState(pick = pick, modifier = modifier.coerceIn(-DiceMath.MAX_MODIFIER, DiceMath.MAX_MODIFIER))
            return kinds.fold(start) { state, kind -> state.add(kind) }
        }
    }
}
