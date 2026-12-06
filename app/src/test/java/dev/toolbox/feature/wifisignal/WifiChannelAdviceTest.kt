package dev.toolbox.feature.wifisignal

import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiBeacon
import dev.toolbox.core.source.wifi.WifiChannelWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiChannelAdviceTest {

    private val me = "aa:00:00:00:00:01"

    private fun ap(
        bssid: String,
        freq: Int,
        rssi: Int = -60,
        width: WifiChannelWidth? = WifiChannelWidth.MHZ_20,
        center: Int = freq,
        beacon: WifiBeacon? = null,
    ) = WifiAccessPoint(bssid, "n", rssi, freq, centerMhz = center, width = width, beacon = beacon)

    private fun neighbor(n: Int, freq: Int, rssi: Int = -60, beacon: WifiBeacon? = null) =
        ap("bb:00:00:00:%02x:01".format(n), freq, rssi, beacon = beacon)

    private fun ChannelAdvice.score(label: String): Float = candidates.first { it.label == label }.score

    private fun ChannelAdvice.count(label: String): Int = candidates.first { it.label == label }.apCount

    @Test
    fun `three neighbours on my channel make it the busiest`() {
        val aps = listOf(ap(me, 2412), neighbor(1, 2412), neighbor(2, 2412), neighbor(3, 2412))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)!!
        assertEquals(3.0f, advice.score("1"), 1e-4f)
        assertEquals(3, advice.count("1"))
        assertEquals(0f, advice.score("6"), 1e-4f)
        assertEquals(0f, advice.score("11"), 1e-4f)
        val current = advice.current!!
        assertEquals("1", current.label)
        assertTrue(current.current)
        assertEquals("6", advice.best!!.label)
        assertTrue(advice.worthSwitching)
        // 最空的排第一，其余照拥挤度
        assertEquals(listOf("6", "11", "1"), advice.candidates.map { it.label })
    }

    @Test
    fun `one full neighbour is exactly enough to switch`() {
        val advice = channelAdvice(WifiBand.GHZ_2_4, listOf(ap(me, 2412), neighbor(1, 2412)), me)!!
        assertEquals(1.0f, advice.current!!.score - advice.best!!.score, 1e-4f)
        assertTrue(advice.worthSwitching)
    }

    @Test
    fun `a smaller difference is not worth switching`() {
        // 占用率 0.8 → 0.25 + 0.6 = 0.85
        val busy = neighbor(1, 2412, beacon = WifiBeacon(channelUtilization = 0.8f))
        val advice = channelAdvice(WifiBand.GHZ_2_4, listOf(ap(me, 2412), busy), me)!!
        assertEquals(0.85f, advice.score("1"), 1e-4f)
        assertFalse(advice.worthSwitching)
    }

    @Test
    fun `an off grid neighbour counts partly on both sides`() {
        // 信道 3（2412–2432）：和信道 1 重叠 10 MHz、和信道 6 重叠 5 MHz
        val advice = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2422)), null)!!
        assertEquals(0.5f, advice.score("1"), 1e-4f)
        assertEquals(0.25f, advice.score("6"), 1e-4f)
        assertEquals(0f, advice.score("11"), 1e-4f)
        assertNull(advice.current)
        assertFalse(advice.worthSwitching)
    }

    @Test
    fun `a 20 MHz neighbour inside an 80 MHz group counts fully`() {
        val advice = channelAdvice(WifiBand.GHZ_5, listOf(neighbor(1, 5200)), null)!!
        assertEquals(1.0f, advice.score("36–48"), 1e-4f)
        assertEquals(0f, advice.score("52–64"), 1e-4f)
    }

    @Test
    fun `my guest network on the same channel is not a neighbour`() {
        val guest = ap("ab:00:00:00:00:02", 2412)
        val advice = channelAdvice(WifiBand.GHZ_2_4, listOf(ap(me, 2412), guest), me)!!
        assertEquals(0f, advice.score("1"), 1e-4f)
    }

    @Test
    fun `the same router on another channel still counts`() {
        val other = ap("ab:00:00:00:00:02", 2437)
        val advice = channelAdvice(WifiBand.GHZ_2_4, listOf(ap(me, 2412), other), me)!!
        assertEquals(1f, advice.score("6"), 1e-4f)
    }

    @Test
    fun `utilization scales the load`() {
        val idle = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2412, beacon = WifiBeacon(channelUtilization = 0f))), null)!!
        assertEquals(0.25f, idle.score("1"), 1e-4f)
        val full = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2412, beacon = WifiBeacon(channelUtilization = 1f))), null)!!
        assertEquals(1.0f, full.score("1"), 1e-4f)
    }

    @Test
    fun `weak neighbours count less or not at all`() {
        val faint = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2412, rssi = -95)), null)!!
        assertEquals(0f, faint.score("1"), 1e-4f)
        assertEquals(0, faint.count("1"))
        val half = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2412, rssi = -85)), null)!!
        assertEquals(0.5f, half.score("1"), 1e-4f)
        assertEquals(1, half.count("1"))
    }

    @Test
    fun `weight and load curves`() {
        assertEquals(0f, adviceWeight(-92), 0f)
        assertEquals(1f, adviceWeight(-78), 1e-6f)
        assertEquals(1f, adviceWeight(-30), 0f)
        assertEquals(1f, adviceLoad(null), 0f)
        assertEquals(0.625f, adviceLoad(0.5f), 1e-6f)
    }

    @Test
    fun `china drops the 100 to 144 groups`() {
        val mine = ap(me, 5180, width = WifiChannelWidth.MHZ_80, center = 5210, beacon = WifiBeacon(countryCode = "CN"))
        val advice = channelAdvice(WifiBand.GHZ_5, listOf(mine), me)!!
        assertEquals(setOf("36–48", "52–64", "149–161"), advice.candidates.map { it.label }.toSet())
    }

    @Test
    fun `other or no country keeps every group with dfs marked`() {
        for (country in listOf("US", null)) {
            val mine = ap(me, 5180, width = WifiChannelWidth.MHZ_80, center = 5210, beacon = WifiBeacon(countryCode = country))
            val advice = channelAdvice(WifiBand.GHZ_5, listOf(mine), me)!!
            assertEquals(6, advice.candidates.size)
            val dfs = advice.candidates.filter { it.dfs }.map { it.label }.toSet()
            assertEquals(setOf("52–64", "100–112", "116–128", "132–144"), dfs)
        }
    }

    @Test
    fun `six and sixty gigahertz get no advice`() {
        assertNull(channelAdvice(WifiBand.GHZ_6, listOf(neighbor(1, 5975)), null))
        assertNull(channelAdvice(WifiBand.GHZ_60, emptyList(), null))
    }

    @Test
    fun `nearly equal scores keep the current channel`() {
        // 信道 1 上一个占用率 0 的邻居（0.25），6 和 11 都是 0：差不到 0.3，留在现在的信道
        val aps = listOf(ap(me, 2412), neighbor(1, 2412, beacon = WifiBeacon(channelUtilization = 0f)))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)!!
        assertEquals("1", advice.best!!.label)
        assertTrue(advice.isBest(advice.current!!))
        assertFalse(advice.worthSwitching)
        assertEquals("1", advice.candidates.first().label)
    }

    @Test
    fun `ties prefer non dfs then the lower channel`() {
        // 没连接、5 GHz 全空：36–48 和 149–161 都不是 DFS，取信道号小的
        val advice = channelAdvice(WifiBand.GHZ_5, listOf(neighbor(1, 2412)), null)!!
        assertEquals("36–48", advice.best!!.label)
        // 36–48 有人、其余都空：DFS 的 52–64 不如 149–161
        val busy = channelAdvice(WifiBand.GHZ_5, listOf(neighbor(1, 5180)), null)!!
        assertEquals("149–161", busy.best!!.label)
    }

    @Test
    fun `an off grid current channel is compared on its own range`() {
        // 我在信道 3，邻居在信道 3 和信道 1
        val aps = listOf(ap(me, 2422), neighbor(1, 2422), neighbor(2, 2412))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)!!
        assertNotNull(advice.current)
        val current = advice.current!!
        assertEquals("3", current.label)
        assertTrue(current.current)
        // 信道 3 的邻居 1.0 + 信道 1 的邻居 10/20 = 1.5
        assertEquals(1.5f, current.score, 1e-4f)
        assertTrue(advice.candidates.none { it.current })
        // 信道 6 只挨着一点（0.25），和全空的 11 差不到 0.3，取信道号小的
        assertEquals("6", advice.best!!.label)
        assertTrue(advice.worthSwitching)
    }

    @Test
    fun `connected on another band gives no current`() {
        val aps = listOf(ap(me, 5180), neighbor(1, 2412))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)!!
        assertNull(advice.current)
        assertFalse(advice.worthSwitching)
    }

    @Test
    fun `score text has one decimal`() {
        assertEquals("3.2", adviceScoreText(3.2f))
        assertEquals("0.0", adviceScoreText(0f))
        assertEquals("1.1", adviceScoreText(1.05f + 1e-4f))
    }

    @Test
    fun `no scan results says so before anything else`() {
        assertEquals(AdviceVerdict.NoResults, adviceVerdict(hasResults = false, advice = null))
        // 扫描结果没了，但上一份建议还在也一样
        val stale = channelAdvice(WifiBand.GHZ_2_4, listOf(ap(me, 2412), neighbor(1, 2412)), me)
        assertEquals(AdviceVerdict.NoResults, adviceVerdict(hasResults = false, advice = stale))
    }

    @Test
    fun `the 6 GHz band with results is sparse`() {
        val aps = listOf(ap(me, 5975), neighbor(1, 2412))
        assertEquals(AdviceVerdict.Sparse, adviceVerdict(hasResults = true, advice = channelAdvice(WifiBand.GHZ_6, aps, me)))
    }

    @Test
    fun `connected on another band only names the emptiest`() {
        // 连在 5 GHz，看的是 2.4 GHz：信道 1 挤，6 和 11 一样空，取 6
        val aps = listOf(ap(me, 5180), neighbor(1, 2412), neighbor(2, 2412))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)
        assertEquals(AdviceVerdict.Best("6"), adviceVerdict(hasResults = true, advice = advice))
    }

    @Test
    fun `a busy current channel suggests switching with both scores`() {
        val aps = listOf(ap(me, 2412), neighbor(1, 2412), neighbor(2, 2412), neighbor(3, 2412))
        val verdict = adviceVerdict(hasResults = true, advice = channelAdvice(WifiBand.GHZ_2_4, aps, me))
        assertEquals(AdviceVerdict.Switch("6", currentScore = 3.0f, bestScore = 0f), verdict)
    }

    @Test
    fun `a quiet current channel says stay`() {
        val aps = listOf(ap(me, 2437), neighbor(1, 2412), neighbor(2, 2462))
        val verdict = adviceVerdict(hasResults = true, advice = channelAdvice(WifiBand.GHZ_2_4, aps, me))
        assertEquals(AdviceVerdict.Stay("6"), verdict)
    }

    @Test
    fun `a current channel nearly as empty as the best still says stay`() {
        // 信道 1 上一个占用率 0 的邻居（0.25），6 和 11 都空：差不到 0.3，信道 1 自己就是「最空」
        val aps = listOf(ap(me, 2412), neighbor(1, 2412, beacon = WifiBeacon(channelUtilization = 0f)))
        val verdict = adviceVerdict(hasResults = true, advice = channelAdvice(WifiBand.GHZ_2_4, aps, me))
        assertEquals(AdviceVerdict.Stay("1"), verdict)
    }

    @Test
    fun `a busier current channel not worth leaving is not called one of the emptiest`() {
        // 信道 1 上一个 −81 dBm 的邻居（11/14 ≈ 0.79），6 和 11 都空：差不到 1，不值得换，但信道 1 是三个里最挤的
        val aps = listOf(ap(me, 2412), neighbor(1, 2412, rssi = -81))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)!!
        assertFalse(advice.worthSwitching)
        assertFalse(advice.amongEmptiest(advice.current!!))
        val verdict = adviceVerdict(hasResults = true, advice = advice)
        assertEquals(AdviceVerdict.Close("6", currentScore = 11 / 14f, bestScore = 0f), verdict)
    }

    @Test
    fun `an off grid current channel close to the emptiest says stay`() {
        // 我在信道 3，只有信道 11 上一个 −88 dBm 的邻居（4/14 ≈ 0.29）：信道 3 是 0，和列表里最空的（1、6）一样空
        val aps = listOf(ap(me, 2422), neighbor(1, 2462, rssi = -88))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)!!
        assertTrue(advice.amongEmptiest(advice.current!!))
        assertEquals(AdviceVerdict.Stay("3"), adviceVerdict(hasResults = true, advice = advice))
    }

    @Test
    fun `an off grid current channel emptier than every listed one says stay`() {
        // 我在信道 13，1、6、11 上各一个满信号的邻居：列表里最空的是 1.0，信道 13 只和信道 11 的邻居重叠一半，是 0.5
        val aps = listOf(ap(me, 2472), neighbor(1, 2412), neighbor(2, 2437), neighbor(3, 2462))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)!!
        val current = advice.current!!
        assertEquals("13", current.label)
        assertEquals(0.5f, current.score, 1e-4f)
        assertEquals(1.0f, advice.candidates.minOf { it.score }, 1e-4f)
        assertFalse(advice.worthSwitching)
        assertTrue(advice.amongEmptiest(current))
        assertEquals(AdviceVerdict.Stay("13"), adviceVerdict(hasResults = true, advice = advice))
    }
}
