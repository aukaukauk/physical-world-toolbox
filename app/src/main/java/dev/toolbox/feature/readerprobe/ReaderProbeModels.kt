package dev.toolbox.feature.readerprobe

import dev.toolbox.core.nfc.hce.PollFrame
import java.util.Locale

/** 观察模式要的最低系统版本：Android 15。 */
const val OBSERVE_MIN_SDK = 35

/** 这台手机能不能探测读卡器，按排查顺序。 */
enum class ProbeSupport {
    /** 系统低于 Android 15，没有观察模式的接口。 */
    TOO_OLD,
    NO_NFC,

    /** 有 NFC，但不能卡模拟（观察模式要靠卡模拟服务收帧）。 */
    NO_HCE,

    /** NFC 没开。 */
    DISABLED,

    /** NFC 芯片不支持观察模式。 */
    NO_OBSERVE,
    READY,
}

/**
 * 判定顺序：系统版本 → NFC → 卡模拟 → NFC 开关 → 芯片。前面不满足时不问 [observeSupported]
 * （它要问 NFC 服务，NFC 关着时回答不可靠）。
 */
fun probeSupport(
    sdkInt: Int,
    hasNfc: Boolean,
    hasHce: Boolean,
    nfcOn: Boolean,
    observeSupported: () -> Boolean,
): ProbeSupport = when {
    sdkInt < OBSERVE_MIN_SDK -> ProbeSupport.TOO_OLD
    !hasNfc -> ProbeSupport.NO_NFC
    !hasHce -> ProbeSupport.NO_HCE
    !nfcOn -> ProbeSupport.DISABLED
    !observeSupported() -> ProbeSupport.NO_OBSERVE
    else -> ProbeSupport.READY
}

/** 系统版本号对应的 Android 大版本名（只用在「系统太低」那句话里，应用最低支持 Android 10）。 */
fun androidVersionName(sdkInt: Int): String = when (sdkInt) {
    in Int.MIN_VALUE..29 -> "10"
    30 -> "11"
    31 -> "12"
    32 -> "12L"
    33 -> "13"
    34 -> "14"
    else -> "15"
}

/** 进入观察模式进行到哪一步。 */
enum class ProbePhase {
    /** 没在监听。 */
    IDLE,

    /** 点了开始，正在设首选、开观察模式（或页面不在前台，等回来再进）。 */
    ENTERING,

    /** 已经在观察模式里。 */
    LISTENING,

    /** 重试了几次，系统都没让进观察模式。 */
    FAILED,
}

/** 状态标签显示什么。 */
enum class ProbeStatus { IDLE, STOPPED, ENTERING, LISTENING, NO_READER, FAILED }

/**
 * 读卡器探测页的界面状态。
 *
 * @param listening 用户点了「开始监听」还没停。页面据此决定要不要在前台时进入观察模式。
 */
data class ReaderProbeUiState(
    val listening: Boolean = false,
    val phase: ProbePhase = ProbePhase.IDLE,
    val summary: ProbeSummary = ProbeSummary(),
) {
    /** 真的在观察模式里。暂停再回来时会假→真一次，所以开关触感和亮屏按 [listening]，不按它。 */
    val active: Boolean get() = listening && phase == ProbePhase.LISTENING

    val failed: Boolean get() = phase == ProbePhase.FAILED

    val status: ProbeStatus
        get() = when {
            failed -> ProbeStatus.FAILED
            !listening -> if (summary.hasFrames) ProbeStatus.STOPPED else ProbeStatus.IDLE
            phase != ProbePhase.LISTENING -> ProbeStatus.ENTERING
            summary.quiet -> ProbeStatus.NO_READER
            else -> ProbeStatus.LISTENING
        }
}

/** 毫秒数：不到 10 留一位小数，其余取整。输入是微秒。 */
fun formatMillis(micros: Long): String {
    val ms = micros / 1000.0
    return if (ms < 10) String.format(Locale.ROOT, "%.1f", ms) else String.format(Locale.ROOT, "%.0f", ms)
}

/** 每秒帧数：不到 10 留一位小数，其余取整。 */
fun formatRate(perSecond: Double): String =
    if (perSecond < 10) String.format(Locale.ROOT, "%.1f", perSecond) else String.format(Locale.ROOT, "%.0f", perSecond)

/** 在找的卡：「A · B · F」（细空格，读数格里一行放得下）。 */
fun formatTypes(types: List<Char>): String = types.joinToString("\u2009·\u2009")

/** 每轮顺序：「A → B → F」。 */
fun formatOrder(order: List<Char>): String = order.joinToString(" → ")

/** 系统码：四位十六进制大写。 */
fun formatSystemCode(code: Int): String = String.format(Locale.ROOT, "%04X", code)

/** 帧类型在列表里显示的字母：寻卡帧用 A / B / F，认不出的用 U，场开关不显示字母。 */
fun frameTypeLetter(type: Char): String? = when (type) {
    PollFrame.FIELD_ON, PollFrame.FIELD_OFF -> null
    else -> type.toString()
}
