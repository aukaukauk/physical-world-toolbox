package dev.toolbox.core.camera

import java.nio.ByteBuffer

/**
 * 图像的一个平面（Y、U 或 V）的只读视图，直接读相机的缓冲区，不拷贝。
 * 第 (x, y) 个采样在 `y * rowStride + x * pixelStride`。
 *
 * 单元测试里用 `ByteBuffer.wrap(...)` 构造，取样函数不碰 Android 类型。
 */
class PlaneView(
    val buffer: ByteBuffer,
    val rowStride: Int,
    val pixelStride: Int,
    val width: Int,
    val height: Int,
) {
    /** (x, y) 处的值，0..255。按绝对下标读，不改缓冲区的 position。 */
    fun at(x: Int, y: Int): Int = buffer.get(y * rowStride + x * pixelStride).toInt() and 0xFF
}

/**
 * 一帧 YUV_420_888（JFIF 全范围，Y 0..255，U / V 以 128 为零点），传感器方向。
 *
 * **只在 [FrameAnalyzer.analyze] 里有效**：返回后缓冲区就还给相机了，不要留着引用。
 *
 * @property rotationDegrees 显示时要顺时针转多少度。行方向就是传感器的读出方向（卷帘快门逐行）。
 * @property timestampNanos 传感器时间戳（和 [FrameMetadata.sensorTimestampNanos] 同一个时基）。
 * @property metadata 这一帧的拍摄参数。按时间戳配对；结果晚到时用最近一帧的参数代替（[metadataExact] 为 false）。
 */
class CameraFrame(
    val width: Int,
    val height: Int,
    val y: PlaneView,
    val u: PlaneView,
    val v: PlaneView,
    val rotationDegrees: Int,
    val timestampNanos: Long,
    val metadata: FrameMetadata?,
    val metadataExact: Boolean = metadata?.sensorTimestampNanos == timestampNanos,
)

/**
 * 逐帧分析。在相机的分析线程上调用（不是主线程），一次一帧；处理慢时中间的帧直接丢掉（只保留最新）。
 * 实现里不要阻塞太久，也不要把 [CameraFrame] 传出去。
 */
fun interface FrameAnalyzer {
    fun analyze(frame: CameraFrame)
}
