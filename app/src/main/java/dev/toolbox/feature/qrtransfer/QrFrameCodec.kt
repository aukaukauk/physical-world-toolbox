package dev.toolbox.feature.qrtransfer

import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.WriterException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import dev.toolbox.feature.barcode.ModuleGrid

/**
 * 帧 ↔ 二维码。帧先编成 Base45 文字，内容只含字母数字模式的字符，ZXing 自动选这个模式；纠错用 L：
 * 整帧糊掉时纠错救不回来，丢帧交给喷泉码。纯函数，单元测试里能整条跑通「编码 → 画成灰度图 → 解码」。
 *
 * ZXing 的 [WriterException]、`ReaderException` 都是受检异常，Kotlin 不提醒，这里自己接住。
 */
object QrFrameCodec {

    /** 帧字节 → 模块阵。帧太大、放不进二维码时返回 null。 */
    fun toGrid(frame: ByteArray): ModuleGrid? {
        val code = try {
            Encoder.encode(Base45.encode(frame), ErrorCorrectionLevel.L)
        } catch (_: WriterException) {
            return null
        }
        val matrix = code.matrix
        val w = matrix.width
        val h = matrix.height
        val cells = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) cells[y * w + x] = matrix.get(x, y).toInt() == 1
        return ModuleGrid(w, h, cells)
    }

    /**
     * 在灰度图里找二维码，读出文字；没找到、读错时返回 null，不抛异常。
     * [reader] 不是线程安全的，由调用方（相机分析器）自己持有一个。二维码解码不怕旋转。
     *
     * 接 `Exception` 而不是只接 `ReaderException`：相机分析线程只兜 `RuntimeException`，受检的一漏出去线程就崩了；
     * 图像退化时 ZXing 偶尔还会抛数组越界之类的运行时异常，一样当作这一帧没读到。
     */
    fun read(reader: QRCodeReader, luma: ByteArray, width: Int, height: Int): String? = try {
        val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        reader.decode(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }

    /** 文字 → 帧；不是本工具的码时返回 null。 */
    fun parse(text: String): TransferFrame? = Base45.decode(text)?.let(TransferFrame::parse)
}
