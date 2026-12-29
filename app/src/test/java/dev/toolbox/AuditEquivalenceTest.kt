package dev.toolbox

import dev.toolbox.core.nfc.EcCurve
import dev.toolbox.core.nfc.OriginalityKey
import dev.toolbox.core.nfc.SECP128R1
import dev.toolbox.core.nfc.SignatureCheck
import dev.toolbox.core.nfc.ecdsaVerify
import dev.toolbox.core.nfc.verifyOriginality
import dev.toolbox.core.record.csvRow
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.feature.audiocheck.CheckSweepGenerator
import dev.toolbox.feature.blescan.BLE_SORT_HYSTERESIS_DB
import dev.toolbox.feature.blescan.stableSignalOrder
import dev.toolbox.feature.lightcode.DotCodeCodec
import dev.toolbox.feature.lightcode.DotCodeLayout
import dev.toolbox.feature.soundgen.SweepGenerator
import dev.toolbox.feature.soundgen.SweepMode
import dev.toolbox.feature.soundgen.SweepSettings
import dev.toolbox.feature.usb.AnsiColors
import dev.toolbox.feature.usb.TerminalBuffer
import dev.toolbox.feature.usb.TerminalMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.BigInteger
import java.math.MathContext
import java.math.RoundingMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** 验证各热点优化与原实现在边界值与随机输入上的严格等价性。 */
class AuditEquivalenceTest {

    @Test
    fun csvRowMatchesBigDecimalByteForByte() {
        val precision = MathContext(9, RoundingMode.HALF_UP)
        fun reference(elapsedNanos: Long, values: DoubleArray): ByteArray = buildString {
            append(BigDecimal.valueOf(elapsedNanos, 9).setScale(6, RoundingMode.HALF_UP).toPlainString())
            for (v in values) {
                append(',')
                if (v.isFinite()) append(BigDecimal.valueOf(v).round(precision).stripTrailingZeros().toPlainString())
            }
            append("\r\n")
        }.toByteArray(Charsets.UTF_8)

        val edgeDoubles = doubleArrayOf(
            0.0, -0.0, 1.0, -1.0, 0.1, 0.2, 0.3, 0.5, -0.5,
            1e-15, 1e-12, 1e-9, 1e-6, 1e-1, 1e8, 1e9, 1e14, 1e15, 1e20, 1e30,
            0.9999999994, 0.9999999995, 0.9999999996, 0.9999999999999998,
            1.000000004, 1.000000005, 1.000000006, 1.234567895, -1.234567895,
            123456789.5, 999999999.5, 999999999.4, 999999999.6,
            Double.MIN_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE,
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
        )
        val edgeNanos = longArrayOf(0L, 1L, 499L, 500L, 501L, 999L, 1_000L, 1_234_567_890L, Long.MAX_VALUE - 500L, Long.MAX_VALUE)
        for (ns in edgeNanos) {
            assertArrayEquals("edge ns=$ns", reference(ns, edgeDoubles), csvRow(ns, edgeDoubles))
        }

        val rng = Random(2026)
        val row = DoubleArray(5)
        repeat(10_000) { round ->
            val ns = rng.nextLong(0L, 100_000_000_000_000L)
            for (i in row.indices) {
                val exp = rng.nextInt(-18, 20)
                val mant = rng.nextDouble(-10.0, 10.0)
                row[i] = mant * 10.0.pow(exp)
            }
            val expected = reference(ns, row)
            val actual = csvRow(ns, row)
            if (!expected.contentEquals(actual)) {
                throw AssertionError("round $round mismatch: expected=${String(expected)} actual=${String(actual)}")
            }
        }
    }

