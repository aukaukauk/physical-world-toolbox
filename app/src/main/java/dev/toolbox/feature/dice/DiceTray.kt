package dev.toolbox.feature.dice

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toolbox.ui.components.DragHeading
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.theme.SmoothCornerCovers
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageSettled
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * 盘：骰子在里面滚、撞、停住。点一颗留住，长按拿掉，手指一甩顺着那个方向掷。
 *
 * 位置和姿势只在绘制时读，滚动时不重组，只重画盘；停着的时候一帧也不画。
 * 盘的底色和主读数区的圆角也在这里画：骰子会滚到边上，按圆角裁切的话每一帧都要重做一张蒙版，所以画成方的，
 * 再用页面底色盖住四个角（[SmoothCornerCovers]）。
 *
 * @param topInset 上面给结果留多高，骰子不停在那里（飞过去可以）。
 * @param onStopped 第几把看着停住了。
 */
@Composable
internal fun DiceTray(
    state: DiceUiState,
    topInset: Dp,
    onToggleHeld: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onFling: (angle: Float, strength: Float) -> Unit,
    onStopped: (Int) -> Unit,
    modifier: Modifier = Modifier,
) = BoxWithConstraints(modifier) {
    val density = LocalDensity.current
    val reduced = ToolboxTheme.motion.reduced
    val palette = rememberDicePalette()
    val painter = rememberDicePainter()
    val width = constraints.maxWidth.toFloat()
    val height = constraints.maxHeight.toFloat()
    val stopped by rememberUpdatedState(onStopped)
    val tray = remember(width, height, density) {
        with(density) { DiceTrayState(width, height, topInset.toPx(), LARGEST.toPx()) }.also { it.start(state) }
    }
    LaunchedEffect(tray, state, reduced) { tray.follow(state, reduced) { stopped(it) } }
    val settled = rememberPageSettled()
    LaunchedEffect(tray, settled) {
        // 第一次算路线时代码还没编译好，会慢；页面展开完先空跑一次，不和转场抢
        snapshotFlow { settled.value }.first { it }
        withContext(Dispatchers.Default) { tray.warmUp() }
    }
    LaunchedEffect(tray, tray.awake) {
        if (!tray.awake) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (tray.awake) withFrameNanos { now ->
            tray.advance(min((now - last) / 1e9f, LONGEST_FRAME)) { stopped(it) }
            last = now
        }
    }
    val toggle by rememberUpdatedState(onToggleHeld)
    val remove by rememberUpdatedState(onRemove)
    val fling by rememberUpdatedState(onFling)
    val panel = ToolboxTheme.shapes.panel
    val outside = ToolboxTheme.colors.background
    val corners = remember { SmoothCornerCovers() }
    LiveCanvas(
        Modifier
            .fillMaxSize()
            .pointerInput(tray) {
                detectTapGestures(
                    onLongPress = { at -> tray.dieAt(at, 24.dp.toPx())?.let(remove) },
                    onTap = { at -> tray.dieAt(at, 24.dp.toPx())?.let(toggle) },
                )
            }
            .pointerInput(tray) {
                val tracker = VelocityTracker()
                val heading = DragHeading(this)
                detectDragGestures(
                    orientationLock = null,
                    onDragStart = { down, start, _ ->
                        tracker.resetTracking()
                        heading.start(start.position - down.position)
                    },
                    onDragEnd = { up ->
                        // 抬手也算进去：停住了再松手就不投
                        tracker.addPointerInputChange(up)
                        val v = tracker.calculateVelocity()
                        val speed = hypot(v.x, v.y) / density.density
                        // 急停时测出来的速度可能是反的，不往反方向投
                        if (speed > FLING_DP && heading.agrees(Offset(v.x, v.y))) fling(atan2(v.y, v.x), speed / FLING_DP_AT_ONE)
                    },
                    onDrag = { change, _ ->
                        tracker.addPointerInputChange(change)
                        heading.move(change.positionChangeIgnoreConsumed())
                        change.consume()
                    },
                )
            },
        bleed = 0.dp,
    ) {
        tray.frame
        clipRect {
            drawRect(palette.container)
            for (piece in tray.drawOrder()) with(painter) {
                die(
                    shape = piece.kind.shape,
                    pose = piece.body.pose,
                    at = Offset(piece.body.x, piece.body.y),
                    radius = tray.radius * (0.6f + 0.4f * piece.shown),
                    skin = palette.skin(piece.held, piece.faded),
                    lift = piece.body.lift,
                    alpha = piece.shown,
                    shadow = palette.deep,
                    pips = piece.kind == DieKind.D6,
                    mark = { DiceMath.mark(piece.kind, it) },
                )
            }
        }
        corners.draw(this, panel, outside)
    }
}

