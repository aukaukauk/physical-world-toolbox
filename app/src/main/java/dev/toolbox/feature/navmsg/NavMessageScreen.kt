package dev.toolbox.feature.navmsg

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.gnss.satelliteLabel
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeepScreenOn
import dev.toolbox.ui.components.MotionRow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberRowMotion
import dev.toolbox.ui.haptics.ToggleHaptic
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 导航电文入口。签名固定，导航图直接调用。 */
@Composable
fun NavMessageRoute(nav: AppNavigator) {
    val vm = appViewModel {
        NavMessageViewModel(
            messages = it.sources.gnssNavigationMessages?.readings,
            fixes = it.sources.location.gnssFixes,
            elapsedNanos = SystemClock::elapsedRealtimeNanos,
            wallMillis = System::currentTimeMillis,
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    // 要放在窗边等十几分钟：接收中保持亮屏
    KeepScreenOn(state.keepScreenOn)
    NavMessageScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onTogglePause = vm::togglePause,
        onClear = vm::clear,
    )
}

/** 导航电文页面（无状态）。 */
@Composable
fun NavMessageScreen(
    state: NavMessageUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTogglePause: () -> Unit,
    onClear: () -> Unit,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    // 暂停 / 继续各一下：只随用户的操作变
    ToggleHaptic(on = !state.paused, origin = "navmsg")
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val ready = permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_nav_message),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.navmsg_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.gnssPresent) {
            null
        } else {
            {
                ToolActionRow(
                    primary = {
                        PrimaryActionButton(
                            text = stringResource(if (state.paused) R.string.navmsg_resume else R.string.navmsg_pause),
                            onClick = onTogglePause,
                            modifier = Modifier.fillMaxWidth(),
                            active = !state.paused,
                            activeContainerColor = category.container,
                            activeContentColor = colors.ink,
                            enabled = ready,
                        )
                    },
                    secondary = {
                        SecondaryActionButton(stringResource(R.string.navmsg_clear), onClear, enabled = state.data.total > 0)
                    },
                )
            }
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.navmsg_info_title),
                closeContentDescription = stringResource(R.string.navmsg_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.navmsg_info_measures)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.navmsg_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.navmsg_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.navmsg_info_failure)),
                ),
            )
        },
    ) {
        if (!state.gnssPresent) {
            InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatusChip(stringResource(R.string.navmsg_status_unsupported))
                Text(stringResource(R.string.navmsg_no_gnss), style = typography.bodyStrong, color = colors.ink)
            }
            NoteBar(text = stringResource(R.string.navmsg_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }

        // 只按种类换，读数变化不触发过渡；权限提示带着当时的权限状态
        val panel = when {
            !ready -> NavPanel.PROMPT
            state.showUnsupported -> NavPanel.UNSUPPORTED
            else -> NavPanel.READING
        }
        PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
            when (shown) {
                NavPanel.PROMPT -> PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.navmsg_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                NavPanel.UNSUPPORTED -> InstrumentPanel(
                    containerColor = category.container,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StatusChip(stringResource(R.string.navmsg_status_unsupported))
                    Text(stringResource(R.string.navmsg_unsupported), style = typography.bodyStrong, color = colors.ink)
                }
                NavPanel.READING -> ReadingPanel(state)
            }
        }
        LeapCards(state.data)
        IonoCard(state)
        SatellitesCard(state.data)
        RecentCard(state.data)
        NoteBar(text = stringResource(R.string.navmsg_limit), label = stringResource(R.string.ui_note_limit))
    }
}

/** 主读数区放什么。 */
private enum class NavPanel { PROMPT, UNSUPPORTED, READING }

/** 主读数区：状态标签、已收条数、一句说明。 */
@Composable
private fun ReadingPanel(state: NavMessageUiState) {
    val category = Category.POSITION.color
    val typography = ToolboxTheme.typography
    val total = state.data.total
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(
            stringResource(
                when (state.phase) {
                    NavPhase.RECEIVING -> R.string.navmsg_chip_receiving
                    NavPhase.WAITING -> R.string.navmsg_chip_waiting
                    NavPhase.PAUSED -> R.string.navmsg_chip_paused
                },
            ),
        )
        val description = stringResource(R.string.navmsg_count_description, total)
        HeroReading(
            value = total.toString(),
            unit = stringResource(R.string.navmsg_unit),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        Text(text = statusLine(state), style = typography.bodyStrong, color = category.onContainerSecondary)
    }
}

