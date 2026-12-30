package dev.toolbox.feature.dice

/**
 * 盘里的一颗。
 *
 * @property face 点数；刚放上来还没掷过时为 null。
 * @property held 点过它，掷的时候留着不动。
 */
data class TrayDie(val id: Int, val kind: DieKind, val face: Int? = null, val held: Boolean = false)

/**
 * 掷出去的一把。掷出去时点数还没定：随机数要现采，采好了才 [decided]，骰子一直滚到那时候。
 *
 * @property number 第几把，用来认出是不是新的一把。
 * @property dice 这一把掷的是哪几颗，键是 [TrayDie.id]。
 * @property angle 往哪个方向甩（弧度，y 向下）；为 null 时随便挑一个朝上的方向。
 * @property strength 用多大的力，1 是点按钮。
 */
data class DiceThrow(
    val number: Int,
    val dice: Map<Int, DieKind>,
    val angle: Float? = null,
    val strength: Float = 1f,
    val decided: Boolean = false,
)

/**
 * 撤回时要回到的样子。
 *
 * @property modifier 加减的数，只有清空时才记：平时它有自己的加减键，不跟着撤。
 */
data class DiceStep(val dice: List<TrayDie>, val lastThrow: DiceThrow?, val modifier: Int? = null)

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
 * @property throws 一共掷过几把。撤回以后不往回数，下一把的编号才不会和撤掉的撞。
 * @property past 能撤回的每一步，最近的在最后。
 */