/** 盘里画着的一颗。 */
internal class TrayPiece(val dieId: Int, val kind: DieKind, val body: MovingDie, var number: Int, val yaw: Float) {
    /** 露出来多少：新放上的从 0 到 1，拿掉的从 1 到 0。 */
    var shown = 1f
    var leaving = false

    /** 留住的颜色变到几成；目标是 [holdGoal]。 */
    var held = 0f
    var holdGoal = 0f

    /** 不算进结果的淡下去几成；目标是 [fadeGoal]。 */
    var faded = 0f
    var fadeGoal = 0f

    fun rest(): Quat = Solid.of(kind.shape).rest(number, yaw)
}

/** 盘里的骰子现在什么样。[frame] 每变一次重画一次。 */
internal class DiceTrayState(
    private val width: Float,
    private val height: Float,
    private val topInset: Float,
    private val largest: Float,
    private val random: Random = Random.Default,
) {
    private class Flying(val pieces: List<TrayPiece>, val flight: DiceFlight, val number: Int?) {
        val moving = pieces.filterIndexed { i, _ -> flight.paths[i] != null }
        var seconds = 0f
        var told = number == null
    }

    /** 掷出去了，点数还没定，滚着等。[dice] 是掷的哪几颗。 */
    private class Rolling(val dice: Set<Int>, val strength: Float) {
        /** 从开始算停到哪儿起，又滚了多久。 */
        var since = 0f
    }

    /** 撤回一把：每颗从现在的地方挪回掷之前的地方，边挪边翻回原来那一面。 */
    private class Returning(val pieces: List<TrayPiece>, val from: List<MovingDie>, val to: List<MovingDie>) {
        var seconds = 0f

        fun place(done: Float) = pieces.forEachIndexed { i, p ->
            val a = from[i]
            val b = to[i]
            p.body.x = a.x + (b.x - a.x) * done
            p.body.y = a.y + (b.y - a.y) * done
            p.body.lift = a.lift * (1 - done)
            p.body.pose = if (done >= 1f) b.pose else (b.pose * a.pose.inverse()).part(done) * a.pose
        }
    }

    val pieces = ArrayList<TrayPiece>()

    var frame by mutableIntStateOf(0)
        private set

    /** 有东西在动，要一帧帧往下走。 */
    var awake by mutableStateOf(false)
        private set

    var radius = largest
        private set
    private var radiusGoal = largest
    private var flying: Flying? = null
    private var shaking = false
    private var rolling: Rolling? = null

    /** 第几把已经滚起来了、第几把已经在往点数上停了。 */
    private var launched = 0
    private var landed = 0
    private var returning: Returning? = null

    /** 盘里现在摆着的是第几把的结果，0 是还没掷过。 */
    private var shownThrow = 0

    /** 每一把停下时骰子都在哪儿，撤回时照着摆回去；键是第几把。 */
    private val layouts = HashMap<Int, Map<Int, Offset>>()

    /** 拿掉的骰子原来在哪儿，撤回时放回去。 */
    private val left = HashMap<Int, Offset>()

    private val TrayPiece.spot get() = Offset(body.x, body.y)

    /** 骰子要离开现在的位置了，先记下来。半路上的不记：那不是谁停下来的位置。 */
    private fun keepLayout() {
        if (flying == null && returning == null && rolling == null) layouts[shownThrow] = pieces.filter { !it.leaving }.associate { it.dieId to it.spot }
    }

    private fun table() = Tabletop(
        left = radiusGoal * 1.15f,
        top = topInset + radiusGoal * 1.45f,
        right = width - radiusGoal * 1.15f,
        bottom = height - radiusGoal * 0.75f,
        radius = radiusGoal,
    )

    private fun fit() {
        radiusGoal = DiceMotion.radius(width, height - topInset, pieces.count { !it.leaving }, largest)
    }

    /** 刚打开：直接摆好，没有动画。正滚到一半换了方向的，当作已经停了。 */
    fun start(state: DiceUiState) {
        pieces.clear()
        state.dice.forEach { addPiece(it) }
        fit()
        radius = radiusGoal
        val table = table()
        DiceMotion.spread(pieces.size, table).forEachIndexed { i, (x, y) ->
            pieces[i].body.x = x
            pieces[i].body.y = y
        }
        val bodies = pieces.map { it.body }
        repeat(SETTLE_AT_ONCE) { DiceMotion.settle(bodies, table, 1f / 60) }
        mark(state)
        shownThrow = state.lastThrow?.number ?: 0
        pieces.forEach {
            it.held = it.holdGoal
            it.faded = it.fadeGoal
        }
    }

    private fun addPiece(die: TrayDie): TrayPiece {
        val number = die.face ?: die.kind.sides
        // 四面骰歪多了，正对着人的就不是同一面了
        val yaw = (random.nextFloat() - 0.5f) * (if (die.kind == DieKind.D4) MAX_YAW / 2 else MAX_YAW)
        return TrayPiece(die.id, die.kind, MovingDie(0f, 0f, Solid.of(die.kind.shape).rest(number, yaw)), number, yaw).also { pieces += it }
    }

    private fun mark(state: DiceUiState) {
        val counted = state.counted
        val byId = state.dice.withIndex().associate { (i, d) -> d.id to (d.held to counted[i]) }
        pieces.forEach { p ->
            val (held, counts) = byId[p.dieId] ?: return@forEach
            p.holdGoal = if (held) 1f else 0f
            p.fadeGoal = if (counts) 0f else 1f
        }
    }

    /** 跟上新的状态。 */
    suspend fun follow(state: DiceUiState, reduced: Boolean, onStopped: (Int) -> Unit) {
        val ids = state.dice.mapTo(HashSet()) { it.id }
        pieces.forEach {
            if (it.dieId !in ids && !it.leaving) left[it.dieId] = it.spot
            it.leaving = it.dieId !in ids
        }
        val have = pieces.mapTo(HashSet()) { it.dieId }
        state.dice.filter { it.id !in have }.forEach { die ->
            val p = addPiece(die)
            fit()
            val placed = pieces.filter { it !== p && !it.leaving }
            val back = left.remove(p.dieId)
            val (x, y) = back?.let { it.x to it.y } ?: DiceMotion.freeSpot(placed.map { it.body }, table())
            p.body.x = x
            p.body.y = y
            if (!reduced) {
                p.shown = 0f
                p.body.lift = DROP_FROM
            }
        }
        fit()
        mark(state)
        awake = true

        val wasShaking = shaking
        shaking = state.phase == DicePhase.SHAKING && !reduced
        if (shaking) {
            if (!wasShaking) keepLayout()
            flying = null
            returning = null
        }
        if (state.phase != DicePhase.ROLLING) rolling = null
        val order = state.lastThrow
        val resting = state.phase == DicePhase.RESTING
        if (resting && (order?.number ?: 0) != shownThrow) {
            goBack(state, reduced)
        } else if (state.phase == DicePhase.ROLLING && order != null) {
            // 摇断了、撤回了清空，也会回到还没定的那一把：重新滚起来
            if (order.number != launched || (!order.decided && rolling == null)) {
                if (!wasShaking) keepLayout()
                shownThrow = order.number
                launch(order, reduced)
                launched = order.number
            }
            if (order.decided && order.number != landed) {
                val moving = pieces.filter { !it.leaving && it.dieId in order.dice }
                turnTo(state)
                land(moving, order.strength, order.number, reduced)
                landed = order.number
                if (reduced) onStopped(order.number)
            }
        } else if (wasShaking && resting) {
            // 摇到一半断了：落回原来的点数
            turnTo(state)
            val moving = pieces.filter { !it.leaving && it.holdGoal == 0f }
            throwNow(moving.mapTo(HashSet()) { it.dieId }, anyAngle(), CANCELLED_STRENGTH)
            land(moving, CANCELLED_STRENGTH, null, reduced)
        } else if (resting && flying == null && returning == null) {
            // 滚着的时候清空又撤回来的：点数定了，但没滚到那一面
            val stale = pieces.filter { !it.leaving && state.dice.first { d -> d.id == it.dieId }.face.let { f -> f != null && f != it.number } }
            turnTo(state)
            stale.forEach { it.body.pose = it.rest() }
        }
        if (reduced) finishNow()
        // 一次清掉一批，既不每帧扫描，也不保留已被撤回上限淘汰的旧位置。
        if (layouts.size > 2 * DiceUiState.MAX_STEPS) layouts.keys.removeAll { !state.canRestoreThrow(it) }
        if (left.size > 2 * DiceUiState.MAX_STEPS) left.keys.removeAll { !state.canRestoreDie(it) }
    }

    /** 每颗要停在哪一面，照着 [state] 来。 */
    private fun turnTo(state: DiceUiState) {
        val faces = state.dice.associate { it.id to it.face }
        pieces.forEach { p -> faces[p.dieId]?.let { p.number = it } }
    }

    /** 滚起来，等点数。「减少动态效果」时原地等。 */
    private fun launch(order: DiceThrow, reduced: Boolean) {
        returning = null
        flying = null
        if (reduced) return
        rolling = Rolling(order.dice.keys, order.strength)
        throwNow(order.dice.keys, order.angle ?: anyAngle(), order.strength)
        awake = true
    }

    private fun throwNow(dice: Set<Int>, angle: Float, strength: Float) {
        val all = pieces.filter { !it.leaving }
        DiceMotion.launch(all.map { it.body }, all.map { it.dieId in dice }, table(), angle, strength, random)
    }

    /** 撤回了一把（可能一下退了好几步）：点数和位置都回到那时候。 */
    private fun goBack(state: DiceUiState, reduced: Boolean) {
        flying = null
        rolling = null
        shownThrow = state.lastThrow?.number ?: 0
        val spots = layouts[shownThrow].orEmpty()
        val dice = state.dice.associateBy { it.id }
        val all = pieces.filter { !it.leaving }
        val to = all.map { p ->
            val die = dice.getValue(p.dieId)
            p.number = die.face ?: p.kind.sides
            val spot = spots[p.dieId] ?: p.spot
            MovingDie(spot.x, spot.y, p.rest())
        }
        returning = Returning(all, all.map { it.body.copy() }, to)
        if (reduced) returning?.place(1f)
    }

    /** 点按钮、摇完：往上方随便偏一点甩，不总是一个样。 */
    private fun anyAngle() = -PI.toFloat() / 2 + (random.nextFloat() - 0.5f) * 2.4f

    /** 从现在的位置和速度滚到停，每颗停在自己的点数上。 */
    private suspend fun land(moving: List<TrayPiece>, strength: Float, number: Int?, reduced: Boolean) {
        if (reduced) {
            rolling = null
            moving.forEach { it.body.pose = it.rest() }
            return
        }
        val all = pieces.filter { !it.leaving }
        val bodies = all.map { it.body.copy() }
        val targets = all.map { if (it in moving) it.rest() else null }
        val table = table()
        rolling?.since = 0f
        val flight = withContext(Dispatchers.Default) { DiceMotion.land(bodies, targets, table, strength) }
        // 算的这几毫秒里骰子还在滚，从它们现在滚到的地方接上
        flying = Flying(all, flight, number).also { it.seconds = rolling?.since ?: 0f }
        rolling = null
        awake = true
    }

    /** 「减少动态效果」：不滚，全部直接到位。 */
    private fun finishNow() {
        flying = null
        returning = null
        pieces.removeAll { it.leaving }
        pieces.forEach {
            it.shown = 1f
            it.held = it.holdGoal
            it.faded = it.fadeGoal
            it.body.lift = 0f
        }
        radius = radiusGoal
        val table = table()
        val bodies = pieces.map { it.body }
        repeat(SETTLE_AT_ONCE) { DiceMotion.settle(bodies, table, 1f / 60) }
        awake = false
        frame++
    }

    fun warmUp() {
        SolidShape.entries.forEach { Solid.of(it) }
        val table = table()
        val bodies = List(4) { MovingDie(table.left, table.top, Quat.Identity) }
        repeat(3) { DiceMotion.plan(bodies, bodies.map { Quat.Identity }, table, 1f, 1f, Random(it)) }
    }

    // 这几份暂存只在主线程的一帧内使用，不交给异步的落点规划。
    private val bodies = ArrayList<MovingDie>(DiceMath.MAX_DICE)
    private val moving = ArrayList<Boolean>(DiceMath.MAX_DICE)
    private val sorted = ArrayList<TrayPiece>(DiceMath.MAX_DICE)

    /** 往前走 [seconds]。 */
    fun advance(seconds: Float, onStopped: (Int) -> Unit) {
        val fade = seconds / FADE_SECONDS
        var changing = false
        fun ease(from: Float, to: Float): Float {
            if (from == to) return to
            changing = true
            return if (from < to) min(to, from + fade) else max(to, from - fade)
        }
        pieces.forEach { p ->
            p.shown = ease(p.shown, if (p.leaving) 0f else 1f)
            p.held = ease(p.held, p.holdGoal)
            p.faded = ease(p.faded, p.fadeGoal)
        }
        pieces.removeAll { it.leaving && it.shown == 0f }
        if (radius != radiusGoal) {
            val next = radius + (radiusGoal - radius) * min(1f, seconds * RADIUS_PER_SECOND)
            radius = if (kotlin.math.abs(next - radiusGoal) < 0.2f) radiusGoal else next
            changing = true
        }

        val table = table()
        val now = flying
        val back = returning
        val inFlight = (now?.moving ?: back?.pieces).orEmpty()
        if (back != null) {
            back.seconds += seconds
            val t = min(1f, back.seconds / RETURN_SECONDS)
            back.place(t * t * (3 - 2 * t))
            if (t >= 1f) returning = null
            changing = true
        }
        if (now != null) {
            now.seconds += seconds
            now.pieces.forEachIndexed { i, p -> now.flight.paths[i]?.place(p.body, now.seconds) }
            if (!now.told && now.seconds >= now.flight.settledSeconds) {
                now.told = true
                now.number?.let(onStopped)
            }
            if (now.seconds >= now.flight.seconds) flying = null
            changing = true
        }
        val roll = rolling?.takeIf { now == null }
        if (roll != null) {
            roll.since += seconds
            bodies.clear()
            moving.clear()
            for (i in pieces.indices) {
                val p = pieces[i]
                if (p.leaving) continue
                bodies.add(p.body)
                moving.add(p.dieId in roll.dice)
            }
            DiceMotion.roll(bodies, moving, table, roll.strength, seconds)
            changing = true
        }
        val rattle = shaking && now == null
        bodies.clear()
        moving.clear()
        for (i in pieces.indices) {
            val p = pieces[i]
            if (p in inFlight || (roll != null && p.dieId in roll.dice)) continue
            if (!rattle && p.leaving) continue
            bodies.add(p.body)
            if (rattle) moving.add(p.holdGoal == 0f && !p.leaving)
        }
        if (rattle) {
            DiceMotion.rattle(bodies, moving, table, seconds, random)
            changing = true
        } else if (bodies.isNotEmpty() && DiceMotion.settle(bodies, table, seconds)) {
            changing = true
        }
        frame++
        awake = changing
    }

    /** 离人近的（靠下的）后画。相同高度按原来的次序。返回值只在本帧绘制时有效。 */
    fun drawOrder(): List<TrayPiece> {
        sorted.clear()
        for (i in pieces.indices) {
            val p = pieces[i]
            var at = i
            while (at > 0 && sorted[at - 1].body.y.compareTo(p.body.y) > 0) at--
            sorted.add(at, p)
        }
        return sorted
    }

    /** 手指点中的是哪颗；[reach] 是最小的触摸半径。 */
    fun dieAt(at: Offset, reach: Float): Int? {
        val limit = max(radius * 1.1f, reach)
        var best = Float.POSITIVE_INFINITY
        var id: Int? = null
        for (i in pieces.indices) {
            val p = pieces[i]
            if (p.leaving) continue
            val d = hypot(p.body.x - at.x, p.body.y - radius * 0.42f - at.y)
            if (d <= limit && d < best) {
                best = d
                id = p.dieId
            }
        }
        return id
    }

    private companion object {
        /** 数字最多歪这么多（弧度），左右各一半。 */
        const val MAX_YAW = 0.3f

        /** 新放上来的从多高落下（以半径为单位）。 */
        const val DROP_FROM = 1.6f
        const val FADE_SECONDS = 0.15f
        const val RETURN_SECONDS = 0.32f
        const val RADIUS_PER_SECOND = 14f
        const val CANCELLED_STRENGTH = 0.6f
        const val SETTLE_AT_ONCE = 90
    }
}

/** 只有一两颗时骰子最大画多大（半径）。 */
private val LARGEST = 72.dp

/** 掉帧时一次最多走这么久，不让骰子跳过去。 */
private const val LONGEST_FRAME = 1f / 20

/** 甩得比这个快（dp 每秒）才算掷；这么快时力度是 1。 */
private const val FLING_DP = 350f
private const val FLING_DP_AT_ONE = 1600f