/** 主读数下面那一句：收了多久、各星座几条；一条都没有时说在等什么。 */
@Composable
private fun statusLine(state: NavMessageUiState): String {
    val data = state.data
    if (data.total == 0) {
        return when {
            state.paused -> stringResource(R.string.navmsg_paused_empty)
            state.silent -> stringResource(R.string.navmsg_silent, state.waitedSeconds)
            else -> stringResource(R.string.navmsg_waiting)
        }
    }
    val c = data.counts
    val parts = listOfNotNull(
        c.gps.takeIf { it > 0 }?.let { stringResource(R.string.navmsg_count_gps, it) },
        c.beidou.takeIf { it > 0 }?.let { stringResource(R.string.navmsg_count_beidou, it) },
        c.galileo.takeIf { it > 0 }?.let { stringResource(R.string.navmsg_count_galileo, it) },
        c.glonass.takeIf { it > 0 }?.let { stringResource(R.string.navmsg_count_glonass, it) },
        c.other.takeIf { it > 0 }?.let { stringResource(R.string.navmsg_count_other, it) },
    )
    val duration = duration(state.receivedSeconds)
    return if (parts.isEmpty()) {
        stringResource(R.string.navmsg_received_bare, duration)
    } else {
        stringResource(R.string.navmsg_received, duration, parts.joinToString(SEPARATOR))
    }
}

@Composable
private fun duration(seconds: Long): String {
    val (minutes, rest) = NavFormat.minutesAndSeconds(seconds)
    return when {
        minutes >= 60 -> stringResource(R.string.navmsg_duration_hours, minutes / 60, minutes % 60)
        minutes > 0 -> stringResource(R.string.navmsg_duration_minutes, minutes, rest)
        else -> stringResource(R.string.navmsg_duration_seconds, rest)
    }
}

/** 当前闰秒、闰秒预告、有星历的卫星。 */
@Composable
private fun LeapCards(data: NavUiData) {
    val missing = stringResource(R.string.value_missing)
    val leap = data.leap
    val wait = stringResource(R.string.navmsg_leap_wait)
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.navmsg_leap_current),
            value = leap?.let { stringResource(R.string.navmsg_leap_value, it.current) } ?: missing,
            dark = true,
            size = ReadingCardSize.Small,
            caption = when (leap?.source) {
                LeapSource.GPS -> stringResource(R.string.navmsg_source_gps)
                LeapSource.GALILEO -> stringResource(R.string.navmsg_source_galileo)
                null -> wait
            },
        )
        val upcomingDay = leap?.upcomingEpochDay
        val upcomingValue = leap?.upcomingValue
        ReadingCard(
            label = stringResource(R.string.navmsg_leap_upcoming),
            value = when {
                leap == null -> missing
                upcomingDay == null || upcomingValue == null -> stringResource(R.string.navmsg_leap_none)
                else -> stringResource(R.string.navmsg_leap_value, upcomingValue)
            },
            size = ReadingCardSize.Small,
            numeric = leap == null || upcomingDay != null,
            caption = when {
                leap == null -> wait
                upcomingDay != null -> stringResource(R.string.navmsg_leap_after, NavFormat.date(upcomingDay))
                else -> null
            },
        )
        ReadingCard(
            label = stringResource(R.string.navmsg_ephemeris_sats),
            value = if (data.total == 0) missing else data.ephemerisSatellites.toString(),
            size = ReadingCardSize.Small,
        )
    }
}

/** GPS 的 Klobuchar 八项、头顶延迟；Galileo 的三项另起一行原样列出。 */
@Composable
private fun IonoCard(state: NavMessageUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val gps = state.data.gpsIono
    val galileo = state.data.galileoIono
    ControlCard(title = stringResource(R.string.navmsg_iono_title)) {
        if (gps == null) {
            Text(stringResource(R.string.navmsg_iono_missing), style = typography.note, color = colors.inkSecondary)
        } else {
            val labels = stringArrayResource(R.array.navmsg_iono_labels).toList()
            val values = (gps.alpha + gps.beta).map(NavFormat::scientific)
            ParamGrid(labels.zip(values), columns = 4)
            val zenith = state.zenithDelayMeters
            Text(
                text = if (zenith != null) {
                    stringResource(R.string.navmsg_iono_zenith, NavFormat.meters(zenith))
                } else {
                    stringResource(R.string.navmsg_iono_no_fix)
                },
                style = typography.note,
                color = colors.inkSecondary,
            )
        }
        if (galileo != null) {
            Text(
                stringResource(
                    R.string.navmsg_iono_galileo,
                    NavFormat.scientific(galileo.ai0),
                    NavFormat.scientific(galileo.ai1),
                    NavFormat.scientific(galileo.ai2),
                ),
                style = typography.note,
                color = colors.inkSecondary,
            )
        }
    }
}

