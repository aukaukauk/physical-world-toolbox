package dev.toolbox.feature.satpass

import dev.toolbox.core.source.SensorAccuracy
import dev.toolbox.feature.attitude.Attitude
import dev.toolbox.ui.haptics.HapticKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.math.abs

class SatPassModelTest {

    private val minute = 60_000L

    private fun pass(
        rise: Long,
        set: Long = rise + 10 * minute,
        kind: PassKind = PassKind.VISIBLE,
        visibleEnd: Long? = null,
        endsInShadow: Boolean = false,
    ) = SatPass(
        riseMillis = rise,
        riseAzimuthDeg = 300.0,
        peakMillis = (rise + set) / 2,
        peakElevationDeg = 60.0,
        peakAzimuthDeg = 210.0,
        setMillis = set,
        setAzimuthDeg = 120.0,
        kind = kind,
        visibleStartMillis = visibleEnd?.let { rise + minute },
        visibleEndMillis = visibleEnd,
        visibleEndAzimuthDeg = visibleEnd?.let { 150.0 },
        endsInShadow = endsInShadow,
    )

    private fun tle(number: Int, name: String? = "SAT $number") = ISS.copy(catalogNumber = number, name = name)

    // ── 选卫星 ──

    @Test
    fun `the two stations come first and the list is capped`() {
        val all = (1..20).map { tle(it) } + tle(TleParser.CSS) + tle(TleParser.ISS)
        val choices = SatPassModel.choices(all)
        assertEquals(SatPassModel.MAX_CHOICES, choices.size)
        assertEquals(listOf(TleParser.ISS, TleParser.CSS, 1, 2), choices.take(4).map { it.catalogNumber })
    }

    @Test
    fun `a new set keeps the selected satellite when it is still there`() {
        val all = listOf(tle(5), tle(TleParser.CSS), tle(7))
        assertEquals(7, SatPassModel.selectionAfter(all, 7))
        assertEquals(TleParser.CSS, SatPassModel.selectionAfter(all, 99))
        assertEquals(TleParser.CSS, SatPassModel.selectionAfter(all, null))
        assertNull(SatPassModel.selectionAfter(emptyList(), 7))
    }

    @Test
    fun `a new set drops a selection that is not among the choices`() {
        val all = (1..20).map { tle(it) } + tle(TleParser.ISS)
        // 原来选的第 15 颗还在全部根数里，但排不进选择列表：选项里高亮不了它，改选第一颗
        val selected = SatPassModel.selectionAfter(all, 15)
        assertEquals(TleParser.ISS, selected)
        val s = build(elements = ElementSet(loaded = true, all = all, selected = selected), forecast = Forecast.None, now = ISS.epochMillis)
        assertEquals(s.elements?.catalogNumber, s.choices[s.selectedChoice].catalogNumber)
        // 还在选择列表里的照旧留着
        assertEquals(11, SatPassModel.selectionAfter(all, 11))
    }

    @Test
    fun `element set falls back to the first choice`() {
        val set = ElementSet(loaded = true, all = listOf(tle(5), tle(TleParser.ISS)), selected = 42)
        assertEquals(TleParser.ISS, set.current?.catalogNumber)
        assertEquals(5, set.copy(selected = 5).current?.catalogNumber)
        assertNull(ElementSet(loaded = true).current)
    }

    // ── 文件 ──

    @Test
    fun `decoding drops a byte order mark and a cut last line`() {
        val text = "\uFEFFISS\nline one\nline tw"
        assertEquals("ISS\nline one\nline tw", SatPassModel.decode(text.toByteArray(), truncated = false))
        assertEquals("ISS\nline one\n", SatPassModel.decode(text.toByteArray(), truncated = true))
        assertEquals("", SatPassModel.decode("no newline".toByteArray(), truncated = true))
    }

    // ── 预报的前提 ──

