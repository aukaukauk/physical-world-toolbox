package dev.toolbox.feature.blefinder

import dev.toolbox.core.audio.AudioOutputState
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.source.bluetooth.BleAdData
import dev.toolbox.core.source.bluetooth.BleDevice
import dev.toolbox.core.source.bluetooth.BleScanSnapshot
import dev.toolbox.core.source.bluetooth.BleScanState
import dev.toolbox.core.source.bluetooth.bleUuid16
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BleFinderModelTest {

    private val sec = 1_000_000_000L
    private val modes = FinderMode.entries

    private fun device(address: String, rssi: Float, lastSeen: Long, name: String? = null) = BleDevice(address, name, rssi, true, lastSeen)

    private fun snapshot(now: Long, vararg devices: BleDevice, state: BleScanState = BleScanState.SCANNING) =
        BleScanSnapshot(state, devices.toList(), now)

    // ── 选设备 ↔ 寻找 ──

    @Test
    fun `picking from the list starts seeking and back returns to the list`() {
        val model = FinderModel()
        var controls = FinderControls()
        model.onSnapshot(snapshot(sec, device("AA", -60f, sec, "Band"), device("BB", -80f, sec)))
        val pick = model.state(controls, present = true, modes = modes)
        assertEquals(FinderStage.PICK, pick.stage)
        assertEquals(listOf("AA", "BB"), pick.rows.map { it.address })
        assertEquals("Band", pick.rows.first().name)

        controls = controls.picked("AA")
        val seek = model.state(controls, present = true, modes = modes)
        assertEquals(FinderStage.SEEK, seek.stage)
        assertTrue(seek.fromPicker)
        assertTrue(seek.feedbackOn)
        // 已经有快照，选中时马上算一次，不用等下一秒
        assertTrue(seek.reading.heard)
        assertEquals("Band", seek.target?.name)
        assertEquals("AA", seek.target?.tail)
        assertTrue(seek.rows.isEmpty())

        controls = controls.backToPick()
        val back = model.state(controls, present = true, modes = modes)
        assertEquals(FinderStage.PICK, back.stage)
        assertFalse(back.fromPicker)
        assertEquals(2, back.rows.size)
    }

    @Test
    fun `a nameless device is called by its newest broadcast`() {
        val model = FinderModel()
        fun nameless(ad: BleAdData, t: Long) = snapshot(t, device("AA", -60f, t).copy(advertising = ad))
        fun recognized() = model.state(FinderControls(), present = true, modes = modes).rows.single().recognized
        model.onSnapshot(nameless(BleAdData(), sec))
        assertNull(recognized())
        model.onSnapshot(nameless(BleAdData(appearance = 0x00C1), 2 * sec))
        assertEquals("手表", recognized())
        model.onSnapshot(nameless(BleAdData(serviceUuids = listOf(bleUuid16(0x180D))), 3 * sec))
        assertEquals("心率设备", recognized())
        assertEquals("心率设备", model.state(FinderControls().picked("AA"), present = true, modes = modes).target?.name)
    }

    @Test
    fun `a stopped scan keeps the list and a pick waits for a new snapshot`() {
        val model = FinderModel()
        model.onSnapshot(snapshot(sec, device("AA", -60f, sec, "Band")))
        val stopped = FinderControls(scanning = false)
        val pick = model.state(stopped, present = true, modes = modes)
        assertFalse(pick.scanning)
        assertEquals(1, pick.rows.size)

        // 手上的快照是停下以前的，不拿它提示；名称先用列表里的
        val controls = stopped.picked("AA")
        assertTrue(controls.scanning)
        val seek = model.state(controls, present = true, modes = modes)
        assertFalse(seek.reading.heard)
        assertNull(seek.reading.intervalMillis)
        assertNull(seek.candidate)
        assertEquals("Band", seek.target?.name)

        model.onSnapshot(snapshot(90 * sec, device("AA", -70f, 90 * sec, "Band")))
        assertTrue(model.state(controls, present = true, modes = modes).reading.heard)
        assertTrue(stopped.backToPick().scanning)
    }

    @Test
    fun `picking again after a pause turns the hints back on`() {
        val paused = FinderControls(feedbackOn = false)
        assertTrue(paused.picked("AA").feedbackOn)
        assertTrue(paused.picked("AA").wantsFeedback)
        assertFalse(FinderControls().wantsFeedback)
        assertFalse(FinderControls(target = "AA", mode = FinderMode.VIBRATION).wantsSound)
        assertTrue(FinderControls(target = "AA").wantsSound)
        assertFalse(FinderControls(target = "AA", feedbackOn = false).wantsSound)
    }

    @Test
    fun `an address from another page seeks straight away and is not from the picker`() {
        val model = FinderModel()
        val state = model.state(FinderControls(target = "AA"), present = true, modes = modes)
        assertEquals(FinderStage.SEEK, state.stage)
        assertFalse(state.fromPicker)
        assertNull(state.scan)
        assertFalse(state.reading.heard)
        assertEquals(FinderChip.STARTING, finderChip(state))
    }

    @Test
    fun `switching target starts a fresh reading`() {
        val model = FinderModel()
        val controls = FinderControls().picked("AA")
        model.state(controls, true, modes)
        model.onSnapshot(snapshot(1 * sec, device("AA", -50f, 1 * sec, "Band")))
        assertEquals(-50f, model.state(controls, true, modes).reading.bestDbm!!, 0f)
        for (t in 2..20) model.onSnapshot(snapshot(t * sec, device("CC", -70f, t * sec, "Band")))
        val lost = model.state(controls, true, modes)
        assertFalse(lost.reading.heard)
        assertEquals("CC", lost.candidate?.address)

        val switched = controls.switchedTo("CC")
        assertTrue(switched.fromPicker)
        val state = model.state(switched, true, modes)
        assertTrue(state.reading.heard)
        assertEquals(-70f, state.reading.bestDbm!!, 0f)
        assertNull(state.candidate)
        assertEquals("CC", state.target?.address)
    }

    @Test
    fun `losing the permission clears the scan but keeps the target`() {
        val model = FinderModel(initialTarget = "AA")
        val controls = FinderControls(target = "AA")
        model.onSnapshot(snapshot(sec, device("AA", -60f, sec)))
        assertTrue(model.state(controls, true, modes).reading.heard)
        model.reset()
        val state = model.state(controls, true, modes)
        assertEquals(FinderStage.SEEK, state.stage)
        assertNull(state.scan)
        assertFalse(state.reading.heard)
        assertNull(state.reading.bestDbm)
    }

    @Test
    fun `the pick list is capped`() {
        val model = FinderModel()
        val devices = (0 until FINDER_PICK_LIMIT + 5).map { device("D%02d".format(it), -40f - it, sec) }
        model.onSnapshot(snapshot(sec, *devices.toTypedArray()))
        val state = model.state(FinderControls(), true, modes)
        assertEquals(FINDER_PICK_LIMIT, state.rows.size)
        assertTrue(state.rowsCapped)
    }

    @Test
    fun `pick rows keep their order through small signal swaps`() {
        val model = FinderModel()
        model.onSnapshot(snapshot(sec, device("AA", -60f, sec), device("BB", -62f, sec)))
        model.onSnapshot(snapshot(2 * sec, device("AA", -62f, 2 * sec), device("BB", -59f, 2 * sec)))
        assertEquals(listOf("AA", "BB"), model.state(FinderControls(), true, modes).rows.map { it.address })
    }

    @Test
    fun `a mode the phone cannot do falls back to one it can`() {
        val model = FinderModel()
        val onlySound = availableModes(canVibrate = false, canSound = true)
        assertEquals(listOf(FinderMode.SOUND), onlySound)
        val state = model.state(FinderControls(mode = FinderMode.BOTH), true, onlySound)
        assertEquals(FinderMode.SOUND, state.mode)
        assertEquals(listOf(FinderMode.VIBRATION), availableModes(canVibrate = true, canSound = false))
        assertEquals(listOf(FinderMode.SOUND), availableModes(canVibrate = false, canSound = false))
        assertEquals(FinderMode.BOTH, defaultMode(canVibrate = true, canSound = true))
    }

    @Test
    fun `lost hint appears after thirty silent seconds`() {
        val model = FinderModel(initialTarget = "AA")
        val controls = FinderControls(target = "AA")
        model.onSnapshot(snapshot(10 * sec, device("AA", -60f, 10 * sec)))
        for (t in 11..40) model.onSnapshot(snapshot(t * sec))
        assertFalse(model.state(controls, true, modes).lostLong)
        model.onSnapshot(snapshot(41 * sec))
        val state = model.state(controls, true, modes)
        assertTrue(state.lostLong)
        assertEquals(31, state.reading.silentSeconds)
        assertEquals(FinderChip.SILENT, finderChip(state))
    }

    // ── 扫描停过再开始 ──

    @Test
    fun `time away from the scan is not counted as silence`() {
        val model = FinderModel(initialTarget = "AA")
        val controls = FinderControls(target = "AA")
        for (t in 1..10) model.onSnapshot(snapshot(t * sec, device("AA", -60f, t * sec)))
        // 退到后台 40 秒再回来：数据源重新开始扫描，第一份是空表
        model.onSnapshot(snapshot(50 * sec))
        val back = model.state(controls, true, modes)
        assertFalse(back.reading.heard)
        assertFalse(back.lostLong)
        assertEquals(FinderChip.STARTING, finderChip(back))
        model.onSnapshot(snapshot(51 * sec, device("AA", -62f, 51 * sec)))
        assertTrue(model.state(controls, true, modes).reading.heard)
    }

    @Test
    fun `waiting or failing scans do not count as silence`() {
        val model = FinderModel(initialTarget = "AA")
        val controls = FinderControls(target = "AA")
        for (t in 1..10) model.onSnapshot(snapshot(t * sec, device("AA", -60f, t * sec)))
        for (t in 11..45) model.onSnapshot(snapshot(t * sec, state = BleScanState.FAILED))
        assertFalse(model.state(controls, true, modes).lostLong)
        model.onSnapshot(snapshot(46 * sec))
        val resumed = model.state(controls, true, modes)
        assertFalse(resumed.lostLong)
        assertEquals(FinderChip.STARTING, finderChip(resumed))
        // 重新扫满 5 秒还没收到：从重新开始的那一刻算
        for (t in 47..51) model.onSnapshot(snapshot(t * sec))
        val silent = model.state(controls, true, modes)
        assertEquals(FinderChip.SILENT, finderChip(silent))
        assertEquals(5, silent.reading.silentSeconds)
    }

    @Test
    fun `a fresh scan says starting before it calls the target silent`() {
        val model = FinderModel(initialTarget = "AA")
        val controls = FinderControls(target = "AA")
        model.onSnapshot(snapshot(sec))
        assertEquals(FinderChip.STARTING, finderChip(model.state(controls, true, modes)))
        for (t in 2..6) model.onSnapshot(snapshot(t * sec))
        val silent = model.state(controls, true, modes)
        assertEquals(FinderChip.SILENT, finderChip(silent))
        assertEquals(5, silent.reading.silentSeconds)
    }

    @Test
    fun `no candidate while a restarted scan is still refilling`() {
        val model = FinderModel(initialTarget = "AA")
        val controls = FinderControls(target = "AA")
        for (t in 1..10) model.onSnapshot(snapshot(t * sec, device("AA", -60f, t * sec, "Band")))
        // 回来的头几秒同款先进了表、目标还没再广播：不能就此说它换了地址
        model.onSnapshot(snapshot(50 * sec, device("CC", -70f, 50 * sec, "Band")))
        assertNull(model.state(controls, true, modes).candidate)
        for (t in 51..55) model.onSnapshot(snapshot(t * sec, device("CC", -70f, t * sec, "Band")))
        assertEquals("CC", model.state(controls, true, modes).candidate?.address)
    }

    @Test
    fun `the lost note carries what it shows`() {
        val candidate = FinderPickRow("CC", "Band", "CC", null, -70)
        val base = BleFinderUiState(
            stage = FinderStage.SEEK,
            scan = BleScanState.SCANNING,
            reading = FinderReading(heard = false, silentSeconds = 5),
        )
        assertNull(base.lostNote)
        assertEquals(FinderLostNote(lostLong = false, candidate = candidate), base.copy(candidate = candidate).lostNote)
        val long = base.copy(reading = FinderReading(heard = false, silentSeconds = 31))
        assertEquals(FinderLostNote(lostLong = true, candidate = null), long.lostNote)
        assertNull(base.copy(reading = FinderReading(heard = true)).lostNote)
    }

    // ── 状态标签 ──

    private fun seeking(scan: BleScanState? = BleScanState.SCANNING, reading: FinderReading = FinderReading(heard = true), feedbackOn: Boolean = true) =
        BleFinderUiState(stage = FinderStage.SEEK, scan = scan, reading = reading, feedbackOn = feedbackOn)

    @Test
    fun `chip follows scan state, silence, pause, nearness and trend in that order`() {
        assertEquals(FinderChip.STARTING, finderChip(seeking(scan = null)))
        assertEquals(FinderChip.WAITING, finderChip(seeking(scan = BleScanState.WAITING)))
        assertEquals(FinderChip.FAILED, finderChip(seeking(scan = BleScanState.FAILED)))
        assertEquals(FinderChip.BLOCKED, finderChip(seeking(scan = BleScanState.LOCATION_OFF)))
        assertEquals(FinderChip.SILENT, finderChip(seeking(reading = FinderReading(heard = false), feedbackOn = false)))
        assertEquals(FinderChip.PAUSED, finderChip(seeking(reading = FinderReading(heard = true, near = true), feedbackOn = false)))
        assertEquals(FinderChip.NEAR, finderChip(seeking(reading = FinderReading(heard = true, near = true, trend = FinderTrend.COLDER))))
        assertEquals(FinderChip.SETTLING, finderChip(seeking()))
        assertEquals(FinderChip.WARMER, finderChip(seeking(reading = FinderReading(heard = true, trend = FinderTrend.WARMER))))
        assertEquals(FinderChip.COLDER, finderChip(seeking(reading = FinderReading(heard = true, trend = FinderTrend.COLDER))))
        assertEquals(FinderChip.STEADY, finderChip(seeking(reading = FinderReading(heard = true, trend = FinderTrend.STEADY))))
    }

    @Test
    fun `hinting needs seeking, hints on and an interval`() {
        assertTrue(seeking(reading = FinderReading(heard = true, intervalMillis = 400)).hinting)
        assertFalse(seeking(reading = FinderReading(heard = true, intervalMillis = 400), feedbackOn = false).hinting)
        assertFalse(seeking(reading = FinderReading(heard = false)).hinting)
        assertFalse(BleFinderUiState(reading = FinderReading(heard = true, intervalMillis = 400)).hinting)
    }

    // ── 声音停止原因、旧快照 ──

    @Test
    fun `audio stop is shown only when sound is wanted and it was not our own stop`() {
        assertEquals(StopReason.BECOMING_NOISY, audioStopShown(AudioOutputState.Idle(StopReason.BECOMING_NOISY), wantsSound = true))
        assertNull(audioStopShown(AudioOutputState.Idle(StopReason.BECOMING_NOISY), wantsSound = false))
        assertNull(audioStopShown(AudioOutputState.Idle(StopReason.REQUESTED), wantsSound = true))
        assertNull(audioStopShown(AudioOutputState.Idle(), wantsSound = true))
        assertNull(audioStopShown(AudioOutputState.Starting, wantsSound = true))
        assertNull(audioStopShown(AudioOutputState.Playing(OutputRoute.SPEAKER), wantsSound = true))
    }

    @Test
    fun `sound stopped by the system stays off when the scan comes back`() {
        val seeking = FinderControls(target = "AA")
        // 耳机断开：系统停下的，记住；自己停的、正在放的不算
        assertEquals(StopReason.BECOMING_NOISY, systemStop(AudioOutputState.Idle(StopReason.BECOMING_NOISY)))
        assertEquals(StopReason.OPEN_FAILED, systemStop(AudioOutputState.Idle(StopReason.OPEN_FAILED)))
        assertNull(systemStop(AudioOutputState.Idle(StopReason.REQUESTED)))
        assertNull(systemStop(AudioOutputState.Idle()))
        assertNull(systemStop(AudioOutputState.Playing(OutputRoute.SPEAKER)))
        // 蓝牙关了又开、失败后自动重试：扫描回到 SCANNING 也不开声音，振动照常
        for (scan in listOf(BleScanState.BLUETOOTH_OFF, BleScanState.FAILED, BleScanState.SCANNING)) {
            assertFalse(soundLive(seeking, active = true, scan = scan, held = true))
        }
        assertTrue(feedbackLive(seeking, active = true, scan = BleScanState.SCANNING))
        assertTrue(soundLive(seeking, active = true, scan = BleScanState.SCANNING, held = false))
    }

    @Test
    fun `replayed snapshots older than two seconds are dropped`() {
        assertTrue(freshSnapshot(100 * sec, 100 * sec))
        assertTrue(freshSnapshot(99 * sec, 100 * sec))
        assertTrue(freshSnapshot(98 * sec, 100 * sec))
        assertFalse(freshSnapshot(97 * sec, 100 * sec))
    }

    // ── 提示的节拍 ──

    private class Recorder {
        val beeps = mutableListOf<Long>()
        val vibrations = mutableListOf<Long>()
    }

    @Test
    fun `feedback beeps at the interval and vibrates no faster than every 250 ms`() = runTest {
        val rec = Recorder()
        var interval: Int? = 120
        val job = launch {
            runFinderFeedback(
                interval = { interval },
                mode = { FinderMode.BOTH },
                nowMillis = { testScheduler.currentTime },
                beep = { rec.beeps += testScheduler.currentTime },
                vibrate = { rec.vibrations += testScheduler.currentTime },
            )
        }
        runCurrent()
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(listOf(0L, 120L, 240L, 360L, 480L, 600L, 720L, 840L, 960L), rec.beeps)
        assertEquals(listOf(0L, 360L, 720L), rec.vibrations)

        // 收不到：不再提示
        interval = null
        val before = rec.beeps.size
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(before, rec.beeps.size)
        job.cancel()
    }

    @Test
    fun `slow interval beeps and vibrates together`() = runTest {
        val rec = Recorder()
        val job = launch {
            runFinderFeedback({ 400 }, { FinderMode.BOTH }, { testScheduler.currentTime }, { rec.beeps += testScheduler.currentTime }, {
                rec.vibrations += testScheduler.currentTime
            })
        }
        runCurrent()
        advanceTimeBy(1700)
        runCurrent()
        assertEquals(listOf(0L, 400L, 800L, 1200L, 1600L), rec.beeps)
        assertEquals(rec.beeps, rec.vibrations)
        job.cancel()
    }

    @Test
    fun `vibration only keeps a 250 ms pace when hints are faster`() = runTest {
        val rec = Recorder()
        val job = launch {
            runFinderFeedback({ 240 }, { FinderMode.VIBRATION }, { testScheduler.currentTime }, { rec.beeps += testScheduler.currentTime }, {
                rec.vibrations += testScheduler.currentTime
            })
        }
        runCurrent()
        advanceTimeBy(800)
        runCurrent()
        assertEquals(listOf(0L, 250L, 500L, 750L), rec.vibrations)
        assertTrue(rec.beeps.isEmpty())
        job.cancel()
    }

    @Test
    fun `vibration only never slows down as the hints speed up`() = runTest {
        var last = Long.MAX_VALUE
        for (interval in 400 downTo 120 step 5) {
            val rec = Recorder()
            val job = launch {
                runFinderFeedback({ interval }, { FinderMode.VIBRATION }, { testScheduler.currentTime }, {}, {
                    rec.vibrations += testScheduler.currentTime
                })
            }
            advanceTimeBy(3000)
            runCurrent()
            job.cancel()
            val gaps = rec.vibrations.zipWithNext { a, b -> b - a }.distinct()
            assertEquals("interval $interval: $gaps", 1, gaps.size)
            val gap = gaps.single()
            assertTrue("interval $interval: $gap after $last", gap in VIBRATE_MIN_GAP_MILLIS..last)
            last = gap
        }
    }

    @Test
    fun `a shorter interval is picked up within the poll period`() = runTest {
        val rec = Recorder()
        var interval: Int? = 1600
        val job = launch {
            runFinderFeedback({ interval }, { FinderMode.SOUND }, { testScheduler.currentTime }, { rec.beeps += testScheduler.currentTime }, {
                rec.vibrations += testScheduler.currentTime
            })
        }
        runCurrent()
        advanceTimeBy(100)
        interval = 120
        advanceTimeBy(250)
        runCurrent()
        // 0 时响一下；间隔在 100 ms 时变短，下一次醒来（200 ms）已经过了 120 ms，马上响
        assertEquals(listOf(0L, 200L, 320L), rec.beeps)
        assertTrue(rec.vibrations.isEmpty())
        job.cancel()
    }

    @Test
    fun `coming back after silence beeps at once and modes pick the outputs`() = runTest {
        val rec = Recorder()
        var interval: Int? = null
        var mode = FinderMode.VIBRATION
        val job = launch {
            runFinderFeedback({ interval }, { mode }, { testScheduler.currentTime }, { rec.beeps += testScheduler.currentTime }, {
                rec.vibrations += testScheduler.currentTime
            })
        }
        runCurrent()
        advanceTimeBy(500)
        runCurrent()
        assertTrue(rec.beeps.isEmpty() && rec.vibrations.isEmpty())
        interval = 1000
        advanceTimeBy(200)
        runCurrent()
        assertNotNull(rec.vibrations.firstOrNull())
        assertTrue(rec.beeps.isEmpty())
        mode = FinderMode.SOUND
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1, rec.beeps.size)
        assertEquals(1, rec.vibrations.size)
        job.cancel()
    }

    @Test
    fun `pausing only touches the switch while seeking and going back resets it`() {
        val picking = FinderControls()
        assertTrue(picking.paused().feedbackOn)
        val seeking = picking.picked("AA")
        val paused = seeking.paused()
        assertFalse(paused.feedbackOn)
        val back = paused.backToPick()
        assertTrue(back.feedbackOn)
        // 再选一台不用把开关从关翻到开
        assertEquals(back.feedbackOn, back.picked("BB").feedbackOn)
    }

    @Test
    fun `feedback and sound run only while the scan is actually running`() {
        val seeking = FinderControls(target = "AA")
        assertTrue(feedbackLive(seeking, active = true, scan = BleScanState.SCANNING))
        assertTrue(soundLive(seeking, active = true, scan = BleScanState.SCANNING))
        // 还没过权限闸门：不开声音、不跑节拍
        assertFalse(feedbackLive(seeking, active = false, scan = BleScanState.SCANNING))
        assertFalse(soundLive(seeking, active = false, scan = null))
        // 寻找中途蓝牙或定位被关、还没有快照、在等额度
        for (blocked in listOf(null, BleScanState.BLUETOOTH_OFF, BleScanState.LOCATION_OFF, BleScanState.NO_PERMISSION, BleScanState.WAITING, BleScanState.FAILED)) {
            assertFalse(feedbackLive(seeking, active = true, scan = blocked))
            assertFalse(soundLive(seeking, active = true, scan = blocked))
        }
        assertFalse(feedbackLive(FinderControls(), active = true, scan = BleScanState.SCANNING))
        assertFalse(feedbackLive(seeking.copy(feedbackOn = false), active = true, scan = BleScanState.SCANNING))
        val vibrateOnly = seeking.copy(mode = FinderMode.VIBRATION)
        assertTrue(feedbackLive(vibrateOnly, active = true, scan = BleScanState.SCANNING))
        assertFalse(soundLive(vibrateOnly, active = true, scan = BleScanState.SCANNING))
    }
}
