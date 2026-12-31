package dev.toolbox.feature.datasource.radio

import dev.toolbox.core.record.AttachmentSink
import dev.toolbox.core.record.RecordAttachment
import dev.toolbox.core.record.RecordAttachmentKinds
import dev.toolbox.core.source.gnss.RinexInfo
import dev.toolbox.core.source.gnss.RinexOutput
import dev.toolbox.core.tr

/**
 * GNSS 原始观测量页录制时附带的 RINEX 观测文件（见 `core/source/gnss/RinexWriter.kt`）。
 *
 * 文件后缀用 `.obs`：RINEX 3 标准的长文件名用 `.rnx`，但它观测文件、导航文件都叫 `.rnx`，要靠文件名里的
 * `_MO` 一类字样区分；`.obs` 一看就是观测文件，RTKLIB 的 convbin 转出来的观测文件默认就是这个后缀，
 * 后处理软件普遍认得。短文件名的 `.26o` 带年份、换年就变，不适合做固定后缀。
 * MIME 用 `application/octet-stream`：没有登记的 RINEX 类型，标成文本时有的接收方会改成 `.txt`。
 */
internal object GnssMeasurementsRinex {
    const val KIND = RecordAttachmentKinds.RINEX_OBS

    val ATTACHMENT = RecordAttachment(
        kind = KIND,
        extension = "obs",
        displayName = tr("RINEX 3.05 观测文件", "RINEX 3.05 observation file"),
        mimeType = "application/octet-stream",
    )

    /**
     * 头部里的程序和接收机信息。
     *
     * @param appVersion 应用的版本名（「0.0.1」）。
     * @param hardwareModel 系统给的 GNSS 硬件型号名（`LocationManager.gnssHardwareModelName`）；没有时写 UNKNOWN。
     * @param androidRelease 系统版本（「14」）。
     */
    fun info(appVersion: String, hardwareModel: String, androidRelease: String, nowMillis: Long) = RinexInfo(
        program = "dev.toolbox $appVersion",
        receiverType = hardwareModel.ifBlank { "UNKNOWN" },
        receiverVersion = "Android $androidRelease",
        createdAtEpochMillis = nowMillis,
    )
}

/** 录制附件 → RINEX 写出器要的输出。只在写盘协程的代码块里用。 */
internal class AttachmentRinexOutput(private val sink: AttachmentSink) : RinexOutput {
    override val size: Long get() = sink.size
    override fun append(bytes: ByteArray) = sink.append(bytes)
    override fun overwrite(position: Long, bytes: ByteArray) = sink.overwrite(position, bytes)
}