/**
 * 卡片里的小字段表：键 11 号次要文字，值数字字体，每行 [columns] 格（同 `KeyValueGrid` 的格子，不另套白卡）。
 * 值是「1.12e−8」这种科学计数，拆成两行就读不出来：每个值只占一行，最宽的值在 [columns] 列的格子里放不下时
 * （窄屏、大字体）改成两列。
 */
@Composable
private fun ParamGrid(items: List<Pair<String, String>>, columns: Int) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val valueStyle = typography.numericLabel
    val measurer = rememberTextMeasurer()
    val widestPx = remember(items, valueStyle, measurer) {
        items.maxOfOrNull { (_, value) -> measurer.measure(value, valueStyle, softWrap = false, maxLines = 1).size.width } ?: 0
    }
    BoxWithConstraints {
        val gapPx = with(LocalDensity.current) { PARAM_GAP.roundToPx() }
        val cellPx = (constraints.maxWidth - gapPx * (columns - 1)) / columns
        val cols = if (widestPx <= cellPx) columns else minOf(columns, 2)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items.chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(PARAM_GAP)) {
                    row.forEach { (label, value) ->
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .semantics(mergeDescendants = true) { },
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(label, style = typography.labelSmall, color = colors.inkSecondary)
                            NumericText(value, style = valueStyle, color = colors.ink)
                        }
                    }
                    repeat(cols - row.size) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** 参数表的列距。 */
private val PARAM_GAP = 10.dp

/** 每颗星一行：编号、星历摘要、条数。 */
@Composable
private fun SatellitesCard(data: NavUiData) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.navmsg_sats_title)) {
        if (data.satellites.isEmpty()) {
            Text(stringResource(R.string.navmsg_sats_empty), style = typography.note, color = colors.inkSecondary)
            return@ControlCard
        }
        val rowMotion = rememberRowMotion()
        // 按星座和编号排序，新出现的星多半插在中间：新行淡入，下面的行滑到新位置
        LookaheadScope {
            val lookahead = this.takeIf { rowMotion }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                data.satellites.forEach { row ->
                    key(row.key) { MotionRow(lookahead) { SatelliteRow(row) } }
                }
            }
        }
        val footer = if (data.satelliteTotal > data.satellites.size) {
            stringResource(R.string.navmsg_sats_footer_capped, data.satellites.size, data.satelliteTotal)
        } else {
            stringResource(R.string.navmsg_sats_footer, data.satelliteTotal)
        }
        Text(footer, style = typography.label, color = colors.inkSecondary)
    }
}

@Composable
private fun SatelliteRow(row: NavSatRow) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val label = satelliteLabel(row.constellation, row.svid)
    val caption = satelliteCaption(row)
    val description = stringResource(R.string.navmsg_sat_description, label, caption, row.count)
    val divider = colors.background
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .drawBehind { drawRect(divider, Offset.Zero, Size(size.width, 2.dp.toPx())) }
            .clearAndSetSemantics { contentDescription = description }
            .padding(top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(label, style = typography.bodyStrong, color = colors.ink)
            Text(caption, style = typography.label, color = colors.inkSecondary)
        }
        NumericText(
            row.count.toString(),
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            autoShrink = false,
            modifier = Modifier.widthIn(min = 44.dp),
        )
    }
}

@Composable
private fun satelliteCaption(row: NavSatRow): String {
    val trustedText = stringResource(R.string.navmsg_sat_trusted)
    return when (val d = row.detail) {
        is NavSatDetail.Ephemeris -> listOfNotNull(
            stringResource(R.string.navmsg_sat_axis, NavFormat.kilometers(d.semiMajorAxisMeters)),
            stringResource(R.string.navmsg_sat_eccentricity, NavFormat.eccentricity(d.eccentricity)),
            stringResource(R.string.navmsg_sat_inclination, NavFormat.degrees(d.inclinationDeg)),
            d.healthy?.let { stringResource(if (it) R.string.navmsg_sat_healthy else R.string.navmsg_sat_unhealthy) },
            trustedText.takeIf { d.trusted },
        ).joinToString(SEPARATOR)
        is NavSatDetail.Partial -> listOfNotNull(
            stringResource(R.string.navmsg_sat_partial, d.pages, d.total),
            trustedText.takeIf { d.trusted },
        ).joinToString(SEPARATOR)
        NavSatDetail.NotDecoded -> stringResource(R.string.navmsg_sat_not_decoded, row.count)
    }
}