    @Test
    fun `old elements are not forecast`() {
        val f = SatPassModel.predictor(ISS, 39.9, 116.4, ISS.epochMillis + 91 * DAY)
        assertSame(Forecast.Expired, f)
        assertTrue(SatPassModel.predictor(ISS, 39.9, 116.4, ISS.epochMillis + 20 * DAY) is Forecast.Ready)
    }

    @Test
    fun `deep space orbits are not supported`() {
        assertSame(Forecast.Unsupported, SatPassModel.predictor(ISS.copy(meanMotionRevPerDay = 2.0), 39.9, 116.4, ISS.epochMillis))
    }

    // ── 一次过境的各个阶段 ──

    @Test
    fun `phase moves from upcoming to guide to in progress to ended`() {
        val p = pass(rise = 100 * minute)
        assertEquals(PassPhase.UPCOMING, SatPassModel.phase(p, 89 * minute))
        assertEquals(PassPhase.GUIDE, SatPassModel.phase(p, 90 * minute))
        assertEquals(PassPhase.GUIDE, SatPassModel.phase(p, 100 * minute - 1))
        assertEquals(PassPhase.IN_PROGRESS, SatPassModel.phase(p, 100 * minute))
        assertEquals(PassPhase.IN_PROGRESS, SatPassModel.phase(p, 110 * minute))
        assertEquals(PassPhase.ENDED, SatPassModel.phase(p, 110 * minute + 1))
    }

    @Test
    fun `finished passes leave the list and the list is capped`() {
        val all = (0 until 80).map { pass(rise = it * 100 * minute) }
        val now = 150 * minute
        val up = SatPassModel.upcoming(all, now)
        assertEquals(SatPassModel.MAX_LISTED, up.size)
        assertEquals(200 * minute, up.first().riseMillis)
        // 正在过境的还在列表里
        assertEquals(100 * minute, SatPassModel.upcoming(all, 105 * minute).first().riseMillis)
    }

    @Test
    fun `the list holds every pass of the three days`() {
        val ready = FORECAST as Forecast.Ready
        val up = SatPassModel.upcoming(ready.passes, ISS.epochMillis)
        assertTrue(ready.passes.size > 12)
        assertEquals(ready.passes, up)
        // 第三天傍晚（北京时间 9 月 22 日 19:30 前后升起）那次看得见的也在
        assertTrue(up.any { it.kind == PassKind.VISIBLE && abs(it.riseMillis - THIRD_EVENING_RISE) < 10 * minute })
    }

    @Test
    fun `selected pass falls back to the next one when it is gone`() {
        val up = listOf(pass(rise = 100 * minute), pass(rise = 200 * minute))
        assertEquals(200 * minute, SatPassModel.selectPass(up, 200 * minute)?.riseMillis)
        assertEquals(100 * minute, SatPassModel.selectPass(up, 5 * minute)?.riseMillis)
        assertEquals(100 * minute, SatPassModel.selectPass(up, null)?.riseMillis)
        assertNull(SatPassModel.selectPass(emptyList(), null))
    }

    @Test
    fun `a recomputed rise a fraction of a second off is still the picked pass`() {
        // 点的时候升起是 200 分整；重算后同一次差了零点几秒，前后各差一点都要认得出
        val later = listOf(pass(rise = 100 * minute + 400), pass(rise = 200 * minute + 731), pass(rise = 300 * minute))
        assertEquals(200 * minute + 731, SatPassModel.selectPass(later, 200 * minute)?.riseMillis)
        val earlier = listOf(pass(rise = 100 * minute - 600), pass(rise = 200 * minute - 999), pass(rise = 300 * minute))
        assertEquals(200 * minute - 999, SatPassModel.selectPass(earlier, 200 * minute)?.riseMillis)
    }

    @Test
    fun `a picked pass already in progress keeps being picked when its rise moves to now`() {
        // 重算出来的升起和点的时候记下的差得再多，落下不早于它的那一次还是原来那一次
        val recomputed = listOf(pass(rise = 105 * minute, set = 110 * minute), pass(rise = 200 * minute))
        assertEquals(105 * minute, SatPassModel.selectPass(recomputed, 100 * minute)?.riseMillis)
    }