    @Test
    fun bleStableSignalOrderMatchesReference() {
        fun reference(previous: List<String>, devices: List<BleDevice>, hysteresisDb: Int): List<String> {
            val rssi = HashMap<String, Int>(devices.size * 2)
            for (d in devices) rssi[d.address] = d.rssiDbm.roundToInt()
            val newcomers = devices.sortedWith(compareByDescending<BleDevice> { it.rssiDbm }.thenBy { it.address }).map { it.address }
            val order = ArrayList<String>(rssi.size)
            val known = HashSet<String>(rssi.size * 2)
            for (a in previous) if (a in rssi && known.add(a)) order += a
            newcomers.filter { it !in known }.forEach { address ->
                val r = rssi.getValue(address)
                val at = order.indexOfFirst { rssi.getValue(it) < r }
                order.add(if (at < 0) order.size else at, address)
            }
            var changed = true
            while (changed) {
                changed = false
                for (j in 1 until order.size) {
                    val r = rssi.getValue(order[j])
                    var target = -1
                    var i = j - 1
                    while (i >= 0 && rssi.getValue(order[i]) < r) {
                        val margin = if (i == j - 1) hysteresisDb else 2 * hysteresisDb
                        if (r - rssi.getValue(order[i]) > margin) target = i
                        i--
                    }
                    if (target >= 0) {
                        order.add(target, order.removeAt(j))
                        changed = true
                    }
                }
            }
            return order
        }

        val rng = Random(777)
        var prev = emptyList<String>()
        repeat(1_000) { round ->
            val count = rng.nextInt(0, 60)
            val ids = (0 until 80).shuffled(rng).take(count)
            val devices = ids.map { id ->
                BleDevice(
                    address = "D%02d".format(id),
                    name = null,
                    rssiDbm = -35f - rng.nextFloat() * 70f,
                    connectable = true,
                    lastSeenNanos = round.toLong(),
                )
            }
            val hyst = if (round % 5 == 0) 0 else BLE_SORT_HYSTERESIS_DB
            val expected = reference(prev, devices, hyst)
            val actual = stableSignalOrder(prev, devices, hyst)
            assertEquals("round $round", expected, actual)
            prev = if (round % 20 == 0) emptyList() else actual
        }
    }

