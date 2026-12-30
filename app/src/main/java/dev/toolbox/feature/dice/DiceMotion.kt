package dev.toolbox.feature.dice

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** 桌面：骰子落点能到的范围（像素）和骰子的半径。 */
internal data class Tabletop(val left: Float, val top: Float, val right: Float, val bottom: Float, val radius: Float) {
    /** 掷出去的基准速度（像素每秒）。骰子大、能滚的地方小时慢一点，不然一直在两边来回撞。 */
    val speed: Float get() = (right - left) * SPEED_PER_ROOM + radius * SPEED_PER_RADIUS

    private companion object {
        const val SPEED_PER_ROOM = 4.8f
        const val SPEED_PER_RADIUS = 3.6f
    }
}

/**
 * 桌面上一颗骰子现在的样子。
 *
 * @property x 落点（像素），也就是骰子中心正下方的桌面。
 * @property lift 离桌面多高，以半径为单位。
 */
internal class MovingDie(var x: Float, var y: Float, var pose: Quat, var lift: Float = 0f) {
    // 只在同一物理子步内用。避免每个子步为每颗骰子再建一个坐标对。
    internal var beforeX = x
    internal var beforeY = y
    var vx = 0f
    var vy = 0f
    var vLift = 0f

    fun copy() = MovingDie(x, y, pose, lift).also {
        it.vx = vx
        it.vy = vy
        it.vLift = vLift
    }
}

/** 掷出去以后一颗骰子的整段路线，每秒 [DiceMotion.SAMPLES_PER_SECOND] 个点。 */
internal class DiePath(private val spots: FloatArray, private val poses: Array<Quat>) {
    val lastIndex: Int get() = poses.lastIndex

    /** 把 [die] 放到第 [seconds] 秒的地方。 */
    fun place(die: MovingDie, seconds: Float) {
        val at = (seconds * DiceMotion.SAMPLES_PER_SECOND).coerceIn(0f, lastIndex.toFloat())
        val i = min(at.toInt(), max(lastIndex - 1, 0))
        val j = min(i + 1, lastIndex)
        val f = at - i
        die.x = mix(0, i, j, f)
        die.y = mix(1, i, j, f)
        die.lift = mix(2, i, j, f)
        val a = poses[i]
        val b = poses[j]
        die.pose = if (f == 0f) a else (b * a.inverse()).part(f) * a
        die.vx = 0f
        die.vy = 0f
        die.vLift = 0f
    }

    fun x(i: Int) = spots[i * 3]
    fun y(i: Int) = spots[i * 3 + 1]
    fun lift(i: Int) = spots[i * 3 + 2]
    fun pose(i: Int) = poses[i]

    private fun mix(field: Int, i: Int, j: Int, f: Float) = spots[i * 3 + field] * (1 - f) + spots[j * 3 + field] * f
}

/**
 * 一把的全部路线。
 *
 * @property paths 和传进来的骰子一一对应；不参加这一把的为 null。
 * @property settledSeconds 从这时起看着就停住了，可以报点数。
 */
internal class DiceFlight(val paths: List<DiePath?>, val settledSeconds: Float, val seconds: Float)

/**
 * 骰子怎么动。每颗当成桌面上的一个圆片：会撞盘边、互相撞、被摩擦慢慢停住，同时上下弹几下。
 *
 * 掷出去以后先一帧一帧地滚（[roll]），点数还没定就不停下来。定了以后（[land]）把剩下的路线一次算完，
 * 再从停下的那一刻倒着推姿势，滚过多少路就转多少，所以停下时正好是要的那一面，中间没有硬切。
 * 接上去的那一刻姿势对不上的部分，在头三分之一秒里匀掉，那时还滚得快，看不出来。
 */
internal object DiceMotion {
    const val SAMPLES_PER_SECOND = 240
    private const val SUBSTEPS = 2
    private const val DT = 1f / (SAMPLES_PER_SECOND * SUBSTEPS)
    private const val MAX_SECONDS = 4

