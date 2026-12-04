package dev.toolbox.feature.actimer

import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.source.audio.MicFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 主读数区放什么，以及过渡只按种类（[MicPanelSwitch] 的 contentKey 是种类）。 */
class MicPanelSlotTest {

    private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)
    private val denied = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Denied)

    @Test
    fun `permission comes first, then failure, then the reading`() {
        assertEquals(MicPanelSlot.Permission(denied), MicPanelSlot.of(denied, MicFailure.OPEN_FAILED))
        assertEquals(MicPanelSlot.Failure(MicFailure.STREAM_ERROR), MicPanelSlot.of(granted, MicFailure.STREAM_ERROR))
        assertEquals(MicPanelSlot.Reading, MicPanelSlot.of(granted, null))
    }

    @Test
    fun `the transition key is the kind, not the details`() {
        val open = MicPanelSlot.of(granted, MicFailure.OPEN_FAILED)
        val stream = MicPanelSlot.of(granted, MicFailure.STREAM_ERROR)
        assertEquals(open::class, stream::class)
        assertNotEquals(open::class, MicPanelSlot.of(granted, null)::class)
    }
}
