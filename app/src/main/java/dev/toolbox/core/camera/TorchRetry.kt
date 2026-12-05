package dev.toolbox.core.camera

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 本 app 放掉相机以后，多久之内还算「相机在关」（毫秒）。CameraX 解绑、ARCore 暂停只是把相机交出去，
 * 相机设备随后才在别的线程上关好，一般 100–300 ms，慢的机器更久；关好之前系统的手电回调报不可用，
 * `setTorchMode` 报占用。
 */
internal const val CAMERA_CLOSE_GRACE_MILLIS = 1_000L

/**
 * 本 app 的相机还要多久才算关好（毫秒）。为 0 时没有在关的：这时手电报不可用、报占用就是真被占着（一般是别的应用）。
 *
 * @param queued 还有排着等释放的相机（[CameraReleaseQueue]）：还开着、很快就放，按刚放掉算。
 * @param closedAt 最近一次放掉相机的时刻；没放过为 null。
 * @param nowMillis 现在，和 [closedAt] 同一个时钟。
 */
internal fun cameraClosingLeft(queued: Boolean, closedAt: Long?, nowMillis: Long): Long = when {
    queued -> CAMERA_CLOSE_GRACE_MILLIS
    closedAt == null -> 0L
    else -> (closedAt + CAMERA_CLOSE_GRACE_MILLIS - nowMillis).coerceIn(0L, CAMERA_CLOSE_GRACE_MILLIS)
}

/**
 * 开灯报占用时等本 app 的相机关好再试一次。
 *
 * 只在 [first] 是占用、而且本 app 的相机还在关（[closingLeftMillis] > 0）时等：等系统再报一次手电能点
 * （[availableReports] 不再等于 [seenReports]，后者在第一次开灯之前记下），最多等 [closingLeftMillis]，等不到也照样试，
 * 只再试这一次。别的结果（点亮了、作废了、被禁用、别的应用占着相机）原样返回，不等。
 *
 * [retry] 要在锁里先确认这次开灯还作数（等的时候页面可能已经关灯），作废了就返回 [TorchResult.Revoked]。
 * 等的时候协程被取消（页面停止）就不再试。
 */
internal suspend fun retryWhileCameraCloses(
    first: TorchResult,
    closingLeftMillis: Long,
    availableReports: Flow<Int>,
    seenReports: Int,
    retry: () -> TorchResult,
): TorchResult {
    if (first != TorchResult.Failed(TorchFailure.IN_USE) || closingLeftMillis <= 0L) return first
    withTimeoutOrNull(closingLeftMillis) { availableReports.first { it != seenReports } }
    return retry()
}
