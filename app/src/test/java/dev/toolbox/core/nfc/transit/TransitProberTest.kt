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
    private val cityUnionSelect = "00A4040009A0000000038698070100"
    private val wuhanSelect = "00A40400094150312E574843544300"
    private val lingnanSelect = "00A40400085041592E4150505900"

    /** 住建部那一项只在 A 型卡上试：A 型卡读完交通联合以后先选它（这里回 6A82），B 型卡直接跳过。 */
    private fun cityUnionAbsent(tech: TransitTech) =
        if (tech == TransitTech.ISO_DEP_A) arrayOf(Exchange(cityUnionSelect, "6A82")) else emptyArray()

    /** 武汉通、岭南通排在钱包族最后：前面的读完以后各选一次（这里都回 6A82）。 */
    private val lastWalletsAbsent = arrayOf(Exchange(wuhanSelect, "6A82"), Exchange(lingnanSelect, "6A82"))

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
            val tag = FakeTag(
                setOf(tech),
                arrayOf(*tUnionCard, *cityUnionAbsent(tech), Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent),
            )
            val card = (probe(tag) as TransitResult.Success).cards.single()
            assertEquals(TransitScheme.T_UNION, card.scheme)
            assertEquals("3100000000000000001", card.cardNumber)
            assertEquals(2755L, card.balanceMinor)
            assertTrue(card.gaps.isEmpty())
            // 读完交通联合再探下一种钱包，探测时又换回短超时
            val probes = List(cityUnionAbsent(tech).size + 1 + lastWalletsAbsent.size) { TransitProber.PROBE_TIMEOUT_MILLIS }
            assertEquals(
                listOf(TransitProber.PROBE_TIMEOUT_MILLIS, TransitProber.READ_TIMEOUT_MILLIS) + probes,
                tag.timeouts,
            )
            assertEquals(select, tag.sent.first())
            assertEquals(1, tag.closes)
            assertEquals(0, tag.reconnects)
        }
    }

    @Test fun absentApplicationIsNotATransitCard() {
        val tag = typeA(Exchange(select, "6A82"), Exchange(cityUnionSelect, "6A82"), Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent)
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertEquals(List(5) { TransitProber.PROBE_TIMEOUT_MILLIS }, tag.timeouts)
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
            probe(typeA(Exchange(select, "6985"), Exchange(cityUnionSelect, "6A82"), Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent)),
        )
    }

    @Test fun silentFirstCommandReconnectsToTellAbsentFromRemoved() {
        val stillThere =
            typeA(Exchange(select, "不理"), Exchange(cityUnionSelect, "6A82"), Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent)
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
            val tag = FakeTag(setOf(tech), arrayOf(Exchange(select, "6A82"), *cityUnionAbsent(tech), *shenzhenCard, *lastWalletsAbsent))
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
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST),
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
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6985),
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
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.REFUSED, 0x6985),
            ),
            cards[0].gaps,
        )
        assertEquals(1760L, cards[1].balanceMinor)
        assertTrue(cards[1].gaps.isEmpty())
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
            arrayOf(Exchange(select, "6A82"), Exchange(shenzhenSelect, "6A82"), *lastWalletsAbsent),
        )
        assertEquals(TransitResult.NotTransitCard, probe(tag))
        assertFalse(tag.sent.contains(cityUnionSelect))
    }

    @Test fun `a Wuhan-only card is found on both card types`() {
        for (tech in TransitTech.entries) {
            val tag = FakeTag(
                setOf(tech),
                arrayOf(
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
        for (tech in TransitTech.entries) {
            lateinit var tag: FakeTag
            // 认出 PAY.APPY 以后，读卡信息和选钱包应用都已经是读取的超时
            val afterRecognition = { assertEquals(TransitProber.READ_TIMEOUT_MILLIS, tag.timeouts.last()) }
            tag = FakeTag(
                setOf(tech),
                arrayOf(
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
            val probes = List(cityUnionAbsent(tech).size + 4) { TransitProber.PROBE_TIMEOUT_MILLIS }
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
            listOf(TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST), TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST)),
            cards[1].gaps,
        )
        assertEquals(0, tag.reconnects)
    }
}