    @Test
    fun `the pass picked from one forecast is found again in the next one`() {
        val start = ISS.epochMillis + 123L
        val first = SatPassModel.forecast(ISS, BEIJING.latitude, BEIJING.longitude, start) as Forecast.Ready
        val picked = first.passes[3]
        // 十分钟后用新的「现在」重算：毫秒尾数不同，升起时刻差了一点
        val now = start + 600_123L
        val second = SatPassModel.forecast(ISS, BEIJING.latitude, BEIJING.longitude, now) as Forecast.Ready
        val again = SatPassModel.selectPass(SatPassModel.upcoming(second.passes, now), picked.riseMillis)
        assertNotNull(again)
        assertEquals(picked.riseMillis.toDouble(), again!!.riseMillis.toDouble(), 2_000.0)
        assertEquals(picked.setMillis.toDouble(), again.setMillis.toDouble(), 2_000.0)
        // 不是最近的那一次
        assertTrue(again.riseMillis > second.passes.first().setMillis)
    }

    @Test
    fun `third reading is the shadow entry when the visible part ends in shadow`() {
        val shadow = SatPassModel.endEvent(pass(rise = 0L, visibleEnd = 6 * minute, endsInShadow = true))
        assertEquals(EndEvent(6 * minute, 150.0, intoShadow = true), shadow)
        val set = SatPassModel.endEvent(pass(rise = 0L, visibleEnd = 6 * minute, endsInShadow = false))
        assertEquals(EndEvent(10 * minute, 120.0, intoShadow = false), set)
    }

    // ── 指引 ──

    @Test
    fun `pointing adds the declination and needs a heading`() {
        val p = SatPassModel.pointing(Attitude(pitch = 25f, roll = 0f, heading = 350f), declinationDeg = 20.0)!!
        assertEquals(10.0, p.azimuthDeg, 1e-4)
        assertEquals(25.0, p.elevationDeg, 1e-6)
        assertNull(SatPassModel.pointing(Attitude(pitch = 85f, roll = 0f, heading = 10f), 0.0))
        assertNull(SatPassModel.pointing(Attitude(pitch = 10f, roll = 0f, heading = null), 0.0))
        assertNull(SatPassModel.pointing(null, 0.0))
    }

    @Test
    fun `no guide outside the ten minutes before rise to set`() {
        val p = pass(rise = 100 * minute)
        assertNull(SatPassModel.guide(p, PassPhase.UPCOMING, null, null, 0.0, true, null))
        assertNull(SatPassModel.guide(p, PassPhase.ENDED, null, null, 0.0, true, null))
    }

    @Test
    fun `before rise the guide points at the rising point on the horizon`() {
        val p = pass(rise = 100 * minute)
        val attitude = Attitude(pitch = 10f, roll = 0f, heading = 280f)
        val g = SatPassModel.guide(p, PassPhase.GUIDE, null, attitude, 0.0, true, SensorAccuracy.HIGH)!!
        assertTrue(g.beforeRise)
        assertEquals(300.0, g.target.azimuthDeg, 0.0)
        assertEquals(0.0, g.target.elevationDeg, 0.0)
        val aim = g.aim!!
        assertEquals(20.0, aim.turnDeg, 1e-4)
        assertEquals(-10.0, aim.raiseDeg, 1e-4)
        assertFalse(g.needsCalibration)
        assertFalse(g.nearVertical)
    }

    @Test
    fun `during the pass the guide follows the live position`() {
        val p = pass(rise = 100 * minute)
        val live = LookAngle(135.0, 40.0, 720.0)
        val g = SatPassModel.guide(p, PassPhase.IN_PROGRESS, live, Attitude(20f, 0f, 100f), 0.0, true, SensorAccuracy.LOW)!!
        assertFalse(g.beforeRise)
        assertEquals(live, g.target)
        val aim = g.aim!!
        assertEquals(35.0, aim.turnDeg, 1e-4)
        assertEquals(20.0, aim.raiseDeg, 1e-4)
        assertTrue(g.needsCalibration)
        assertTrue(
            SatPassModel.guide(p, PassPhase.IN_PROGRESS, live, Attitude(20f, 0f, 100f), 0.0, true, SensorAccuracy.UNRELIABLE)!!
                .needsCalibration,
        )
    }