    /** 摩擦：一部分固定（用的力越大越滑，滚得就越久），一部分随速度（每秒）。 */
    private const val FRICTION = 0.4f
    private const val DRAG = 0.5f

    /** 撞盘边、撞别的骰子以后剩多少速度。 */
    private const val WALL_BOUNCE = 0.82f
    private const val DIE_BOUNCE = 0.9f

    /** 重力（半径每二次方秒）和落地反弹。 */
    private const val GRAVITY = 34f
    private const val FLOOR_BOUNCE = 0.42f
    private const val FLOOR_STOP = 1.2f

    /** 两颗的圆心至少隔这么多个半径。 */
    private const val SPACING = 2 * 0.98f

    private const val BLEND_SECONDS = 0.34f

    /** 掷出去的那一下：给 [moving] 的几颗速度，往 [angle] 那边（弧度，屏幕坐标，y 向下），每颗偏一点。 */
    fun launch(dice: List<MovingDie>, moving: List<Boolean>, table: Tabletop, angle: Float, strength: Float, random: Random) {
        dice.forEachIndexed { i, d ->
            d.vx = 0f
            d.vy = 0f
            if (!moving[i]) return@forEachIndexed
            val a = angle + (random.nextFloat() - 0.5f) * 0.9f
            val v = table.speed * strength * (0.86f + random.nextFloat() * 0.28f)
            d.vx = cos(a) * v
            d.vy = sin(a) * v
            d.vLift = 6.5f + random.nextFloat() * 3f
        }
    }

    /**
     * 掷出去了、点数还没定：走一帧。和真的一样越滚越慢，但慢到一定程度就保持着，不停下来。
     */
    fun roll(dice: List<MovingDie>, moving: List<Boolean>, table: Tabletop, strength: Float, seconds: Float) {
        drive(dice, moving, table, seconds, FRICTION / strength)
        val slowest = table.speed * SLOWEST_ROLL
        dice.forEachIndexed { i, d ->
            val v = hypot(d.vx, d.vy)
            if (!moving[i] || v >= slowest) return@forEachIndexed
            // 正好撞停了：往中间滚
            val dx = if (v > 1f) d.vx / v else if (d.x < (table.left + table.right) / 2) 1f else -1f
            val dy = if (v > 1f) d.vy / v else 0f
            d.vx = dx * slowest
            d.vy = dy * slowest
        }
    }

    /** 点数没定时最慢滚到基准速度的几成。 */
    private const val SLOWEST_ROLL = 0.45f

    /** 掷出去就知道点数的一把：[launch] 加 [land]。 */
    fun plan(dice: List<MovingDie>, targets: List<Quat?>, table: Tabletop, angle: Float, strength: Float, random: Random): DiceFlight {
        val bodies = dice.map { it.copy() }
        launch(bodies, targets.map { it != null }, table, angle, strength, random)
        return land(bodies, targets, table, strength)
    }

