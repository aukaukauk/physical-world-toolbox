package dev.toolbox.ui.haptics

import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.SourceKey
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.Routes
import dev.toolbox.core.record.RecordStopReason
import dev.toolbox.core.record.RecorderError
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingHapticsTest {

    private val recording = RecorderState.Recording("a", 0, 0, 0)
    private val saving = RecorderState.Saving("a")
    private fun saved(cause: StopCause) = RecorderState.Saved("a", 10, 100, 1_000, RecordStopReason.USER, cause)

    @Test
    fun startConfirmsOnlyOnPlainPages() {
        assertEquals(HapticKind.CONFIRM, RecordingHaptics.feedback(RecorderState.Starting, recording, sensitive = false))
        assertNull(RecordingHaptics.feedback(RecorderState.Starting, recording, sensitive = true))
        // 界面没看到「正在开始」那一帧，直接从空闲或上一条的「已保存」进到录制中，也算开始
        assertEquals(HapticKind.CONFIRM, RecordingHaptics.feedback(RecorderState.Idle, recording, sensitive = false))
        assertEquals(HapticKind.CONFIRM, RecordingHaptics.feedback(saved(StopCause.USER), recording, sensitive = false))
        assertNull(RecordingHaptics.feedback(RecorderState.Idle, recording, sensitive = true))
        // 点下去那一刻（空闲 → 正在开始）什么都不出
        assertNull(RecordingHaptics.feedback(RecorderState.Idle, RecorderState.Starting, sensitive = false))
    }

    @Test
    fun progressUpdatesDoNotFire() {
        assertNull(RecordingHaptics.feedback(recording, recording.copy(rows = 5), sensitive = false))
        assertNull(RecordingHaptics.feedback(recording, saving, sensitive = false))
    }

    @Test
    fun userStopConfirmsAfterSavedOnBothKinds() {
        for (sensitive in listOf(false, true)) {
            assertEquals(HapticKind.CONFIRM, RecordingHaptics.feedback(saving, saved(StopCause.USER), sensitive))
        }
    }

    @Test
    fun automaticStopsReject() {
        assertEquals(HapticKind.REJECT, RecordingHaptics.feedback(saving, saved(StopCause.LIMIT), true))
        assertEquals(HapticKind.REJECT, RecordingHaptics.feedback(saving, saved(StopCause.SOURCE_LOST), false))
        assertEquals(HapticKind.REJECT, RecordingHaptics.feedback(recording, RecorderState.Failed("a", RecorderError.WRITE_FAILED), true))
        assertEquals(
            HapticKind.REJECT,
            RecordingHaptics.feedback(RecorderState.Starting, RecorderState.Failed(null, RecorderError.START_FAILED), false),
        )
    }

    @Test
    fun leavingThePageIsSilent() {
        assertNull(RecordingHaptics.feedback(saving, saved(StopCause.LEFT_SCREEN), false))
    }

    @Test
    fun dismissingTheNoticeIsSilent() {
        assertNull(RecordingHaptics.feedback(saved(StopCause.USER), RecorderState.Idle, false))
    }

    @Test
    fun sensitivePagesAreQuietFromStartingUntilSaved() {
        assertTrue(RecordingHaptics.quietWhile(RecorderState.Starting, true))
        assertTrue(RecordingHaptics.quietWhile(recording, true))
        assertTrue(RecordingHaptics.quietWhile(saving, true))
        assertFalse(RecordingHaptics.quietWhile(saved(StopCause.USER), true))
        assertFalse(RecordingHaptics.quietWhile(RecorderState.Idle, true))
        assertFalse(RecordingHaptics.quietWhile(recording, false))
    }

    // ── 导航目的地 → 敏感页面 ──

    @Test
    fun toolPagesFollowTheCatalog() {
        assertTrue(HapticPages.isSensitive(Routes.toolRoute(ToolId.SOUND_LEVEL), null))
        assertTrue(HapticPages.isSensitive(Routes.toolRoute(ToolId.G_METER), null))
        assertTrue(HapticPages.isSensitive(Routes.toolRoute(ToolId.VIBRATION_SPECTRUM), null))
        assertFalse(HapticPages.isSensitive(Routes.toolRoute(ToolId.LIGHT_METER), null))
        assertFalse(HapticPages.isSensitive(Routes.toolRoute(ToolId.BATTERY), null))
        assertFalse(HapticPages.isSensitive(Routes.toolRoute(ToolId.SPEEDOMETER), null))
    }

    @Test
    fun dataSourcePagesFollowTheSource() {
        assertTrue(HapticPages.isSensitive(Routes.DATA_SOURCE, SourceKey.Builtin(DataSourceId.ACCELEROMETER).encode()))
        assertTrue(HapticPages.isSensitive(Routes.DATA_SOURCE, SourceKey.Builtin(DataSourceId.MICROPHONE).encode()))
        assertFalse(HapticPages.isSensitive(Routes.DATA_SOURCE, SourceKey.Builtin(DataSourceId.LIGHT).encode()))
        assertFalse(HapticPages.isSensitive(Routes.DATA_SOURCE, SourceKey.Builtin(DataSourceId.CELLULAR).encode()))
        // 未校准陀螺仪（类型 16）是传感器键
        assertTrue(HapticPages.isSensitive(Routes.DATA_SOURCE, SourceKey.Sensor(16, "g", "v", false).encode()))
        // 认不出的参数算敏感
        assertTrue(HapticPages.isSensitive(Routes.DATA_SOURCE, "???"))
    }

    @Test
    fun plainAndUnknownPages() {
        assertFalse(HapticPages.isSensitive(Routes.HOME, null))
        assertFalse(HapticPages.isSensitive(Routes.RECORD, null))
        assertTrue(HapticPages.isSensitive(null, null))
        assertTrue(HapticPages.isSensitive("tool/something_new", null))
    }

    @Test
    fun everyRecordingToolResolvesFromItsRoute() {
        // 每个工具的路由都认得出来（不会掉进「不认识，算敏感」）
        for (id in ToolId.entries) {
            val route = Routes.toolRoute(id)
            assertEquals(
                id.name,
                dev.toolbox.core.catalog.VibrationSensitivity.tool(dev.toolbox.core.catalog.ToolCatalog[id]),
                HapticPages.isSensitive(route, null),
            )
        }
    }
}
