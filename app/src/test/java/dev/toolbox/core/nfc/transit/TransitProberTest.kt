package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.send
import java.io.IOException
import java.time.LocalDate
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TransitProberTest {
    private val select = "00A4040008A00000063201010500"
    private val balance = "805C000204"
    private val info = "00B095001E"
    private val firstRecord = "00B201C400"
    private val shenzhenSelect = "00A40400075041592E535A5400"
    private val cityUnionSelect = "00A4040009A0000000038698070100"
    private val wuhanSelect = "00A40400094150312E574843544300"
    private val lingnanSelect = "00A40400085041592E4150505900"

    /** 住建部那一项只在 A 型卡上试：A 型卡读完交通联合以后先选它（这里回 6A82），B 型卡直接跳过。 */
    private fun cityUnionAbsent(tech: TransitTech) =
        if (tech == TransitTech.ISO_DEP_A) arrayOf(Exchange(cityUnionSelect, "6A82")) else emptyArray()

    /** 武汉通、岭南通排在钱包族最后：前面的读完以后各选一次（这里都回 6A82）。 */
    private val lastWalletsAbsent = arrayOf(Exchange(wuhanSelect, "6A82"), Exchange(lingnanSelect, "6A82"))

    private val tmoneySelect = "00A4040007D410000003000100"
    private val cashbeeSelect = "00A4040007D410000014000100"

    /** 国内钱包一个都没认出时才试韩国卡：T-money、Cashbee 各选一次（这里都回 6A82）。 */
    private val koreaAbsent = arrayOf(Exchange(tmoneySelect, "6A82"), Exchange(cashbeeSelect, "6A82"))

    private val opalSelect = "905A00000331455300"
    private val clipperSelect = "905A0000039011F200"

    private val cepasSelect = "00A4000002400000"

    /** 新加坡 CEPAS 卡只在 B 型卡上试、排在最前：先按文件号选 4000（这里回 6A82，不是这种卡），A 型卡上不发。 */
    private fun cepasAbsent(tech: TransitTech) =
        if (tech == TransitTech.ISO_DEP_B) arrayOf(Exchange(cepasSelect, "6A82")) else emptyArray()

    /** A 型卡上前两族都没认出时再试 DESFire：这里回 6E00，不是 DESFire 卡，这一族就此跳过。 */
    private val desfireAbsent = arrayOf(Exchange(opalSelect, "6E00"))

    /** 构造的公共应用信息：卡号 3100000000000000001，启用日 2024-02-29，有效期 2034-02-28。 */
    private val publicInfo = "00000000000000000201" + "03100000000000000001" + "202402292034022800009000"

    /** 交通联合从选应用到读完（没有记录）。 */
    private val tUnionCard = arrayOf(
        Exchange(select, "9000"),
        Exchange(balance, "00000AC39000"),
        Exchange(info, publicInfo),
        Exchange(firstRecord, "6A83"),
    )

    /** 卡对一条命令的反应。[response] 写「断开」或「不理」时抛通信异常；[after] 在应答之前跑（拨假时钟用）。 */
    private class Exchange(val command: String, val response: String, val after: () -> Unit = {})

    /**
     * 假卡：按顺序回放「命令 → 响应」，命令不符或多发都算失败。记下重连次数、设过的超时、关了几次。
     * [present] 为 false 时重连失败（卡已经拿开）。
     */
    private class FakeTag(
        override val techs: Set<TransitTech>,
        exchanges: Array<out Exchange>,
        private val present: Boolean = true,
        private val opens: Boolean = true,
        private val felica: FakeFelica? = null,
    ) : TransitTag {
        private val remaining = exchanges.iterator()
        val timeouts = mutableListOf<Int>()
        var reconnects = 0
        var closes = 0
        var openCalls = 0
        var felicaOpenCalls = 0
        val sent = mutableListOf<String>()

        override fun openFelica(): FelicaLink? {
            felicaOpenCalls++
            return felica
        }

        override fun openApdu(): ApduLink? {
            openCalls++
            if (!opens) return null
            return object : ApduLink {
                override fun transceive(command: ByteArray): ByteArray {
                    val hex = command.toHexString().uppercase()
                    sent += hex
                    if (!remaining.hasNext()) throw AssertionError("多余的 APDU：$hex")
                    val next = remaining.next()
                    assertArrayEquals(next.command.hexToByteArray(), command)
                    next.after()
                    return when (next.response) {
                        // 系统异常的消息里可能带着命令的字节
                        "断开" -> throw IOException("Transceive failed: $hex")
                        "不理" -> throw IOException("Tag was lost.")
                        else -> next.response.hexToByteArray()
                    }
                }

                override fun reconnect(): Boolean {
                    reconnects++
                    return present
                }

                override fun setTimeout(millis: Int) {
                    timeouts += millis
                }

                override fun close() {
                    closes++
                }
            }
        }

        fun assertDone() = assertTrue("卡片回放尚有未发出的命令", !remaining.hasNext())
    }

    /** APDU 路的两种卡（FeliCa 走另一条路，见文件末尾）。 */
    private val apduTechs = listOf(TransitTech.ISO_DEP_A, TransitTech.ISO_DEP_B)

    /** 假时钟：毫秒，测试里随时拨。 */
    private var nowMillis = 0L
    private val clock = { nowMillis * 1_000_000 }

    private fun typeA(vararg exchanges: Exchange, present: Boolean = true) =
        FakeTag(setOf(TransitTech.ISO_DEP_A), exchanges, present)

    private fun probe(tag: FakeTag): TransitResult? = TransitProber.read(tag, clock).also { tag.assertDone() }

    /** 只探测给出的这几项钱包，不带前面的新加坡卡、后面的韩国卡和 DESFire 三族。 */
    private fun probe(tag: FakeTag, vararg wallets: WalletVariant): TransitResult? =
        TransitProber.read(tag, clock, wallets.toList(), ksx6924 = emptyList(), desfireCards = emptyList(), cepas = false)
            .also { tag.assertDone() }

    /** 测试用的钱包：读法和交通联合一样，只是选应用的命令、射频类型不同。 */
    private class TestWallet(
        val selectCommand: String,
        override val techs: Set<TransitTech> = setOf(TransitTech.ISO_DEP_A, TransitTech.ISO_DEP_B),
    ) : WalletVariant by TUnionWallet {
        override fun open(apdu: ApduTransport): WalletOpen = selectByName(apdu, selectCommand)
    }

    private val walletOne = TestWallet("00A4040007A000000001000100")
    private val walletTwo = TestWallet("00A4040007A000000002000200")

    @Test fun cardsWithoutIsoDepAreNotProbed() {
        val tag = FakeTag(emptySet(), emptyArray())
        assertEquals(TransitResult.NoSupportedTech, probe(tag))
        assertEquals(0, tag.openCalls)
    }

    @Test fun connectFailureIsNull() {
        val tag = FakeTag(setOf(TransitTech.ISO_DEP_B), emptyArray(), opens = false)
        assertNull(probe(tag))
        assertEquals(1, tag.openCalls)
    }

    @Test fun readsTUnionWithProbeTimeoutFirstAndReadTimeoutOnceRecognized() {
        for (tech in apduTechs) {
            val tag = FakeTag(
                setOf(tech),
                arrayOf(*cepasAbsent(tech), *tUnionCard, *cityUnionAbsent(tech), Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent),
            )
            val card = (probe(tag) as TransitResult.Success).cards.single()
            assertEquals(TransitScheme.T_UNION, card.scheme)
            assertEquals("3100000000000000001", card.cardNumber)
            assertEquals(2755L, card.balanceMinor)
            assertTrue(card.gaps.isEmpty())
            // 读完交通联合再探下一种钱包，探测时又换回短超时；B 型卡在这之前先试新加坡卡
            val cepasProbes = List(cepasAbsent(tech).size) { TransitProber.PROBE_TIMEOUT_MILLIS }
            val probes = List(cityUnionAbsent(tech).size + 1 + lastWalletsAbsent.size) { TransitProber.PROBE_TIMEOUT_MILLIS }
            assertEquals(
                cepasProbes + listOf(TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.READ_TIMEOUT_MILLIS) + probes,
                tag.timeouts,
            )
            // A 型卡上交通联合的选应用仍是第一条命令
            assertEquals(cepasAbsent(tech).map { it.command } + select, tag.sent.take(cepasAbsent(tech).size + 1))
            assertEquals(1, tag.closes)
            assertEquals(0, tag.reconnects)
        }
    }

    @Test fun absentApplicationIsNotATransitCard() {
        val tag = typeA(
            Exchange(select, "6A82"),
            Exchange(cityUnionSelect, "6A82"),
            Exchange(shenzhenSelect, "6A82"),
            *lastWalletsAbsent,
            *koreaAbsent,
            *desfireAbsent,
        )
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertEquals(List(8) { TransitProber.PROBE_TIMEOUT_MILLIS }, tag.timeouts)
        assertEquals(1, tag.closes)
    }

    @Test fun refusedSelectIsReportedWhenItIsTheOnlyProbe() {
        assertEquals(
            TransitResult.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, 0x6985)),
            probe(typeA(Exchange(select, "6985")), TUnionWallet),
        )
        // 别的钱包回 6A82：只有交通联合选不中，照样报出来
        assertEquals(
            TransitResult.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, 0x6985)),
            probe(
                typeA(
                    Exchange(select, "6985"),
                    Exchange(cityUnionSelect, "6A82"),
                    Exchange(shenzhenSelect, "6A82"),
                    *lastWalletsAbsent,
                    *koreaAbsent,
                    *desfireAbsent,
                ),
            ),
        )
    }

    @Test fun silentFirstCommandReconnectsToTellAbsentFromRemoved() {
        val stillThere =
            typeA(
                Exchange(select, "不理"),
                Exchange(cityUnionSelect, "6A82"),
                Exchange(shenzhenSelect, "6A82"),
                *lastWalletsAbsent,
                *koreaAbsent,
                *desfireAbsent,
            )
        assertEquals(TransitResult.NotTransitCard, probe(stillThere))
        assertEquals(1, stillThere.reconnects)
        assertEquals(1, stillThere.closes)

        val removed = typeA(Exchange(select, "不理"), present = false)
        assertEquals(TransitResult.Lost(null), probe(removed))
        assertEquals(1, removed.reconnects)
        assertEquals(1, removed.closes)
    }

    @Test fun lossAfterRecognitionIsNotRetried() {
        val tag = typeA(Exchange(select, "9000"), Exchange(balance, "断开"))
        assertEquals(TransitResult.Lost(TransitScheme.T_UNION), probe(tag))
        assertEquals(0, tag.reconnects)
        assertEquals(1, tag.closes)
    }

    @Test fun lossWhileReadingRecordsKeepsWhatWasRead() {
        val tag = typeA(
            Exchange(select, "9000"),
            Exchange(balance, "00000AC39000"),
            Exchange(info, publicInfo),
            Exchange(firstRecord, "断开"),
        )
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(2755L, card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)), card.gaps)
        assertEquals(0, tag.reconnects)
    }

    @Test fun nothingIsSentOnceTheProbeBudgetIsSpent() {
        nowMillis = 0
        val tag = FakeTag(setOf(TransitTech.ISO_DEP_A), emptyArray())
        val late = TransitProber.read(tag, { (nowMillis.also { nowMillis += TransitProber.PROBE_BUDGET_MILLIS }) * 1_000_000 })
        assertEquals(TransitResult.NotTransitCard, late)
        assertTrue(tag.sent.isEmpty())
        assertEquals(1, tag.closes)
    }

    @Test fun recordsAreSkippedOnceTheTotalBudgetIsSpent() {
        val tag = typeA(
            Exchange(select, "9000"),
            Exchange(balance, "00000AC39000"),
            Exchange(info, publicInfo) { nowMillis = TransitProber.TOTAL_BUDGET_MILLIS.toLong() },
        )
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(2755L, card.balanceMinor)
        assertEquals("3100000000000000001", card.cardNumber)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)), card.gaps)
    }

    @Test fun cardBytesNeverReachTheExceptionChain() {
        val leaky = "805C000204 00000AC3"
        val guarded = guardedTransport { throw IOException("Transceive failed: $leaky") }
        try {
            guarded.send(balance.hexToByteArray())
            fail("应当抛出通信异常")
        } catch (lost: ApduLostException) {
            // 读卡时异常走的就是这条路：guardedTransport 包一层，send 再包一层
            var layer: Throwable? = lost
            val layers = mutableListOf<Throwable>()
            while (layer != null) {
                layers += layer
                assertFalse(layer.message.orEmpty().contains("805C", ignoreCase = true))
                assertFalse(layer.message.orEmpty().contains("0AC3", ignoreCase = true))
                assertFalse(layer.toString().contains("805C", ignoreCase = true))
                assertFalse(layer.toString().contains("0AC3", ignoreCase = true))
                layer = layer.cause
            }
            assertEquals(listOf(ApduLostException::class, CardLostException::class), layers.map { it::class })
            assertEquals("IOException", layers.last().message)
        }
    }

    @Test fun aResultWithALostGapCarriesNoCommandBytes() {
        // 结果类型现在没有字符串字段；这条只防以后给它加上带原始字节的字段
        val tag = typeA(
            Exchange(select, "9000"),
            Exchange(balance, "00000AC39000"),
            Exchange(info, publicInfo),
            Exchange(firstRecord, "断开"),
        )
        val result = probe(tag) as TransitResult.Success
        assertEquals(TransitGap.Cause.LOST, result.cards.single().gaps.single().cause)
        assertFalse(result.toString().contains(firstRecord, ignoreCase = true))
        assertFalse(result.toString().contains("0AC3", ignoreCase = true))
    }

    @Test fun cancellationIsNotTurnedIntoALostCard() {
        val guarded = guardedTransport { throw CancellationException("cancelled") }
        try {
            guarded.transceive(select.hexToByteArray())
            fail("取消应当原样抛出")
        } catch (_: CancellationException) {
            // 期望的结果
        }
    }

    @Test fun everyWalletIsTriedAndEachRecognizedOneIsRead() {
        val tag = typeA(
            Exchange(walletOne.selectCommand, "9000"),
            Exchange(balance, "000003E89000"),
            Exchange(info, publicInfo),
            Exchange(firstRecord, "6A83"),
            Exchange(walletTwo.selectCommand, "6A82"),
            *tUnionCard,
        )
        val cards = (probe(tag, walletOne, walletTwo, TUnionWallet) as TransitResult.Success).cards
        assertEquals(listOf(1000L, 2755L), cards.map { it.balanceMinor })
        assertEquals(
            listOf(
                TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.READ_TIMEOUT_MILLIS,
                TransitProber.PROBE_TIMEOUT_MILLIS,
                TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.READ_TIMEOUT_MILLIS,
            ),
            tag.timeouts,
        )
    }

    @Test fun walletsAfterRecognitionAreNotHeldToTheProbeBudget() {
        val tag = typeA(
            Exchange(walletOne.selectCommand, "9000"),
            Exchange(balance, "000003E89000"),
            Exchange(info, publicInfo),
            Exchange(firstRecord, "6A83") { nowMillis = TransitProber.PROBE_BUDGET_MILLIS + 1L },
            Exchange(walletTwo.selectCommand, "6A82"),
        )
        assertEquals(1, (probe(tag, walletOne, walletTwo) as TransitResult.Success).cards.size)
    }

    @Test fun removalWhileReadingOneWalletStopsTheRest() {
        val tag = typeA(
            Exchange(walletOne.selectCommand, "9000"),
            Exchange(balance, "000003E89000"),
            Exchange(info, "断开"),
        )
        val card = (probe(tag, walletOne, walletTwo) as TransitResult.Success).cards.single()
        assertEquals(1000L, card.balanceMinor)
        assertEquals(0, tag.reconnects)
    }

    @Test fun walletsLimitedToTypeAAreSkippedOnTypeB() {
        val typeAOnly = TestWallet("00A4040007A000000003000300", setOf(TransitTech.ISO_DEP_A))
        val tag = FakeTag(setOf(TransitTech.ISO_DEP_B), arrayOf(Exchange(walletOne.selectCommand, "6A82")))
        assertEquals(TransitResult.NotTransitCard, probe(tag, typeAOnly, walletOne))
    }

    @Test fun twoSilentProbesInARowEndTheFamily() {
        val tag = typeA(Exchange(walletOne.selectCommand, "不理"), Exchange(walletTwo.selectCommand, "不理"))
        assertEquals(TransitResult.NotTransitCard, probe(tag, walletOne, walletTwo, TUnionWallet))
        assertEquals(2, tag.reconnects)
    }

    @Test fun oneSilentProbeDoesNotStopTheNext() {
        val tag = typeA(Exchange(walletOne.selectCommand, "不理"), *tUnionCard)
        val result = probe(tag, walletOne, TUnionWallet)
        assertEquals(TransitScheme.T_UNION, (result as TransitResult.Success).cards.single().scheme)
        assertEquals(1, tag.reconnects)
    }

    @Test fun aRecognizedCardIsKeptWhenTheNextProbeFindsTheCardGone() {
        val tag = typeA(
            Exchange(walletOne.selectCommand, "9000"),
            Exchange(balance, "000003E89000"),
            Exchange(info, publicInfo),
            Exchange(firstRecord, "6A83"),
            Exchange(walletTwo.selectCommand, "不理"),
            present = false,
        )
        val card = (probe(tag, walletOne, walletTwo) as TransitResult.Success).cards.single()
        assertEquals(1000L, card.balanceMinor)
        assertTrue(card.gaps.isEmpty())
        assertEquals(1, tag.reconnects)
    }

    @Test fun anEarlierFailureIsKeptWhenTheNextProbeFindsTheCardGone() {
        val tag = typeA(
            Exchange(walletOne.selectCommand, "9000"),
            // 余额被拒、选应用时也没带卡信息：这一项认出来了，却一项能显示的都没有
            Exchange(balance, "6985"),
            Exchange(walletTwo.selectCommand, "不理"),
            present = false,
        )
        assertEquals(
            TransitResult.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x6985)),
            probe(tag, walletOne, walletTwo),
        )
        assertEquals(1, tag.reconnects)
    }

    @Test fun theSameRefusalFromEverySelectMeansSelectByNameIsUnsupported() {
        val tag = typeA(Exchange(walletOne.selectCommand, "6D00"), Exchange(select, "6D00"))
        assertEquals(TransitResult.NotTransitCard, probe(tag, walletOne, TUnionWallet))
    }

    @Test fun theFirstRefusalIsReportedWhenAnswersDiffer() {
        val tag = typeA(Exchange(walletOne.selectCommand, "6985"), Exchange(select, "6A82"))
        assertEquals(
            TransitResult.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, 0x6985)),
            probe(tag, walletOne, TUnionWallet),
        )
    }

    @Test fun aRecognizedCardWinsOverAnEarlierRefusal() {
        val tag = typeA(Exchange(walletOne.selectCommand, "6985"), *tUnionCard)
        val result = probe(tag, walletOne, TUnionWallet)
        assertEquals(2755L, (result as TransitResult.Success).cards.single().balanceMinor)
    }

    /** 深圳通从选应用到读完（没有记录）：卡号 735902418，余额 17.60 元。 */
    private val shenzhenCard = arrayOf(
        Exchange(shenzhenSelect, "9000"),
        Exchange(balance, "800006E09000"),
        Exchange("00B0950000", "00".repeat(16) + "D2FADC2B" + "20200101" + "20301231" + "00000000" + "9000"),
        Exchange(firstRecord, "6A83"),
    )

    @Test fun `a Shenzhen-only card is found after T-Union is absent`() {
        for (tech in apduTechs) {
            val tag = FakeTag(
                setOf(tech),
                arrayOf(*cepasAbsent(tech), Exchange(select, "6A82"), *cityUnionAbsent(tech), *shenzhenCard, *lastWalletsAbsent),
            )
            val card = (probe(tag) as TransitResult.Success).cards.single()
            assertEquals(TransitScheme.SHENZHEN, card.scheme)
            assertEquals("735902418", card.cardNumber)
            assertEquals(1760L, card.balanceMinor)
            // 钱包族里该试的选应用都发了；住建部只在 A 型卡上
            val selects = listOf(select) + cityUnionAbsent(tech).map { it.command } + shenzhenSelect + wuhanSelect + lingnanSelect
            assertEquals(selects, tag.sent.filter { it.startsWith("00A404") })
        }
    }

    @Test fun `a card with T-Union and Shenzhen lists both without interleaving commands`() {
        val tag = typeA(*tUnionCard, Exchange(cityUnionSelect, "6A82"), *shenzhenCard, *lastWalletsAbsent)
        val cards = (probe(tag) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.SHENZHEN), cards.map { it.scheme })
        assertEquals(listOf(2755L, 1760L), cards.map { it.balanceMinor })
        // 交通联合的命令全部发完才选下一个
        val expected = tUnionCard.map { it.command } + cityUnionSelect + shenzhenCard.map { it.command } + wuhanSelect + lingnanSelect
        assertEquals(expected, tag.sent)
    }

    @Test fun `the other wallets are still tried after T-Union once the probe budget is spent`() {
        val tag = typeA(
            Exchange(select, "9000"),
            Exchange(balance, "00000AC39000"),
            Exchange(info, publicInfo),
            Exchange(firstRecord, "6A83") { nowMillis = TransitProber.PROBE_BUDGET_MILLIS + 1L },
            Exchange(cityUnionSelect, "6A82"),
            Exchange(shenzhenSelect, "6A82"),
            *lastWalletsAbsent,
        )
        assertEquals(TransitScheme.T_UNION, (probe(tag) as TransitResult.Success).cards.single().scheme)
    }

    @Test fun `Shenzhen is not probed once the card is gone after T-Union`() {
        val tag = typeA(Exchange(select, "9000"), Exchange(balance, "断开"))
        assertEquals(TransitResult.Lost(TransitScheme.T_UNION), probe(tag))
        assertFalse(tag.sent.contains(shenzhenSelect))
    }

    @Test fun `a Shenzhen wallet lost right after selection is still listed next to T-Union`() {
        val tag = typeA(*tUnionCard, Exchange(cityUnionSelect, "6A82"), Exchange(shenzhenSelect, "9000"), Exchange(balance, "断开"))
        val cards = (probe(tag) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.SHENZHEN), cards.map { it.scheme })
        assertTrue(cards[0].gaps.isEmpty())
        // 深圳通一项都没读到：各处写「—」，每一部分都说明是卡移开了
        val shenzhen = cards[1]
        assertNull(shenzhen.balanceMinor)
        assertNull(shenzhen.cardNumber)
        assertTrue(shenzhen.transactions.isEmpty())
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true),
            ),
            shenzhen.gaps,
        )
        assertEquals(0, tag.reconnects)
    }

    @Test fun `a Shenzhen wallet whose balance is refused is still listed next to T-Union`() {
        val tag = typeA(
            *tUnionCard,
            Exchange(cityUnionSelect, "6A82"),
            Exchange(shenzhenSelect, "9000"),
            Exchange(balance, "6985"),
            *lastWalletsAbsent,
        )
        val cards = (probe(tag) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.SHENZHEN), cards.map { it.scheme })
        assertTrue(cards[0].gaps.isEmpty())
        val shenzhen = cards[1]
        assertNull(shenzhen.balanceMinor)
        assertNull(shenzhen.cardNumber)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x6985),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6985, skipped = true),
            ),
            shenzhen.gaps,
        )
    }

    @Test fun `an unreadable T-Union wallet keeps its place before a Shenzhen card that was read`() {
        val tag = typeA(Exchange(select, "9000"), Exchange(balance, "6985"), Exchange(cityUnionSelect, "6A82"), *shenzhenCard, *lastWalletsAbsent)
        val cards = (probe(tag) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.SHENZHEN), cards.map { it.scheme })
        assertNull(cards[0].balanceMinor)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x6985),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6985, skipped = true),
            ),
            cards[0].gaps,
        )
        assertEquals(1760L, cards[1].balanceMinor)
        assertTrue(cards[1].gaps.isEmpty())
    }

    /** 余额被拒绝（6985）、没读到别的的一个钱包：页面上各处「—」，余额写原因，记录跟着余额没有去读。 */
    private fun refusedWallet(scheme: TransitScheme) = TransitCard(
        scheme = scheme,
        cardNumber = null,
        balanceMinor = null,
        validFrom = null,
        validUntil = null,
        transactions = emptyList(),
        gaps = listOf(
            TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x6985),
            TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6985, skipped = true),
        ),
    )

    @Test fun `two wallets recognised and neither read are both listed`() {
        for (tech in apduTechs) {
            val tag = FakeTag(
                setOf(tech),
                arrayOf(
                    *cepasAbsent(tech),
                    Exchange(select, "9000"),
                    Exchange(balance, "6985"),
                    *cityUnionAbsent(tech),
                    Exchange(shenzhenSelect, "9000"),
                    Exchange(balance, "6985"),
                    *lastWalletsAbsent,
                ),
            )
            // 认出了两个，不只报第一个：每个各一张，各自说明为什么没读成；后面的韩国卡、DESFire 两族照旧不试
            assertEquals(
                TransitResult.Unread(listOf(refusedWallet(TransitScheme.T_UNION), refusedWallet(TransitScheme.SHENZHEN))),
                probe(tag),
            )
        }
    }

    @Test fun `a refused wallet and one lifted while it is read are both listed`() {
        // 交通联合余额回 6985，接着选中深圳通、读余额时卡被拿开
        val tag = typeA(
            Exchange(select, "9000"),
            Exchange(balance, "6985"),
            Exchange(cityUnionSelect, "6A82"),
            Exchange(shenzhenSelect, "9000"),
            Exchange(balance, "断开"),
        )
        val shenzhenLifted = TransitCard(
            scheme = TransitScheme.SHENZHEN,
            cardNumber = null,
            balanceMinor = null,
            validFrom = null,
            validUntil = null,
            transactions = emptyList(),
            gaps = listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true),
            ),
        )
        assertEquals(TransitResult.Unread(listOf(refusedWallet(TransitScheme.T_UNION), shenzhenLifted)), probe(tag))
        // 拿开以后不重连，也不再选武汉通、岭南通
        assertEquals(0, tag.reconnects)
        assertFalse(tag.sent.contains(wuhanSelect))
    }

    @Test fun `a single wallet recognised and not read is still reported on its own`() {
        val refused = typeA(
            Exchange(select, "9000"),
            Exchange(balance, "6985"),
            Exchange(cityUnionSelect, "6A82"),
            Exchange(shenzhenSelect, "6A82"),
            *lastWalletsAbsent,
        )
        assertEquals(
            TransitResult.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x6985)),
            probe(refused),
        )
        // 下一项选应用时就断了：还不知道那是哪种卡，不算第二个应用
        val gone = typeA(Exchange(select, "9000"), Exchange(balance, "6985"), Exchange(cityUnionSelect, "不理"), present = false)
        assertEquals(
            TransitResult.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x6985)),
            probe(gone),
        )
        assertEquals(1, gone.reconnects)
        // 唯一认出的那个读到一半被拿开
        assertEquals(TransitResult.Lost(TransitScheme.T_UNION), probe(typeA(Exchange(select, "9000"), Exchange(balance, "断开"))))
    }

    /** 住建部卡从选应用到读完：四个记录文件里只有 0x18 有一条记录。 */
    private val cityUnionCard = arrayOf(
        Exchange(cityUnionSelect, "9000"),
        Exchange(balance, "000005789000"),
        Exchange("00B0950000", "0000" + "7100" + "000000000200" + "0000" + "7100000100123456" + "20210301" + "20310228" + "0000" + "9000"),
        Exchange(firstRecord, "0001" + "000000" + "000000C8" + "06" + "710010203040" + "20241205084200" + "9000"),
        Exchange("00B202C400", "6A83"),
        Exchange("00B2018400", "6A82"),
        Exchange("00B201D400", "6A82"),
        Exchange("00B2013400", "6A82"),
    )

    @Test fun `a City Union-only card is read with its city code and raw serial`() {
        val tag = typeA(Exchange(select, "6A82"), *cityUnionCard, Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent)
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(TransitScheme.CITY_UNION, card.scheme)
        assertEquals(1400L, card.balanceMinor)
        assertNull(card.cardNumber)
        assertEquals(
            listOf(
                TransitFact(TransitFactKey.CITY_CODE, TransitFactValue.Code("7100")),
                TransitFact(TransitFactKey.SERIAL_RAW, TransitFactValue.Code("7100000100123456")),
            ),
            card.facts,
        )
        assertEquals(listOf(TransitNotice.CITY_UNION_SERIAL), card.notices)
        assertEquals(1, card.transactions.size)
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `a card with T-Union and City Union lists both without interleaving commands`() {
        val tag = typeA(*tUnionCard, *cityUnionCard, Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent)
        val cards = (probe(tag) as TransitResult.Success).cards
        // 交通联合在前，余额各算各的
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.CITY_UNION), cards.map { it.scheme })
        assertEquals(listOf(2755L, 1400L), cards.map { it.balanceMinor })
        assertEquals((tUnionCard + cityUnionCard).map { it.command } + shenzhenSelect + wuhanSelect + lingnanSelect, tag.sent)
        assertEquals(
            listOf(
                TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.READ_TIMEOUT_MILLIS,
                TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.READ_TIMEOUT_MILLIS,
                TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.PROBE_TIMEOUT_MILLIS,
            ),
            tag.timeouts,
        )
    }

    @Test fun `City Union is not selected on a type B card`() {
        // B 型卡上住建部那一项不试：回放里没有它的选应用，发了就会失败
        val tag = FakeTag(
            setOf(TransitTech.ISO_DEP_B),
            arrayOf(Exchange(cepasSelect, "6A82"), Exchange(select, "6A82"), Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent, *koreaAbsent),
        )
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertFalse(tag.sent.contains(cityUnionSelect))
    }

    @Test fun `a Wuhan-only card is found on both card types`() {
        for (tech in apduTechs) {
            val tag = FakeTag(
                setOf(tech),
                arrayOf(
                    *cepasAbsent(tech),
                    Exchange(select, "6A82"),
                    *cityUnionAbsent(tech),
                    Exchange(shenzhenSelect, "6A82"),
                    Exchange(wuhanSelect, "9000"),
                    Exchange(balance, "00000C309000"),
                    Exchange("00B0950000", "00".repeat(20) + "20190601" + "20290531" + "0000" + "9000"),
                    Exchange(firstRecord, "6A83"),
                    Exchange(lingnanSelect, "6A82"),
                ),
            )
            val card = (probe(tag) as TransitResult.Success).cards.single()
            assertEquals(TransitScheme.WUHAN, card.scheme)
            assertEquals(3120L, card.balanceMinor)
            assertNull(card.cardNumber)
            assertTrue(card.gaps.isEmpty())
        }
    }

    /** 岭南通卡信息文件（70 字节）：卡号 5100001234，有效期 2030-12-31。 */
    private val lingnanInfo = ("00".repeat(11) + "5100001234" + "00".repeat(11) + "20301231").padEnd(140, '0') + "9000"
    private val lingnanWalletSelect = "00A40400085041592E5449434C00"

    /** 岭南通从选 PAY.APPY 到读完：一条没有年份的记录。 */
    private val lingnanCard = arrayOf(
        Exchange(lingnanSelect, "9000"),
        Exchange("00B0950000", lingnanInfo),
        Exchange(lingnanWalletSelect, "9000"),
        Exchange(balance, "000007D09000"),
        Exchange(firstRecord, "0005000000000000C80601020304050600FA1205141717" + "9000"),
        Exchange("00B202C400", "6A83"),
    )

    @Test fun `a Lingnan card is read through both of its applications once recognised`() {
        for (tech in apduTechs) {
            lateinit var tag: FakeTag
            // 认出 PAY.APPY 以后，读卡信息和选钱包应用都已经是读取的超时
            val afterRecognition = { assertEquals(TransitProber.READ_TIMEOUT_MILLIS, tag.timeouts.last()) }
            tag = FakeTag(
                setOf(tech),
                arrayOf(
                    *cepasAbsent(tech),
                    Exchange(select, "6A82"),
                    *cityUnionAbsent(tech),
                    Exchange(shenzhenSelect, "6A82"),
                    Exchange(wuhanSelect, "6A82"),
                    Exchange(lingnanSelect, "9000"),
                    Exchange("00B0950000", lingnanInfo, afterRecognition),
                    Exchange(lingnanWalletSelect, "9000", afterRecognition),
                    *lingnanCard.drop(3).toTypedArray(),
                ),
            )
            val card = (probe(tag) as TransitResult.Success).cards.single()
            assertEquals(TransitScheme.LINGNAN, card.scheme)
            assertEquals("5100001234", card.cardNumber)
            assertEquals(2000L, card.balanceMinor)
            assertEquals(TransitYearlessTime(12, 5, 14, 17), card.transactions.single().yearless)
            assertEquals(listOf(TransitNotice.LINGNAN_NO_YEAR), card.notices)
            val probes = List(cepasAbsent(tech).size + cityUnionAbsent(tech).size + 4) { TransitProber.PROBE_TIMEOUT_MILLIS }
            assertEquals(probes + TransitProber.READ_TIMEOUT_MILLIS, tag.timeouts)
        }
    }

    @Test fun `a card with T-Union and Lingnan lists both without interleaving commands`() {
        val tag = typeA(
            *tUnionCard,
            Exchange(cityUnionSelect, "6A82"),
            Exchange(shenzhenSelect, "6A82"),
            Exchange(wuhanSelect, "6A82"),
            *lingnanCard,
        )
        val cards = (probe(tag) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.LINGNAN), cards.map { it.scheme })
        assertEquals(listOf(2755L, 2000L), cards.map { it.balanceMinor })
        val expected = tUnionCard.map { it.command } + cityUnionSelect + shenzhenSelect + wuhanSelect + lingnanCard.map { it.command }
        assertEquals(expected, tag.sent)
    }

    @Test fun `a Lingnan card removed while its card info is read is reported as Lingnan`() {
        // 选中 PAY.APPY 以后再断就是读到一半被拿开：不重连，不当成「这一项没应答」去试别的
        val tag = typeA(
            Exchange(select, "6A82"),
            Exchange(cityUnionSelect, "6A82"),
            Exchange(shenzhenSelect, "6A82"),
            Exchange(wuhanSelect, "6A82"),
            Exchange(lingnanSelect, "9000"),
            Exchange("00B0950000", "断开"),
        )
        assertEquals(TransitResult.Lost(TransitScheme.LINGNAN), probe(tag))
        assertEquals(0, tag.reconnects)
        assertEquals(1, tag.closes)
    }

    @Test fun `a Lingnan wallet lost after its card info still lists the card number next to T-Union`() {
        val tag = typeA(
            *tUnionCard,
            Exchange(cityUnionSelect, "6A82"),
            Exchange(shenzhenSelect, "6A82"),
            Exchange(wuhanSelect, "6A82"),
            Exchange(lingnanSelect, "9000"),
            Exchange("00B0950000", lingnanInfo),
            Exchange(lingnanWalletSelect, "断开"),
        )
        val cards = (probe(tag) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.LINGNAN), cards.map { it.scheme })
        assertEquals("5100001234", cards[1].cardNumber)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true),
            ),
            cards[1].gaps,
        )
        assertEquals(0, tag.reconnects)
    }

    // ── 韩国卡 ──

    /** 钱包信息（47 字节）：预付卡，卡号 1234567890123456，有效期 2024-04-18 到 2029-04-17。 */
    private fun koreaPurse(issuer: String) =
        "001001" + issuer + "1234567890123456" + "1357924680" + "20240418" + "20290417" + "0100" + "0007A120" + "0000" + "00".repeat(14)

    private fun koreaFci(issuer: String) = "6F31B02F" + koreaPurse(issuer) + "9000"

    private val koreaBalance = "904C000004"

    /** 选中以后读余额（1590 韩元）、记录（没有）。 */
    private val koreaRead = arrayOf(Exchange(koreaBalance, "000006369000"), Exchange("00B2012400", "6A83"))

    /** 国内钱包族在这种标签上该发的选应用，都回 6A82。 */
    private fun walletsAbsent(tech: TransitTech) =
        arrayOf(Exchange(select, "6A82"), *cityUnionAbsent(tech), Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent)

    @Test fun `a Cashbee-only card is found after every wallet and T-money`() {
        for (tech in apduTechs) {
            val tag = FakeTag(
                setOf(tech),
                arrayOf(*cepasAbsent(tech), *walletsAbsent(tech), Exchange(tmoneySelect, "6A82"), Exchange(cashbeeSelect, koreaFci("0B")), *koreaRead),
            )
            val card = (probe(tag) as TransitResult.Success).cards.single()
            assertEquals(TransitScheme.CASHBEE, card.scheme)
            assertEquals(1590L, card.balanceMinor)
            assertEquals("1234567890123456", card.cardNumber)
            assertTrue(card.gaps.isEmpty())
            // 钱包族的选应用全发了，T-money 一次，然后认出 Cashbee；后面再没有别的探测
            val selects = walletsAbsent(tech).map { it.command } + tmoneySelect + cashbeeSelect
            assertEquals(selects, tag.sent.filter { it.startsWith("00A404") })
            val probes = cepasAbsent(tech).size + selects.size
            assertEquals(List(probes) { TransitProber.PROBE_TIMEOUT_MILLIS } + TransitProber.READ_TIMEOUT_MILLIS, tag.timeouts)
            assertEquals(0, tag.reconnects)
            assertEquals(1, tag.closes)
        }
    }

    @Test fun `a T-money card ends the Korean family`() {
        val tag = typeA(*walletsAbsent(TransitTech.ISO_DEP_A), Exchange(tmoneySelect, koreaFci("08")), *koreaRead)
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(TransitScheme.TMONEY, card.scheme)
        assertEquals(1590L, card.balanceMinor)
        assertFalse(tag.sent.contains(cashbeeSelect))
    }

    @Test fun `a recognised wallet keeps the Korean family from being tried`() {
        val tag = typeA(*tUnionCard, *cityUnionAbsent(TransitTech.ISO_DEP_A), Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent)
        assertEquals(TransitScheme.T_UNION, (probe(tag) as TransitResult.Success).cards.single().scheme)
        assertFalse(tag.sent.contains(tmoneySelect))
        assertFalse(tag.sent.contains(cashbeeSelect))
    }

    @Test fun `a Snapper card on the T-money application is not recognised`() {
        val tag = typeA(
            *walletsAbsent(TransitTech.ISO_DEP_A),
            Exchange(tmoneySelect, koreaFci("02")),
            Exchange(cashbeeSelect, "6A82"),
            *desfireAbsent,
        )
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertFalse(tag.sent.contains(koreaBalance))
        // 没有放宽过超时：没有认出任何一项
        assertTrue(tag.timeouts.all { it == TransitProber.PROBE_TIMEOUT_MILLIS })
    }

    @Test fun `a T-money selection without purse info fails without trying Cashbee`() {
        val tag = typeA(*walletsAbsent(TransitTech.ISO_DEP_A), Exchange(tmoneySelect, "9000"))
        assertEquals(
            TransitResult.Failed(TransitScheme.TMONEY, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.MALFORMED)),
            probe(tag),
        )
        assertFalse(tag.sent.contains(cashbeeSelect))
        assertFalse(tag.sent.contains(koreaBalance))
    }

    @Test fun `a refused T-money selection is reported when nothing is recognised`() {
        val tag = typeA(
            *walletsAbsent(TransitTech.ISO_DEP_A),
            Exchange(tmoneySelect, "6985"),
            Exchange(cashbeeSelect, "6A82"),
            *desfireAbsent,
        )
        assertEquals(
            TransitResult.Failed(TransitScheme.TMONEY, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, 0x6985)),
            probe(tag),
        )
    }

    @Test fun `the same refusal from every select in both families means select by name is unsupported`() {
        val selects = walletsAbsent(TransitTech.ISO_DEP_A).map { it.command } + tmoneySelect + cashbeeSelect
        // 不认这条命令的卡对包装过的 DESFire 命令也回 6D00：不是 DESFire 卡
        val tag = typeA(*(selects + opalSelect).map { Exchange(it, "6D00") }.toTypedArray())
        assertEquals(TransitResult.NotTransitCard, probe(tag))
    }

    @Test fun `two silent wallets end only their own family`() {
        val tag = typeA(
            Exchange(walletOne.selectCommand, "不理"),
            Exchange(walletTwo.selectCommand, "不理"),
            *koreaAbsent,
            *desfireAbsent,
        )
        val result = TransitProber.read(tag, clock, listOf(walletOne, walletTwo, TUnionWallet))
        tag.assertDone()
        assertEquals(TransitResult.NotTransitCard, result)
        assertFalse(tag.sent.contains(select))
        assertEquals(2, tag.reconnects)
    }

    @Test fun `a silent T-money selection is followed by Cashbee after a reconnect`() {
        val tag = typeA(
            *walletsAbsent(TransitTech.ISO_DEP_A),
            Exchange(tmoneySelect, "不理"),
            Exchange(cashbeeSelect, koreaFci("0B")),
            *koreaRead,
        )
        assertEquals(TransitScheme.CASHBEE, (probe(tag) as TransitResult.Success).cards.single().scheme)
        assertEquals(1, tag.reconnects)
    }

    @Test fun `the Korean family is not tried once the probe budget is spent`() {
        val tag = typeA(
            Exchange(select, "6A82"),
            Exchange(cityUnionSelect, "6A82"),
            Exchange(shenzhenSelect, "6A82"),
            Exchange(wuhanSelect, "6A82"),
            Exchange(lingnanSelect, "6A82") { nowMillis = TransitProber.PROBE_BUDGET_MILLIS.toLong() },
        )
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertFalse(tag.sent.contains(tmoneySelect))
    }

    @Test fun `a T-money card lifted while it is read is not retried`() {
        val tag = typeA(*walletsAbsent(TransitTech.ISO_DEP_A), Exchange(tmoneySelect, koreaFci("08")), Exchange(koreaBalance, "断开"))
        val card = (probe(tag) as TransitResult.Success).cards.single()
        // 钱包信息在选应用时就到手了：卡号、有效期照样显示
        assertEquals(TransitScheme.TMONEY, card.scheme)
        assertEquals("1234567890123456", card.cardNumber)
        assertNull(card.balanceMinor)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true),
            ),
            card.gaps,
        )
        assertEquals(0, tag.reconnects)
        assertFalse(tag.sent.contains(cashbeeSelect))
    }

    @Test fun `a Cashbee card lifted before anything could be shown is lost as Cashbee`() {
        val tag = typeA(
            *walletsAbsent(TransitTech.ISO_DEP_A),
            Exchange(tmoneySelect, "6A82"),
            Exchange(cashbeeSelect, "9000"),
            Exchange(koreaBalance, "断开"),
        )
        assertEquals(TransitResult.Lost(TransitScheme.CASHBEE), probe(tag))
        assertEquals(0, tag.reconnects)
    }

    // ── DESFire ──

    private val opalReadFile = "90BD0000070700000000000000"

    /** 照布局造的 Opal 文件 7：卡号 3085220123456783，余额 −1.50 澳元。 */
    private val opalFile = "4E61BC00439A40EDFFC30BFDA358CDAB"

    /** Opal 从选应用到读完。 */
    private val opalCard = arrayOf(Exchange(opalSelect, "9100"), Exchange(opalReadFile, opalFile + "9100"))

    /** A 型卡上标准选应用的两族该发的，都回 6A82。 */
    private val standardAbsent = arrayOf(*walletsAbsent(TransitTech.ISO_DEP_A), *koreaAbsent)

    /** 是 DESFire 卡，但 Opal、Clipper 两个应用都没有。 */
    private val desfireNone = arrayOf(Exchange(opalSelect, "91A0"), Exchange(clipperSelect, "91A0"))

    /** 测试用的 DESFire 应用：读法和 Opal 一样，只是应用号不同。 */
    private class TestDesfireCard(override val application: ByteArray) : DesfireCardReader by OpalReader

    private val desfireTwo = TestDesfireCard("A1A2A3".hexToByteArray())
    private val desfireTwoSelect = "905A000003A1A2A300"
    private val desfireThree = TestDesfireCard("B1B2B3".hexToByteArray())
    private val desfireThreeSelect = "905A000003B1B2B300"

    /** 只探测给出的这几个 DESFire 应用，前面的两族不带。 */
    private fun probeDesfire(tag: FakeTag, vararg cards: DesfireCardReader): TransitResult? =
        TransitProber.read(tag, clock, emptyList(), ksx6924 = emptyList(), desfireCards = cards.toList()).also { tag.assertDone() }

    @Test fun `an Opal card is read after every standard selection with no reconnect in between`() {
        val tag = typeA(*standardAbsent, *opalCard)
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(TransitScheme.OPAL, card.scheme)
        assertEquals("3085220123456783", card.cardNumber)
        assertEquals(-150L, card.balanceMinor)
        assertEquals(listOf(TransitNotice.OPAL_NO_HISTORY), card.notices)
        // 钱包族 5 条、韩国族 2 条标准选应用，然后选 Opal，接着就是读文件 7
        assertEquals(standardAbsent.map { it.command } + opalSelect + opalReadFile, tag.sent)
        assertEquals(List(8) { TransitProber.PROBE_TIMEOUT_MILLIS } + TransitProber.READ_TIMEOUT_MILLIS, tag.timeouts)
        assertEquals(0, tag.reconnects)
        assertEquals(1, tag.closes)
    }

    @Test fun `a type A card with neither DESFire application is not a transit card`() {
        val tag = typeA(*standardAbsent, *desfireNone)
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        // Opal 回「没有这个应用」以后接着选 Clipper
        assertEquals(standardAbsent.map { it.command } + opalSelect + clipperSelect, tag.sent)
        assertEquals(0, tag.reconnects)
    }

    @Test fun `nothing DESFire is sent to a type B card`() {
        val tag = FakeTag(
            setOf(TransitTech.ISO_DEP_B),
            arrayOf(*cepasAbsent(TransitTech.ISO_DEP_B), *walletsAbsent(TransitTech.ISO_DEP_B), *koreaAbsent),
        )
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertTrue(tag.sent.none { it.startsWith("905A") })
    }

    @Test fun `a card that does not answer in DESFire form skips the rest of the family`() {
        for (sw in listOf("6E00", "6D00", "6A82", "9000")) {
            val tag = typeA(Exchange(opalSelect, sw))
            assertEquals(TransitResult.NotTransitCard, probeDesfire(tag, OpalReader, desfireTwo))
            assertFalse(tag.sent.contains(desfireTwoSelect))
        }
    }

    @Test fun `a missing or unselectable application moves on to the next one`() {
        for (status in listOf("91A0", "91AE", "919D")) {
            val tag = typeA(
                Exchange(opalSelect, status),
                Exchange(desfireTwoSelect, "9100"),
                Exchange(opalReadFile, opalFile + "9100"),
            )
            assertEquals(-150L, (probeDesfire(tag, OpalReader, desfireTwo) as TransitResult.Success).cards.single().balanceMinor)
            assertEquals(
                listOf(
                    TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.READ_TIMEOUT_MILLIS,
                ),
                tag.timeouts,
            )
        }
    }

    @Test fun `a recognised DESFire application ends the family`() {
        val tag = typeA(*opalCard)
        assertEquals(TransitScheme.OPAL, (probeDesfire(tag, OpalReader, desfireTwo) as TransitResult.Success).cards.single().scheme)
        assertFalse(tag.sent.contains(desfireTwoSelect))
    }

    @Test fun `a silent DESFire selection reconnects to tell absent from removed`() {
        val stillThere = typeA(Exchange(opalSelect, "不理"), Exchange(desfireTwoSelect, "91A0"))
        assertEquals(TransitResult.NotTransitCard, probeDesfire(stillThere, OpalReader, desfireTwo))
        assertEquals(1, stillThere.reconnects)

        val removed = typeA(Exchange(opalSelect, "不理"), present = false)
        assertEquals(TransitResult.Lost(null), probeDesfire(removed, OpalReader, desfireTwo))
        assertEquals(1, removed.reconnects)
        assertEquals(1, removed.closes)
    }

    @Test fun `two silent DESFire selections in a row end the family`() {
        val tag = typeA(Exchange(opalSelect, "不理"), Exchange(desfireTwoSelect, "不理"))
        assertEquals(TransitResult.NotTransitCard, probeDesfire(tag, OpalReader, desfireTwo, desfireThree))
        assertFalse(tag.sent.contains(desfireThreeSelect))
        assertEquals(2, tag.reconnects)
    }

    @Test fun `an Opal card lifted while its file is read is lost as Opal without a reconnect`() {
        val tag = typeA(*standardAbsent, Exchange(opalSelect, "9100"), Exchange(opalReadFile, "断开"))
        assertEquals(TransitResult.Lost(TransitScheme.OPAL), probe(tag))
        assertEquals(0, tag.reconnects)
        assertEquals(1, tag.closes)
    }

    @Test fun `an Opal file that needs authentication is a failure on the balance`() {
        val tag = typeA(*standardAbsent, Exchange(opalSelect, "9100"), Exchange(opalReadFile, "91AE"))
        val failed = probe(tag) as TransitResult.Failed
        assertEquals(TransitScheme.OPAL, failed.scheme)
        assertEquals(TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x91AE), failed.gap)
    }

    @Test fun `the DESFire family is not tried once the probe budget is spent`() {
        val tag = typeA(
            *walletsAbsent(TransitTech.ISO_DEP_A),
            Exchange(tmoneySelect, "6A82"),
            Exchange(cashbeeSelect, "6A82") { nowMillis = TransitProber.PROBE_BUDGET_MILLIS.toLong() },
        )
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertFalse(tag.sent.contains(opalSelect))
    }

    @Test fun `an Opal card is found even when every standard selection gets the same refusal`() {
        val refusals = standardAbsent.map { Exchange(it.command, "6D00") }.toTypedArray()
        val tag = typeA(*refusals, *opalCard)
        assertEquals(TransitScheme.OPAL, (probe(tag) as TransitResult.Success).cards.single().scheme)

        // DESFire 卡上没有认得的应用：DESFire 的状态码不进「每条都回同一个状态字」的比较，仍然是不认按名选应用
        val noOpal = typeA(*refusals, *desfireNone)
        assertEquals(TransitResult.NotTransitCard, probe(noOpal))
    }

    @Test fun `a refused standard selection is still reported when no DESFire application is found`() {
        val tag = typeA(
            Exchange(select, "6985"),
            *standardAbsent.drop(1).toTypedArray(),
            *desfireNone,
        )
        assertEquals(
            TransitResult.Failed(TransitScheme.T_UNION, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, 0x6985)),
            probe(tag),
        )
        // 认出了 Opal 就报 Opal
        val opal = typeA(Exchange(select, "6985"), *standardAbsent.drop(1).toTypedArray(), *opalCard)
        assertEquals(TransitScheme.OPAL, (probe(opal) as TransitResult.Success).cards.single().scheme)
    }

    private val desfireNext = "90AF000000"

    /** 读一个 DESFire 数据文件：数据按每帧 59 字节切开，前面的帧回 91AF、接着「取下一帧」，最后一帧回 9100。 */
    private fun desfireRead(file: Int, data: ByteArray): Array<Exchange> {
        val frames = data.toList().chunked(59).map { it.toByteArray() }.ifEmpty { listOf(ByteArray(0)) }
        return frames.mapIndexed { i, frame ->
            val status = if (i == frames.lastIndex) "9100" else "91AF"
            Exchange(if (i == 0) "90BD000007%02X00000000000000".format(file) else desfireNext, frame.toHexString().uppercase() + status)
        }.toTypedArray()
    }

    /** 照布局造的 Clipper：余额 −2.50 美元，卡号 12345678，有效期 2030-01-01，一条行程、一条充值。 */
    private val clipperPurse = "00 00 00 01 EB E7 0C 98 12 34 00 00 00 00 00 00 00 2A FF 06".replace(" ", "").hexToByteArray().copyOf(32)
    private val clipperNumber = "0100BC614E".hexToByteArray().copyOf(32)
    private val clipperInfo = ByteArray(16).also { "B97A".hexToByteArray().copyInto(it, 8) }
    private val clipperTrips = "10 00 00 04 00 00 01 2C 00 00 00 00 EB E7 0C 98 EB E7 1A A8 00 08 00 0E 00 00 00 00 00 00 00 6F"
        .replace(" ", "").hexToByteArray().copyOf(512)
    private val clipperTopUps = ByteArray(64).also {
        "01BC".hexToByteArray().copyInto(it, 2)
        "EBD72580".hexToByteArray().copyInto(it, 4)
        "07D0".hexToByteArray().copyInto(it, 14)
    }

    /** Clipper 从选应用到读完：行程文件 512 字节是 9 帧，充值文件先取设置（标准文件），64 字节是 2 帧。 */
    private val clipperCard = arrayOf(
        Exchange(clipperSelect, "9100"),
        *desfireRead(0x02, clipperPurse),
        *desfireRead(0x08, clipperNumber),
        *desfireRead(0x01, clipperInfo),
        *desfireRead(0x0E, clipperTrips),
        Exchange("90F50000010400", "000000E00002009100"),
        *desfireRead(0x04, clipperTopUps),
    )

    @Test fun `a Clipper card is read after the Opal application is not found`() {
        val tag = typeA(*standardAbsent, Exchange(opalSelect, "91A0"), *clipperCard)
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(TransitScheme.CLIPPER, card.scheme)
        assertEquals(-250L, card.balanceMinor)
        assertEquals("12345678", card.cardNumber)
        assertEquals(LocalDate.of(2030, 1, 1), card.validUntil)
        assertEquals(listOf(TransitTransaction.Kind.PURCHASE, TransitTransaction.Kind.RECHARGE), card.transactions.map { it.kind })
        assertEquals(listOf(300L, 2000L), card.transactions.map { it.amountMinor })
        assertEquals(listOf(TransitNotice.CLIPPER_MAY_BE_STALE), card.notices)
        assertTrue(card.gaps.isEmpty())
        // 选的是实体卡的应用号；手机钱包的那个从头到尾没有出现过
        assertTrue(tag.sent.contains(clipperSelect))
        assertTrue(tag.sent.none { it.contains("9111F2") })
        // 行程 9 帧、充值 2 帧：后续帧都是接着取的
        assertEquals(8 + 1, tag.sent.count { it == desfireNext })
        // 钱包族 5 条、韩国族 2 条、Opal、Clipper 都用探测超时，认出 Clipper 以后放宽一次
        assertEquals(List(9) { TransitProber.PROBE_TIMEOUT_MILLIS } + TransitProber.READ_TIMEOUT_MILLIS, tag.timeouts)
        assertEquals(0, tag.reconnects)
        assertEquals(1, tag.closes)
    }

    @Test fun `a Clipper card lifted in the middle of its trips keeps what was read`() {
        val trips = desfireRead(0x0E, clipperTrips)
        val tag = typeA(
            *standardAbsent,
            Exchange(opalSelect, "91A0"),
            *clipperCard.take(4).toTypedArray(),
            trips[0],
            trips[1],
            Exchange(desfireNext, "断开"),
        )
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(TransitScheme.CLIPPER, card.scheme)
        assertEquals(-250L, card.balanceMinor)
        assertEquals("12345678", card.cardNumber)
        assertTrue(card.transactions.isEmpty())
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)), card.gaps)
        assertEquals(listOf(TransitNotice.CLIPPER_MAY_BE_STALE), card.notices)
        // 认出以后断开：不重连，充值文件的命令一条都没发
        assertEquals(0, tag.reconnects)
        assertTrue(tag.sent.none { it.startsWith("90F5") })
    }

    @Test fun `a Clipper card that runs out of time shows its balance without records`() {
        val head = clipperCard.take(3)
        val info = desfireRead(0x01, clipperInfo).single()
        val tag = typeA(
            *standardAbsent,
            Exchange(opalSelect, "91A0"),
            *head.toTypedArray(),
            Exchange(info.command, info.response) { nowMillis = TransitProber.TOTAL_BUDGET_MILLIS.toLong() },
        )
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(-250L, card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)), card.gaps)
        assertTrue(tag.sent.none { it.startsWith("90BD0000070E") || it.startsWith("90F5") })
    }

    @Test fun `a Clipper card whose files all need authentication is a failure on the balance`() {
        val refusals = listOf(0x02, 0x08, 0x01, 0x0E).map { Exchange("90BD000007%02X00000000000000".format(it), "91AE") } +
            listOf(
                Exchange("90F50000010400", "91AE"),
                Exchange("90BD0000070400000000000000", "91AE"),
                Exchange("90BB0000070400000000000000", "91AE"),
            )
        val tag = typeA(*standardAbsent, Exchange(opalSelect, "91A0"), Exchange(clipperSelect, "9100"), *refusals.toTypedArray())
        assertEquals(
            TransitResult.Failed(TransitScheme.CLIPPER, TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x91AE)),
            probe(tag),
        )
    }

    @Test fun `an Opal card is read without trying Clipper`() {
        val tag = typeA(*standardAbsent, *opalCard)
        assertEquals(TransitScheme.OPAL, (probe(tag) as TransitResult.Success).cards.single().scheme)
        assertFalse(tag.sent.contains(clipperSelect))
    }

    // ── 新加坡卡 ──

    private val cepasPurse = "9032030000"
    private val cepasHistory = "90320300010000"

    /** 照布局造的 3 号钱包（95 字节）加状态字：余额、卡号、到期日的天数、卡里记了 1 条记录、最近一笔。 */
    private fun cepasPurseReply(
        balance: String = "000346",
        number: String = "1009876543210123",
        days: String = "2393",
        latest: String = "00".repeat(16),
    ) = "0201" + balance + "000000" + number + "00".repeat(8) + days + "1B03" + "00".repeat(12) + "01" + "20" + "00000000" +
        latest + "00".repeat(33) + "9000"

    /** 一笔 1.87 新元的地铁，2024-03-01 08:30，带 8 个字符「AAA-BBB 」。 */
    private val cepasRide = "30FFFF4536DBA1884141412D42424220"

    /** 新加坡卡从选 4000 到读完：卡号 1009876543210123，余额 8.38 新元，一条记录。 */
    private val cepasCard = arrayOf(
        Exchange(cepasSelect, "9000"),
        Exchange(cepasPurse, cepasPurseReply()),
        Exchange(cepasHistory, cepasRide + "9000"),
    )

    private fun typeB(vararg exchanges: Exchange, present: Boolean = true) =
        FakeTag(setOf(TransitTech.ISO_DEP_B), exchanges, present)

    @Test fun `a CEPAS card on a type B tag is probed first and ends the probe`() {
        val tag = typeB(*cepasCard)
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(TransitScheme.EZ_LINK, card.scheme)
        assertEquals("1009876543210123", card.cardNumber)
        assertEquals(838L, card.balanceMinor)
        assertEquals(java.time.LocalDate.of(2019, 12, 8), card.validUntil)
        assertEquals(listOf("AAA-BBB"), card.transactions.map { it.note })
        assertEquals(listOf(TransitNotice.CEPAS_ACCOUNT_BASED), card.notices)
        assertTrue(card.gaps.isEmpty())
        // 第一条命令是选 4000；认出以后钱包族、韩国卡、DESFire 一条都没发
        assertEquals(cepasCard.map { it.command }, tag.sent)
        // 认卡的两步用探测超时，读记录前放宽
        assertEquals(listOf(TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.READ_TIMEOUT_MILLIS), tag.timeouts)
        assertEquals(0, tag.reconnects)
        assertEquals(1, tag.closes)
    }

    @Test fun `a type B tag without the CEPAS purse file goes on to the wallets and the Korean cards`() {
        val tag = typeB(Exchange(cepasSelect, "6A82"), *walletsAbsent(TransitTech.ISO_DEP_B), *koreaAbsent)
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertEquals(cepasSelect, tag.sent.first())
        // 住建部只在 A 型卡上试，DESFire 只有 A 型
        assertFalse(tag.sent.contains(cityUnionSelect))
        assertTrue(tag.sent.none { it.startsWith("905A") })
        assertEquals(List(1 + walletsAbsent(TransitTech.ISO_DEP_B).size + koreaAbsent.size) { TransitProber.PROBE_TIMEOUT_MILLIS }, tag.timeouts)
        assertEquals(0, tag.reconnects)
    }

    @Test fun `a type B wallet with a file 4000 but no CEPAS purse is still read as a wallet`() {
        val tag = typeB(
            Exchange(cepasSelect, "9000"),
            Exchange(cepasPurse, "6D00"),
            *tUnionCard,
            Exchange(shenzhenSelect, "6A82"),
            *lastWalletsAbsent,
        )
        assertEquals(TransitScheme.T_UNION, (probe(tag) as TransitResult.Success).cards.single().scheme)
        assertEquals(0, tag.reconnects)
    }

    @Test fun `nothing CEPAS is sent to a type A tag`() {
        val tag = typeA(*standardAbsent, *desfireAbsent)
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertTrue(tag.sent.none { it.startsWith("00A40000") || it.startsWith("9032") })
    }

    @Test fun `a silent CEPAS selection reconnects to tell absent from removed`() {
        val stillThere = typeB(Exchange(cepasSelect, "不理"), *walletsAbsent(TransitTech.ISO_DEP_B), *koreaAbsent)
        assertEquals(TransitResult.NotTransitCard, probe(stillThere))
        assertEquals(1, stillThere.reconnects)

        val removed = typeB(Exchange(cepasSelect, "不理"), present = false)
        assertEquals(TransitResult.Lost(null), probe(removed))
        assertEquals(1, removed.reconnects)
        assertEquals(1, removed.closes)
    }

    @Test fun `an unanswered CEPAS purse read is treated like a silent probe`() {
        val tag = typeB(Exchange(cepasSelect, "9000"), Exchange(cepasPurse, "不理"), *walletsAbsent(TransitTech.ISO_DEP_B), *koreaAbsent)
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertEquals(1, tag.reconnects)
        // 还没认出：超时一直是探测的
        assertTrue(tag.timeouts.all { it == TransitProber.PROBE_TIMEOUT_MILLIS })
    }

    @Test fun `a CEPAS card lifted while its history is read keeps its purse and is not retried`() {
        val tag = typeB(Exchange(cepasSelect, "9000"), Exchange(cepasPurse, cepasPurseReply()), Exchange(cepasHistory, "断开"))
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(838L, card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)), card.gaps)
        assertEquals(0, tag.reconnects)
        assertEquals(1, tag.closes)
    }

    @Test fun `a CEPAS card with nothing to show lifted while its history is read is lost as that scheme`() {
        val junk = cepasPurseReply(balance = "7FFFFF", number = "F".repeat(16), days = "0000")
        val tag = typeB(Exchange(cepasSelect, "9000"), Exchange(cepasPurse, junk), Exchange(cepasHistory, "断开"))
        assertEquals(TransitResult.Lost(TransitScheme.CEPAS_OTHER), probe(tag))
        assertEquals(0, tag.reconnects)
    }

    @Test fun `the CEPAS history is skipped once the total budget is spent`() {
        val tag = typeB(
            Exchange(cepasSelect, "9000"),
            Exchange(cepasPurse, cepasPurseReply(latest = cepasRide)) { nowMillis = TransitProber.TOTAL_BUDGET_MILLIS.toLong() },
        )
        val card = (probe(tag) as TransitResult.Success).cards.single()
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)), card.gaps)
        // 钱包里自带的最近一笔照样显示
        assertEquals(listOf(187L), card.transactions.map { it.amountMinor })
    }

    @Test fun `nothing is sent to a type B tag once the probe budget is spent`() {
        nowMillis = 0
        val tag = FakeTag(setOf(TransitTech.ISO_DEP_B), emptyArray())
        val late = TransitProber.read(tag, { (nowMillis.also { nowMillis += TransitProber.PROBE_BUDGET_MILLIS }) * 1_000_000 })
        assertEquals(TransitResult.NotTransitCard, late)
        assertTrue(tag.sent.isEmpty())
    }

    @Test fun `the CEPAS select stays out of the same-refusal check`() {
        // 按名选应用每条都回 6985：不认按名选应用。按文件号选 4000 回的 6A82 不算进比较，不然会报成交通联合被拒
        val selects = walletsAbsent(TransitTech.ISO_DEP_B).map { it.command } + tmoneySelect + cashbeeSelect
        val tag = typeB(Exchange(cepasSelect, "6A82"), *selects.map { Exchange(it, "6985") }.toTypedArray())
        assertEquals(TransitResult.NotTransitCard, probe(tag))
    }

    // ── FeliCa 路 ──

    /**
     * 假的 FeliCa 通道：按顺序回放「帧 → 应答」，帧不符或多发都算失败。应答写「不理」「断开」时抛通信异常。
     * [present] 为 false 时重连失败（卡已经拿开）。
     */
    private class FakeFelica(
        override val idm: ByteArray,
        override val systemCode: Int?,
        exchanges: Array<out Exchange>,
        private val present: Boolean = true,
    ) : FelicaLink {
        private val remaining = exchanges.iterator()
        val timeouts = mutableListOf<Int>()
        var reconnects = 0
        var closes = 0
        val sent = mutableListOf<String>()

        override fun transceive(frame: ByteArray): ByteArray {
            val hex = frame.toHexString().uppercase()
            sent += hex
            if (!remaining.hasNext()) throw AssertionError("多余的帧：$hex")
            val next = remaining.next()
            assertEquals(next.command, hex)
            next.after()
            return when (next.response) {
                "断开" -> throw IOException("Transceive failed: $hex")
                "不理" -> throw IOException("Tag was lost.")
                else -> next.response.hexToByteArray()
            }
        }

        override fun reconnect(): Boolean {
            reconnects++
            return present
        }

        override fun setTimeout(millis: Int) {
            timeouts += millis
        }

        override fun close() {
            closes++
        }

        fun assertDone() = assertTrue("卡片回放尚有未发出的帧", !remaining.hasNext())
    }

    /** 发现标签时的 IDm，和轮询日本卡那个系统以后应答里的 IDm（第一个字节的高 4 位是系统号）。 */
    private val discoveredIdm = "0102030405060708"
    private val polledIdm = "1102030405060708"
    private val requestSystemCodes = "0A0C$discoveredIdm"
    private val pollJapan = "060000030100"
    private val pollOctopus = "060080080100"

    private fun systemCodes(vararg codes: Int) =
        "%02X0D".format(11 + 2 * codes.size) + discoveredIdm + "%02X".format(codes.size) + codes.joinToString("") { "%04X".format(it) }

    private fun pollReply(idm: String, code: Int) = "1401" + idm + "100B4B428485D0FF" + "%04X".format(code)

    private fun readFrame(idm: String, service: Int, blocks: IntRange) =
        felicaReadFrame(idm.hexToByteArray(), service, blocks.toList()).toHexString().uppercase()

    private fun blocksReply(idm: String, vararg data: String) =
        "%02X07".format(13 + 16 * data.size) + idm + "0000" + "%02X".format(data.size) + data.joinToString("")

    /** 日本卡从余额块读到履历（一条记录：2026-12-05 进 E510 出 E520，余额 1234 日元）。 */
    private fun japanCard(idm: String): Array<Exchange> {
        val balanceBlock = "00".repeat(11) + "D204" + "00".repeat(3)
        val record = "16010000" + "3585E510" + "E520D204" + "00010200"
        return arrayOf(
            Exchange(readFrame(idm, 0x008B, 0..0), blocksReply(idm, balanceBlock)),
            Exchange(readFrame(idm, 0x090F, 0..11), blocksReply(idm, record, *Array(11) { "00".repeat(16) })),
        )
    }

    private fun felicaTag(felica: FakeFelica, techs: Set<TransitTech> = setOf(TransitTech.FELICA)) =
        FakeTag(techs, emptyArray(), felica = felica)

    private fun probeFelica(felica: FakeFelica, vararg cards: FelicaCardReader): TransitResult? {
        val tag = felicaTag(felica)
        val result = if (cards.isEmpty()) {
            TransitProber.read(tag, clock)
        } else {
            TransitProber.read(tag, clock, emptyList(), cards.toList())
        }
        felica.assertDone()
        assertEquals(1, felica.closes)
        return result
    }

    private fun assertJapanCard(result: TransitResult?) {
        val card = (result as TransitResult.Success).cards.single()
        assertEquals(TransitScheme.JAPAN_IC, card.scheme)
        assertEquals(1234L, card.balanceMinor)
        assertEquals(1, card.transactions.size)
        assertTrue(card.gaps.isEmpty())
    }

    @Test fun `a Japanese card found at discovery is read with the discovery IDm and nothing else`() {
        val felica = FakeFelica(discoveredIdm.hexToByteArray(), 0x0003, japanCard(discoveredIdm))
        assertJapanCard(probeFelica(felica))
        // 第一帧就是读余额块，没有请求系统码、没有轮询
        assertEquals("1006${discoveredIdm}018B00018000", felica.sent.first())
        assertEquals(listOf(TransitProber.FELICA_TIMEOUT_MILLIS), felica.timeouts)
        assertEquals(0, felica.reconnects)
    }

    @Test fun `a Japanese card behind another system is polled and read with the polled IDm`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(
                Exchange(requestSystemCodes, systemCodes(0xFE00, 0x0003, 0x86A7)),
                Exchange(pollJapan, pollReply(polledIdm, 0x0003)),
                *japanCard(polledIdm),
            ),
        )
        assertJapanCard(probeFelica(felica))
        assertEquals(listOf(requestSystemCodes, pollJapan), felica.sent.take(2))
        // 轮询以后的读帧都换成了应答里的 IDm
        assertTrue(felica.sent.drop(2).all { it.substring(4, 20) == polledIdm })
        // 探测时短超时，开始读块前放宽
        assertEquals(listOf(TransitProber.FELICA_PROBE_TIMEOUT_MILLIS, TransitProber.FELICA_TIMEOUT_MILLIS), felica.timeouts)
        assertEquals(0, felica.reconnects)
    }

    // 下面两条只认日本卡一个系统：盲轮询时只发它一条，看的是请求系统码没应答、应答不对时怎么办

    @Test fun `a card that ignores the system code request is polled blindly after a reconnect`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(Exchange(requestSystemCodes, "不理"), Exchange(pollJapan, pollReply(polledIdm, 0x0003)), *japanCard(polledIdm)),
        )
        assertJapanCard(probeFelica(felica, JapanIcReader))
        assertEquals(1, felica.reconnects)
    }

    @Test fun `a garbled system code list is treated like no answer without reconnecting`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            null,
            arrayOf(Exchange(requestSystemCodes, "0F0D$discoveredIdm"), Exchange(pollJapan, pollReply(polledIdm, 0x0003)), *japanCard(polledIdm)),
        )
        assertJapanCard(probeFelica(felica, JapanIcReader))
        assertEquals(0, felica.reconnects)
    }

    @Test fun `listed systems that are all unknown are not polled`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(Exchange(requestSystemCodes, systemCodes(0xFE00, 0x12FC))),
        )
        assertEquals(TransitResult.NotTransitCard, probeFelica(felica))
        assertEquals(listOf(requestSystemCodes), felica.sent)
    }

    @Test fun `blind polls that go unanswered mean this is not a transit card`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(Exchange(requestSystemCodes, "不理"), Exchange(pollOctopus, "不理"), Exchange(pollJapan, "不理")),
        )
        assertEquals(TransitResult.NotTransitCard, probeFelica(felica))
        // 每次没应答都重连一次，确认卡还在：请求系统码、八达通、日本卡各一次
        assertEquals(3, felica.reconnects)
    }

    @Test fun `a garbled poll reply means the system is not there`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(Exchange(requestSystemCodes, systemCodes(0x0003)), Exchange(pollJapan, "1201$polledIdm")),
        )
        assertEquals(TransitResult.NotTransitCard, probeFelica(felica))
        assertEquals(0, felica.reconnects)
    }

    @Test fun `a card removed during the probe is lost before it is recognised`() {
        val atRequest = FakeFelica(discoveredIdm.hexToByteArray(), 0xFE00, arrayOf(Exchange(requestSystemCodes, "不理")), present = false)
        assertEquals(TransitResult.Lost(null), probeFelica(atRequest))
        assertEquals(1, atRequest.reconnects)

        val atPoll = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(Exchange(requestSystemCodes, systemCodes(0x0003)), Exchange(pollJapan, "不理")),
            present = false,
        )
        assertEquals(TransitResult.Lost(null), probeFelica(atPoll))
        assertEquals(1, atPoll.reconnects)
    }

    @Test fun `a card removed while it is read is not retried`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0x0003,
            arrayOf(Exchange(readFrame(discoveredIdm, 0x008B, 0..0), "断开")),
        )
        assertEquals(TransitResult.Lost(TransitScheme.JAPAN_IC), probeFelica(felica))
        assertEquals(0, felica.reconnects)
    }

    @Test fun `nothing is sent to a FeliCa card once the probe budget is spent`() {
        val felica = FakeFelica(discoveredIdm.hexToByteArray(), 0x0003, emptyArray())
        val late = TransitProber.read(felicaTag(felica), { (nowMillis.also { nowMillis += TransitProber.PROBE_BUDGET_MILLIS }) * 1_000_000 })
        assertEquals(TransitResult.NotTransitCard, late)
        assertTrue(felica.sent.isEmpty())
        assertEquals(1, felica.closes)
    }

    @Test fun `the history is skipped once the total budget is spent`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0x0003,
            arrayOf(japanCard(discoveredIdm).first().let { Exchange(it.command, it.response) { nowMillis = TransitProber.TOTAL_BUDGET_MILLIS.toLong() } }),
        )
        val card = (probeFelica(felica) as TransitResult.Success).cards.single()
        assertEquals(1234L, card.balanceMinor)
        assertEquals(listOf(TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.OUT_OF_TIME)), card.gaps)
    }

    @Test fun `a tag reported with both FeliCa and ISO-DEP takes the FeliCa path`() {
        val felica = FakeFelica(discoveredIdm.hexToByteArray(), 0x0003, japanCard(discoveredIdm))
        val tag = felicaTag(felica, setOf(TransitTech.FELICA, TransitTech.ISO_DEP_A))
        assertJapanCard(TransitProber.read(tag, clock))
        assertEquals(0, tag.openCalls)
        assertEquals(1, tag.felicaOpenCalls)
    }

    @Test fun `a FeliCa tag that cannot be opened is a connect failure`() {
        val tag = FakeTag(setOf(TransitTech.FELICA), emptyArray())
        assertNull(TransitProber.read(tag, clock))
        assertEquals(1, tag.felicaOpenCalls)
        assertEquals(0, tag.openCalls)
    }

    /** 测试用的第二种 FeliCa 卡：读法和日本卡一样，只是系统码不同。 */
    private object OtherSystem : FelicaCardReader by JapanIcReader {
        override val systemCode = 0x12FC
    }

    @Test fun `every known system the card lists is polled and read with its own IDm`() {
        val otherIdm = "2102030405060708"
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(
                Exchange(requestSystemCodes, systemCodes(0x0003, 0x12FC)),
                Exchange(pollJapan, pollReply(polledIdm, 0x0003)),
                *japanCard(polledIdm),
                Exchange("060012FC0100", pollReply(otherIdm, 0x12FC)),
                *japanCard(otherIdm),
            ),
        )
        val cards = (probeFelica(felica, JapanIcReader, OtherSystem) as TransitResult.Success).cards
        assertEquals(2, cards.size)
        // 读完一个系统再轮询下一个，探测时换回短超时
        assertEquals(
            listOf(
                TransitProber.FELICA_PROBE_TIMEOUT_MILLIS, TransitProber.FELICA_TIMEOUT_MILLIS,
                TransitProber.FELICA_PROBE_TIMEOUT_MILLIS, TransitProber.FELICA_TIMEOUT_MILLIS,
            ),
            felica.timeouts,
        )
    }

    @Test fun `a system read after another is still listed when the card is lifted`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(
                Exchange(requestSystemCodes, systemCodes(0x0003, 0x12FC)),
                Exchange(pollJapan, pollReply(polledIdm, 0x0003)),
                *japanCard(polledIdm),
                Exchange("060012FC0100", pollReply("2102030405060708", 0x12FC)),
                Exchange(readFrame("2102030405060708", 0x008B, 0..0), "断开"),
            ),
        )
        val cards = (probeFelica(felica, JapanIcReader, OtherSystem) as TransitResult.Success).cards
        assertEquals(2, cards.size)
        assertTrue(cards[0].gaps.isEmpty())
        // 日本卡页面上没有卡号、有效期两行：只记余额和记录两条
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true),
            ),
            cards[1].gaps,
        )
        assertEquals(0, felica.reconnects)
    }

    // ── 八达通 ──

    /** 轮询八达通那个系统以后应答里的 IDm。 */
    private val octopusIdm = "2102030405060708"

    /** 八达通读余额块：存的数 5000，余额 450.0 港元。 */
    private fun octopusCard(idm: String) =
        arrayOf(Exchange(readFrame(idm, 0x0117, 0..0), blocksReply(idm, "00001388" + "00".repeat(12))))

    private fun assertOctopus(card: TransitCard) {
        assertEquals(TransitScheme.OCTOPUS, card.scheme)
        assertEquals(4500L, card.balanceMinor)
        assertTrue(card.gaps.isEmpty())
        assertEquals(listOf(TransitNotice.OCTOPUS_OFFSET), card.notices)
    }

    @Test fun `an Octopus card found at discovery is read with a single frame`() {
        val felica = FakeFelica(discoveredIdm.hexToByteArray(), 0x8008, octopusCard(discoveredIdm))
        assertOctopus((probeFelica(felica) as TransitResult.Success).cards.single())
        assertEquals(listOf("1006${discoveredIdm}011701018000"), felica.sent)
        assertEquals(listOf(TransitProber.FELICA_TIMEOUT_MILLIS), felica.timeouts)
        assertEquals(0, felica.reconnects)
    }

    @Test fun `an Octopus card behind another system is polled with its system code`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(
                Exchange(requestSystemCodes, systemCodes(0xFE00, 0x8008)),
                Exchange(pollOctopus, pollReply(octopusIdm, 0x8008)),
                *octopusCard(octopusIdm),
            ),
        )
        assertOctopus((probeFelica(felica) as TransitResult.Success).cards.single())
        // 日本卡的系统没列出来，不轮询它；读余额用的是轮询应答里的 IDm
        assertEquals(listOf(requestSystemCodes, pollOctopus, readFrame(octopusIdm, 0x0117, 0..0)), felica.sent)
        assertEquals(0, felica.reconnects)
    }

    @Test fun `an old Octopus card that ignores the system code request is found by a blind poll`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(
                Exchange(requestSystemCodes, "不理"),
                Exchange(pollOctopus, pollReply(octopusIdm, 0x8008)),
                *octopusCard(octopusIdm),
                Exchange(pollJapan, "不理"),
            ),
        )
        assertOctopus((probeFelica(felica) as TransitResult.Success).cards.single())
        // 盲轮询先轮询八达通：读余额之前只有请求系统码没应答、重连过一次，日本卡那次没应答的轮询排在读完以后
        assertEquals(
            listOf(requestSystemCodes, pollOctopus, readFrame(octopusIdm, 0x0117, 0..0), pollJapan),
            felica.sent,
        )
        assertEquals(
            listOf(TransitProber.FELICA_PROBE_TIMEOUT_MILLIS, TransitProber.FELICA_TIMEOUT_MILLIS, TransitProber.FELICA_PROBE_TIMEOUT_MILLIS),
            felica.timeouts,
        )
        // 请求系统码、日本卡的轮询没应答，各重连一次
        assertEquals(2, felica.reconnects)
    }

    @Test fun `a card with both Japanese and Octopus systems lists both`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(
                Exchange(requestSystemCodes, systemCodes(0xFE00, 0x0003, 0x8008)),
                Exchange(pollJapan, pollReply(polledIdm, 0x0003)),
                *japanCard(polledIdm),
                Exchange(pollOctopus, pollReply(octopusIdm, 0x8008)),
                *octopusCard(octopusIdm),
            ),
        )
        val cards = (probeFelica(felica) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.JAPAN_IC, TransitScheme.OCTOPUS), cards.map { it.scheme })
        assertJapanCard(TransitResult.Success(listOf(cards[0])))
        assertOctopus(cards[1])
    }

    /** 日本卡的系统被轮询到了，余额块被拒绝，记录那一帧按 [history] 回。 */
    private fun refusedJapanCard(vararg history: Exchange) = arrayOf(
        Exchange(requestSystemCodes, systemCodes(0x0003, 0x8008)),
        Exchange(pollJapan, pollReply(polledIdm, 0x0003)),
        Exchange(readFrame(polledIdm, 0x008B, 0..0), "0C07${polledIdm}01A6"),
        *history,
        Exchange(pollOctopus, pollReply(octopusIdm, 0x8008)),
        *octopusCard(octopusIdm),
    )

    @Test fun `an unread Japanese system next to Octopus keeps the history gap its reader gave`() {
        val refused = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            refusedJapanCard(
                Exchange(readFrame(polledIdm, 0x090F, 0..11), "0C07${polledIdm}FFA2"),
                Exchange(readFrame(polledIdm, 0x090F, 0..0), "0C07${polledIdm}01A6"),
            ),
        )
        val cards = (probeFelica(refused) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.JAPAN_IC, TransitScheme.OCTOPUS), cards.map { it.scheme })
        assertNull(cards[0].balanceMinor)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A6),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x01A6),
            ),
            cards[0].gaps,
        )
        // 记录是读了被拒绝，不是余额没读成就没去读：页面不能说「记录没有接着读」
        assertFalse(cards[0].gaps.single { it.part == TransitPart.TRANSACTIONS }.skipped)
        assertOctopus(cards[1])
    }

    @Test fun `an unread Japanese system whose history was read empty gets no made-up history gap`() {
        val empty = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            refusedJapanCard(Exchange(readFrame(polledIdm, 0x090F, 0..11), blocksReply(polledIdm, *Array(12) { "00".repeat(16) }))),
        )
        val cards = (probeFelica(empty) as TransitResult.Success).cards
        // 记录读过了、卡里没有：页面说「卡里没有交易记录」，不说「记录没有接着读」
        assertEquals(listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A6)), cards[0].gaps)
        assertTrue(cards[0].transactions.isEmpty())
        assertOctopus(cards[1])
    }

    @Test fun `a refused Octopus system next to a Japanese card is listed with only its balance gap`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(
                Exchange(requestSystemCodes, systemCodes(0x0003, 0x8008)),
                Exchange(pollJapan, pollReply(polledIdm, 0x0003)),
                *japanCard(polledIdm),
                Exchange(pollOctopus, pollReply(octopusIdm, 0x8008)),
                Exchange(readFrame(octopusIdm, 0x0117, 0..0), "0C07${octopusIdm}01A8"),
            ),
        )
        val cards = (probeFelica(felica) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.JAPAN_IC, TransitScheme.OCTOPUS), cards.map { it.scheme })
        // 八达通页面上只有余额：没有卡号、有效期、记录的缺口
        assertEquals(listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A8)), cards[1].gaps)
        assertNull(cards[1].balanceMinor)
    }

    @Test fun `an unread Japanese system and an Octopus lifted while it is read are both listed`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0xFE00,
            arrayOf(
                Exchange(requestSystemCodes, systemCodes(0x0003, 0x8008)),
                Exchange(pollJapan, pollReply(polledIdm, 0x0003)),
                Exchange(readFrame(polledIdm, 0x008B, 0..0), "0C07${polledIdm}01A6"),
                Exchange(readFrame(polledIdm, 0x090F, 0..11), "0C07${polledIdm}FFA2"),
                Exchange(readFrame(polledIdm, 0x090F, 0..0), "0C07${polledIdm}01A6"),
                Exchange(pollOctopus, pollReply(octopusIdm, 0x8008)),
                Exchange(readFrame(octopusIdm, 0x0117, 0..0), "断开"),
            ),
        )
        val unread = probeFelica(felica) as TransitResult.Unread
        assertEquals(listOf(TransitScheme.JAPAN_IC, TransitScheme.OCTOPUS), unread.cards.map { it.scheme })
        assertTrue(unread.cards.all { it.balanceMinor == null && it.transactions.isEmpty() })
        // 日本卡照读卡器给的缺口；八达通页面上只有余额，只记余额那一条
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A6),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, sw = 0x01A6),
            ),
            unread.cards[0].gaps,
        )
        assertEquals(listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST)), unread.cards[1].gaps)
        assertEquals(0, felica.reconnects)
    }

    @Test fun `a refused Octopus card on its own is a failure on the balance`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0x8008,
            arrayOf(Exchange(readFrame(discoveredIdm, 0x0117, 0..0), "0C07${discoveredIdm}01A8")),
        )
        assertEquals(
            TransitResult.Failed(
                TransitScheme.OCTOPUS,
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, sw = 0x01A8),
                otherGaps = emptyList(),
            ),
            probeFelica(felica),
        )
    }

    @Test fun `an Octopus card removed while its balance is read is lost as Octopus`() {
        val felica = FakeFelica(
            discoveredIdm.hexToByteArray(),
            0x8008,
            arrayOf(Exchange(readFrame(discoveredIdm, 0x0117, 0..0), "断开")),
        )
        assertEquals(TransitResult.Lost(TransitScheme.OCTOPUS), probeFelica(felica))
        assertEquals(0, felica.reconnects)
    }
}
