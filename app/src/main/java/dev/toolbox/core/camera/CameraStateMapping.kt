package dev.toolbox.core.camera

import androidx.camera.core.CameraState

/** CameraX 的相机状态类型（`CameraState.Type`），抄成自己的枚举，映射逻辑才能脱离 Android 测试。 */
internal enum class CameraStateKind { PENDING_OPEN, OPENING, OPEN, CLOSING, CLOSED }

/** 映射结果：打开中、已打开、已关闭（正常）、出错。 */
internal sealed interface MappedCameraState {
    data object Opening : MappedCameraState
    data object Open : MappedCameraState
    data object Closed : MappedCameraState
    data class Failed(val reason: CameraFailure) : MappedCameraState
}

/**
 * CameraX 的「状态 + 错误码」→ 页面要显示的状态。
 *
 * - 被占用（`ERROR_CAMERA_IN_USE`、`ERROR_MAX_CAMERAS_IN_USE`）：报 [CameraFailure.IN_USE]。CameraX 会在相机空出来后
 *   自己再打开（状态变成 OPEN），页面随之恢复；用户也可以点「重试」。
 * - 被禁用（`ERROR_CAMERA_DISABLED`）：设备管理策略或系统的相机访问开关。
 * - 被拔掉（`ERROR_CAMERA_REMOVED`）：当作没有摄像头。
 * - `ERROR_OTHER_RECOVERABLE_ERROR`：CameraX 会自己重试，仍算打开中。
 * - 其余错误码（配置不支持、致命错误、勿扰模式的系统缺陷）：[CameraFailure.ERROR]。
 */
internal fun mapCameraState(kind: CameraStateKind, errorCode: Int?): MappedCameraState {
    if (errorCode != null) {
        when (errorCode) {
            CameraState.ERROR_OTHER_RECOVERABLE_ERROR -> Unit
            CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE ->
                return MappedCameraState.Failed(CameraFailure.IN_USE)
            CameraState.ERROR_CAMERA_DISABLED -> return MappedCameraState.Failed(CameraFailure.DISABLED)
            CameraState.ERROR_CAMERA_REMOVED -> return MappedCameraState.Failed(CameraFailure.NO_CAMERA)
            else -> return MappedCameraState.Failed(CameraFailure.ERROR)
        }
    }
    return when (kind) {
        CameraStateKind.OPEN -> MappedCameraState.Open
        CameraStateKind.PENDING_OPEN, CameraStateKind.OPENING -> MappedCameraState.Opening
        CameraStateKind.CLOSING, CameraStateKind.CLOSED -> MappedCameraState.Closed
    }
}

internal fun CameraState.Type.toKind(): CameraStateKind = when (this) {
    CameraState.Type.PENDING_OPEN -> CameraStateKind.PENDING_OPEN
    CameraState.Type.OPENING -> CameraStateKind.OPENING
    CameraState.Type.OPEN -> CameraStateKind.OPEN
    CameraState.Type.CLOSING -> CameraStateKind.CLOSING
    CameraState.Type.CLOSED -> CameraStateKind.CLOSED
}