    /**
     * 从现在的位置和速度滚到停。
     *
     * @param dice 桌上所有的骰子现在的样子，不会被改。
     * @param targets 每颗要停成什么姿势；为 null 的不动，别的骰子会撞上它弹开。
     * @param strength 用多大的力，1 是点按钮。
     */
    fun land(dice: List<MovingDie>, targets: List<Quat?>, table: Tabletop, strength: Float): DiceFlight {
        val bodies = dice.map { it.copy() }
        val moving = targets.map { it != null }
        val limit = MAX_SECONDS * SAMPLES_PER_SECOND
        val spots = Array(dice.size) { i -> if (moving[i]) FloatArray((limit + 1) * 3) else null }
        var count = 0
        while (true) {
            for (i in bodies.indices) {
                val path = spots[i] ?: continue
                val d = bodies[i]
                path[count * 3] = d.x
                path[count * 3 + 1] = d.y
                path[count * 3 + 2] = d.lift
            }
            count++
            if (count > limit || bodies.indices.all { !moving[it] || bodies[it].still }) break
            repeat(SUBSTEPS) { step(bodies, moving, table, DT, FRICTION / strength) }
        }
        val paths = dice.indices.map { i ->
            val target = targets[i] ?: return@map null
            val path = checkNotNull(spots[i])
            DiePath(path.copyOf(count * 3), poses(path, count, dice[i].pose, target, table.radius))
        }
        // 倒着找：最后一次看得出还在动是什么时候。最后那一点点挪动不等，不然看着停了数字还不出来
        val slack = table.radius * 0.12f
        val settled = (count - 1 downTo 0).firstOrNull { k ->
            paths.any { p ->
                p != null && (p.lift(k) > 0.1f || hypot(p.x(k) - p.x(count - 1), p.y(k) - p.y(count - 1)) > slack)
            }
        } ?: 0
        return DiceFlight(paths, settled / SAMPLES_PER_SECOND.toFloat(), (count - 1) / SAMPLES_PER_SECOND.toFloat())
    }

    /** 从停下的姿势倒着推每一刻的姿势，再把开头和原来的姿势接上。 */
    private fun poses(spots: FloatArray, count: Int, start: Quat, target: Quat, radius: Float): Array<Quat> {
        val out = Array(count) { target }
        for (k in count - 2 downTo 0) {
            val dx = spots[(k + 1) * 3] - spots[k * 3]
            val dy = spots[(k + 1) * 3 + 1] - spots[k * 3 + 1]
            out[k] = rolling(dx, dy, radius)?.let { it.inverse() * out[k + 1] } ?: out[k + 1]
        }
        val gap = start * out[0].inverse()
        val blend = ceil(BLEND_SECONDS * SAMPLES_PER_SECOND).toInt()
        for (k in 0 until min(blend, count)) {
            val u = k.toFloat() / blend
            out[k] = gap.part(1 - u * u * (3 - 2 * u)) * out[k]
        }
        // 路太短、不够匀完的（几乎没动）：最后一刻仍然是要的那一面
        out[count - 1] = target
        return out
    }

    /** 在桌面上滚过 (dx, dy) 像素转了多少；没动为 null。 */
    private fun rolling(dx: Float, dy: Float, radius: Float): Quat? {
        val d = hypot(dx, dy)
        if (d < 1e-4f) return null
        // 屏幕的 y 向下，桌面的 y 向上
        return Quat.turn(Vec3(dy / d, dx / d, 0f), d / radius)
    }

    private val MovingDie.still: Boolean get() = vx == 0f && vy == 0f && lift == 0f && vLift == 0f

    private fun step(dice: List<MovingDie>, moving: List<Boolean>, table: Tabletop, dt: Float, friction: Float) {
        for (i in dice.indices) {
            if (!moving[i]) continue
            val d = dice[i]
            val v = hypot(d.vx, d.vy)
            val k = if (v > 0f) max(0f, v - (table.speed * friction + v * DRAG) * dt) / v else 0f
            d.vx *= k
            d.vy *= k
            d.x += d.vx * dt
            d.y += d.vy * dt
            fall(d, dt)
        }
        // 碰撞可能把邻居再推到一起。整轮没有移动任何一颗，余下几轮输入相同，才可以提前结束。
        val spacing = SPACING * table.radius
        for (pass in 0 until 3) {
            var moved = false
            for (i in dice.indices) for (j in i + 1 until dice.size) {
                if (collide(dice[i], dice[j], moving[i], moving[j], spacing)) moved = true
            }
            if (!moved) break
        }
        for (i in dice.indices) if (moving[i]) walls(dice[i], table)
    }