    @Test
    fun `without attitude sensors the guide only gives numbers`() {
        val p = pass(rise = 100 * minute)
        val g = SatPassModel.guide(p, PassPhase.IN_PROGRESS, LookAngle(1.0, 2.0, 3.0), Attitude(20f, 0f, 100f), 0.0, false, null)!!
        assertFalse(g.hasSensors)
        assertNull(g.aim)
        assertFalse(g.needsCalibration)
        assertFalse(g.nearVertical)
    }

    @Test
    fun `a nearly vertical phone gets no aim and a hint`() {
        val p = pass(rise = 100 * minute)
        val g = SatPassModel.guide(p, PassPhase.IN_PROGRESS, LookAngle(1.0, 70.0, 3.0), Attitude(84f, 0f, 100f), 0.0, true, null)!!
        assertTrue(g.nearVertical)
        assertNull(g.aim)
    }

    @Test
    fun `waiting for the first attitude reading`() {
        val p = pass(rise = 100 * minute)
        val g = SatPassModel.guide(p, PassPhase.GUIDE, null, null, 0.0, true, null)!!
        assertTrue(g.hasSensors)
        assertNull(g.aim)
        assertFalse(g.nearVertical)
    }

    // ── 状态标签 ──

    @Test
    fun `forecast status priorities`() {
        val visible = pass(rise = 100 * minute)
        val ready = Forecast.Ready(listOf(visible), PREDICTOR)
        assertEquals(PassChip.Unsupported, SatPassModel.chip(Forecast.Unsupported, null, null, null, 0L))
        assertEquals(PassChip.Expired, SatPassModel.chip(Forecast.Expired, null, null, null, 0L))
        assertEquals(PassChip.Computing, SatPassModel.chip(Forecast.Computing, null, null, null, 0L))
        assertEquals(PassChip.Computing, SatPassModel.chip(Forecast.None, null, null, null, 0L))
        assertEquals(PassChip.NoPass, SatPassModel.chip(ready.copy(passes = emptyList()), null, null, null, 0L))
        assertEquals(
            PassChip.Countdown(40 * minute),
            SatPassModel.chip(ready, visible, PassPhase.UPCOMING, null, 60 * minute),
        )
        assertEquals(
            PassChip.NotVisible,
            SatPassModel.chip(ready, visible.copy(kind = PassKind.SHADOW), PassPhase.UPCOMING, null, 60 * minute),
        )
        assertEquals(PassChip.InProgress, SatPassModel.chip(ready, visible, PassPhase.IN_PROGRESS, null, 101 * minute))
        val aligned = GuideUi(LookAngle(0.0, 0.0, 0.0), false, Aim(1.0, 1.0, 2.0), true, false, false)
        assertEquals(PassChip.Aligned, SatPassModel.chip(ready, visible, PassPhase.IN_PROGRESS, aligned, 101 * minute))
        // 看不见的那种正在过境时也说「正在过境」
        assertEquals(
            PassChip.InProgress,
            SatPassModel.chip(ready, visible.copy(kind = PassKind.LOW), PassPhase.IN_PROGRESS, null, 101 * minute),
        )
    }

    // ── 粘贴、导入的结果 ──

