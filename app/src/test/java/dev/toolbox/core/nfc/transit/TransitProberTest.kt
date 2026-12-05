package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.apdu.send
import java.io.IOException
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
    ) : TransitTag {
        private val remaining = exchanges.iterator()
        val timeouts = mutableListOf<Int>()
        var reconnects = 0
        var closes = 0
        var openCalls = 0
        val sent = mutableListOf<String>()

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

    /** 假时钟：毫秒，测试里随时拨。 */
    private var nowMillis = 0L
    private val clock = { nowMillis * 1_000_000 }

    private fun typeA(vararg exchanges: Exchange, present: Boolean = true) =
        FakeTag(setOf(TransitTech.ISO_DEP_A), exchanges, present)

    private fun probe(tag: FakeTag): TransitResult? = TransitProber.read(tag, clock).also { tag.assertDone() }

    private fun probe(tag: FakeTag, vararg wallets: WalletVariant): TransitResult? =
        TransitProber.read(tag, clock, wallets.toList()).also { tag.assertDone() }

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
        for (tech in TransitTech.entries) {
            val tag = FakeTag(setOf(tech), arrayOf(*tUnionCard, Exchange(shenzhenSelect, "6A82")))
            val card = (probe(tag) as TransitResult.Success).cards.single()
            assertEquals(TransitScheme.T_UNION, card.scheme)
            assertEquals("3100000000000000001", card.cardNumber)
            assertEquals(2755L, card.balanceMinor)
            assertTrue(card.gaps.isEmpty())
            // 读完交通联合再探下一种钱包，探测时又换回短超时
            assertEquals(
                listOf(TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.READ_TIMEOUT_MILLIS, TransitProber.PROBE_TIMEOUT_MILLIS),
                tag.timeouts,
            )
            assertEquals(select, tag.sent.first())
            assertEquals(1, tag.closes)
            assertEquals(0, tag.reconnects)
        }
    }

    @Test fun absentApplicationIsNotATransitCard() {
        val tag = typeA(Exchange(select, "6A82"), Exchange(shenzhenSelect, "6A82"))
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertEquals(listOf(TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.PROBE_TIMEOUT_MILLIS), tag.timeouts)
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
            probe(typeA(Exchange(select, "6985"), Exchange(shenzhenSelect, "6A82"))),
        )
    }

    @Test fun silentFirstCommandReconnectsToTellAbsentFromRemoved() {
        val stillThere = typeA(Exchange(select, "不理"), Exchange(shenzhenSelect, "6A82"))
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
        for (tech in TransitTech.entries) {
            val tag = FakeTag(setOf(tech), arrayOf(Exchange(select, "6A82"), *shenzhenCard))
            val card = (probe(tag) as TransitResult.Success).cards.single()
            assertEquals(TransitScheme.SHENZHEN, card.scheme)
            assertEquals("735902418", card.cardNumber)
            assertEquals(1760L, card.balanceMinor)
            assertEquals(listOf(select, shenzhenSelect), tag.sent.filter { it.startsWith("00A404") })
        }
    }

    @Test fun `a card with T-Union and Shenzhen lists both without interleaving commands`() {
        val tag = typeA(*tUnionCard, *shenzhenCard)
        val cards = (probe(tag) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.SHENZHEN), cards.map { it.scheme })
        assertEquals(listOf(2755L, 1760L), cards.map { it.balanceMinor })
        // 交通联合的命令全部发完才选深圳通
        val expected = (tUnionCard + shenzhenCard).map { it.command }
        assertEquals(expected, tag.sent)
    }

    @Test fun `Shenzhen is still tried after T-Union once the probe budget is spent`() {
        val tag = typeA(
            Exchange(select, "9000"),
            Exchange(balance, "00000AC39000"),
            Exchange(info, publicInfo),
            Exchange(firstRecord, "6A83") { nowMillis = TransitProber.PROBE_BUDGET_MILLIS + 1L },
            Exchange(shenzhenSelect, "6A82"),
        )
        assertEquals(TransitScheme.T_UNION, (probe(tag) as TransitResult.Success).cards.single().scheme)
    }

    @Test fun `Shenzhen is not probed once the card is gone after T-Union`() {
        val tag = typeA(Exchange(select, "9000"), Exchange(balance, "断开"))
        assertEquals(TransitResult.Lost(TransitScheme.T_UNION), probe(tag))
        assertFalse(tag.sent.contains(shenzhenSelect))
    }

    @Test fun `a Shenzhen wallet lost right after selection is still listed next to T-Union`() {
        val tag = typeA(*tUnionCard, Exchange(shenzhenSelect, "9000"), Exchange(balance, "断开"))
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
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST),
            ),
            shenzhen.gaps,
        )
        assertEquals(0, tag.reconnects)
    }

    @Test fun `a Shenzhen wallet whose balance is refused is still listed next to T-Union`() {
        val tag = typeA(*tUnionCard, Exchange(shenzhenSelect, "9000"), Exchange(balance, "6985"))
        val cards = (probe(tag) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.SHENZHEN), cards.map { it.scheme })
        assertTrue(cards[0].gaps.isEmpty())
        val shenzhen = cards[1]
        assertNull(shenzhen.balanceMinor)
        assertNull(shenzhen.cardNumber)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x6985),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6985),
            ),
            shenzhen.gaps,
        )
    }

    @Test fun `an unreadable T-Union wallet keeps its place before a Shenzhen card that was read`() {
        val tag = typeA(Exchange(select, "9000"), Exchange(balance, "6985"), *shenzhenCard)
        val cards = (probe(tag) as TransitResult.Success).cards
        assertEquals(listOf(TransitScheme.T_UNION, TransitScheme.SHENZHEN), cards.map { it.scheme })
        assertNull(cards[0].balanceMinor)
        assertEquals(
            listOf(
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.REFUSED, 0x6985),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6985),
            ),
            cards[0].gaps,
        )
        assertEquals(1760L, cards[1].balanceMinor)
        assertTrue(cards[1].gaps.isEmpty())
    }
}
