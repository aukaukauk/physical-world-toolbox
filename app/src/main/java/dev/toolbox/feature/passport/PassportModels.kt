package dev.toolbox.feature.passport

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.ImageBitmap
import dev.toolbox.R
import dev.toolbox.core.nfc.passport.Dg1
import dev.toolbox.core.nfc.passport.FaceImageFormat
import dev.toolbox.core.nfc.passport.HashMatch
import dev.toolbox.core.nfc.passport.PassportData
import dev.toolbox.core.nfc.passport.PassportFailure
import dev.toolbox.core.nfc.passport.PassportStage
import dev.toolbox.core.nfc.passport.SignatureVerdict
import dev.toolbox.core.nfc.passport.bacKeyInput
import dev.toolbox.core.nfc.passport.checkSod
import dev.toolbox.core.nfc.passport.findFaceImage
import dev.toolbox.core.nfc.passport.parseSod
import dev.toolbox.ui.haptics.HapticKind
import java.security.PublicKey
import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale

/**
 * 电子护照页的界面状态（纯数据）。三项输入和读到的资料只在这里，随 ViewModel 一起清掉，不进保存的页面状态。
 *
 * @property number 护照号码（已过滤成大写字母和数字）；[birth]、[expiry] 是 8 位数字（YYYYMMDD），可能还没填完。
 * @property armed 点了「开始读取」，在等护照贴上来。
 * @property busy 正在读一本。
 * @property stage 正在读的那一步；[percent] 是这一步里文件读了百分之几（还不知道总长时为 null）。
 * @property unarmedTap 没点「开始读取」时贴了卡。
 * @property result 读到的结果；读取中也会先放进读完的部分。
 * @property finished 读完了几次（读完、没读成都算，取消不算）。和 [result]、[busy] 在同一次更新里写入，页面靠它出触感。
 */
data class PassportUiState(
    val number: String = "",
    val birth: String = "",
    val expiry: String = "",
    val armed: Boolean = false,
    val busy: Boolean = false,
    val stage: PassportStage? = null,
    val percent: Int? = null,
    val unarmedTap: Boolean = false,
    val result: PassportOutcome? = null,
    val finished: Int = 0,
) {
    val input: MrzInputCheck get() = checkMrzInput(number, birth, expiry)
}

/** 一次读取的结果。 */
sealed interface PassportOutcome {
    /**
     * 至少读到了文字。[stoppedAt] 不为 null 时是在那一步停下的；[stopReason] 为 null 表示被取消了，
     * 或读取还没结束（这时 [PassportUiState.busy] 为真，[stoppedAt] 只是当前读到的那一步）。
     */
    data class Read(
        val report: PassportReport,
        val stoppedAt: PassportStage? = null,
        val stopReason: PassportFailure? = null,
        val stopSw: Int? = null,
    ) : PassportOutcome {
        val complete: Boolean get() = stoppedAt == null
    }

    /** 文字都没读到。 */
    data class Failed(val reason: PassportFailure, val sw: Int? = null, val paceAdvertised: Boolean = false) : PassportOutcome

    /** 连不上，多半是贴上马上又移开了。 */
    data object ConnectFailed : PassportOutcome
}

/** 页面上显示的资料：文字、照片、核对。[check] 在读取结束（读完或停下）以后才有。 */
data class PassportReport(val dg1: Dg1, val photo: PhotoView, val check: PassportCheck? = null)

sealed interface PhotoView {
    data class Shown(val image: ImageBitmap) : PhotoView

    /** JPEG 2000：安卓解不了，只报大小。 */
    data class Jpeg2000(val kilobytes: Int) : PhotoView

    /** 照片没读完（或还没开始读）。 */
    data object NotRead : PhotoView

    /** 读完了，但找不到能显示的图像。 */
    data object Unreadable : PhotoView
}

/** 签发证书（SOD 里带的那一张）的显示内容和公钥。解不出公钥时 [key] 为 null。 */
class DocSigner(val subject: String, val notAfter: LocalDate?, val key: PublicKey?)

/** 一行哈希核对。[UNKNOWN] 是 SOD 里的哈希算法不认识；[UNCHECKED] 是 SOD 解析不了，根本没比。 */
enum class HashRow { MATCH, MISMATCH, UNKNOWN, UNCHECKED, NOT_READ }