    @Test
    fun `notices confirm, reject or stay quiet`() {
        assertEquals(HapticKind.CONFIRM, SatPassModel.noticeHaptic(ImportNotice.Loaded(1, 0, 0, null, false)))
        assertEquals(HapticKind.REJECT, SatPassModel.noticeHaptic(ImportNotice.Failed(TleProblem.NoneFound)))
        assertEquals(HapticKind.REJECT, SatPassModel.noticeHaptic(ImportNotice.DownloadFailed(DownloadFailure.UNREACHABLE)))
        assertEquals(HapticKind.REJECT, SatPassModel.noticeHaptic(ImportNotice.ClipboardEmpty))
        assertEquals(HapticKind.REJECT, SatPassModel.noticeHaptic(ImportNotice.FileUnreadable))
        assertEquals(HapticKind.REJECT, SatPassModel.noticeHaptic(ImportNotice.PickerMissing))
        assertNull(SatPassModel.noticeHaptic(ImportNotice.UrlCopied))
        assertNull(SatPassModel.noticeHaptic(null))
    }

    @Test
    fun `the same notice shown twice is a new value each time`() {
        val first = SatPassModel.nextNotice(null, ImportNotice.ClipboardEmpty)
        val second = SatPassModel.nextNotice(first, ImportNotice.ClipboardEmpty)
        assertTrue(first != second)
        assertEquals(ImportNotice.ClipboardEmpty, second.notice)
        val loaded = ImportNotice.Loaded(3, 0, 0, null, false)
        val a = SatPassModel.nextNotice(second, loaded)
        assertTrue(a != SatPassModel.nextNotice(a, loaded))
        // 界面上显示的还是提示本身
        val s = SatPassModel.build(BEIJING, ElementSet(loaded = true), Forecast.None, null, second, 0L, null, null, 0.0, true)
        assertEquals(ImportNotice.ClipboardEmpty, s.notice)
        assertEquals(second, s.shownNotice)
    }

    @Test
    fun `only good news goes away by itself`() {
        assertTrue(ImportNotice.Loaded(1, 0, 0, null, false).transient)
        assertTrue(ImportNotice.UrlCopied.transient)
        assertFalse(ImportNotice.Loaded(1, 0, 2, TleProblem.NoneFound, false).transient)
        assertFalse(ImportNotice.Loaded(1, 0, 0, null, truncated = true).transient)
        assertFalse(ImportNotice.Failed(TleProblem.NoneFound).transient)
        assertFalse(ImportNotice.ClipboardEmpty.transient)
        assertFalse(ImportNotice.FileUnreadable.transient)
        assertFalse(ImportNotice.PickerMissing.transient)
    }

    // ── 汇总 ──

    private fun build(
        place: PlaceState = BEIJING,
        elements: ElementSet = ElementSet(loaded = true, all = listOf(ISS), selected = TleParser.ISS),
        forecast: Forecast = FORECAST,
        selectedRise: Long? = null,
        now: Long,
        attitude: Attitude? = null,
        hasSensors: Boolean = true,
    ) = SatPassModel.build(place, elements, forecast, selectedRise, null, now, attitude, null, 0.0, hasSensors)

    @Test
    fun `the initial state is a complete waiting state`() {
        val s = SatPassUiState()
        assertFalse(s.loaded)
        assertFalse(s.hasElements)
        assertFalse(s.located)
        assertFalse(s.keepScreenOn)
        assertEquals(PassChip.Computing, s.chip)
        assertNull(s.endEvent)
    }

    @Test
    fun `without elements there is nothing to forecast`() {
        val s = build(elements = ElementSet(loaded = true), forecast = Forecast.None, now = ISS.epochMillis)
        assertTrue(s.loaded)
        assertFalse(s.hasElements)
        assertTrue(s.passes.isEmpty())
        assertNull(s.selectedPass)
        assertNull(s.guide)
        assertEquals(PassChip.Computing, s.chip)
    }

    @Test
    fun `while locating the elements card is there but no passes`() {
        val s = build(place = PlaceState.Locating, forecast = Forecast.None, now = ISS.epochMillis)
        assertTrue(s.hasElements)
        assertFalse(s.located)
        assertEquals(TleParser.ISS, s.elements?.catalogNumber)
        assertEquals("ISS (ZARYA)", s.elements?.name)
        assertTrue(s.passes.isEmpty())
    }

