package dev.toolbox.feature.dice

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiceMotionTest {
    private val shapes = SolidShape.entries
    private val width = 1050f
    private val height = 840f

    private fun table(count: Int): Tabletop {
        val r = DiceMotion.radius(width, height, count, 216f)
        return Tabletop(r * 1.15f, r * 1.45f, width - r * 1.15f, height - r * 0.75f, r)
    }

    private fun dice(count: Int, table: Tabletop) = DiceMotion.spread(count, table).mapIndexed { i, (x, y) ->
        val solid = Solid.of(shapes[i % shapes.size])
        MovingDie(x, y, solid.rest(1 + i % solid.shape.faces, 0.2f))
    }

    private fun target(i: Int, number: Int) = Solid.of(shapes[i % shapes.size]).rest(number, -0.3f)

    private fun distance(a: Quat, b: Quat) = shapesProbe.maxOf { (a * it - b * it).length }
    private val shapesProbe = listOf(Vec3.X, Vec3.Y, Vec3.Z)

    @Test
    fun `every die stops on the chosen number inside the tray without overlapping`() {
        for (count in listOf(1, 2, 4, 7, 12)) for (seed in 1..12) {
            val table = table(count)
            val start = dice(count, table)
            val random = Random(seed)
            val targets = start.indices.map { target(it, 1 + random.nextInt(shapes[it % shapes.size].faces)) }
            val flight = DiceMotion.plan(start, targets, table, random.nextFloat() * 6.28f, 1f + seed % 3 * 0.25f, random)
            val ends = flight.paths.map { it!! }
            ends.forEachIndexed { i, p ->
                assertTrue(distance(targets[i], p.pose(p.lastIndex)) < 1e-4f)
                assertEquals(0f, p.lift(p.lastIndex), 0f)
                for (k in 0..p.lastIndex) {
                    assertTrue(p.x(k) in table.left - 1f..table.right + 1f && p.y(k) in table.top - 1f..table.bottom + 1f)
                }
            }
            for (i in ends.indices) for (j in i + 1 until ends.size) {
                val a = ends[i]
                val b = ends[j]
                val gap = hypot(a.x(a.lastIndex) - b.x(b.lastIndex), a.y(a.lastIndex) - b.y(b.lastIndex))
                assertTrue("$count seed $seed gap ${gap / table.radius}", gap > table.radius * 1.8f)
            }
            assertTrue("${flight.seconds}", flight.seconds in 0.5f..3.5f)
            assertTrue(flight.settledSeconds in 0.3f..flight.seconds)
        }
    }

    @Test
    fun `the motion has no jumps from start to end`() {
        val table = table(5)
        val start = dice(5, table)
        val flight = DiceMotion.plan(start, start.indices.map { target(it, 2) }, table, -1.2f, 1.5f, Random(3))
        val step = 1f / 120
        flight.paths.forEachIndexed { i, path ->
            val d = start[i].copy()
            path!!.place(d, 0f)
            assertEquals(start[i].x, d.x, 1e-2f)
            assertEquals(start[i].y, d.y, 1e-2f)
            assertTrue(distance(start[i].pose, d.pose) < 1e-3f)
            var last = d.copy()
            var t = step
            while (t < flight.seconds) {
                path.place(d, t)
                assertTrue(hypot(d.x - last.x, d.y - last.y) < table.speed * 1.5f * 1.3f * step + table.radius * 0.2f)
                assertTrue("turn ${distance(last.pose, d.pose)}", distance(last.pose, d.pose) < 0.6f)
                assertTrue(abs(d.lift - last.lift) < 0.2f)
                last = d.copy()
                t += step
            }
        }
    }

    @Test
    fun `dice keep rolling until told where to stop`() {
        for (count in listOf(1, 5, 12)) for (seed in 1..6) {
            val table = table(count)
            val dice = dice(count, table)
            val moving = dice.indices.map { it != 1 }
            val random = Random(seed)
            val x = dice.getOrNull(1)?.x
            DiceMotion.launch(dice, moving, table, random.nextFloat() * 6.28f, 1f, random)
            var last = dice.map { it.copy() }
            repeat(4 * 60) {
                DiceMotion.roll(dice, moving, table, 1f, 1f / 60)
                dice.forEachIndexed { i, d ->
                    assertTrue(d.x in table.left - 1f..table.right + 1f && d.y in table.top - 1f..table.bottom + 1f)
                    if (moving[i]) assertTrue(hypot(d.vx, d.vy) >= table.speed * 0.44f)
                    assertTrue(hypot(d.x - last[i].x, d.y - last[i].y) < table.speed * 1.3f / 60 + table.radius * 0.3f)
                }
                last = dice.map { it.copy() }
            }
            if (x != null) assertEquals(x, dice[1].x, 0f)
            // 接上去的那一刻位置、姿势都不跳
            val targets = dice.indices.map { i -> if (moving[i]) target(i, 2) else null }
            val flight = DiceMotion.land(dice, targets, table, 1f)
            flight.paths.forEachIndexed { i, p ->
                if (p == null) return@forEachIndexed
                assertEquals(dice[i].x, p.x(0), 1e-2f)
                assertTrue(distance(dice[i].pose, p.pose(0)) < 1e-3f)
                assertTrue(distance(targets[i]!!, p.pose(p.lastIndex)) < 1e-4f)
            }
            println("land $count ${flight.settledSeconds}")
            assertTrue("${flight.seconds}", flight.seconds in 0.3f..2.5f)
        }
    }

    @Test
    fun `held dice stay where they are and others bounce off`() {
        val table = table(4)
        val start = dice(4, table)
        for (seed in 1..10) {
            val flight = DiceMotion.plan(start, listOf(null, target(1, 1), null, target(3, 1)), table, seed.toFloat(), 1f, Random(seed))
            assertNull(flight.paths[0])
            assertNull(flight.paths[2])
            for (i in listOf(1, 3)) for (h in listOf(0, 2)) {
                val p = flight.paths[i]!!
                assertTrue(hypot(p.x(p.lastIndex) - start[h].x, p.y(p.lastIndex) - start[h].y) > table.radius * 1.8f)
            }
        }
    }

    @Test
    fun `a harder throw rolls longer`() {
        val table = table(1)
        val start = dice(1, table)
        // 撞几次盘边每次不一样，看平均
        fun seconds(strength: Float) = (1..20).map { DiceMotion.plan(start, listOf(target(0, 1)), table, it.toFloat(), strength, Random(it)).seconds }.average()
        val ratio = seconds(1.5f) / seconds(1f)
        assertTrue("$ratio", ratio > 1.08)
    }

    @Test
    fun `dropped dice land and crowded dice move apart without turning`() {
        val table = table(3)
        val pose = target(0, 1)
        val crowd = List(3) { MovingDie(table.left + 100f, table.top + 100f, pose, lift = if (it == 0) 1.6f else 0f) }
        var frames = 0
        while (DiceMotion.settle(crowd, table, 1f / 60) && frames < 600) frames++
        assertTrue("$frames", frames < 240)
        assertEquals(0f, crowd[0].lift, 0f)
        assertTrue(crowd.all { it.pose == pose })
        for (i in 0..2) for (j in i + 1..2) {
            assertTrue(hypot(crowd[i].x - crowd[j].x, crowd[i].y - crowd[j].y) > table.radius * 1.85f)
        }
    }

    @Test
    fun `shaking keeps dice in the tray and leaves held ones alone`() {
        val table = table(4)
        val dice = dice(4, table)
        val x = dice[2].x
        val random = Random(5)
        repeat(300) { DiceMotion.rattle(dice, listOf(true, true, false, true), table, 1f / 60, random) }
        assertEquals(x, dice[2].x, 0f)
        assertTrue(dice.all { it.x in table.left..table.right && it.y in table.top..table.bottom && it.lift >= 0f })
    }

    @Test
    fun `more dice are drawn smaller and new ones find room`() {
        val sizes = (1..12).map { table(it).radius }
        assertEquals(sizes.sortedDescending(), sizes)
        assertTrue(sizes.last() > 80f)
        val table = table(3)
        val two = dice(2, table)
        val (x, y) = DiceMotion.freeSpot(two, table)
        val room = two.minOf { hypot(it.x - x, it.y - y) } / table.radius
        // 放上去可以稍微挤着，随后会自己让开
        assertTrue("$room", room > 1.4f)
    }
}