sealed interface SignatureRow {
    data class Valid(val algorithm: String) : SignatureRow
    data object Invalid : SignatureRow
    data object Unsupported : SignatureRow

    /** 签名对象读到了，但格式解析不了。 */
    data object Unreadable : SignatureRow
    data object NotRead : SignatureRow
}

/** 「核对」卡片的内容。[signer] 为 null 时证书那一行写「—」。 */
data class PassportCheck(val text: HashRow, val photo: HashRow, val signature: SignatureRow, val signer: DocSigner?)

enum class Verdict {
    /** 文字、照片的哈希都一致，签名有效。 */
    PASSED,

    /** 有不一致或签名无效。 */
    FAILED,

    /** 没有不一致，但有几项没能核对。 */
    INCOMPLETE,
}

fun PassportCheck.verdict(): Verdict = when {
    text == HashRow.MISMATCH || photo == HashRow.MISMATCH || signature == SignatureRow.Invalid -> Verdict.FAILED
    text == HashRow.MATCH && photo == HashRow.MATCH && signature is SignatureRow.Valid -> Verdict.PASSED
    else -> Verdict.INCOMPLETE
}

/**
 * 读取结束时的核对：SOD 解析、各文件的哈希、签名。[signerOf] 把证书的原始字节解成 [DocSigner]（页面一侧用系统的证书解析）。
 */
fun buildCheck(data: PassportData, signerOf: (ByteArray) -> DocSigner?): PassportCheck {
    val sodBytes = data.sod ?: return PassportCheck(HashRow.NOT_READ, HashRow.NOT_READ, SignatureRow.NotRead, null)
    val sod = parseSod(sodBytes)
        ?: return PassportCheck(HashRow.UNCHECKED, if (data.dg2 == null) HashRow.NOT_READ else HashRow.UNCHECKED, SignatureRow.Unreadable, null)
    val signer = sod.certificate?.let(signerOf)
    val files = buildMap {
        put(1, data.dg1Bytes)
        data.dg2?.let { put(2, it) }
    }
    val check = checkSod(sod, files, signer?.key)
    val signature = when (check.signatureHolds) {
        SignatureVerdict.VALID -> SignatureRow.Valid(check.algorithm.orEmpty())
        SignatureVerdict.INVALID -> SignatureRow.Invalid
        SignatureVerdict.UNSUPPORTED -> SignatureRow.Unsupported
    }
    return PassportCheck(
        text = hashRow(check.hashes[1]),
        photo = hashRow(check.hashes[2]),
        signature = signature,
        signer = signer,
    )
}

private fun hashRow(match: HashMatch?): HashRow = when (match) {
    null -> HashRow.NOT_READ
    HashMatch.MATCH -> HashRow.MATCH
    HashMatch.MISMATCH -> HashRow.MISMATCH
    HashMatch.UNKNOWN -> HashRow.UNKNOWN
}

/** 从 DG2 里取照片：JPEG 交给 [decodeJpeg]（从偏移处起解码），JPEG 2000 只报大小。 */
fun buildPhoto(dg2: ByteArray?, decodeJpeg: (bytes: ByteArray, offset: Int) -> ImageBitmap?): PhotoView {
    if (dg2 == null) return PhotoView.NotRead
    val face = findFaceImage(dg2) ?: return PhotoView.Unreadable
    return when (face.format) {
        FaceImageFormat.JPEG -> decodeJpeg(dg2, face.offset)?.let(PhotoView::Shown) ?: PhotoView.Unreadable
        FaceImageFormat.JP2, FaceImageFormat.J2K -> PhotoView.Jpeg2000((dg2.size - face.offset + 1023) / 1024)
    }
}

// ── 三项输入 ──

enum class MrzField { NUMBER, BIRTH, EXPIRY }

enum class MrzProblemKind {
    /** 还没填。 */
    MISSING,

    /** 日期不够 8 位。 */
    SHORT,

    /** 日期不存在（2 月 30 日、13 月）或年份不在 1900–2099。 */
    NO_SUCH_DATE,
}

sealed interface MrzInputCheck {
    /** 三项都没填。 */
    data object Empty : MrzInputCheck

    /** 第一个有问题的那一项。 */
    data class Problem(val field: MrzField, val kind: MrzProblemKind) : MrzInputCheck