    @Test
    fun `an hour before the visible pass it counts down without a guide`() {
        val s = build(now = VISIBLE_RISE - 60 * minute)
        assertEquals(VISIBLE_RISE.toDouble(), s.selectedPass!!.riseMillis.toDouble(), 3_000.0)
        assertEquals(PassPhase.UPCOMING, s.phase)
        assertTrue(s.chip is PassChip.Countdown)
        assertNull(s.guide)
        assertNull(s.live)
        assertFalse(s.keepScreenOn)
        assertTrue(s.endEvent!!.intoShadow)
    }

    @Test
    fun `five minutes before rise the guide appears and the screen stays on`() {
        val s = build(now = VISIBLE_RISE - 5 * minute)
        assertEquals(PassPhase.GUIDE, s.phase)
        assertNotNull(s.guide)
        assertTrue(s.guide!!.beforeRise)
        assertTrue(s.keepScreenOn)
        assertNull(s.live)
    }

    @Test
    fun `during the pass the live position is shown and aligning is reported`() {
        val now = VISIBLE_RISE + 2 * minute
        val first = build(now = now)
        assertEquals(PassPhase.IN_PROGRESS, first.phase)
        val live = first.live!!
        assertTrue(live.elevationDeg > 0)
        assertEquals(PassChip.InProgress, first.chip)
        // 顶边正对着它
        val attitude = Attitude(live.elevationDeg.toFloat(), 0f, live.azimuthDeg.toFloat())
        val aligned = build(now = now, attitude = attitude)
        assertTrue(aligned.guide!!.aim!!.aligned)
        assertEquals(PassChip.Aligned, aligned.chip)
    }

    @Test
    fun `without sensors the pass still shows numbers`() {
        val s = build(now = VISIBLE_RISE + 2 * minute, attitude = Attitude(20f, 0f, 100f), hasSensors = false)
        assertNotNull(s.guide)
        assertNull(s.guide!!.aim)
        assertEquals(PassChip.InProgress, s.chip)
    }

    @Test
    fun `after the pass ends the next one is selected`() {
        val s = build(now = VISIBLE_RISE + 30 * minute, selectedRise = VISIBLE_RISE)
        assertTrue(s.selectedPass!!.riseMillis > VISIBLE_RISE)
        assertTrue(s.passes.none { it.setMillis < VISIBLE_RISE + 30 * minute })
    }

    @Test
    fun `a pass picked from the list is the one on show`() {
        val ready = FORECAST as Forecast.Ready
        val third = ready.passes[2]
        val s = build(now = ISS.epochMillis, selectedRise = third.riseMillis)
        assertEquals(third, s.selectedPass)
    }

    @Test
    fun `expired elements report the problem instead of passes`() {
        val s = build(forecast = Forecast.Expired, now = ISS.epochMillis + 100 * DAY)
        assertEquals(PassChip.Expired, s.chip)
        assertEquals(PassPanel.EXPIRED, SatPassModel.panel(s, permissionReady = true))
        assertEquals(TleAge.EXPIRED, s.elements!!.age)
        assertTrue(s.passes.isEmpty())
    }

    // ── 下载 ──

    @Test
    fun `orbit data is downloaded once a day`() {
        val at = 1_000 * DAY
        assertTrue(SatPassModel.downloadDue(null, at))
        assertFalse(SatPassModel.downloadDue(at, at))
        assertFalse(SatPassModel.downloadDue(at, at + DAY - 1))
        assertTrue(SatPassModel.downloadDue(at, at + DAY))
        // 手机时钟往回调过：记下的时刻在将来，不能一直等下去
        assertTrue(SatPassModel.downloadDue(at, at - minute))
    }

    @Test
    fun `right after a download there is nothing newer to fetch`() {
        val at = 1_000 * DAY
        assertFalse(SatPassModel.upToDate(null, at))
        assertTrue(SatPassModel.upToDate(at, at))
        assertTrue(SatPassModel.upToDate(at, at + 119 * minute))
        assertFalse(SatPassModel.upToDate(at, at + 120 * minute))
        assertFalse(SatPassModel.upToDate(at, at - minute))
    }

