package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import kotlin.coroutines.cancellation.CancellationException

/**
 * 贴上来的一张卡是哪种交通卡：按射频技术选路，按顺序探测，认出来的交给对应的读卡器读完。阻塞调用，在 IO 线程上调。
 *
 * 探测不能把通道搞坏：每一项都从自己的「选应用」开始；一项的选应用通信断了，分不清是卡不理这条命令还是卡拿开了，
 * 重连一次来区分；认出卡以后再断就是读到一半被拿开，不重连、不重读。
 */
object TransitProber {
    /** 探测阶段单条命令的超时。系统默认的 IsoDep 超时约 618 ms，略放宽。 */
    const val PROBE_TIMEOUT_MILLIS = 700

    /** 认出卡以后的超时：有的卡读余额要几百毫秒。 */
    const val READ_TIMEOUT_MILLIS = 3000

    /** 一张都没认出时，探测最多花这么久；到点不再发新的探测。 */
    const val PROBE_BUDGET_MILLIS = 2500

    /** 整次读取的上限；到点不再开始读新的一部分，已经读到的照常返回。 */
    const val TOTAL_BUDGET_MILLIS = 6000

    /** 返回 null 表示连不上。读到的卡号等只在返回值里，不进日志或异常。 */
    fun read(tag: TransitTag, nanoTime: () -> Long = System::nanoTime): TransitResult? =
        read(tag, nanoTime, WALLET_VARIANTS)

    internal fun read(tag: TransitTag, nanoTime: () -> Long, wallets: List<WalletVariant>): TransitResult? {
        val start = nanoTime()
        val tech = when {
            TransitTech.ISO_DEP_B in tag.techs -> TransitTech.ISO_DEP_B
            TransitTech.ISO_DEP_A in tag.techs -> TransitTech.ISO_DEP_A
            else -> return TransitResult.NoSupportedTech
        }
        val link = tag.openApdu() ?: return null
        return try {
            ApduProbe(link, tech) { (nanoTime() - start) / 1_000_000 }.run(wallets)
        } finally {
            link.close()
        }
    }
}

/**
 * 交通联合排第一：唯一在真卡上验证过的，A 型卡上它的选应用仍是整次读取的第一条命令。
 * 住建部互联互通卡、地方钱包排在后面，同一张卡上几个应用都在时各读各的。
 */
private val WALLET_VARIANTS: List<WalletVariant> = listOf(TUnionWallet, CityUnionWallet, ShenzhenWallet, WuhanWallet, LingnanWallet)

/**
 * APDU 路的一次探测。只用一次。
 *
 * @param elapsedMillis 从开始读这张卡到现在过了多久。
 */
