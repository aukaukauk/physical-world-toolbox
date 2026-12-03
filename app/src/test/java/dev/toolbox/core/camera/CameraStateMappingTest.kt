package dev.toolbox.core.camera

import androidx.camera.core.CameraState
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraStateMappingTest {

    @Test
    fun normalStates() {
        assertEquals(MappedCameraState.Opening, mapCameraState(CameraStateKind.PENDING_OPEN, null))
        assertEquals(MappedCameraState.Opening, mapCameraState(CameraStateKind.OPENING, null))
        assertEquals(MappedCameraState.Open, mapCameraState(CameraStateKind.OPEN, null))
        assertEquals(MappedCameraState.Closed, mapCameraState(CameraStateKind.CLOSING, null))
        assertEquals(MappedCameraState.Closed, mapCameraState(CameraStateKind.CLOSED, null))
    }

    @Test
    fun inUseErrors() {
        val inUse = MappedCameraState.Failed(CameraFailure.IN_USE)
        // 被别的 app 抢走时 CameraX 报 PENDING_OPEN + 占用错误
        assertEquals(inUse, mapCameraState(CameraStateKind.PENDING_OPEN, CameraState.ERROR_CAMERA_IN_USE))
        assertEquals(inUse, mapCameraState(CameraStateKind.PENDING_OPEN, CameraState.ERROR_MAX_CAMERAS_IN_USE))
    }

    @Test
    fun disabledRemovedAndFatal() {
        assertEquals(
            MappedCameraState.Failed(CameraFailure.DISABLED),
            mapCameraState(CameraStateKind.CLOSING, CameraState.ERROR_CAMERA_DISABLED),
        )
        assertEquals(
            MappedCameraState.Failed(CameraFailure.NO_CAMERA),
            mapCameraState(CameraStateKind.CLOSED, CameraState.ERROR_CAMERA_REMOVED),
        )
        assertEquals(
            MappedCameraState.Failed(CameraFailure.ERROR),
            mapCameraState(CameraStateKind.CLOSING, CameraState.ERROR_CAMERA_FATAL_ERROR),
        )
        assertEquals(
            MappedCameraState.Failed(CameraFailure.ERROR),
            mapCameraState(CameraStateKind.CLOSED, CameraState.ERROR_STREAM_CONFIG),
        )
        assertEquals(
            MappedCameraState.Failed(CameraFailure.ERROR),
            mapCameraState(CameraStateKind.CLOSED, CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED),
        )
    }

    @Test
    fun recoverableErrorKeepsOpening() {
        assertEquals(MappedCameraState.Opening, mapCameraState(CameraStateKind.OPENING, CameraState.ERROR_OTHER_RECOVERABLE_ERROR))
        assertEquals(MappedCameraState.Open, mapCameraState(CameraStateKind.OPEN, CameraState.ERROR_OTHER_RECOVERABLE_ERROR))
    }

    @Test
    fun everyCameraXTypeHasAKind() {
        CameraState.Type.entries.forEach { it.toKind() }
        assertEquals(CameraStateKind.OPEN, CameraState.Type.OPEN.toKind())
    }

    @Test
    fun metadataRingFindsByTimestampAndDropsOldest() {
        val ring = MetadataRing(3)
        (1L..5L).forEach { ring.put(FrameMetadata(sensorTimestampNanos = it * 100)) }
        assertEquals(null, ring.find(100))
        assertEquals(null, ring.find(200))
        assertEquals(300L, ring.find(300)?.sensorTimestampNanos)
        assertEquals(500L, ring.latest()?.sensorTimestampNanos)
        ring.clear()
        assertEquals(null, ring.latest())
    }
}