    @Test
    fun `only the stations are kept from the downloaded group`() {
        // 同一组里还有对接着的飞船：拿一份编号不同的根数当它（校验位跟着改）
        val l1 = ISS.line1.replaceRange(2, 7, "36086").dropLast(1).let { it + TleParser.checksumOf(it + "0") }
        val l2 = ISS.line2.replaceRange(2, 7, "36086").dropLast(1).let { it + TleParser.checksumOf(it + "0") }
        val poisk = "POISK\r\n$l1\r\n$l2\r\n"
        assertEquals(1, TleParser.parse(poisk).elements.size)
        val result = SatPassModel.stationsFrom(poisk + ISS.toText())
        assertEquals(listOf(TleParser.ISS), (result as DownloadResult.Ok).elements.map { it.catalogNumber })
        assertEquals(DownloadResult.Failed(DownloadFailure.NO_DATA), SatPassModel.stationsFrom(poisk))
        // 网站也会用一句话代替数据
        assertEquals(DownloadResult.Failed(DownloadFailure.NO_DATA), SatPassModel.stationsFrom("GP data has not updated"))
    }

    @Test
    fun `new elements replace the same satellite and leave the others alone`() {
        val now = ISS.epochMillis + 2 * DAY
        val fresh = ISS.copy(epochMillis = ISS.epochMillis + DAY)
        val hubble = tle(20580)
        val merged = SatPassModel.merge(listOf(ISS, hubble), listOf(fresh, tle(TleParser.CSS)), now)
        assertEquals(listOf(fresh, tle(TleParser.CSS), hubble), merged)
        // 粘贴进来的比手里的还旧：不倒退
        assertEquals(listOf(fresh), SatPassModel.merge(listOf(fresh), listOf(ISS), now))
        // 手里已经算不了的顺手丢掉
        assertEquals(listOf(fresh), SatPassModel.merge(listOf(hubble), listOf(fresh), now + 90 * DAY + 1))
    }

    @Test
    fun `while downloading the panel waits instead of reporting missing or old data`() {
        fun panel(set: ElementSet, forecast: Forecast, now: Long) =
            SatPassModel.panel(build(elements = set, forecast = forecast, now = now), permissionReady = true)
        val none = ElementSet(loaded = true)
        val now = ISS.epochMillis
        assertEquals(PassPanel.PASS, panel(none.copy(fetch = Fetch.Running), Forecast.None, now))
        assertEquals(PassPanel.EMPTY, panel(none.copy(fetch = Fetch.Failed(DownloadFailure.UNREACHABLE)), Forecast.None, now))
        val old = ElementSet(loaded = true, all = listOf(ISS))
        val later = now + 100 * DAY
        assertEquals(PassPanel.PASS, panel(old.copy(fetch = Fetch.Running), Forecast.Expired, later))
        assertEquals(PassPanel.EXPIRED, panel(old.copy(fetch = Fetch.Failed(DownloadFailure.NO_DATA)), Forecast.Expired, later))
        // 新的到了，预报说的还是上一份
        val fresh = ElementSet(loaded = true, all = listOf(ISS.copy(epochMillis = later)))
        assertEquals(PassPanel.PASS, panel(fresh, Forecast.Expired, later))
    }

    @Test
    fun `extras can be removed only when a station stays`() {
        val now = ISS.epochMillis
        assertFalse(build(now = now).hasExtras)
        assertTrue(build(elements = ElementSet(loaded = true, all = listOf(ISS, tle(20580))), now = now).hasExtras)
        assertFalse(build(elements = ElementSet(loaded = true, all = listOf(tle(20580))), now = now).hasExtras)
    }

    @Test
    fun `reading stops at the limit`() {
        val data = ByteArray(10) { it.toByte() }
        val (all, cut) = ByteArrayInputStream(data).readUpTo(10)
        assertEquals(10, all.size)
        assertFalse(cut)
        val (head, truncated) = ByteArrayInputStream(data).readUpTo(4)
        assertEquals(listOf<Byte>(0, 1, 2, 3), head.toList())
        assertTrue(truncated)
    }