/** 最近 5 条：一行说明、一段十六进制。 */
@Composable
private fun RecentCard(data: NavUiData) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(title = stringResource(R.string.navmsg_raw_title)) {
        if (data.recent.isEmpty()) {
            Text(stringResource(R.string.navmsg_raw_empty), style = typography.note, color = colors.inkSecondary)
        } else {
            data.recent.forEach { entry ->
                key(entry.seq) {
                    Column(
                        modifier = Modifier.semantics(mergeDescendants = true) { },
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(recentTitle(entry), style = typography.label, color = colors.ink)
                        // 长串用会换行的 Text，不用 NumericText（单行会裁）
                        Text(entry.hex, style = typography.numericCaption, color = colors.inkSecondary)
                    }
                }
            }
        }
        val week = data.gpsWeek
        val tow = data.gpsTow
        if (week != null && tow != null) {
            Text(stringResource(R.string.navmsg_gps_time, week, tow), style = typography.label, color = colors.inkSecondary)
        }
    }
}

@Composable
private fun recentTitle(entry: NavRecent): String {
    val sub = entry.subframe
    val position = when {
        sub == null -> null
        entry.type == NavTypes.GALILEO_INAV -> stringResource(R.string.navmsg_word_type, sub)
        entry.page != null -> stringResource(R.string.navmsg_subframe_page, sub, entry.page)
        else -> stringResource(R.string.navmsg_subframe, sub)
    }
    return listOfNotNull(
        satelliteLabel(entry.constellation, entry.svid),
        typeName(entry.type),
        position,
        stringResource(verdictText(entry.verdict)),
    ).joinToString(SEPARATOR)
}

@Composable
private fun typeName(type: Int): String = when (type) {
    NavTypes.GPS_L1CA -> stringResource(R.string.navmsg_type_gps_l1ca)
    NavTypes.GPS_L2CNAV -> stringResource(R.string.navmsg_type_gps_l2cnav)
    NavTypes.GPS_L5CNAV -> stringResource(R.string.navmsg_type_gps_l5cnav)
    NavTypes.GPS_CNAV2 -> stringResource(R.string.navmsg_type_gps_cnav2)
    NavTypes.SBAS_L1 -> stringResource(R.string.navmsg_type_sbas)
    NavTypes.GLONASS_L1CA -> stringResource(R.string.navmsg_type_glonass)
    NavTypes.QZSS_L1CA -> stringResource(R.string.navmsg_type_qzss)
    NavTypes.BEIDOU_D1 -> stringResource(R.string.navmsg_type_beidou_d1)
    NavTypes.BEIDOU_D2 -> stringResource(R.string.navmsg_type_beidou_d2)
    NavTypes.BEIDOU_CNAV1 -> stringResource(R.string.navmsg_type_beidou_cnav1)
    NavTypes.BEIDOU_CNAV2 -> stringResource(R.string.navmsg_type_beidou_cnav2)
    NavTypes.GALILEO_INAV -> stringResource(R.string.navmsg_type_galileo_inav)
    NavTypes.GALILEO_FNAV -> stringResource(R.string.navmsg_type_galileo_fnav)
    NavTypes.IRNSS_L5CA -> stringResource(R.string.navmsg_type_navic)
    else -> stringResource(R.string.navmsg_type_unknown, type)
}

@StringRes
private fun verdictText(verdict: NavVerdict): Int = when (verdict) {
    NavVerdict.PARITY_OK -> R.string.navmsg_verdict_parity_ok
    NavVerdict.PARITY_FAILED -> R.string.navmsg_verdict_parity_failed
    NavVerdict.TRUSTED -> R.string.navmsg_verdict_trusted
    NavVerdict.CRC_OK -> R.string.navmsg_verdict_crc_ok
    NavVerdict.CRC_FAILED -> R.string.navmsg_verdict_crc_failed
    NavVerdict.BAD_FORMAT -> R.string.navmsg_verdict_bad_format
    NavVerdict.NOT_DECODED -> R.string.navmsg_verdict_not_decoded
}