data class DiceUiState(
    val dice: List<TrayDie> = emptyList(),
    val modifier: Int = 0,
    val pick: DicePick = DicePick.SUM,
    val phase: DicePhase = DicePhase.RESTING,
    val lastThrow: DiceThrow? = null,
    private val nextId: Int = dice.size,
    private val throws: Int = 0,
    private val past: List<DiceStep> = emptyList(),
) {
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

    val canUndo: Boolean get() = past.isNotEmpty()

    /** 盘面动画只需留住还能撤回到的位置。跳过的掷骰、清空和一次去掉多颗，不能按编号大小猜。 */
    internal fun canRestoreThrow(number: Int): Boolean =
        (lastThrow?.number ?: 0) == number || past.any { (it.lastThrow?.number ?: 0) == number }

    internal fun canRestoreDie(id: Int): Boolean =
        dice.any { it.id == id } || past.any { step -> step.dice.any { it.id == id } }

    val canAdd: Boolean get() = dice.size < DiceMath.MAX_DICE

    fun count(kind: DieKind): Int = dice.count { it.kind == kind }

    fun add(kind: DieKind): DiceUiState =
        if (canAdd) noted().copy(dice = dice + TrayDie(nextId, kind), nextId = nextId + 1) else this

    fun remove(id: Int): DiceUiState = if (dice.none { it.id == id }) this else noted().copy(dice = dice.filter { it.id != id })

    /** 点一颗骰子：留住，再点一下放开。没有点数的留不住，滚着的时候点不了。 */
    fun toggleHeld(id: Int): DiceUiState =
        if (phase != DicePhase.RESTING) this else copy(dice = dice.map { if (it.id == id && it.face != null) it.copy(held = !it.held) else it })

    fun changeModifier(delta: Int): DiceUiState =
        copy(modifier = (modifier + delta).coerceIn(-DiceMath.MAX_MODIFIER, DiceMath.MAX_MODIFIER))

    fun cleared(): DiceUiState =
        if (!canClear) this else noted(modifier).copy(dice = emptyList(), modifier = 0, phase = DicePhase.RESTING)

    /** 把现在的样子记下来，能撤回到这里。 */
    private fun noted(modifier: Int? = null) = copy(past = (past + DiceStep(dice, lastThrow, modifier)).takeLast(MAX_STEPS))

    /**
     * 退一步：加、拿掉、清空、掷都算一步，留住和放开不算。滚着、摇着的时候也能退，直接停在上一步的样子。
     */
    fun undone(): DiceUiState {
        val step = past.lastOrNull() ?: return this
        val now = dice.associateBy { it.id }
        return copy(
            // 点数没变的那几颗，留没留住按现在的算
            dice = step.dice.map { old -> now[old.id]?.takeIf { it.face == old.face } ?: old },
            modifier = step.modifier ?: modifier,
            lastThrow = step.lastThrow,
            // 退掉的是滚着的时候加、拿掉的，那一把还没定，接着滚
            phase = if (step.lastThrow?.decided == false) DicePhase.ROLLING else DicePhase.RESTING,
            past = past.dropLast(1),
        )
    }

    fun shaking(): DiceUiState = if (canRoll) copy(phase = DicePhase.SHAKING) else this

    /** 摇到一半断了：回到停着，点数还是原来的。摇之前那一把还没定的，接着滚。 */
    fun shakeCancelled(): DiceUiState = when {
        phase != DicePhase.SHAKING -> this
        undecided -> copy(phase = DicePhase.ROLLING)
        else -> copy(phase = DicePhase.RESTING)
    }

    private val undecided: Boolean get() = lastThrow?.decided == false

    /** 掷出去：没留住的都滚起来，点数等 [decided]。 */
    fun thrown(angle: Float?, strength: Float): DiceUiState {
        if (!canRoll) return this
        // 还没停就又掷了一把：中间那把没看见结果，撤回时跳过它
        val unseen = phase == DicePhase.ROLLING || (phase == DicePhase.SHAKING && undecided)
        return forgotten().let { if (unseen) it else it.noted() }.copy(
            phase = DicePhase.ROLLING,
            lastThrow = DiceThrow(throws + 1, dice.filter { !it.held }.associate { it.id to it.kind }, angle, strength),
            throws = throws + 1,
        )
    }

    /** 上一把还没定就不要了：当它没掷过，不然撤回到它那儿就一直等着一个不会来的点数。 */
    private fun forgotten(): DiceUiState {
        if (!undecided) return this
        val number = lastThrow?.number
        val before = past.lastOrNull { it.lastThrow?.number != number }?.lastThrow
        return copy(lastThrow = before, past = past.map { if (it.lastThrow?.number == number) it.copy(lastThrow = before) else it })
    }

    /** 随机数采好了：这一把掷的每颗换新点数。没有在等点数的时不算。 */
    fun decided(random: (bound: Int) -> Int): DiceUiState {
        val order = lastThrow?.takeIf { !it.decided } ?: return this
        val faces = order.dice.mapValues { (_, kind) -> DiceMath.roll(kind, random) }
        fun List<TrayDie>.turned() = map { die -> faces[die.id]?.let { die.copy(face = it) } ?: die }
        val done = order.copy(decided = true)
        return copy(
            dice = dice.turned(),
            lastThrow = done,
            // 滚着的时候加、拿掉过：撤回到那一步时也是这一把的点数
            past = past.map { if (it.lastThrow?.number == order.number) it.copy(dice = it.dice.turned(), lastThrow = done) else it },
        )
    }

    /** 第 [number] 把停住了；早就换了新的一把时不算。 */
    fun stopped(number: Int): DiceUiState =
        if (phase == DicePhase.ROLLING && lastThrow?.number == number && !undecided) copy(phase = DicePhase.RESTING) else this

    /** 每种几颗，存起来下次打开还是这些。 */
    fun savedDice(): String = DieKind.entries.joinToString(",") { count(it).toString() }

    companion object {
        /** 最多能连着退这么多步。 */
        const val MAX_STEPS = 50

        /** 从 [savedDice] 读回来；认不出来时放两颗六面骰。 */
        fun restore(saved: String?, modifier: Int, pick: DicePick): DiceUiState {
            val counts = saved?.split(',')?.map { it.toIntOrNull()?.takeIf { n -> n >= 0 } }
            val kinds = if (counts != null && counts.size == DieKind.entries.size && null !in counts) {
                DieKind.entries.flatMapIndexed { i, kind -> List(minOf(counts[i] ?: 0, DiceMath.MAX_DICE)) { kind } }
            } else {
                listOf(DieKind.D6, DieKind.D6)
            }
            val start = DiceUiState(pick = pick, modifier = modifier.coerceIn(-DiceMath.MAX_MODIFIER, DiceMath.MAX_MODIFIER))
            return kinds.fold(start) { state, kind -> state.add(kind) }.copy(past = emptyList())
        }
    }
}