    private fun walls(d: MovingDie, table: Tabletop) {
        if (d.x < table.left) {
            d.x = table.left
            d.vx = abs(d.vx) * WALL_BOUNCE
        } else if (d.x > table.right) {
            d.x = table.right
            d.vx = -abs(d.vx) * WALL_BOUNCE
        }
        if (d.y < table.top) {
            d.y = table.top
            d.vy = abs(d.vy) * WALL_BOUNCE
        } else if (d.y > table.bottom) {
            d.y = table.bottom
            d.vy = -abs(d.vy) * WALL_BOUNCE
        }
    }

    private fun fall(d: MovingDie, dt: Float) {
        if (d.lift == 0f && d.vLift == 0f) return
        d.vLift -= GRAVITY * dt
        d.lift += d.vLift * dt
        if (d.lift <= 0f) {
            d.lift = 0f
            d.vLift = if (abs(d.vLift) > FLOOR_STOP) abs(d.vLift) * FLOOR_BOUNCE else 0f
        }
    }

    private fun collide(a: MovingDie, b: MovingDie, aMoves: Boolean, bMoves: Boolean, spacing: Float): Boolean {
        if (!aMoves && !bMoves) return false
        // 任一方向的间距已经够了，圆心距离一定不小于它。挨得近的仍按原来的 hypot 算。
        val dx = b.x - a.x
        if (abs(dx) >= spacing) return false
        val dy = b.y - a.y
        if (abs(dy) >= spacing) return false
        val d = hypot(dx, dy)
        val overlap = spacing - d
        if (overlap <= 0f || d < 1e-3f) return false
        val nx = dx / d
        val ny = dy / d
        // 不动的那颗不让，另一颗全让
        val shareA = if (!aMoves) 0f else if (!bMoves) 1f else 0.5f
        val shareB = 1f - shareA
        a.x -= nx * overlap * shareA
        a.y -= ny * overlap * shareA
        b.x += nx * overlap * shareB
        b.y += ny * overlap * shareB
        val closing = (b.vx - a.vx) * nx + (b.vy - a.vy) * ny
        if (closing >= 0f) return true
        val push = -closing * DIE_BOUNCE * 2f
        a.vx -= push * shareA * nx
        a.vy -= push * shareA * ny
        b.vx += push * shareB * nx
        b.vy += push * shareB * ny
        return true
    }

    /**
     * 手机正在摇：骰子在盘里乱撞，走一帧。
     *
     * @param moving 哪些在动；留住的不动。
     */
    fun rattle(dice: List<MovingDie>, moving: List<Boolean>, table: Tabletop, seconds: Float, random: Random) {
        dice.forEachIndexed { i, d ->
            if (!moving[i] || random.nextFloat() > seconds * KICKS_PER_SECOND) return@forEachIndexed
            val a = random.nextFloat() * 2 * PI.toFloat()
            val v = table.speed * (0.35f + random.nextFloat() * 0.35f)
            d.vx = cos(a) * v
            d.vy = sin(a) * v
            if (d.lift < 0.3f) d.vLift = 4f + random.nextFloat() * 4f
        }
        drive(dice, moving, table, seconds, FRICTION)
    }

    /** 走 [seconds]，滚过多少路就转多少。 */
    private fun drive(dice: List<MovingDie>, moving: List<Boolean>, table: Tabletop, seconds: Float, friction: Float) {
        val steps = max(1, ceil(seconds / DT).toInt())
        repeat(steps) {
            for (i in dice.indices) {
                val d = dice[i]
                d.beforeX = d.x
                d.beforeY = d.y
            }
            step(dice, moving, table, seconds / steps, friction)
            for (i in dice.indices) {
                val d = dice[i]
                rolling(d.x - d.beforeX, d.y - d.beforeY, table.radius)?.let { d.pose = it * d.pose }
            }
        }
    }

    private const val KICKS_PER_SECOND = 7f