    // ── 主读数区 ──

    @Test
    fun `the main panel says what is missing before it shows a pass`() {
        val noElements = ElementSet(loaded = true)
        val now = ISS.epochMillis
        fun panel(state: SatPassUiState, ready: Boolean = true) = SatPassModel.panel(state, ready)
        assertEquals(PassPanel.PROMPT, panel(SatPassUiState(loaded = true), ready = false))
        // 已经拿到的位置在权限收回以后照样能算
        assertEquals(PassPanel.PASS, panel(build(now = now), ready = false))
        assertEquals(PassPanel.EMPTY, panel(build(elements = noElements, forecast = Forecast.None, now = now)))
        assertEquals(PassPanel.FAILED, panel(build(place = PlaceState.Unavailable, forecast = Forecast.None, now = now)))
        assertEquals(PassPanel.UNSUPPORTED, panel(build(forecast = Forecast.Unsupported, now = now)))
        assertEquals(PassPanel.NO_PASS, panel(build(forecast = Forecast.Ready(emptyList(), PREDICTOR), now = now)))
        // 还没读盘、还在定位、还在算：先画空的场景，不说「没有」
        assertEquals(PassPanel.PASS, panel(SatPassUiState()))
        assertEquals(PassPanel.PASS, panel(build(place = PlaceState.Locating, forecast = Forecast.None, now = now)))
        assertEquals(PassPanel.PASS, panel(build(forecast = Forecast.Computing, now = now)))
    }

    @Test
    fun `the big number counts to the rise and then to the end`() {
        assertNull(SatPassUiState().countdownTarget)
        val before = build(now = VISIBLE_RISE - 60 * minute)
        assertEquals(before.selectedPass!!.riseMillis, before.countdownTarget)
        val during = build(now = VISIBLE_RISE + 2 * minute)
        assertEquals(during.endEvent!!.millis, during.countdownTarget)
        // 进了地影、还没落下：接着数到落下
        val after = build(now = during.endEvent!!.millis + 1_000L)
        assertEquals(PassPhase.IN_PROGRESS, after.phase)
        assertEquals(after.selectedPass!!.setMillis, after.countdownTarget)
        assertFalse(after.countingToShadow)
    }

    @Test
    fun `only a load without leftovers is clean`() {
        assertTrue(ImportNotice.Loaded(2, 0, 0, null, truncated = false).clean)
        assertFalse(ImportNotice.Loaded(2, 1, 0, null, truncated = false).clean)
        assertFalse(ImportNotice.Loaded(2, 0, 1, TleProblem.BadLength(3), truncated = false).clean)
        assertFalse(ImportNotice.Loaded(2, 0, 0, null, truncated = true).clean)
    }

    private companion object {
        const val DAY = 86_400_000L

        val ISS: Tle = TleParser.parse(
            """
            ISS (ZARYA)
            1 25544U 98067A   08264.51782528 -.00002182  00000-0 -11606-4 0  2927
            2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.72125391563537
            """.trimIndent(),
        ).elements.single()

        val BEIJING = PlaceState.Located(39.9042, 116.4074)

        /** 北京那次看得见、以进入地影结束的过境（2008-09-21 11:03:25 UTC 升起）。 */
        const val VISIBLE_RISE = 1_221_995_005_000L

        /** 两天后傍晚那次看得见的过境，大约 2008-09-22 11:30 UTC 升起（只用来按十分钟找）。 */
        const val THIRD_EVENING_RISE = 1_222_083_000_000L

        val FORECAST: Forecast by lazy { SatPassModel.forecast(ISS, BEIJING.latitude, BEIJING.longitude, ISS.epochMillis) }

        val PREDICTOR: PassPredictor by lazy { (FORECAST as Forecast.Ready).predictor }
    }
}
