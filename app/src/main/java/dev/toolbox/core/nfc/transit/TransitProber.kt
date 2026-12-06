package dev.toolbox.core.nfc.transit

import dev.toolbox.core.nfc.apdu.ApduLostException
import dev.toolbox.core.nfc.parseSystemCodes
import kotlin.coroutines.cancellation.CancellationException

/**
 * 贴上来的一张卡是哪种交通卡：按射频技术选路，按顺序探测，认出来的交给对应的读卡器读完。阻塞调用，在 IO 线程上调。
 *
 * 探测不能把通道搞坏：每一项都从自己的「选应用」（FeliCa 是轮询）开始；一项的第一条命令通信断了，
 * 分不清是卡不理这条命令还是卡拿开了，重连一次来区分；认出卡以后再断就是读到一半被拿开，不重连、不重读。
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

    /** 认出 FeliCa 卡以后单帧的超时。系统默认约 255 ms，一帧读多块时放宽。 */
    const val FELICA_TIMEOUT_MILLIS = 500

    /**
     * FeliCa 探测（请求系统码、轮询）单帧的超时。卡上没有被轮询的那个系统时要等满这么久，所以只比系统默认略宽。
     */
    const val FELICA_PROBE_TIMEOUT_MILLIS = 300

    /** 返回 null 表示连不上。读到的卡号等只在返回值里，不进日志或异常。 */
    fun read(tag: TransitTag, nanoTime: () -> Long = System::nanoTime): TransitResult? =
        read(tag, nanoTime, WALLET_VARIANTS)

    internal fun read(
        tag: TransitTag,
        nanoTime: () -> Long,
        wallets: List<WalletVariant>,
        felicaCards: List<FelicaCardReader> = FELICA_CARDS,
        ksx6924: List<Ksx6924Card> = KSX6924_CARDS,
        desfireCards: List<DesfireCardReader> = DESFIRE_CARDS,
        cepas: Boolean = true,
    ): TransitResult? {
        val start = nanoTime()
        val elapsedMillis = { (nanoTime() - start) / 1_000_000 }
        val techs = tag.techs
        // 一个标签对象只按一种射频技术被发现；万一同时报了几种，FeliCa 的轮询不会惊动 CPU 卡的应用，先走它
        if (TransitTech.FELICA in techs) {
            val link = tag.openFelica() ?: return null
            return try {
                FelicaProbe(link, elapsedMillis).run(felicaCards)
            } finally {
                link.close()
            }
        }
        val tech = when {
            TransitTech.ISO_DEP_B in techs -> TransitTech.ISO_DEP_B
            TransitTech.ISO_DEP_A in techs -> TransitTech.ISO_DEP_A
            else -> return TransitResult.NoSupportedTech
        }
        val link = tag.openApdu() ?: return null
        return try {
            ApduProbe(link, tech, elapsedMillis).run(wallets, ksx6924, desfireCards, cepas)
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

/** 韩国交通卡，按这个顺序试：T-money 的应用号有几个来源确认过，Cashbee 的只有一个。 */
private val KSX6924_CARDS: List<Ksx6924Card> = listOf(Ksx6924Card.TMONEY, Ksx6924Card.CASHBEE)

/**
 * 认得的 DESFire 应用，按选的顺序。Clipper 只试实体卡的应用号：手机钱包里的那个应用号只有一个来源，
 * 能不能这样读也没有实测记录。
 */
private val DESFIRE_CARDS: List<DesfireCardReader> = listOf(OpalReader, ClipperReader)

/** DESFire 卡只有 A 型。 */
private val DESFIRE_TECHS = setOf(TransitTech.ISO_DEP_A)

/** 认得的 FeliCa 系统，按轮询的顺序；盲轮询时见 [FelicaCardReader.mayIgnoreSystemCodeRequest]。 */
private val FELICA_CARDS: List<FelicaCardReader> = listOf(JapanIcReader, OctopusReader)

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

    /**
     * 按族探测，一族里认出了就不再试别的族。B 型卡上新加坡 CEPAS 卡排最前：它不认按名选应用，先走它自己的读法。
     * 然后国内电子钱包族，认出几个读几个（一张卡上可以同时有地方钱包和交通联合）；韩国卡排第三，认出一个就停；
     * DESFire 排最后、只在 A 型卡上试：它的命令是私有的，放在标准的选应用后面，认出一个就停。
     * A 型卡上交通联合的选应用仍是整次读取的第一条命令。
     */
    fun run(
        wallets: List<WalletVariant>,
        ksx6924: List<Ksx6924Card>,
        desfireCards: List<DesfireCardReader>,
        cepas: Boolean,
    ): TransitResult {
        var end: ProbeEnd = if (cepas && tech in CEPAS_TECHS) probeCepas() else ProbeEnd.Done
        if (end is ProbeEnd.Done && !recognized) end = probeFamily(wallets.map(::walletProbe), firstOnly = false)
        if (end is ProbeEnd.Done && !recognized) end = probeFamily(ksx6924.map(::ksx6924Probe), firstOnly = true)
        if (end is ProbeEnd.Done && !recognized && tech in DESFIRE_TECHS) end = probeDesfire(desfireCards)
        combine(outcomes)?.let { return it }
        if (end is ProbeEnd.Gone) return TransitResult.Lost(end.scheme)
        return unrecognized()
    }

    /**
     * 一族里逐项按名选应用。每一项都读完再选下一个，读命令只作用在当前应用上。
     * [firstOnly] 为 true 时认出一项就停。连着两项都没应答只停这一族，下一族照样试。
     */
    private fun probeFamily(items: List<ApduProbeItem>, firstOnly: Boolean): ProbeEnd {
        var mutes = 0
        for (item in items) {
            if (tech !in item.techs) continue
            if (!mayProbe()) break
            link.setTimeout(TransitProber.PROBE_TIMEOUT_MILLIS)
            val read = try {
                item.read(
                    transport,
                    { elapsedMillis() >= TransitProber.TOTAL_BUDGET_MILLIS },
                    { link.setTimeout(TransitProber.READ_TIMEOUT_MILLIS) },
                )
            } catch (_: ApduLostException) {
                if (!link.reconnect()) return ProbeEnd.Gone(null)
                // 卡还在，只是不理这条命令：这一项算「不是」。连着两项都这样，这张卡多半不认这一族的命令
                if (++mutes >= 2) break
                continue
            }
            mutes = 0
            when (read) {
                WalletRead.Absent -> answers += SW_ABSENT
                is WalletRead.Refused -> {
                    answers += read.sw
                    if (refused == null) refused = item.scheme to read.sw
                }
                is WalletRead.Recognized -> {
                    answers += SW_SELECTED
                    if (record(read.result)) return ProbeEnd.Gone(item.scheme)
                    if (firstOnly) break
                }
            }
        }
        return ProbeEnd.Done
    }

    /**
     * 新加坡 CEPAS 卡：按文件号选 4000，再读 3 号钱包，两步都过才算认出，认出以后只读记录。认不出就接着试按名选应用的几族。
     * 两步里哪一步没应答都和别的探测项的第一条命令一样，重连一次来区分「不理这条命令」和「卡拿开了」。
     * 这两条命令回的状态字不进 [answers]：那里比的是按名选应用的回答。
     */
    private fun probeCepas(): ProbeEnd {
        if (!mayProbe()) return ProbeEnd.Done
        link.setTimeout(TransitProber.PROBE_TIMEOUT_MILLIS)
        val read = try {
            CepasReader.read(
                transport,
                { elapsedMillis() >= TransitProber.TOTAL_BUDGET_MILLIS },
                { link.setTimeout(TransitProber.READ_TIMEOUT_MILLIS) },
            )
        } catch (_: ApduLostException) {
            return if (link.reconnect()) ProbeEnd.Done else ProbeEnd.Gone(null)
        }
        if (read !is WalletRead.Recognized) return ProbeEnd.Done
        val result = read.result
        // 卡种要看钱包里的卡号才知道：读到一半断了时报读卡器给的那一种
        return if (record(result)) ProbeEnd.Gone((result as? TransitResult.Lost)?.scheme) else ProbeEnd.Done
    }

    /**
     * DESFire 一族：逐个用包装成 APDU 的「选应用」试，认出一个就停。选应用回 A0（没有这个应用）或别的 91 xx
     * 都算「不是这一种」，试下一种；回的不是 91 xx，这张卡不是 DESFire，或者不认这种包装，整族跳过。
     * 这些状态码不进 [answers]：那里比的是标准选应用的回答。
     *
     * 前面不用重连：卡在一次激活里由第一条命令定下帧格式，前面的标准选应用和这里的包装命令是同一种格式。
     */
    private fun probeDesfire(readers: List<DesfireCardReader>): ProbeEnd {
        val desfire = WrappedDesfire(transport)
        var mutes = 0
        for (reader in readers) {
            if (!mayProbe()) break
            link.setTimeout(TransitProber.PROBE_TIMEOUT_MILLIS)
            val status = try {
                desfire.selectApplication(reader.application)
            } catch (_: NotDesfireException) {
                break
            } catch (_: CardLostException) {
                if (!link.reconnect()) return ProbeEnd.Gone(null)
                if (++mutes >= 2) break
                continue
            }
            mutes = 0
            if (status != DESFIRE_OK) continue
            link.setTimeout(TransitProber.READ_TIMEOUT_MILLIS)
            val result = reader.read(desfire) { elapsedMillis() >= TransitProber.TOTAL_BUDGET_MILLIS }
            if (record(result)) return ProbeEnd.Gone(reader.scheme)
            break
        }
        return ProbeEnd.Done
    }

    /** 记下认出来的一项读成什么样。返回 true 表示读到一半断了：卡已经拿开，不再选下一个应用。 */
    private fun record(result: TransitResult): Boolean = when (result) {
        is TransitResult.Success -> {
            outcomes += result
            result.cards.any { card -> card.gaps.any { it.cause == TransitGap.Cause.LOST } }
        }
        is TransitResult.Failed -> {
            outcomes += result
            false
        }
        is TransitResult.Lost -> {
            outcomes += result
            true
        }
        // APDU 路的读卡器不会给这三种（几个应用都没读成是在 combine 里合出来的），留着让 when 穷尽
        TransitResult.NotTransitCard, TransitResult.NoSupportedTech, is TransitResult.Unread -> false
    }

    private fun mayProbe(): Boolean = withinProbeBudget(elapsedMillis(), recognized)

    /**
     * 一个都没认出。有「有但选不中」的，报第一个；但发过不止一条选应用、每条都回同一个不是 6A82 的状态字时，
     * 说明这张卡根本不认按名选应用，不是哪个应用被锁了。
     */
    private fun unrecognized(): TransitResult {
        val (scheme, sw) = refused ?: return TransitResult.NotTransitCard
        if (answers.size > 1 && answers.all { it == answers.first() }) return TransitResult.NotTransitCard
        return TransitResult.Failed(scheme, TransitGap(TransitPart.IDENTIFY, TransitGap.Cause.REFUSED, sw))
    }
}

/**
 * APDU 路的一个探测项：按名选一个应用，选中了就交给它的读卡器读完。
 * [read] 在选应用那一步通信断了时抛 [ApduLostException]，选中以后的异常都在结果里。
 */
private class ApduProbeItem(
    val scheme: TransitScheme,
    val techs: Set<TransitTech>,
    val read: (apdu: ApduTransport, outOfTime: () -> Boolean, onOpened: () -> Unit) -> WalletRead,
)

private fun walletProbe(variant: WalletVariant) = ApduProbeItem(variant.scheme, variant.techs) { apdu, outOfTime, onOpened ->
    WalletReader.read(apdu, variant, outOfTime, onOpened)
}

private fun ksx6924Probe(card: Ksx6924Card) = ApduProbeItem(card.scheme, KSX6924_TECHS) { apdu, outOfTime, onOpened ->
    Ksx6924Reader.read(apdu, card, outOfTime, onOpened)
}

/**
 * FeliCa 路的一次探测。只用一次。
 *
 * 系统发现标签时只给一个系统码。它就是认得的：直接用发现时的 IDm 读，一条多余的帧都不发。否则先「请求系统码」
 * 列出卡上的全部系统，对认得的逐个轮询，用轮询应答里的 IDm 读（IDm 里带着系统号，换了系统就变）。
 * 有的旧卡不回答「请求系统码」：重连以后对每个认得的系统码各盲发一次轮询，有这种旧卡的卡种先发。
 * 轮询没应答说明卡上没有这个系统（或者卡拿开了），重连一次来区分，再试下一个。
 *
 * @param elapsedMillis 从开始读这张卡到现在过了多久。
 */
private class FelicaProbe(
    private val link: FelicaLink,
    private val elapsedMillis: () -> Long,
) {
    /** 认出来的每个系统读成什么样，按读的顺序。 */
    private val outcomes = mutableListOf<TransitResult>()

    /** 当前设的超时；一样时不重复设。 */
    private var timeout: Int? = null

    fun run(cards: List<FelicaCardReader>): TransitResult {
        val end = probe(cards)
        combine(outcomes)?.let { return it }
        if (end is ProbeEnd.Gone) return TransitResult.Lost(end.scheme)
        return TransitResult.NotTransitCard
    }

    private fun probe(cards: List<FelicaCardReader>): ProbeEnd {
        if (!mayProbe()) return ProbeEnd.Done
        cards.firstOrNull { it.systemCode == link.systemCode }?.let { return read(it, link.idm) }

        useTimeout(TransitProber.FELICA_PROBE_TIMEOUT_MILLIS)
        val listed = try {
            parseSystemCodes(link.exchange(felicaRequestSystemCodeFrame(link.idm)))
        } catch (_: CardLostException) {
            if (!link.reconnect()) return ProbeEnd.Gone(null)
            emptyList()
        }
        // 卡列出了系统就只轮询列出来的；没回答、或者回的格式不对，每个认得的都盲试一次。
        // 盲试时先试旧卡可能不回答「请求系统码」的那种：走到这一步的多半就是它，先把它读完，
        // 别的系统没应答时的等待和重连就排在它后面
        val targets = if (listed.isEmpty()) {
            cards.sortedByDescending { it.mayIgnoreSystemCodeRequest }
        } else {
            cards.filter { it.systemCode in listed }
        }
        for (card in targets) {
            if (!mayProbe()) break
            useTimeout(TransitProber.FELICA_PROBE_TIMEOUT_MILLIS)
            val polled = try {
                parseFelicaPoll(link.exchange(felicaPollFrame(card.systemCode)))
            } catch (_: CardLostException) {
                if (!link.reconnect()) return ProbeEnd.Gone(null)
                continue
            }
            // 回了却格式不对：当成没有这个系统；通道还通着，不用重连
            if (polled == null) continue
            val end = read(card, polled.idm)
            if (end is ProbeEnd.Gone) return end
        }
        return ProbeEnd.Done
    }

    /** 认出了一个系统：放宽超时，交给它的读卡器读完。读到一半断了就不再轮询别的系统。 */
    private fun read(card: FelicaCardReader, idm: ByteArray): ProbeEnd {
        useTimeout(TransitProber.FELICA_TIMEOUT_MILLIS)
        val result = card.read(link, idm) { elapsedMillis() >= TransitProber.TOTAL_BUDGET_MILLIS }
        outcomes += result
        val lost = when (result) {
            is TransitResult.Lost -> true
            is TransitResult.Success -> result.cards.any { c -> c.gaps.any { it.cause == TransitGap.Cause.LOST } }
            else -> false
        }
        return if (lost) ProbeEnd.Gone(card.scheme) else ProbeEnd.Done
    }

    private fun mayProbe(): Boolean = withinProbeBudget(elapsedMillis(), outcomes.isNotEmpty())

    private fun useTimeout(millis: Int) {
        if (timeout == millis) return
        timeout = millis
        link.setTimeout(millis)
    }
}

/** 还能不能发下一条探测：认出卡以前受探测预算管，认出以后只受总预算管。 */
private fun withinProbeBudget(elapsed: Long, recognized: Boolean): Boolean {
    if (elapsed >= TransitProber.TOTAL_BUDGET_MILLIS) return false
    return recognized || elapsed < TransitProber.PROBE_BUDGET_MILLIS
}

/** 一族探测停在哪。 */
private sealed interface ProbeEnd {
    /** 该试的都试完了，或者预算到了。 */
    data object Done : ProbeEnd

    /** 卡拿开了；[scheme] 是读到一半时正在读的卡种，探测时就断了为 null。 */
    data class Gone(val scheme: TransitScheme?) : ProbeEnd
}

/**
 * 认出来的各项合成一个结果；没有可报的为 null。认出了不止一个应用时每个各列一张，认出来却没读成的也列，
 * 不然看不出卡上还有一个应用、也看不出它为什么没读到：有一项读到了东西是 [TransitResult.Success]，
 * 一项都没读到是 [TransitResult.Unread]。只认出一个又没读成时照它自己的结果报（被拿开的由调用方按探测停在哪报）。
 * 探测时就断了、还不知道是哪种卡的不算认出，[cardsOf] 不给它列卡。
 */
private fun combine(outcomes: List<TransitResult>): TransitResult? {
    val cards = outcomes.flatMap(::cardsOf)
    if (outcomes.any { it is TransitResult.Success }) return TransitResult.Success(cards)
    // 没有读成的，每个认出的应用正好一张
    if (cards.size > 1) return TransitResult.Unread(cards)
    return outcomes.firstOrNull { it is TransitResult.Failed }
}

/**
 * 几个应用一起列出时，认出来的一项列成什么样：读到的照原样；一项都没读到的也列一张，各处写「—」，缺口说明原因。
 */
private fun cardsOf(outcome: TransitResult): List<TransitCard> = when (outcome) {
    is TransitResult.Success -> outcome.cards
    is TransitResult.Unread -> outcome.cards
    is TransitResult.Failed -> {
        // 读卡器给了其余各部分的缺口就照用（日本交通 IC 卡余额没读成时照样读记录，八达通除了余额没有别的部分）。
        // 没给的是钱包、韩国卡和 DESFire 的读卡器。国内钱包只在余额没读成、又没有卡信息时给这个，余额没读成就
        // 不再读记录，所以记录记成没有去读，原因跟着余额。韩国卡、DESFire 两族只在前面的族一个都没认出时才试、
        // 认出一个就停，它们的结果不会和别的卡一起列出，到不了这里
        val others = outcome.otherGaps ?: listOfNotNull(
            TransitGap(TransitPart.TRANSACTIONS, outcome.gap.cause, outcome.gap.sw, skipped = true)
                .takeIf { outcome.scheme.hasTransactions },
        )
        listOf(unreadCard(outcome.scheme, outcome.gap, *others.toTypedArray()))
    }
    // 认出以后卡就拿开了：后面没来得及读的每一部分各记一条，只记这种卡页面上有的部分。余额没读到，记录也就没有去读
    is TransitResult.Lost -> listOfNotNull(
        outcome.scheme?.let { scheme ->
            unreadCard(
                scheme,
                TransitGap(TransitPart.BALANCE, TransitGap.Cause.LOST),
                TransitGap(TransitPart.CARD_INFO, TransitGap.Cause.LOST).takeIf { scheme.hasCardInfo },
                TransitGap(TransitPart.TRANSACTIONS, TransitGap.Cause.LOST, skipped = true).takeIf { scheme.hasTransactions },
            )
        },
    )
    TransitResult.NotTransitCard, TransitResult.NoSupportedTech -> emptyList()
}

private fun unreadCard(scheme: TransitScheme, vararg gaps: TransitGap?) = TransitCard(
    scheme = scheme,
    cardNumber = null,
    balanceMinor = null,
    validFrom = null,
    validUntil = null,
    transactions = emptyList(),
    gaps = gaps.filterNotNull(),
)

/** 页面上有卡号或有效期的行（日本交通 IC 卡、八达通两样都没有）。 */
private val TransitScheme.hasCardInfo: Boolean
    get() = TransitField.CARD_NUMBER in fields || TransitField.VALIDITY in fields

private val TransitScheme.hasTransactions: Boolean get() = TransitField.TRANSACTIONS in fields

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
