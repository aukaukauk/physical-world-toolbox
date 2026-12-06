package dev.toolbox.feature.satpass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class TleTest {

    private val issText = """
        ISS (ZARYA)
        1 25544U 98067A   08264.51782528 -.00002182  00000-0 -11606-4 0  2927
        2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.72125391563537
    """.trimIndent()

    private val testSatText = """
        1 88888U          80275.98708465  .00073094  13844-3  66816-4 0    87
        2 88888  72.8435 115.9689 0086731  52.6988 110.5714 16.05824518  1058
    """.trimIndent()

    @Test
    fun `both reference sets parse and pass the checksum`() {
        val iss = TleParser.parse(issText)
        assertNull(iss.problem)
        assertEquals(1, iss.elements.size)
        val t = iss.elements.single()
        assertEquals(25544, t.catalogNumber)
        assertEquals("ISS (ZARYA)", t.name)
        assertEquals(51.6416, t.inclinationDeg, 1e-9)
        assertEquals(247.4627, t.raanDeg, 1e-9)
        assertEquals(0.0006703, t.eccentricity, 1e-12)
        assertEquals(130.5360, t.argPerigeeDeg, 1e-9)
        assertEquals(325.0288, t.meanAnomalyDeg, 1e-9)
        assertEquals(15.72125391, t.meanMotionRevPerDay, 1e-9)
        assertEquals(-0.11606e-4, t.bstar, 1e-12)

        val test = TleParser.parse(testSatText)
        assertNull(test.problem)
        val s = test.elements.single()
        assertEquals(88888, s.catalogNumber)
        assertNull(s.name)
        assertEquals(0.66816e-4, s.bstar, 1e-12)
        assertEquals(0.0086731, s.eccentricity, 1e-12)
    }

    @Test
    fun `changing any digit breaks the checksum and names the line`() {
        val lines = issText.lines()
        // 历元日的一位数字 4 → 5：第 2 行
        val broken = listOf(lines[0], lines[1].replaceFirst("08264", "08265"), lines[2]).joinToString("\n")
        val r = TleParser.parse(broken)
        assertTrue(r.elements.isEmpty())
        assertEquals(TleProblem.BadChecksum(2), r.problem)

        val broken2 = listOf(lines[0], lines[1], lines[2].replaceFirst("51.6416", "51.6417")).joinToString("\n")
        assertEquals(TleProblem.BadChecksum(3), TleParser.parse(broken2).problem)
    }

    @Test
    fun `a dropped space is reported as a length problem`() {
        val lines = issText.lines()
        val short = listOf(lines[0], lines[1].replaceFirst("  00000-0", " 00000-0"), lines[2]).joinToString("\n")
        val r = TleParser.parse(short)
        assertTrue(r.elements.isEmpty())
        assertEquals(TleProblem.BadLength(2), r.problem)
    }

    @Test
    fun `name line with a leading zero is stripped`() {
        val r = TleParser.parse("0 ISS (ZARYA)\n" + issText.lines().drop(1).joinToString("\n"))
        assertEquals("ISS (ZARYA)", r.elements.single().name)
    }

    @Test
    fun `sets are found inside other text, with windows line ends and trailing spaces`() {
        val text = "Here are the elements:\r\n\r\n" +
            issText.lines().joinToString("\r\n") { "$it   " } +
            "\r\nsome footer\r\n" + testSatText + "\n"
        val r = TleParser.parse(text)
        assertNull(r.problem)
        assertEquals(listOf(25544, 88888), r.elements.map { it.catalogNumber })
        assertEquals("ISS (ZARYA)", r.elements[0].name)
        // 88888 前面一行是「some footer」，被当作名称
        assertEquals("some footer", r.elements[1].name)
    }

    @Test
    fun `text without any two-line set says none found`() {
        val r = TleParser.parse("hello\nworld")
        assertEquals(TleProblem.NoneFound, r.problem)
        assertTrue(r.elements.isEmpty())
    }

    @Test
    fun `mismatched catalog numbers between the two lines are rejected`() {
        val l2 = withChecksum(issText.lines()[2].replaceFirst("2 25544", "2 25545"))
        val r = TleParser.parse(issText.lines()[1] + "\n" + l2)
        assertEquals(TleProblem.NumberMismatch(2), r.problem)
    }

    @Test
    fun `one bad set among good ones is skipped and reported`() {
        val lines = issText.lines()
        val bad = listOf(lines[1].replaceFirst("08264", "08265"), lines[2]).joinToString("\n")
        val r = TleParser.parse(bad + "\n" + testSatText)
        assertEquals(listOf(88888), r.elements.map { it.catalogNumber })
        assertEquals(1, r.skipped)
        assertEquals(TleProblem.BadChecksum(1), r.problem)
    }

    @Test
    fun `a damaged element line is not taken as the next name`() {
        val lines = issText.lines()
        val shortLine2 = lines[2].replaceFirst("  51.6416", " 51.6416")
        val r = TleParser.parse(listOf(lines[1], shortLine2, testSatText).joinToString("\n"))
        assertEquals(TleProblem.BadLength(2), r.problem)
        assertNull(r.elements.single().name)
    }

    @Test
    fun `epoch is year start plus fractional day`() {
        val iss = TleParser.parse(issText).elements.single()
        assertEquals(1_221_913_540_104L.toDouble(), iss.epochMillis.toDouble(), 1.0)
        val s = TleParser.parse(testSatText).elements.single()
        val date = Instant.ofEpochMilli(s.epochMillis).atZone(ZoneOffset.UTC)
        assertEquals(1980, date.year)
        assertEquals(275, date.dayOfYear)
    }

    @Test
    fun `exponent fields`() {
        assertEquals(0.66816e-4, TleParser.exponential(" 66816-4")!!, 1e-15)
        assertEquals(-0.11606e-4, TleParser.exponential("-11606-4")!!, 1e-15)
        assertEquals(0.0, TleParser.exponential(" 00000-0")!!, 0.0)
        assertEquals(0.12345, TleParser.exponential(" 12345+0")!!, 1e-15)
        assertNull(TleParser.exponential(" 1x345-4"))
    }

    @Test
    fun `checksum counts digits and minus signs`() {
        assertTrue(TleParser.checksumOk(issText.lines()[1]))
        assertFalse(TleParser.checksumOk(issText.lines()[1].dropLast(1) + "8"))
        assertFalse(TleParser.checksumOk("1 25544"))
    }

    @Test
    fun `only the first 200 are kept, plus the two stations wherever they are`() {
        val base = issText.lines()
        fun set(number: Int): String {
            val n = number.toString().padStart(5, '0')
            val l1 = withChecksum(base[1].replaceFirst("1 25544", "1 $n"))
            val l2 = withChecksum(base[2].replaceFirst("2 25544", "2 $n"))
            return "SAT $number\n$l1\n$l2"
        }
        val numbers = (10_001..10_250).toList()
        val text = (numbers.map(::set) + set(TleParser.CSS) + set(TleParser.ISS)).joinToString("\n")
        val r = TleParser.parse(text)
        assertNull(r.problem)
        assertEquals(TleParser.MAX_ELEMENTS + 2, r.elements.size)
        assertEquals(50, r.dropped)
        assertEquals(numbers.take(200) + listOf(TleParser.CSS, TleParser.ISS), r.elements.map { it.catalogNumber })
    }

    @Test
    fun `a satellite listed twice keeps its newest set and is not counted as dropped`() {
        val base = issText.lines()
        val newer = listOf(base[0], withChecksum(base[1].replace("08264.51782528", "08270.51782528")), base[2]).joinToString("\n")
        // 旧的在前、新一期追加在后
        val r = TleParser.parse(issText + "\n" + testSatText + "\n" + newer)
        assertNull(r.problem)
        assertEquals(listOf(TleParser.ISS, 88888), r.elements.map { it.catalogNumber })
        assertEquals(0, r.dropped)
        assertEquals(TleParser.epochMillis("08", "270.51782528"), r.elements.first().epochMillis)
        // 新的在前也一样
        val reversed = TleParser.parse(newer + "\n" + issText)
        assertEquals(0, reversed.dropped)
        assertEquals(r.elements.first().epochMillis, reversed.elements.single().epochMillis)
    }

    @Test
    fun `text form round-trips`() {
        val all = TleParser.parse(issText + "\n" + testSatText).elements
        val again = TleParser.parse(SatPassModel.serialize(all)).elements
        assertEquals(all, again)
    }

    @Test
    fun `alpha-5 catalog numbers`() {
        val base = issText.lines()
        val l1 = withChecksum(base[1].replaceFirst("1 25544", "1 A0001"))
        val l2 = withChecksum(base[2].replaceFirst("2 25544", "2 A0001"))
        assertEquals(100_001, TleParser.parse("$l1\n$l2").elements.single().catalogNumber)
    }

    private fun withChecksum(line: String): String = line.dropLast(1) + TleParser.checksumOf(line)
}