/** 拼接用的分隔符（同蓝牙扫描页，直接写在代码里）。 */
private const val SEPARATOR = " · "

// ── 预览 ──

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

private val previewData = NavUiData(
    total = 214,
    counts = NavCounts(gps = 96, beidou = 71, galileo = 39, glonass = 8),
    leap = NavLeap(current = 18, source = LeapSource.GPS),
    ephemerisSatellites = 2,
    gpsIono = GpsIono(
        alpha = listOf(1.1176e-8, 7.4506e-9, -5.9605e-8, -5.9605e-8),
        beta = listOf(90_112.0, 0.0, -196_610.0, -65_536.0),
    ),
    galileoIono = GalileoIono(ai0 = 46.25, ai1 = 0.2421875, ai2 = 0.0089),
    satellites = listOf(
        NavSatRow(NavTypes.GPS, 5, 31, NavSatDetail.Ephemeris(26_559_592.0, 0.0123, 55.1, healthy = true, trusted = false)),
        NavSatRow(NavTypes.GPS, 13, 22, NavSatDetail.Partial(2, 3, trusted = false)),
        NavSatRow(NavTypes.BEIDOU, 23, 71, NavSatDetail.NotDecoded),
        NavSatRow(NavTypes.GALILEO, 11, 39, NavSatDetail.Ephemeris(29_600_318.0, 0.0002, 56.0, healthy = true, trusted = false)),
        NavSatRow(NavTypes.GLONASS, 7, 8, NavSatDetail.NotDecoded),
    ),
    satelliteTotal = 5,
    recent = listOf(
        NavRecent(213, NavTypes.GPS_L1CA, 5, 4, 18, NavVerdict.PARITY_OK, "22C0001B 1F4A2C83 0E38F0A1 3C2F0011 2AC401B4 0E4F7A21 0F00C3D4 01C0FF32 2F1E0C44 3FFFFFC0"),
        NavRecent(212, NavTypes.GALILEO_INAV, 11, 5, null, NavVerdict.CRC_OK, "15B90A48 0001D21C 7E000000 40000000 00000000 00000000 00A1B2C3 40"),
        NavRecent(211, NavTypes.BEIDOU_D1, 23, 3, null, NavVerdict.NOT_DECODED, "38902714 0A2B3C4D 1E2F3A4B 05060708 090A0B0C 0D0E0F10 11121314 15161718 191A1B1C 1D1E1F20"),
    ),
    gpsWeek = 2_396,
    gpsTow = 252_816,
)

@Composable
private fun NavMessagePreview(state: NavMessageUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        NavMessageScreen(state, permission, {}, {}, {}, {})
    }
}

@Preview(name = "导航电文 · 接收中", widthDp = 390, heightDp = 2000)
@Composable
private fun NavMessageReceivingPreview() = NavMessagePreview(
    NavMessageUiState(receiving = true, receivedSeconds = 754, data = previewData, hasFix = true, zenithDelayMeters = 4.68),
)

@Preview(name = "导航电文 · 等待", widthDp = 390, heightDp = 1300)
@Composable
private fun NavMessageWaitingPreview() = NavMessagePreview(NavMessageUiState(receiving = true, waitedSeconds = 12))

@Preview(name = "导航电文 · 一直没有电文", widthDp = 390, heightDp = 1300)
@Composable
private fun NavMessageSilentPreview() = NavMessagePreview(NavMessageUiState(receiving = true, waitedSeconds = 75))

@Preview(name = "导航电文 · 本机不支持", widthDp = 390, heightDp = 1300)
@Composable
private fun NavMessageUnsupportedPreview() = NavMessagePreview(NavMessageUiState(receiving = true, unsupported = true))

@Preview(name = "导航电文 · 没权限", widthDp = 390, heightDp = 1300)
@Composable
private fun NavMessagePermissionPreview() = NavMessagePreview(
    NavMessageUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "导航电文 · 本机没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun NavMessageNoGnssPreview() = NavMessagePreview(NavMessageUiState(gnssPresent = false))

@Preview(name = "导航电文 · 360 dp 大字", widthDp = 360, heightDp = 2400, fontScale = 1.3f)
@Composable
private fun NavMessageLargeFontPreview() = NavMessagePreview(
    NavMessageUiState(receiving = true, paused = true, receivedSeconds = 3_720, data = previewData),
)
