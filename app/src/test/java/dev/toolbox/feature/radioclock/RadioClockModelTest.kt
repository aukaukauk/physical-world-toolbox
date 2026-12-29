package dev.toolbox.feature.radioclock

import dev.toolbox.R
import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioClockModelTest {

    private val second = 1_000_000_000L
    private val started = SendSession().start(10 * second)

    // ── 发送的进度 ──

    @Test
    fun `start aligns first then sends`() {
        assertEquals(SendPhase.ALIGNING, started.phase)
        assertTrue(started.active)
        assertEquals(SendPhase.SENDING, started.aligned().phase)
        // 已经在发时再对上一次不变
        val sending = started.aligned()
        assertSame(sending, sending.aligned())
        // 没在发时对上了也不会变成在发
        assertEquals(SendPhase.IDLE, SendSession().aligned().phase)
    }

    @Test
    fun `starting clears the previous stop note`() {
        val stopped = SendSession(note = SendNote.AutoStopped)
        val next = stopped.start(0L)
        assertNull(next.note)
        assertEquals(0L, next.startedElapsedNanos)
    }

    @Test
    fun `user stop says nothing`() {
        val s = started.aligned().stopped()
        assertFalse(s.active)
        assertNull(s.note)
        assertNull(s.startedElapsedNanos)
    }

    @Test
    fun `stopping when idle keeps the last note`() {
        val idle = SendSession(note = SendNote.Output(StopReason.FOCUS_LOST))
        assertSame(idle, idle.stopped())
        assertSame(idle, idle.autoStopped())
    }

    @Test
    fun `system stop while sending is remembered`() {
        val s = started.aligned().onOutput(AudioOutputState.Idle(StopReason.BECOMING_NOISY))
        assertFalse(s.active)
        assertEquals(SendNote.Output(StopReason.BECOMING_NOISY), s.note)
    }

    @Test
    fun `failing to open while aligning is remembered`() {
        val s = started.onOutput(AudioOutputState.Idle(StopReason.OPEN_FAILED))
        assertEquals(SendNote.Output(StopReason.OPEN_FAILED), s.note)
    }

    @Test
    fun `playing and starting outputs do not change the session`() {
        val sending = started.aligned()
        assertSame(sending, sending.onOutput(AudioOutputState.Starting))
        assertSame(sending, sending.onOutput(AudioOutputState.Playing(OutputRoute.BLUETOOTH)))
    }

    @Test
    fun `output stopped by the page itself leaves no note`() {
        val s = started.onOutput(AudioOutputState.Idle(StopReason.REQUESTED))
        assertFalse(s.active)
        assertNull(s.note)
    }

    @Test
    fun `idle output while idle changes nothing`() {
        val idle = SendSession(note = SendNote.AutoStopped)
        assertSame(idle, idle.onOutput(AudioOutputState.Idle(StopReason.REQUESTED)))
        assertSame(idle, idle.onOutput(AudioOutputState.Idle(StopReason.FOCUS_LOST)))
    }

    @Test
    fun `auto stop after thirty minutes`() {
        val sending = started.aligned()
        assertFalse(sending.due(10 * second + SendSession.MAX_SEND_NANOS - 1))
        assertTrue(sending.due(10 * second + SendSession.MAX_SEND_NANOS))
        val stopped = sending.autoStopped()
        assertFalse(stopped.active)
        assertEquals(SendNote.AutoStopped, stopped.note)
        assertFalse(stopped.due(Long.MAX_VALUE))
    }

    @Test
    fun `sent time counts from the start and only while sending`() {
        assertEquals(128_000L, started.sentMillis(138 * second))
        assertEquals(0L, started.sentMillis(5 * second))
        assertNull(SendSession().sentMillis(138 * second))
    }

    // ── 界面状态 ──

    @Test
    fun `status label follows the session`() {
        assertEquals(RadioClockStatus.STANDBY, RadioClockUiState().status)
        assertEquals(RadioClockStatus.ALIGNING, RadioClockUiState(session = started).status)
        assertEquals(RadioClockStatus.SENDING, RadioClockUiState(session = started.aligned()).status)
        assertEquals(RadioClockStatus.AUTO_STOPPED, RadioClockUiState(session = SendSession(note = SendNote.AutoStopped)).status)
        assertEquals(
            RadioClockStatus.STANDBY,
            RadioClockUiState(session = SendSession(note = SendNote.Output(StopReason.FOCUS_LOST))).status,
        )
        assertEquals(RadioClockStatus.UNSUPPORTED, RadioClockUiState(supported = false).status)
    }

    @Test
    fun `stop message explains why it stopped`() {
        assertNull(RadioClockUiState().stopMessage)
        assertEquals(R.string.radioclock_auto_stopped, RadioClockUiState(session = SendSession(note = SendNote.AutoStopped)).stopMessage)
        assertEquals(
            R.string.audio_stopped_noisy,
            RadioClockUiState(session = SendSession(note = SendNote.Output(StopReason.BECOMING_NOISY))).stopMessage,
        )
    }

    @Test
    fun `controls lock while sending and the page counts as playing while the output is still open`() {
        assertFalse(RadioClockUiState().controlsLocked)
        assertTrue(RadioClockUiState(session = started).controlsLocked)
        assertTrue(RadioClockUiState(session = started).sending)
        // 页面自己停了、输出还在淡出：按钮仍是「停止」，亮屏也还开着
        assertTrue(RadioClockUiState(outputActive = true).sending)
        assertFalse(RadioClockUiState().sending)
    }

    @Test
    fun `bluetooth note follows the route`() {
        assertTrue(RadioClockUiState(route = OutputRoute.BLUETOOTH).bluetooth)
        assertFalse(RadioClockUiState(route = OutputRoute.WIRED).bluetooth)
        assertFalse(RadioClockUiState().bluetooth)
    }

    @Test
    fun `sent millis in the ui state uses the tick time`() {
        val s = RadioClockUiState(session = started.aligned(), nowElapsedNanos = 70 * second)
        assertEquals(60_000L, s.sentMillis)
        assertNull(RadioClockUiState(nowElapsedNanos = 70 * second).sentMillis)
    }

    @Test
    fun `whole seconds show the same sent time and hold still in between`() {
        val begin = started.startedElapsedNanos!!
        val ticks = (0L..300L).map { begin + 70_000_000L + it * 200_000_000L }
        for (now in ticks) {
            val shown = started.sentMillis(started.wholeSecond(now))!!
            assertEquals(RadioClockFormat.minutesSeconds(started.sentMillis(now)!!), RadioClockFormat.minutesSeconds(shown))
        }
        // 每秒五拍，只有一个值
        assertEquals(ticks.size / 5, ticks.map(started::wholeSecond).distinct().size - 1)
        // 开始之前取的那一拍算 0 秒，不是负的
        assertEquals(0L, started.sentMillis(started.wholeSecond(begin - 100_000_000L)))
        assertEquals(0L, SendSession().wholeSecond(70 * second))
    }

    @Test
    fun `settings pick the audio frequency of the station`() {
        assertEquals(13_700.0, RadioClockSettings().audioHz, 1e-6)
        assertEquals(12_000.0, RadioClockSettings(station = TimeStation.WWVB, alternateTone = true).audioHz, 1e-6)
    }

    // ── 卫星校时 ──

    @Test
    fun `declined permission is told three ways`() {
        assertEquals(
            SatelliteError.LOCATION_OFF,
            SatelliteError.declined(PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted, locationEnabled = false)),
        )
        assertEquals(
            SatelliteError.PERMISSION_PERMANENTLY_DENIED,
            SatelliteError.declined(PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.PermanentlyDenied)),
        )
        assertEquals(
            SatelliteError.PERMISSION_DENIED,
            SatelliteError.declined(PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Denied)),
        )
        assertEquals(
            SatelliteError.PERMISSION_DENIED,
            SatelliteError.declined(PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.ApproximateOnly(canUpgrade = false))),
        )
    }

    @Test
    fun `waiting flag follows the satellite status`() {
        assertTrue(RadioClockUiState(satellite = SatelliteStatus.Waiting).satelliteWaiting)
        assertFalse(RadioClockUiState(satellite = SatelliteStatus.Failed(SatelliteError.TIMEOUT)).satelliteWaiting)
        assertFalse(RadioClockUiState().satelliteWaiting)
    }

    // ── 台站时间和柱子 ──

    @Test
    fun `station clock shows local time and this minute's code`() {
        val utc = Instant.parse("2026-12-05T06:23:07.400Z").toEpochMilli().toDouble()
        val clock = StationClock.of(TimeStation.BPC, utc) { s, m -> TimeCode.masks(s, m) }
        assertEquals("14:23:07", clock.text)
        assertEquals(7, clock.second)
        assertEquals("UTC+8", clock.offsetLabel)
        assertEquals(60, clock.bars.size)
        // 帧头不压低，四进制数字 v 压低 v + 1 格
        assertEquals(0, clock.bars[0])
        assertEquals(1, clock.bars[1])
        assertEquals(4, clock.bars[10])
    }

    @Test
    fun `station clock uses the station's own zone`() {
        val utc = Instant.parse("2027-07-01T23:59:59Z").toEpochMilli().toDouble()
        val berlin = StationClock.of(TimeStation.DCF77, utc) { s, m -> TimeCode.masks(s, m) }
        assertEquals("01:59:59", berlin.text)
        assertEquals("UTC+2", berlin.offsetLabel)
        val wwvb = StationClock.of(TimeStation.WWVB, utc) { s, m -> TimeCode.masks(s, m) }
        assertEquals("23:59:59", wwvb.text)
    }

    @Test
    fun `minute masks are cached per station and minute`() {
        val cache = MinuteMasks()
        val t = Instant.parse("2026-12-05T06:23:00Z").epochSecond
        val a = cache.of(TimeStation.BPC, t)
        assertSame(a, cache.of(TimeStation.BPC, t))
        val b = cache.of(TimeStation.BPC, t + 60)
        assertFalse(a === b)
        val c = cache.of(TimeStation.JJY40, t + 60)
        assertFalse(b === c)
        assertTrue(c.contentEquals(TimeCode.masks(TimeStation.JJY40, t + 60)))
    }

    // ── 格式 ──

    @Test
    fun `formats`() {
        assertEquals("13.7 kHz", RadioClockFormat.khz(13_700.0))
        assertEquals("9.8 kHz", RadioClockFormat.khz(68_500.0 / 7))
        assertEquals("68.5 kHz", RadioClockFormat.carrierKhz(68_500))
        assertEquals("40 kHz", RadioClockFormat.carrierKhz(40_000))
        assertEquals(2 to 8, RadioClockFormat.minutesSeconds(128_900L))
        assertEquals(0 to 0, RadioClockFormat.minutesSeconds(-5L))
        assertEquals(100, RadioClockFormat.volumePercent(15, 15))
        assertEquals(60, RadioClockFormat.volumePercent(9, 15))
        assertEquals(0, RadioClockFormat.volumePercent(0, 15))
        assertNull(RadioClockFormat.volumePercent(3, 0))
        assertEquals("0.4", RadioClockFormat.seconds(420.0))
        assertEquals("18.0", RadioClockFormat.seconds(-18_000.0))
    }

    @Test
    fun `opening state knows the time source but not the output device yet`() {
        val opening = RadioClockUiState.opening(
            supported = true,
            satelliteSupported = false,
            audioCheckAvailable = true,
            reference = TimeKind.NETWORK,
        )
        assertEquals(TimeKind.NETWORK, opening.reference)
        assertNull(opening.shownRoute)
        assertNull(opening.clock)
        assertFalse(opening.satelliteSupported)
        assertTrue(opening.audioCheckAvailable)
        assertEquals(OutputRoute.WIRED, opening.copy(route = OutputRoute.WIRED, routeKnown = true).shownRoute)
    }
}