    /**
     * 没在掷的时候走一帧：新放上来的落到桌面，挤在一起的慢慢让开，不转面。
     *
     * @return 还在动。
     */
    fun settle(dice: List<MovingDie>, table: Tabletop, seconds: Float): Boolean {
        val ease = min(1f, seconds * SETTLE_PER_SECOND)
        for (i in dice.indices) {
            val d = dice[i]
            d.beforeX = d.x
            d.beforeY = d.y
            d.vx = 0f
            d.vy = 0f
            fall(d, seconds)
        }
        for (i in dice.indices) for (j in i + 1 until dice.size) {
            val a = dice[i]
            val b = dice[j]
            var dx = b.x - a.x
            var dy = b.y - a.y
            var d = hypot(dx, dy)
            if (d < 1e-3f) {
                // 完全叠在一起：随便挑个方向，按次序错开，每次结果一样
                dx = cos(j.toFloat())
                dy = sin(j.toFloat())
                d = 1f
            }
            val overlap = SPACING * table.radius - d
            if (overlap <= 0f) continue
            val k = overlap * ease / 2 / d
            a.x -= dx * k
            a.y -= dy * k
            b.x += dx * k
            b.y += dy * k
        }
        var moved = 0f
        for (i in dice.indices) {
            val d = dice[i]
            d.x += (d.x.coerceIn(table.left, table.right) - d.x) * ease
            d.y += (d.y.coerceIn(table.top, table.bottom) - d.y) * ease
            moved = max(moved, hypot(d.x - d.beforeX, d.y - d.beforeY))
        }
        return moved > 0.02f || dice.any { !it.still }
    }

    private const val SETTLE_PER_SECOND = 14f

    /** 桌上放 [count] 颗时每颗多大：越多越小，一颗时也不超过 [largest]。 */
    fun radius(width: Float, height: Float, count: Int, largest: Float): Float =
        min(largest, kotlin.math.sqrt(width * height * FILL / (PI.toFloat() * max(count, 1))))

    /** 骰子最多占桌面的几成，再多就滚不开了。 */
    private const val FILL = 0.33f

    /** 刚打开时 [count] 颗怎么摆：一行最多三颗，单双行错开。 */
    fun spread(count: Int, table: Tabletop): List<Pair<Float, Float>> {
        if (count == 0) return emptyList()
        val perRow = when {
            count <= 2 -> 2
            count <= 4 -> 2
            count <= 9 -> 3
            else -> 4
        }
        val rows = (count + perRow - 1) / perRow
        return List(count) { i ->
            val row = i / perRow
            val inRow = if (row == rows - 1) count - row * perRow else perRow
            val fx = (i % perRow + 1f) / (inRow + 1f)
            val fy = (row + 1f) / (rows + 1f)
            // 摆得太齐不像骰子：左右、上下各错开一点
            val dx = sin(i * 2.4f + 1f) * 0.05f
            val dy = cos(i * 1.7f) * 0.07f
            val wide = 1.5f
            val x = table.left + (table.right - table.left) * (0.5f + (fx - 0.5f) * wide + dx).coerceIn(0f, 1f)
            val y = table.top + (table.bottom - table.top) * (0.5f + (fy - 0.5f) * wide + dy).coerceIn(0f, 1f)
            x to y
        }
    }

    /** 再放一颗时放在哪：离别的骰子最远的地方，一样远就靠中间。 */
    fun freeSpot(dice: List<MovingDie>, table: Tabletop): Pair<Float, Float> {
        val cx = (table.left + table.right) / 2
        val cy = (table.top + table.bottom) / 2
        var best = cx to cy
        var bestScore = Float.NEGATIVE_INFINITY
        for (i in 0..GRID) for (j in 0..GRID) {
            val x = table.left + (table.right - table.left) * i / GRID
            val y = table.top + (table.bottom - table.top) * j / GRID
            val room = min(dice.minOfOrNull { hypot(it.x - x, it.y - y) } ?: Float.MAX_VALUE, table.radius * 2.4f)
            val score = room - hypot(x - cx, y - cy) * 0.1f
            if (score > bestScore) {
                bestScore = score
                best = x to y
            }
        }
        return best
    }

    private const val GRID = 8
}