    /** 合法：[keyInput] 是算 BAC 钥匙用的那串字符。 */
    data class Ok(val keyInput: String) : MrzInputCheck
}

/** 护照号码只留 A–Z、0–9（转大写），最多 9 位。输入框和 ViewModel 都用它过滤。 */
fun sanitizeNumber(text: String): String =
    text.uppercase(Locale.ROOT).filter { it in 'A'..'Z' || it in '0'..'9' }.take(9)

/** 日期只留数字，最多 8 位。 */
fun sanitizeDate(text: String): String = text.filter { it in '0'..'9' }.take(8)

/** 依次查号码、出生日期、有效期，给出第一个问题；都合法时给出钥匙串。 */
fun checkMrzInput(number: String, birth: String, expiry: String): MrzInputCheck {
    if (number.isEmpty() && birth.isEmpty() && expiry.isEmpty()) return MrzInputCheck.Empty
    if (number.isEmpty()) return MrzInputCheck.Problem(MrzField.NUMBER, MrzProblemKind.MISSING)
    dateProblem(birth)?.let { return MrzInputCheck.Problem(MrzField.BIRTH, it) }
    dateProblem(expiry)?.let { return MrzInputCheck.Problem(MrzField.EXPIRY, it) }
    return MrzInputCheck.Ok(bacKeyInput(number, toYymmdd(birth), toYymmdd(expiry)))
}

private fun dateProblem(text: String): MrzProblemKind? {
    if (text.isEmpty()) return MrzProblemKind.MISSING
    if (text.length < 8 || text.any { it !in '0'..'9' }) return MrzProblemKind.SHORT
    val year = text.substring(0, 4).toInt()
    if (year !in 1900..2099) return MrzProblemKind.NO_SUCH_DATE
    return try {
        LocalDate.of(year, text.substring(4, 6).toInt(), text.substring(6, 8).toInt())
        null
    } catch (_: DateTimeException) {
        MrzProblemKind.NO_SUCH_DATE
    }
}

/** 8 位日期（YYYYMMDD）去掉世纪，变成机读码里的 6 位。 */
fun toYymmdd(yyyymmdd: String): String = yyyymmdd.substring(2)

// ── 显示 ──

/** 读完一次时出哪种触感：整本读完「确认」，没读完或没读成「拒绝」。 */
fun PassportUiState.outcomeHaptic(): HapticKind? = when (val r = result) {
    null -> null
    is PassportOutcome.Read -> if (r.complete) HapticKind.CONFIRM else HapticKind.REJECT
    else -> HapticKind.REJECT
}

/**
 * 读完以后还要不要接着等护照：整本读完、认证没通过（别反复试）时不再等；中途移开、不是护照等，贴上来可以直接再读。
 */
fun PassportOutcome.keepsArmed(): Boolean = when (this) {
    is PassportOutcome.Read -> !complete
    is PassportOutcome.Failed -> reason != PassportFailure.BAC_REJECTED
    PassportOutcome.ConnectFailed -> true
}

fun formatDate(date: LocalDate): String =
    String.format(Locale.ROOT, "%04d-%02d-%02d", date.year, date.monthValue, date.dayOfMonth)

/** 机读码里的姓、名连成一行（机读码的拼写）。 */
fun formatName(surname: String, givenNames: String): String = listOf(surname, givenNames).filter { it.isNotEmpty() }.joinToString(" ")

@StringRes
fun sexName(sex: Char): Int = when (sex) {
    'F' -> R.string.passport_sex_female
    'M' -> R.string.passport_sex_male
    else -> R.string.passport_sex_unspecified
}

/** 页面上提到某一步时的叫法。 */
@StringRes
fun stageName(stage: PassportStage): Int = when (stage) {
    PassportStage.AUTH -> R.string.passport_stage_auth
    PassportStage.DG1 -> R.string.passport_stage_dg1
    PassportStage.SOD -> R.string.passport_stage_sod
    PassportStage.DG2 -> R.string.passport_stage_dg2
}

@StringRes
fun fieldName(field: MrzField): Int = when (field) {
    MrzField.NUMBER -> R.string.passport_field_number
    MrzField.BIRTH -> R.string.passport_field_birth
    MrzField.EXPIRY -> R.string.passport_field_expiry
}
