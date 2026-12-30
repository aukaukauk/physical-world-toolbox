package dev.toolbox.feature.wifisignal

import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiBand
import dev.toolbox.core.source.wifi.WifiBeacon
import dev.toolbox.core.source.wifi.WifiChannelWidth
import org.junit.Assert.assertEquals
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

    private fun List<ChannelCandidate>.score(label: String): Float = first { it.label == label }.score

    @Test
    fun `three neighbours on my channel make it the busiest`() {
        val aps = listOf(ap(me, 2412), neighbor(1, 2412), neighbor(2, 2412), neighbor(3, 2412))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)
        assertEquals(3.0f, advice.score("1"), 1e-4f)
        assertEquals(0f, advice.score("6"), 1e-4f)
        assertEquals(0f, advice.score("11"), 1e-4f)
        assertEquals("1", advice.single { it.current }.label)
        // 最空的排第一，其余照拥挤度
        assertEquals(listOf("6", "11", "1"), advice.map { it.label })
    }

    @Test
    fun `an off grid neighbour counts partly on both sides`() {
        // 信道 3（2412–2432）：和信道 1 重叠 10 MHz、和信道 6 重叠 5 MHz
        val advice = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2422)), null)
        assertEquals(0.5f, advice.score("1"), 1e-4f)
        assertEquals(0.25f, advice.score("6"), 1e-4f)
        assertEquals(0f, advice.score("11"), 1e-4f)
        assertTrue(advice.none { it.current })
    }

    @Test
    fun `a 20 MHz neighbour inside an 80 MHz group counts fully`() {
        val advice = channelAdvice(WifiBand.GHZ_5, listOf(neighbor(1, 5200)), null)
        assertEquals(1.0f, advice.score("36–48"), 1e-4f)
        assertEquals(0f, advice.score("52–64"), 1e-4f)
    }

    @Test
    fun `my guest network on the same channel is not a neighbour`() {
        val guest = ap("ab:00:00:00:00:02", 2412)
        val advice = channelAdvice(WifiBand.GHZ_2_4, listOf(ap(me, 2412), guest), me)
        assertEquals(0f, advice.score("1"), 1e-4f)
    }

    @Test
    fun `the same router on another channel still counts`() {
        val other = ap("ab:00:00:00:00:02", 2437)
        val advice = channelAdvice(WifiBand.GHZ_2_4, listOf(ap(me, 2412), other), me)
        assertEquals(1f, advice.score("6"), 1e-4f)
    }

    @Test
    fun `utilization scales the load`() {
        val idle = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2412, beacon = WifiBeacon(channelUtilization = 0f))), null)
        assertEquals(0.25f, idle.score("1"), 1e-4f)
        val full = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2412, beacon = WifiBeacon(channelUtilization = 1f))), null)
        assertEquals(1.0f, full.score("1"), 1e-4f)
    }

    @Test
    fun `weak neighbours count less or not at all`() {
        val faint = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2412, rssi = -95)), null)
        assertEquals(0f, faint.score("1"), 1e-4f)
        val half = channelAdvice(WifiBand.GHZ_2_4, listOf(neighbor(1, 2412, rssi = -85)), null)
        assertEquals(0.5f, half.score("1"), 1e-4f)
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
        val advice = channelAdvice(WifiBand.GHZ_5, listOf(mine), me)
        assertEquals(setOf("36–48", "52–64", "149–161"), advice.map { it.label }.toSet())
    }

    @Test
    fun `other or no country keeps every group with dfs marked`() {
        for (country in listOf("US", null)) {
            val mine = ap(me, 5180, width = WifiChannelWidth.MHZ_80, center = 5210, beacon = WifiBeacon(countryCode = country))
            val advice = channelAdvice(WifiBand.GHZ_5, listOf(mine), me)
            assertEquals(6, advice.size)
            val dfs = advice.filter { it.dfs }.map { it.label }.toSet()
            assertEquals(setOf("52–64", "100–112", "116–128", "132–144"), dfs)
        }
    }

    @Test
    fun `six and sixty gigahertz get no advice`() {
        assertTrue(channelAdvice(WifiBand.GHZ_6, listOf(neighbor(1, 5975)), null).isEmpty())
        assertTrue(channelAdvice(WifiBand.GHZ_60, emptyList(), null).isEmpty())
    }

    @Test
    fun `nearly equal scores keep the current channel`() {
        // 信道 1 上一个占用率 0 的邻居（0.25），6 和 11 都是 0：差不到 0.3，留在现在的信道
        val aps = listOf(ap(me, 2412), neighbor(1, 2412, beacon = WifiBeacon(channelUtilization = 0f)))
        assertEquals("1", channelAdvice(WifiBand.GHZ_2_4, aps, me).first().label)
        // 一个 −81 dBm 的邻居（11/14 ≈ 0.79）就不算差不多了
        val busier = listOf(ap(me, 2412), neighbor(1, 2412, rssi = -81))
        assertEquals("6", channelAdvice(WifiBand.GHZ_2_4, busier, me).first().label)
    }

    @Test
    fun `ties prefer non dfs then the lower channel`() {
        // 没连接、5 GHz 全空：36–48 和 149–161 都不是 DFS，取信道号小的
        assertEquals("36–48", channelAdvice(WifiBand.GHZ_5, listOf(neighbor(1, 2412)), null).first().label)
        // 36–48 有人、其余都空：DFS 的 52–64 不如 149–161
        assertEquals("149–161", channelAdvice(WifiBand.GHZ_5, listOf(neighbor(1, 5180)), null).first().label)
    }

    @Test
    fun `an off grid current channel marks no candidate`() {
        // 我在信道 3，邻居在信道 3 和信道 1
        val aps = listOf(ap(me, 2422), neighbor(1, 2422), neighbor(2, 2412))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)
        assertTrue(advice.none { it.current })
        // 信道 6 只挨着一点（0.25），和全空的 11 差不到 0.3，取信道号小的
        assertEquals("6", advice.first().label)
    }

    @Test
    fun `connected on another band names the emptiest`() {
        // 连在 5 GHz，看的是 2.4 GHz：信道 1 挤，6 和 11 一样空，取 6
        val aps = listOf(ap(me, 5180), neighbor(1, 2412), neighbor(2, 2412))
        val advice = channelAdvice(WifiBand.GHZ_2_4, aps, me)
        assertTrue(advice.none { it.current })
        assertEquals("6", advice.first().label)
    }
}
