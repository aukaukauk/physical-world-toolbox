package dev.toolbox.feature.dtmf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class DtmfTest {

    // —— 频率表、按键串 ——

    @Test
    fun `keys sit on the standard grid`() {
        assertEquals("123A456B789C*0#D", DtmfKey.entries.joinToString("") { it.label.toString() })
        assertEquals(697 to 1209, DtmfKey.ONE.lowHz to DtmfKey.ONE.highHz)
        assertEquals(770 to 1336, DtmfKey.FIVE.lowHz to DtmfKey.FIVE.highHz)
        assertEquals(941 to 1336, DtmfKey.ZERO.lowHz to DtmfKey.ZERO.highHz)
        assertEquals(941 to 1633, DtmfKey.D.lowHz to DtmfKey.D.highHz)
        assertEquals(DtmfKey.HASH, DtmfKey.of('#'))
        assertNull(DtmfKey.of(' '))
    }

    @Test
    fun `appending stops at the length limit`() {
        var text = ""
        repeat(DtmfMath.MAX_LENGTH + 5) { text = DtmfMath.append(text, DtmfKey.SEVEN) }
        assertEquals(DtmfMath.MAX_LENGTH, text.length)
    }

    @Test
    fun `a long pause starts a new group`() {
        var text = DtmfMath.append("", DtmfKey.ONE, gapSeconds = 10.0)
        assertEquals("1", text)
        text = DtmfMath.append(text, DtmfKey.TWO, gapSeconds = 0.2)
        text = DtmfMath.append(text, DtmfKey.THREE, gapSeconds = 2.5)
        assertEquals("12 3", text)
        assertEquals(listOf(DtmfKey.ONE, DtmfKey.TWO, DtmfKey.THREE), DtmfMath.keysOf(text))
    }

    @Test
    fun `backspace drops the key and the separator before it`() {
        assertEquals("12", DtmfMath.backspace("12 3"))
        assertEquals("1", DtmfMath.backspace("12"))
        assertEquals("", DtmfMath.backspace(""))
    }

    @Test
    fun `long text keeps the longest tail that fits`() {
        val fitsFive = { shown: String -> shown.length <= 5 }
        assertEquals("123", DtmfMath.tailThatFits("123", fitsFive))
        assertEquals("\u20266789", DtmfMath.tailThatFits("123456789", fitsFive))
        // 末尾那一段开头的空格不留
        assertEquals("\u2026789", DtmfMath.tailThatFits("123456 789", fitsFive))
        // 什么都放不下时也留一个字符
        assertEquals("\u20269", DtmfMath.tailThatFits("123456789") { false })
        assertEquals("", DtmfMath.tailThatFits("") { false })
    }

    // —— 解码 ——

    @Test
    fun `decodes every key`() {
        val all = "123A456B789C*0#D"
        assertEquals(all, decode(tones(all, toneMs = 100, gapMs = 100)))
    }

    @Test
    fun `decodes short tones and repeated keys`() {
        assertEquals("1100##55", decode(tones("1100##55", toneMs = 50, gapMs = 50)))
    }

    @Test
    fun `a held key counts once`() {
        assertEquals("8", decode(tones("8", toneMs = 2000, gapMs = 100)))
    }

    @Test
    fun `decodes quiet tones in noise`() {
        val samples = tones("13800138000", toneMs = 100, gapMs = 100, amplitude = 0.01)
        val random = Random(7)
        for (i in samples.indices) samples[i] += ((random.nextDouble() * 2 - 1) * 0.01).toFloat()
        assertEquals("13800138000", decode(samples))
    }

    @Test
    fun `tolerates uneven loudness and slightly off frequencies`() {
        assertEquals("159D", decode(tones("159D", 100, 100, highGain = 2.5)))
        assertEquals("159D", decode(tones("159D", 100, 100, highGain = 0.4)))
        assertEquals("159D", decode(tones("159D", 100, 100, detune = 1.012)))
        assertEquals("159D", decode(tones("159D", 100, 100, detune = 0.988)))
    }

    @Test
    fun `works at other sample rates and chunk sizes`() {
        assertEquals("2580", decode(tones("2580", 80, 80, rate = 44_100), rate = 44_100, chunk = 441))
        assertEquals("2580", decode(tones("2580", 80, 80, rate = 16_000), rate = 16_000, chunk = 1000))
    }

    @Test
    fun `ignores noise, single tones and voiced sounds`() {
        val random = Random(3)
        assertEquals("", decode(FloatArray(RATE * 2) { ((random.nextDouble() * 2 - 1) * 0.3).toFloat() }))
        assertEquals("", decode(FloatArray(RATE) { (0.2 * sin(2 * PI * 770 * it / RATE)).toFloat() }))
        assertEquals("", decode(FloatArray(RATE) { (0.2 * sin(2 * PI * 1000 * it / RATE)).toFloat() }))
        // 154 Hz 的锯齿波：第 5 个谐波正好是 770 Hz，但能量散在很多谐波上
        assertEquals("", decode(FloatArray(RATE) { (0.3 * (2.0 * ((it * 154.0 / RATE) % 1.0) - 1)).toFloat() }))
        // 低频组里两个一起响，分不出是哪一行
        assertEquals(
            "",
            decode(FloatArray(RATE) { (0.1 * (sin(2 * PI * 697 * it / RATE) + sin(2 * PI * 770 * it / RATE) + sin(2 * PI * 1336 * it / RATE))).toFloat() }),
        )
    }

    @Test
    fun `a fading echo is not a second press`() {
        // 一个键响 100 ms，然后按 60 ms 一半的速度慢慢弱下去（回声），中间没有静下来
        val tone = tones("4", toneMs = 100, gapMs = 0)
        val tailFrames = RATE / 2
        val samples = FloatArray(tone.size + tailFrames)
        tone.copyInto(samples)
        for (i in 0 until tailFrames) {
            val decay = Math.pow(0.5, i / (RATE * 0.06))
            // 接着前面那段的相位（前面先静了 50 ms）
            val t = (tone.size - RATE / 20 + i).toDouble() / RATE
            samples[tone.size + i] = (0.1 * decay * (sin(2 * PI * 770 * t) + sin(2 * PI * 1209 * t))).toFloat()
        }
        assertEquals("4", decode(samples))
    }

    @Test
    fun `reports the key that is sounding`() {
        val decoder = DtmfDecoder(RATE)
        decoder.process(tones("6", toneMs = 200, gapMs = 0)) { }
        assertEquals(DtmfKey.SIX, decoder.current)
        decoder.process(FloatArray(RATE / 5)) { }
        assertNull(decoder.current)
    }

    // —— 发声 ——

    @Test
    fun `a played sequence decodes back`() {
        val generator = DtmfGenerator(RATE)
        val text = "0123456789*#ABCD"
        val job = generator.play(DtmfMath.keysOf(text))
        val samples = render(generator, seconds = text.length * 0.2 + 0.1)
        assertTrue(job.finished)
        assertEquals(text.length - 1, job.position)
        assertEquals(text, decode(samples))
        // 放完以后是静音
        assertTrue(samples.takeLast(RATE / 20).all { it == 0f })
    }

    @Test
    fun `a tap sounds for the minimum time even if released at once`() {
        val generator = DtmfGenerator(RATE)
        generator.press(DtmfKey.NINE)
        generator.release()
        val samples = render(generator, seconds = 0.3)
        val sounding = samples.count { abs(it) > 0.001f }.toDouble() / RATE
        assertTrue("sounded $sounding s", sounding in DtmfMath.MIN_TONE_SECONDS - 0.01..DtmfMath.MIN_TONE_SECONDS + 0.02)
        assertEquals("9", decode(samples))
    }

    @Test
    fun `a held key keeps sounding until released`() {
        val generator = DtmfGenerator(RATE)
        generator.press(DtmfKey.STAR)
        val held = render(generator, seconds = 0.5)
        assertTrue(abs(held.takeLast(480).maxOf { abs(it) } - 2 * DtmfGenerator.TONE_AMPLITUDE.toFloat()) < 0.1f)
        generator.release()
        val after = render(generator, seconds = 0.1, startFrame = held.size.toLong())
        assertTrue(after.takeLast(480).all { it == 0f })
        assertEquals("*", decode(held + after))
    }

    @Test
    fun `tones start and end without a jump`() {
        val generator = DtmfGenerator(RATE)
        generator.play(DtmfMath.keysOf("5D"))
        val samples = render(generator, seconds = 0.5)
        var worst = 0f
        for (i in 1 until samples.size) worst = maxOf(worst, abs(samples[i] - samples[i - 1]))
        // 1633 Hz、幅度 0.35 的正弦相邻两个采样最多差 0.075，两个音叠起来不会超过 0.15
        assertTrue("largest step $worst", worst < 0.15f)
        assertTrue(abs(samples.first()) < 0.01f)
    }

    @Test
    fun `pressing a key interrupts a sequence`() {
        val generator = DtmfGenerator(RATE)
        val job = generator.play(DtmfMath.keysOf("111111"))
        val first = render(generator, seconds = 0.25)
        generator.press(DtmfKey.HASH)
        generator.release()
        val second = render(generator, seconds = 0.5, startFrame = first.size.toLong())
        assertTrue(!job.finished)
        assertEquals("11#", decode(first + second))
    }

    @Test
    fun `a new playback does not resume the old tone`() {
        val generator = DtmfGenerator(RATE)
        generator.press(DtmfKey.TWO)
        render(generator, seconds = 0.2)
        generator.release()
        // 输出停了又重新打开：帧号从 0 重新数，这时没有新的按键，应该是静音
        val restarted = render(generator, seconds = 0.2, startFrame = 0)
        assertTrue(restarted.all { it == 0f })
    }

    private fun render(generator: DtmfGenerator, seconds: Double, startFrame: Long = 0): FloatArray {
        val total = (seconds * RATE).toInt()
        val out = FloatArray(total)
        val buffer = FloatArray(BURST)
        var done = 0
        while (done < total) {
            val n = minOf(BURST, total - done)
            generator.render(buffer, n, startFrame + done)
            buffer.copyInto(out, done, 0, n)
            done += n
        }
        return out
    }

    /** [text] 里的键一个接一个：每个响 [toneMs]，后面静 [gapMs]；最前面先静 50 ms。 */
    private fun tones(
        text: String,
        toneMs: Int,
        gapMs: Int,
        amplitude: Double = 0.1,
        highGain: Double = 1.0,
        detune: Double = 1.0,
        rate: Int = RATE,
    ): FloatArray {
        val lead = rate / 20
        val tone = rate * toneMs / 1000
        val gap = rate * gapMs / 1000
        val out = FloatArray(lead + text.length * (tone + gap))
        text.forEachIndexed { index, c ->
            val key = DtmfKey.of(c)!!
            val start = lead + index * (tone + gap)
            for (i in 0 until tone) {
                val t = i.toDouble() / rate
                out[start + i] = (amplitude * (sin(2 * PI * key.lowHz * detune * t) + highGain * sin(2 * PI * key.highHz * detune * t))).toFloat()
            }
        }
        return out
    }

    private fun decode(samples: FloatArray, rate: Int = RATE, chunk: Int = 960): String {
        val decoder = DtmfDecoder(rate)
        val heard = StringBuilder()
        var at = 0
        while (at < samples.size) {
            val n = minOf(chunk, samples.size - at)
            decoder.process(samples.copyOfRange(at, at + n)) { heard.append(it.label) }
            at += n
        }
        // 末尾补一段静音，让最后一个键收尾
        decoder.process(FloatArray(rate / 10)) { heard.append(it.label) }
        return heard.toString()
    }

    private companion object {
        const val RATE = 48_000
        const val BURST = 192
    }
}
