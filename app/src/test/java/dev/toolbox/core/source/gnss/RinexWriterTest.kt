package dev.toolbox.core.source.gnss

import java.time.Duration
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RinexWriterTest {

    /** 内存里的「文件」：ASCII，一个字符一个字节。 */
    private class MemoryOutput : RinexOutput {
        val text = StringBuilder()
        var appends = 0
        var overwrites = 0
        override val size: Long get() = text.length.toLong()
        override fun append(bytes: ByteArray) {
            appends++
            text.append(String(bytes, Charsets.US_ASCII))
        }
        override fun overwrite(position: Long, bytes: ByteArray) {
            overwrites++
            val s = String(bytes, Charsets.US_ASCII)
            require(position + s.length <= text.length)
            text.replace(position.toInt(), position.toInt() + s.length, s)
        }
    }

    private val start: Long = Duration.between(
        LocalDateTime.of(1980, 1, 6, 0, 0),
        LocalDateTime.of(2026, 12, 4, 2, 15, 36),
    ).seconds * 1_000_000_000L + 123_456_700L

    private val info = RinexInfo("dev.toolbox 0.0.1", "Pixel GNSS 1.0", "Android 14", 0L)
    private val l1 = 1575.42e6
    private val l5 = 1176.45e6
    private val lambda1 = SPEED_OF_LIGHT_MPS / l1

    private fun gps(
        svid: Int,
        hz: Double = l1,
        range: Double? = 21_234_567.123,
        adr: Double = 1000.0,
        adrState: Int = RawState.ADR_VALID,
        cn0: Double = 45.2,
        prr: Double = -100.0,
        type: Int = RawConstellation.GPS,
    ) = GnssObservation(type, svid, hz, cn0, prr, adrState, adrMeters = adr, pseudorangeMeters = range)

    private fun snap(gpsNanos: Long?, observations: List<GnssObservation>, serial: Int = 0) = GnssMeasurementSnapshot(
        GnssRawStatus.RUNNING, observations, emptyList(), 0L,
        clock = GnssClockData(0L, leapSecond = 18),
        reference = gpsNanos?.let { ClockReference(0L, 0.0, 0, serial) },
        gpsTimeNanos = gpsNanos,
    )

    private fun headerLines(text: String) = text.substring(0, text.indexOf("END OF HEADER") + 21).split("\n").filter { it.isNotEmpty() }

    private fun String.labelIs(label: String) = length >= 60 && substring(60).trimEnd() == label

    private fun body(text: String) = text.substring(text.indexOf("END OF HEADER") + 21).split("\n").filter { it.isNotEmpty() }

    @Test fun headerLinesAreEightyColumnsWithLabelsAtColumn61() {
        val out = MemoryOutput()
        val writer = RinexObsWriter(info)
        assertTrue(writer.write(snap(start, listOf(gps(5))), out))
        val header = headerLines(out.text.toString())
        header.forEach { line ->
            assertEquals(line, 80, line.length)
            assertTrue(line, line.all { it in ' '..'~' })
        }
        val labels = header.map { it.substring(60).trimEnd() }
        assertEquals("RINEX VERSION / TYPE", labels.first())
        assertEquals("END OF HEADER", labels.last())
        for (required in listOf(
            "PGM / RUN BY / DATE", "MARKER NAME", "MARKER TYPE", "OBSERVER / AGENCY", "REC # / TYPE / VERS", "ANT # / TYPE",
            "APPROX POSITION XYZ", "ANTENNA: DELTA H/E/N", "SYS / # / OBS TYPES", "SYS / PHASE SHIFT",
            "GLONASS SLOT / FRQ #", "GLONASS COD/PHS/BIS", "TIME OF FIRST OBS", "SIGNAL STRENGTH UNIT", "LEAP SECONDS",
        )) {
            assertTrue(required, required in labels)
        }
        val first = header.first()
        assertEquals("     3.05", first.substring(0, 9))
        assertEquals("OBSERVATION DATA", first.substring(20, 36))
        assertEquals('M', first[40])
        val rec = header.single { it.labelIs("REC # / TYPE / VERS") }
        assertEquals("Pixel GNSS 1.0", rec.substring(20, 40).trimEnd())
        assertEquals("Android 14", rec.substring(40, 60).trimEnd())
        val pos = header.single { it.labelIs("APPROX POSITION XYZ") }
        assertEquals("        0.0000        0.0000        0.0000", pos.substring(0, 42))
        assertEquals(
            "  2026    12     4     2    15   36.1234567     GPS",
            header.single { it.labelIs("TIME OF FIRST OBS") }.substring(0, 51),
        )
        assertEquals("G    4 C1C L1C D1C S1C", header.single { it.labelIs("SYS / # / OBS TYPES") }.substring(0, 22))
        assertEquals("G L1C  0.00000", header.single { it.labelIs("SYS / PHASE SHIFT") }.substring(0, 14).trimEnd())
        assertEquals("  0", header.single { it.labelIs("GLONASS SLOT / FRQ #") }.substring(0, 4).trimEnd())
        assertEquals("    18", header.single { it.labelIs("LEAP SECONDS") }.substring(0, 6))
    }

    @Test fun epochAndObservationColumns() {
        val out = MemoryOutput()
        val writer = RinexObsWriter(info)
        writer.write(snap(start, listOf(gps(5), gps(12, range = null))), out)
        val lines = body(out.text.toString())
        assertEquals("> 2026 12 04 02 15 36.1234567  0  2", lines[0])
        val g05 = lines[1]
        assertEquals("G05", g05.substring(0, 3))
        // C1C：F14.3，有相位时信号强度跟着相位、伪距这格不带
        assertEquals("  21234567.123", g05.substring(3, 17))
        assertEquals("  ", g05.substring(17, 19))
        // L1C：ADR / λ，第一次出现失锁位 1，信号强度 int(45.2 / 6) = 7
        assertEquals(String.format(java.util.Locale.ROOT, "%14.3f", 1000.0 / lambda1), g05.substring(19, 33))
        assertEquals("17", g05.substring(33, 35))
        // D1C：−伪距率 / λ（伪距率 −100 m/s 在接近，多普勒为正）
        assertEquals(String.format(java.util.Locale.ROOT, "%14.3f", 100.0 / lambda1), g05.substring(35, 49))
        assertEquals("        45.200", g05.substring(51, 65))
        // 最后一格的失锁、信号强度两位是空的，行尾省掉
        assertEquals(3 + 3 * 16 + 14, g05.length)
        // 没有伪距的卫星：C 那一格空着
        val g12 = lines[2]
        assertEquals("G12" + " ".repeat(16), g12.substring(0, 19))
    }

    @Test fun newCodesRewriteFixedSizeHeaderInPlace() {
        val out = MemoryOutput()
        val writer = RinexObsWriter(info)
        writer.write(snap(start, listOf(gps(5))), out)
        val headerEnd = out.text.indexOf("END OF HEADER")
        val firstEpoch = out.text.substring(headerEnd)
        // 第二个历元多了 L5 和 GLONASS：观测码表、相位修正、GLONASS 频道都要改
        val glo = gps(9, hz = 1602.5625e6, type = RawConstellation.GLONASS)
        assertTrue(writer.write(snap(start + 1_000_000_000L, listOf(gps(5), gps(5, hz = l5), glo)), out))
        assertEquals(headerEnd, out.text.indexOf("END OF HEADER"))
        assertTrue(out.text.substring(headerEnd).startsWith(firstEpoch))
        val header = headerLines(out.text.toString())
        assertEquals(
            listOf("G    8 C1C L1C D1C S1C C5Q L5Q D5Q S5Q", "R    4 C1C L1C D1C S1C"),
            header.filter { it.labelIs("SYS / # / OBS TYPES") }.map { it.substring(0, 60).trimEnd() },
        )
        assertEquals(
            listOf("G L1C  0.00000", "G L5Q -0.25000", "R L1C  0.00000"),
            header.filter { it.labelIs("SYS / PHASE SHIFT") }.map { it.substring(0, 60).trimEnd() },
        )
        assertEquals("  1 R09  1", header.single { it.labelIs("GLONASS SLOT / FRQ #") }.substring(0, 60).trimEnd())
        val lines = body(out.text.toString())
        assertEquals("> 2026 12 04 02 15 37.1234567  0  2", lines[2])
        // 第一个历元只有四列，行尾省掉；第二个历元的 G05 有八列
        assertTrue(lines[1].length <= 3 + 4 * 16)
        assertTrue(lines[3].length > 3 + 4 * 16)
        // L5Q 的相位加了 −1/4 周
        val l5q = lines[3].substring(3 + 5 * 16, 3 + 5 * 16 + 14).trim().toDouble()
        assertEquals(1000.0 / (SPEED_OF_LIGHT_MPS / l5) - 0.25, l5q, 0.001)
        assertTrue(lines[4].startsWith("R09"))
        assertEquals(2, out.appends)
    }

    @Test fun lossOfLockIndicators() {
        val out = MemoryOutput()
        val writer = RinexObsWriter(info)
        fun lli(line: String) = line[3 + 16 + 14]
        writer.write(snap(start, listOf(gps(5))), out)
        writer.write(snap(start + 1_000_000_000L, listOf(gps(5))), out)
        assertEquals(' ', lli(body(out.text.toString()).last()))
        writer.write(snap(start + 2_000_000_000L, listOf(gps(5, adrState = RawState.ADR_VALID or RawState.ADR_CYCLE_SLIP))), out)
        assertEquals('1', lli(body(out.text.toString()).last()))
        writer.write(snap(start + 3_000_000_000L, listOf(gps(5, adrState = RawState.ADR_VALID or RawState.ADR_HALF_CYCLE_REPORTED))), out)
        assertEquals('2', lli(body(out.text.toString()).last()))
        // 相位断了一个历元（无效）再回来：失锁
        writer.write(snap(start + 4_000_000_000L, listOf(gps(5, adrState = 0))), out)
        assertEquals(' ', lli(body(out.text.toString()).last().padEnd(40)))
        writer.write(snap(start + 5_000_000_000L, listOf(gps(5))), out)
        assertEquals('1', lli(body(out.text.toString()).last()))
        // 钟基准重取（硬件钟不连续）：所有相位失锁
        writer.write(snap(start + 6_000_000_000L, listOf(gps(5)), serial = 1), out)
        assertEquals('1', lli(body(out.text.toString()).last()))
    }

    @Test fun skippedEpochsAreCountedAndWriteNothing() {
        val out = MemoryOutput()
        val writer = RinexObsWriter(info)
        assertFalse(writer.write(snap(null, listOf(gps(5))), out))
        assertEquals(0L, out.size)
        assertTrue(writer.write(snap(start, listOf(gps(5))), out))
        val size = out.size
        assertFalse(writer.write(snap(start, listOf(gps(5))), out))
        assertFalse(writer.write(snap(start - 1, listOf(gps(5))), out))
        assertFalse(writer.write(snap(start + 1_000_000_000L, emptyList()), out))
        // GLONASS 不知道轨位号的、不认识的观测码：不写，计数；只剩它们时整个历元跳过
        val unknownSlot = gps(100, hz = 1602.0e6, type = RawConstellation.GLONASS)
        val badCode = gps(6).copy(codeType = "Q")
        assertFalse(writer.write(snap(start + 2_000_000_000L, listOf(unknownSlot, badCode)), out))
        assertEquals(size, out.size)
        assertEquals(
            RinexStats(
                epochsWritten = 1, skippedNoClock = 1, skippedEmpty = 2, skippedOutOfOrder = 2, lastSatellites = 1,
                unknownSlot = 1, unmapped = 1,
            ),
            writer.stats,
        )
    }

    /**
     * 一颗远离中的卫星（伪距率 +500 m/s）连续十个历元：相位每秒增加 500 / λ 周、多普勒是 −500 / λ Hz。
     * 顺便把文件写到 build/ 下，给仓库外的独立检查脚本用。
     */
    @Test fun phaseGrowsWithRangeWhileDopplerIsNegativeForReceding() {
        val out = MemoryOutput()
        val writer = RinexObsWriter(info)
        for (i in 0 until 10) {
            val obs = listOf(
                gps(5, range = 21_000_000.0 + 500.0 * i, adr = 500.0 * i, prr = 500.0),
                gps(5, hz = l5, range = 21_000_002.0 + 500.0 * i, adr = 500.0 * i, prr = 500.0),
                gps(9, hz = 1602.5625e6, range = 20_100_000.0 - 300.0 * i, adr = -300.0 * i, prr = -300.0, type = RawConstellation.GLONASS),
            )
            assertTrue(writer.write(snap(start + i * 1_000_000_000L, obs), out))
        }
        val lines = body(out.text.toString()).filter { it.startsWith("G05") }
        val l1 = lines.map { it.substring(19, 33).trim().toDouble() }
        val d1 = lines.map { it.substring(35, 49).trim().toDouble() }
        for (k in 1 until l1.size) {
            val rate = l1[k] - l1[k - 1]
            assertEquals(500.0 / lambda1, rate, 0.002)
            assertEquals(-rate, d1[k], 0.002)
        }
        java.io.File("build").takeIf { it.isDirectory }?.let { java.io.File(it, "rinex-sample.obs").writeText(out.text.toString()) }
    }

    @Test fun addingASlotDoesNotMoveAnyEarlierSample() {
        val writer = RinexObsWriter(info)
        val out = MemoryOutput()
        fun rows(k: Int) = listOf(gps(1), gps(2, hz = l5)) + List(k) { idx ->
            gps(idx + 1, hz = 1602e6 + 562500.0 * (idx - 4), type = RawConstellation.GLONASS)
        }
        assertTrue(writer.write(snap(start, rows(8)), out))
        val first = body(out.text.toString())
        assertTrue(writer.write(snap(start + 1_000_000_000L, rows(8).reversed()), out))
        assertEquals(0, out.overwrites)
        assertTrue(writer.write(snap(start + 2_000_000_000L, rows(9)), out))
        assertEquals(1, out.overwrites)
        assertEquals(2, headerLines(out.text.toString()).count { it.labelIs("GLONASS SLOT / FRQ #") })
        assertEquals(first, body(out.text.toString()).take(first.size))
    }

    @Test fun roundingAtAFourteenColumnBoundaryMatchesTheOriginalFormatter() {
        val rng = kotlin.random.Random(8812)
        val width = " ".repeat(14)
        fun compare(n: Double) {
            val text = String.format(java.util.Locale.ROOT, "%14.3f", n)
            assertEquals(n.toString(), if (text.length > 14) width else text, f14(n))
        }
        for (n in listOf(0.0, -0.0, -0.0005, 9999999999.9995, -999999999.9995)) {
            compare(n)
            compare(Math.nextUp(n))
            compare(Math.nextDown(n))
        }
        repeat(2048) {
            val x = (rng.nextLong(-1_000_000_000_000L, 10_000_000_000_000L) + .5) / 1000
            compare(x)
            compare(Math.nextDown(x))
            compare(Math.nextUp(x))
            compare(rng.nextDouble(-1e9, 1e10))
        }
    }

    @Test fun formattingHelpers() {
        assertEquals("  21234567.123", f14(21_234_567.1234))
        assertEquals("        -0.500", f14(-0.5))
        assertEquals(" ".repeat(14), f14(null))
        assertEquals(" ".repeat(14), f14(Double.NaN))
        assertEquals(" ".repeat(14), f14(1e11))
        assertEquals("G05  21234567.123  ", satelliteLine("G05", listOf(Field(21_234_567.123, 0, 0))).let { it.dropLast(1) + "  " })
        assertEquals("G05" + " ".repeat(16) + "        45.000\n", satelliteLine("G05", listOf(null, Field(45.0))))
        // 秒取整到 100 ns，进位到下一分钟
        assertEquals("> 2026 12 04 02 16  0.0000000  0  1\n", epochLine(start - 123_456_700L + 23_999_999_960L, 0, 1))
        assertEquals("abc_d", ascii("abcéd"))
    }
}