private class ApduProbe(
    private val link: ApduLink,
    private val tech: TransitTech,
    private val elapsedMillis: () -> Long,
) {
    /** 读卡器看到的通道：系统抛的任何通信异常都换成不带内容的 [CardLostException]。 */
    private val transport = guardedTransport(link)

    /** 认出来的每一项读成什么样（[TransitResult.Success]、[TransitResult.Failed] 或 [TransitResult.Lost]），按探测顺序。 */
    private val outcomes = mutableListOf<TransitResult>()

    /** 每条有应答的选应用回的状态字（选中记 9000），按发出的顺序。 */
    private val answers = mutableListOf<Int>()

    /** 第一个「有但选不中」的卡种和状态字。 */
    private var refused: Pair<TransitScheme, Int>? = null

    private val recognized: Boolean get() = outcomes.isNotEmpty()

    fun run(wallets: List<WalletVariant>): TransitResult {
        val end = probeWallets(wallets)
        // 有一项读到了东西，别的认出来却没读成的应用也各列一张，不然看不出卡上还有一个应用没读到
        if (outcomes.any { it is TransitResult.Success }) return TransitResult.Success(outcomes.flatMap(::cardsOf))
        outcomes.firstOrNull { it is TransitResult.Failed }?.let { return it }
        if (end is End.Gone) return TransitResult.Lost(end.scheme)
        return unrecognized()
    }

    /**
     * 国内电子钱包族：逐项按名选应用，认出几个读几个（一张卡上可以同时有地方钱包和交通联合）。
     * 每一项都读完再选下一个，读命令只作用在当前应用上。
     */
    private fun probeWallets(wallets: List<WalletVariant>): End {
        var mutes = 0
        for (variant in wallets) {
            if (tech !in variant.techs) continue
            if (!mayProbe()) break
            link.setTimeout(TransitProber.PROBE_TIMEOUT_MILLIS)
            val read = try {
                WalletReader.read(
                    transport,
                    variant,
                    outOfTime = { elapsedMillis() >= TransitProber.TOTAL_BUDGET_MILLIS },
                    onOpened = { link.setTimeout(TransitProber.READ_TIMEOUT_MILLIS) },
                )
            } catch (_: ApduLostException) {
                if (!link.reconnect()) return End.Gone(null)
                // 卡还在，只是不理这条命令：这一项算「不是」。连着两项都这样，这张卡多半不认这一族的命令
                if (++mutes >= 2) break
                continue
            }
            mutes = 0
            when (read) {
                WalletRead.Absent -> answers += SW_ABSENT
                is WalletRead.Refused -> {
                    answers += read.sw
                    if (refused == null) refused = variant.scheme to read.sw
                }
                is WalletRead.Recognized -> {
                    answers += SW_SELECTED
                    when (val result = read.result) {
                        is TransitResult.Success -> {
                            outcomes += result
                            // 读到一半断了：卡已经拿开，不再选下一个应用
                            if (result.cards.any { card -> card.gaps.any { it.cause == TransitGap.Cause.LOST } }) {
                                return End.Gone(variant.scheme)
                            }
                        }
                        is TransitResult.Failed -> outcomes += result
                        is TransitResult.Lost -> {
                            outcomes += result
                            return End.Gone(variant.scheme)
                        }
                        // 钱包读卡器不会给这两种，留着让 when 穷尽
                        TransitResult.NotTransitCard, TransitResult.NoSupportedTech -> Unit
                    }
                }
            }
        }
        return End.Done
    }

    /** 还能不能发下一条探测：认出卡以前受探测预算管，认出以后只受总预算管。 */
    private fun mayProbe(): Boolean {
        val elapsed = elapsedMillis()
        if (elapsed >= TransitProber.TOTAL_BUDGET_MILLIS) return false
        return recognized || elapsed < TransitProber.PROBE_BUDGET_MILLIS
    }

    /**
     * 一个都没认出。有「有但选不中」的，报第一个；但发过不止一条选应用、每条都回同一个不是 6A82 的状态字时，
     * 说明这张卡根本不认按名选应用，不是哪个应用被锁了。
     */
    private fun unrecognized(): TransitResult {
        val (scheme, sw) = refused ?: return TransitResult.NotTransitCard
        if (answers.size > 1 && answers.all { it == answers.first() }) return TransitResult.NotTransitCard
        return TransitResult.Failed(scheme, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, sw))
    }

    private sealed interface End {
        /** 该试的都试完了，或者预算到了。 */
        data object Done : End

        /** 卡拿开了；[scheme] 是读到一半时正在读的卡种，探测时就断了为 null。 */
        data class Gone(val scheme: TransitScheme?) : End
    }
}

/**
 * 几个应用一起列出时，认出来的一项列成什么样：读到的照原样；一项都没读到的也列一张，各处写「—」，缺口说明原因。
 */
private fun cardsOf(outcome: TransitResult): List<TransitCard> = when (outcome) {
    is TransitResult.Success -> outcome.cards
    // 钱包读卡器只在余额没读成、又没有卡信息时给这个；余额没读成就不读记录，记录的缺口记同一个原因
    is TransitResult.Failed -> listOf(
        unreadCard(outcome.scheme, outcome.gap, TransitGap(TransitPart.TRANSACTIONS, outcome.gap.cause, outcome.gap.sw)),
    )
    // 选中以后卡就拿开了：后面没来得及读的每一部分各记一条
    is TransitResult.Lost -> listOfNotNull(
        outcome.scheme?.let { scheme ->
            unreadCard(
                scheme,
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST),
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST),
            )
        },
    )
    TransitResult.NotTransitCard, TransitResult.NoSupportedTech -> emptyList()
}

private fun unreadCard(scheme: TransitScheme, vararg gaps: TransitGap) = TransitCard(
    scheme = scheme,
    cardNumber = null,
    balanceMinor = null,
    validFrom = null,
    validUntil = null,
    transactions = emptyList(),
    gaps = gaps.toList(),
)

private const val SW_ABSENT = 0x6A82
private const val SW_SELECTED = 0x9000

/** 包一层：取消照常抛出，别的异常一律换成 [CardLostException]，原异常（可能带着卡的字节）不往外带。 */
internal fun guardedTransport(link: ApduTransport) = ApduTransport { command ->
    try {
        link.transceive(command)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        throw CardLostException(failure)
    }
}