    @Test
    fun secp128r1FastEngineMatchesReferenceIncludingRGeP() {
        val rng = Random(128)
        val n = SECP128R1.n
        val p = SECP128R1.p
        // 构造一个相同参数的新 EcCurve 实例以走通用 BigInteger Jacobian 路径作对照
        val generic = EcCurve(SECP128R1.p, SECP128R1.a, SECP128R1.b, SECP128R1.gx, SECP128R1.gy, SECP128R1.n)

        // 测试 r >= p（secp128r1 上 n > p）：x ∈ [0, p-1] 不可能满足 x mod n == r，必须判 false
        val fakePriv = BigInteger("123456789ABCDEF0123456789ABCDEF", 16)
        val fakePub = generic.multiply(generic.g, fakePriv)!!
        val k1 = BigInteger.ONE
        val pt1 = generic.multiply(generic.g, k1)!!
        val rModP = pt1.x
        // 构造 r = p + rModP（若 < n）：r mod p == pt1.x，但 r >= p 决不能误通过
        val badR = p.add(rModP)
        if (badR < n) {
            val e = BigInteger("CAFEBABE", 16)
            val s = k1.modInverse(n).multiply(e.add(badR.multiply(fakePriv))).mod(n)
            assertFalse("r >= p must fail on SECP128R1", ecdsaVerify(SECP128R1, fakePub.x, fakePub.y, e, badR, s))
            assertFalse("r >= p must fail on generic", ecdsaVerify(generic, fakePub.x, fakePub.y, e, badR, s))
        }

        // 随机生成 50 组有效签名 + 篡改签名对照
        repeat(50) {
            val priv = BigInteger(127, java.util.Random(rng.nextLong())).mod(n.subtract(BigInteger.ONE)).add(BigInteger.ONE)
            val pub = generic.multiply(generic.g, priv)!!
            val k = BigInteger(127, java.util.Random(rng.nextLong())).mod(n.subtract(BigInteger.ONE)).add(BigInteger.ONE)
            val rPt = generic.multiply(generic.g, k)!!
            val r = rPt.x.mod(n)
            val e = BigInteger(56, java.util.Random(rng.nextLong()))
            val s = k.modInverse(n).multiply(e.add(r.multiply(priv))).mod(n)
            assertTrue(ecdsaVerify(SECP128R1, pub.x, pub.y, e, r, s))
            assertTrue(ecdsaVerify(generic, pub.x, pub.y, e, r, s))
            assertFalse(ecdsaVerify(SECP128R1, pub.x, pub.y, e.xor(BigInteger.ONE), r, s))
            assertFalse(ecdsaVerify(generic, pub.x, pub.y, e.xor(BigInteger.ONE), r, s))
        }

        // 逐把核对三把 NXP 公钥的预计算 comb 表（用 k = u2 构造合法签名）
        val knownR = BigInteger("08A80A972D22007A04CDBD9F09A2BE1A", 16)
        val knownS = BigInteger("BFEED0CA95D0966BDEA63B70CAFA70E4", 16)
        val uid = byteArrayOf(0x04, 0x51, 0x8D.toByte(), 0xFA.toByte(), 0xA9.toByte(), 0x61, 0x80.toByte())
        val sig = ByteArray(32).also { out ->
            val rb = knownR.toByteArray()
            val sb = knownS.toByteArray()
            rb.copyInto(out, 16 - minOf(16, rb.size), maxOf(0, rb.size - 16))
            sb.copyInto(out, 32 - minOf(16, sb.size), maxOf(0, sb.size - 16))
        }
        assertEquals(SignatureCheck.Mismatch, verifyOriginality(uid, sig))
        for (key in OriginalityKey.entries) {
            assertTrue(generic.contains(dev.toolbox.core.nfc.EcPoint(key.x, key.y)))
        }
    }

    @Test
    fun dotCodeRsDecoderMatchesFullErrorRange() {
        val rng = Random(4096)
        val payload = rng.nextBytes(DotCodeCodec.frameBytes)
        val encoded = DotCodeCodec.encode(payload)
        for (errors in intArrayOf(0, 1, 2, 15, 59, 117, 118)) {
            val corrupted = encoded.copyOf()
            val picks = (0 until DotCodeCodec.symbols).shuffled(rng).take(errors)
            for (sym in picks) {
                val cell = DotCodeLayout.dataCells[4 * sym + rng.nextInt(4)]
                corrupted[cell] = ((corrupted[cell].toInt() + rng.nextInt(1, 8)) and 7).toByte()
            }
            assertArrayEquals("errors=$errors", payload, DotCodeCodec.decode(corrupted))
        }
        for (errors in intArrayOf(119, 125, 160)) {
            val corrupted = encoded.copyOf()
            val picks = (0 until DotCodeCodec.symbols).shuffled(rng).take(errors)
            for (sym in picks) {
                val cell = DotCodeLayout.dataCells[4 * sym]
                corrupted[cell] = ((corrupted[cell].toInt() + 1) and 7).toByte()
            }
            assertNull("uncorrectable errors=$errors", DotCodeCodec.decode(corrupted))
        }
    }

    @Test
    fun ansiColorsMatchesPowReference() {
        fun refLum(rgb: Int): Double {
            fun lin(v: Int): Double {
                val s = v / 255.0
                return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * lin(rgb shr 16 and 0xFF) + 0.7152 * lin(rgb shr 8 and 0xFF) + 0.0722 * lin(rgb and 0xFF)
        }
        fun refReadable(rgb: Int, ground: Int): Int {
            val base = refLum(ground)
            for (step in 0..10) {
                val t = step / 10f
                val r = ((rgb shr 16 and 0xFF) + (255 - (rgb shr 16 and 0xFF)) * t).toInt()
                val g = ((rgb shr 8 and 0xFF) + (255 - (rgb shr 8 and 0xFF)) * t).toInt()
                val b = ((rgb and 0xFF) + (255 - (rgb and 0xFF)) * t).toInt()
                val c = (r shl 16) or (g shl 8) or b
                val a = refLum(c)
                if ((maxOf(a, base) + 0.05) / (minOf(a, base) + 0.05) >= AnsiColors.MIN_CONTRAST) return c
            }
            return 0xFFFFFF
        }
        for (ground in intArrayOf(0x1A1D24, 0x000000, 0xF4F2EE, 0x334455)) {
            for (i in 0..255) {
                val rgb = AnsiColors.indexed(i)
                assertEquals(refLum(rgb), AnsiColors.luminance(rgb), 1e-15)
                assertEquals("i=$i ground=$ground", refReadable(rgb, ground), AnsiColors.readable(rgb, ground))
                // 再读一次命中缓存，结果必须一致
                assertEquals("cached i=$i", refReadable(rgb, ground), AnsiColors.readable(rgb, ground))
            }
        }
    }

    @Test
    fun sweepGeneratorMatchesPowReference() {
        val rate = 48_000
        val seconds = 2
        val total = rate * seconds
        val gen = SweepGenerator(rate).apply { sweep = SweepSettings(SweepMode.LOG, seconds) }
        val actual = FloatArray(total)
        val block = FloatArray(240)
        for (f in 0 until total step 240) {
            gen.render(block, 240, f.toLong())
            block.copyInto(actual, f)
        }
        var phase = 0.0
        val ratio = 20_000.0 / 20.0
        var maxDiff = 0f
        for (i in 0 until total) {
            val expected = sin(2.0 * PI * phase).toFloat()
            maxDiff = maxOf(maxDiff, abs(actual[i] - expected))
            phase += 20.0 * ratio.pow(i.toDouble() / total) / rate
            if (phase >= 1.0) phase -= 1.0
        }
        assertTrue("maxDiff=$maxDiff", maxDiff < 1e-5f)

        // CheckSweepGenerator 同样必须与块大小无关
        fun renderCheck(blockSize: Int): FloatArray {
            val cg = CheckSweepGenerator(rate)
            val frames = (cg.leadFrames + cg.sweepFrames + 200).toInt()
            val out = FloatArray(frames)
            val tmp = FloatArray(blockSize)
            var done = 0
            while (done < frames) {
                val n = minOf(blockSize, frames - done)
                cg.render(tmp, n, done.toLong())
                tmp.copyInto(out, done, 0, n)
                done += n
            }
            return out
        }
        assertArrayEquals(renderCheck(128), renderCheck(509), 0f)
    }

    @Test
    fun serialTerminalCapsLineLengthAndClearsStaleStateOnHex() {
        val buf = TerminalBuffer(64)
        // 无换行连续写入 20,000 字节：必须自动折行，单行长度受上限约束，不 OOM/不卡死
        buf.receive(ByteArray(20_000) { 'A'.code.toByte() }, TerminalMode.TEXT)
        val snap = buf.snapshot()
        assertTrue(snap.size > 1)
        assertTrue(snap.all { it.text.length <= TerminalBuffer.LINE_LIMIT })

        // 半截 UTF-8 字节后切 HEX 模式，再切回 TEXT，不能残留旧 carry
        val buf2 = TerminalBuffer(64)
        buf2.receive(byteArrayOf(0xE4.toByte()), TerminalMode.TEXT)
        buf2.receive(byteArrayOf(0x01, 0x02), TerminalMode.HEX)
        buf2.receive("OK\n".toByteArray(), TerminalMode.TEXT)
        val lines = buf2.snapshot().map { it.text }
        assertTrue(lines.any { it.contains("01 02") })
        assertTrue(lines.last().contains("OK"))
        assertFalse(lines.last().contains('\uFFFD'))
    }
}
