package dev.toolbox.feature.sunmoon

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.measure.HeadingMath
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SheetButton
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolSheet
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageSettled
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** 太阳 / 月亮入口。签名固定，导航图直接调用。 */
@Composable
fun SunMoonRoute(nav: AppNavigator) {
    val vm = appViewModel { SunMoonViewModel(it.sources.location) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.LOCATION_APPROXIMATE)
    val settled by rememberPageSettled()
    // 有权限、定位开关开着、页面展开完，才去取大致位置
    LaunchedEffect(gate.state.isReady, settled) { vm.setActive(gate.state.isReady && settled) }
    SunMoonScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onSelectBody = vm::selectBody,
        onToggleLock = vm::toggleLock,
        onShiftDate = vm::shiftDate,
        onToday = vm::backToToday,
        onRetry = vm::retryLocation,
    )
}

/** 太阳 / 月亮页面（无状态）。 */
@Composable
internal fun SunMoonScreen(
    state: SunMoonUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onSelectBody: (SkyBody) -> Unit,
    onToggleLock: () -> Unit,
    onShiftDate: (Int) -> Unit,
    onToday: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showDate by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val zone = state.moment?.zone ?: ZoneId.systemDefault()
    ToolScaffold(
        title = stringResource(R.string.tool_sun_moon),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.sunmoon_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.locked) R.string.sunmoon_locked else R.string.sunmoon_lock),
                        onClick = onToggleLock,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.locked,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                    )
                },
                secondary = {
                    // 换过日期以后按钮上写着那一天，看得到算的是哪天
                    val shifted = state.moment?.takeIf { state.dateOffsetDays != 0 }
                    SecondaryActionButton(
                        text = if (shifted != null) {
                            stringResource(R.string.sunmoon_date_value, shifted.monthValue, shifted.dayOfMonth)
                        } else {
                            stringResource(R.string.sunmoon_change_date)
                        },
                        onClick = { showDate = true },
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.sunmoon_info_title),
                closeContentDescription = stringResource(R.string.sunmoon_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.sunmoon_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.sunmoon_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.sunmoon_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.sunmoon_info_failure)),
                    InfoSheetRow(stringResource(R.string.ui_note_reference), referenceText(state, zone)),
                ),
            )
            DateSheet(showDate, { showDate = false }, state, onShiftDate, onToday)
        },
    ) {
        // 已经拿到的位置在权限收回、定位关掉以后照样能算；还没有位置时才用权限提示占住主读数区。
        // 权限提示 / 没拿到位置 / 太阳 / 月亮之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，每秒的读数不触发。
        // 带着当时的权限状态，退场的那一份照旧画退场前的样子
        val panel = when {
            state.located == null && !permission.isReady -> SkyPanelKind.PROMPT
            state.place == PlaceState.Unavailable -> SkyPanelKind.FAILED
            state.body == SkyBody.SUN -> SkyPanelKind.SUN
            else -> SkyPanelKind.MOON
        }
        PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
            when (shown) {
                SkyPanelKind.PROMPT -> PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.sunmoon_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                SkyPanelKind.FAILED -> InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    Text(
                        stringResource(R.string.sunmoon_unavailable),
                        style = ToolboxTheme.typography.cardTitle,
                        color = colors.ink,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    PrimaryActionButton(text = stringResource(R.string.sunmoon_retry), onClick = onRetry, modifier = Modifier.fillMaxWidth())
                }
                SkyPanelKind.SUN -> SunStage(state, zone)
                SkyPanelKind.MOON -> MoonStage(state)
            }
        }
        SegmentedToggle(
            labels = listOf(stringResource(R.string.sunmoon_sun), stringResource(R.string.sunmoon_moon)),
            selectedIndex = state.body.ordinal,
            onSelect = { onSelectBody(SkyBody.entries[it]) },
        )
        PanelSwap(target = state.body, key = { it }) { body ->
            Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                if (body == SkyBody.SUN) SunReadings(state, zone) else MoonReadings(state, zone)
            }
        }
    }
}

/** 主读数区放什么。 */
private enum class SkyPanelKind { PROMPT, FAILED, SUN, MOON }

// ── 读数 ──

/** 太阳：方位和高度，白天时长和正午，再下面是晨昏和正午时的高度。看别的日期时大字已经是白天时长，那一格换成正午高度。 */
@Composable
private fun SunReadings(state: SunMoonUiState, zone: ZoneId) {
    val sun = state.day?.sun
    val noonAltitude = sun?.noonAltitudeDeg?.let(SunMoonFormat::degrees)
    val noon = sun?.noon?.let { SunMoonFormat.clock(it, zone) }
    PositionTiles(state.now?.sun)
    ReadingCardRow {
        if (state.dateOffsetDays == 0) {
            ReadingTile(stringResource(R.string.sunmoon_daylight), sun?.daylightMillis?.let(SunMoonFormat::hoursClock), null)
            ReadingTile(stringResource(R.string.sunmoon_noon), noon, null)
        } else {
            ReadingTile(stringResource(R.string.sunmoon_noon), noon, null)
            ReadingTile(stringResource(R.string.sunmoon_noon_altitude), noonAltitude, null)
        }
    }
    ReadingRows {
        ReadingRow(stringResource(R.string.sunmoon_dawn), sun?.civil?.dawn?.let { SunMoonFormat.clock(it, zone) })
        ReadingRow(stringResource(R.string.sunmoon_dusk), sun?.civil?.dusk?.let { SunMoonFormat.clock(it, zone) })
        if (state.dateOffsetDays == 0) ReadingRow(stringResource(R.string.sunmoon_noon_altitude), noonAltitude)
    }
}

/** 月亮：月出和月落，方位和高度，再下面是月龄和下次满月、新月。 */
@Composable
private fun MoonReadings(state: SunMoonUiState, zone: ZoneId) {
    val moon = state.day?.moon
    val now = state.now
    ReadingCardRow {
        // 月亮每天晚出来约 50 分钟，有的日子只升不落或只落不升：写出来，不写「—」
        ReadingTile(
            label = stringResource(R.string.sunmoon_moonrise),
            value = moon?.rise?.let { SunMoonFormat.clock(it, zone) },
            unit = null,
            sentence = when {
                moon == null || moon.rise != null -> null
                moon.kind == DayKind.ALWAYS_UP -> stringResource(R.string.sunmoon_always_up)
                moon.kind == DayKind.ALWAYS_DOWN -> stringResource(R.string.sunmoon_always_down)
                else -> stringResource(R.string.sunmoon_no_rise)
            },
        )
        ReadingTile(
            label = stringResource(R.string.sunmoon_moonset),
            value = moon?.set?.let { SunMoonFormat.clock(it, zone) },
            unit = null,
            sentence = when {
                moon == null || moon.set != null -> null
                moon.kind == DayKind.ALWAYS_UP -> stringResource(R.string.sunmoon_always_up)
                moon.kind == DayKind.ALWAYS_DOWN -> stringResource(R.string.sunmoon_always_down)
                else -> stringResource(R.string.sunmoon_no_set)
            },
        )
    }
    PositionTiles(now?.moon?.position)
    ReadingRows {
        ReadingRow(stringResource(R.string.sunmoon_age), now?.let { stringResource(R.string.sunmoon_age_value, SunMoonFormat.oneDecimal(it.moonAgeDays)) })
        ReadingRow(stringResource(R.string.sunmoon_next_full), now?.let { eventTime(it.nextFullMillis, zone) })
        ReadingRow(stringResource(R.string.sunmoon_next_new), now?.let { eventTime(it.nextNewMillis, zone) })
    }
}

/** 此刻的方位（带八方位名）和高度。 */
@Composable
private fun PositionTiles(position: BodyNow?) {
    val directions = stringArrayResource(R.array.sunmoon_directions)
    ReadingCardRow {
        ReadingTile(
            label = stringResource(R.string.sunmoon_azimuth),
            value = position?.let { SunMoonFormat.degrees(it.azimuthDeg) },
            unit = position?.let { directions[HeadingMath.octant(it.azimuthDeg.toFloat())] },
        )
        ReadingTile(stringResource(R.string.sunmoon_altitude), position?.let { SunMoonFormat.degrees(it.altitudeDeg) }, null)
    }
}

/** 整行的一块，里面一行一个读数。 */
@Composable
private fun ReadingRows(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.whiteTile().padding(horizontal = 18.dp, vertical = 6.dp), content = content)
}

@Composable
private fun ReadingRow(label: String, value: String?) {
    val typography = ToolboxTheme.typography
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = typography.cardTitle, color = ToolboxTheme.colors.ink, modifier = Modifier.weight(1f))
        FadingReading(value, null, typography.readingRow, typography.cardTitle)
    }
}

/** 「6 月 22 日 09:08」。 */
@Composable
private fun eventTime(epochMillis: Long, zone: ZoneId): String {
    val t = Instant.ofEpochMilli(epochMillis).atZone(zone)
    return stringResource(R.string.sunmoon_event_value, t.monthValue, t.dayOfMonth, SunMoonFormat.clock(epochMillis, zone))
}

// ── 日期 ──

/** 换日期的卡片：前一天、后一天（长按连续），和「回到今天」。 */
@Composable
private fun DateSheet(visible: Boolean, onDismiss: () -> Unit, state: SunMoonUiState, onShiftDate: (Int) -> Unit, onToday: () -> Unit) {
    val moment = state.moment ?: return
    val colors = ToolboxTheme.colors
    val accent = Category.POSITION.color.container
    val date = moment.toLocalDate()
    val sameYear = date.year == LocalDate.now(moment.zone).year
    val value = if (sameYear) {
        stringResource(R.string.sunmoon_date_value, date.monthValue, date.dayOfMonth)
    } else {
        stringResource(R.string.sunmoon_date_value_year, date.year, date.monthValue, date.dayOfMonth)
    }
    val weekday = stringArrayResource(R.array.sunmoon_weekdays)[date.dayOfWeek.value - 1]
    val offset = state.dateOffsetDays
    val relative = when {
        offset == 0 -> stringResource(R.string.sunmoon_today)
        offset == 1 -> stringResource(R.string.sunmoon_tomorrow)
        offset == -1 -> stringResource(R.string.sunmoon_yesterday)
        offset > 0 -> pluralStringResource(R.plurals.sunmoon_days_later, offset, offset)
        else -> pluralStringResource(R.plurals.sunmoon_days_earlier, -offset, -offset)
    }
    ToolSheet(
        visible = visible,
        onDismiss = onDismiss,
        accentColor = accent,
        title = stringResource(R.string.sunmoon_date),
        closeContentDescription = stringResource(R.string.sunmoon_close_date),
    ) {
        StepperRow(
            value = value,
            caption = stringResource(R.string.sunmoon_date_caption, weekday, relative),
            onDecrement = { onShiftDate(-1) },
            onIncrement = { onShiftDate(1) },
            valueStyle = ToolboxTheme.typography.readingCardLarge,
            valueColor = colors.onInk,
            captionColor = colors.onInkSecondary,
            decrementContentDescription = stringResource(R.string.sunmoon_earlier_day),
            incrementContentDescription = stringResource(R.string.sunmoon_later_day),
            onInk = true,
        )
        SheetButton(
            text = stringResource(R.string.sunmoon_back_to_today),
            onClick = onToday,
            accentColor = accent,
            primary = false,
            enabled = offset != 0,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun referenceText(state: SunMoonUiState, zone: ZoneId): String {
    val offset = SunMoonFormat.utcOffset((state.moment ?: ZonedDateTime.now(zone)).offset)
    val place = state.located ?: return stringResource(R.string.sunmoon_reference_waiting, offset)
    val lat = stringResource(
        if (place.latitude >= 0) R.string.sunmoon_north else R.string.sunmoon_south,
        SunMoonFormat.coordinate(place.latitude),
    )
    val lon = stringResource(
        if (place.longitude >= 0) R.string.sunmoon_east else R.string.sunmoon_west,
        SunMoonFormat.coordinate(place.longitude),
    )
    return stringResource(R.string.sunmoon_reference_located, lat, lon, offset)
}

// ── 预览 ──

private val previewZone: ZoneId = ZoneId.of("Asia/Shanghai")

private fun previewState(
    body: SkyBody = SkyBody.SUN,
    latitude: Double = 39.9042,
    longitude: Double = 116.4074,
    moment: ZonedDateTime = ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, previewZone),
    locked: Boolean = false,
    dateOffsetDays: Int = 0,
): SunMoonUiState {
    val millis = moment.toInstant().toEpochMilli()
    return SunMoonUiState(
        body = body,
        place = PlaceState.Located(latitude, longitude, 2000f),
        moment = moment,
        locked = locked,
        dateOffsetDays = dateOffsetDays,
        day = SunMoonModel.dayReport(moment.toLocalDate(), moment.zone, latitude, longitude),
        now = SunMoonModel.skyMoment(millis, latitude, longitude),
    )
}

private val granted = PermissionUiState(AppPermission.LOCATION_APPROXIMATE, PermissionStatus.Granted)

@Composable
private fun SunMoonPreviewFrame(state: SunMoonUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        SunMoonScreen(state, permission, {}, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "太阳 · 北京夏至下午", widthDp = 390, heightDp = 844)
@Composable
private fun SunMoonSunPreview() = SunMoonPreviewFrame(previewState())

@Preview(name = "太阳 · 夜里", widthDp = 390, heightDp = 844)
@Composable
private fun SunMoonNightPreview() = SunMoonPreviewFrame(
    previewState(moment = ZonedDateTime.of(2024, 6, 21, 22, 0, 0, 0, previewZone)),
)

@Preview(name = "太阳 · 看三天后", widthDp = 390, heightDp = 1100)
@Composable
private fun SunMoonOtherDatePreview() = SunMoonPreviewFrame(
    previewState(moment = ZonedDateTime.of(2024, 6, 24, 9, 0, 0, 0, previewZone), dateOffsetDays = 3),
)

@Preview(name = "太阳 · 特罗姆瑟极夜", widthDp = 390, heightDp = 844)
@Composable
private fun SunMoonPolarNightPreview() = SunMoonPreviewFrame(
    previewState(
        latitude = 69.6492,
        longitude = 18.9553,
        moment = ZonedDateTime.of(2024, 12, 21, 12, 0, 0, 0, ZoneId.of("Europe/Oslo")),
    ),
)

@Preview(name = "月亮 · 北京夏至夜里 · 已锁定", widthDp = 390, heightDp = 844)
@Composable
private fun SunMoonMoonPreview() = SunMoonPreviewFrame(
    previewState(body = SkyBody.MOON, moment = ZonedDateTime.of(2024, 6, 21, 22, 0, 0, 0, previewZone), locked = true),
)

@Preview(name = "月亮 · 悉尼下弦前", widthDp = 390, heightDp = 844)
@Composable
private fun SunMoonSydneyPreview() = SunMoonPreviewFrame(
    previewState(
        body = SkyBody.MOON,
        latitude = -33.8688,
        longitude = 151.2093,
        moment = ZonedDateTime.of(2024, 12, 21, 6, 0, 0, 0, ZoneId.of("Australia/Sydney")),
    ),
)

@Preview(name = "太阳 · 特罗姆瑟极昼 · 360 dp 大字", widthDp = 360, heightDp = 1400, fontScale = 1.5f)
@Composable
private fun SunMoonPolarPreview() = SunMoonPreviewFrame(
    previewState(
        latitude = 69.6492,
        longitude = 18.9553,
        moment = ZonedDateTime.of(2024, 6, 21, 23, 30, 0, 0, ZoneId.of("Europe/Oslo")),
        dateOffsetDays = 3,
    ),
)

@Preview(name = "正在定位", widthDp = 390, heightDp = 844)
@Composable
private fun SunMoonLocatingPreview() = SunMoonPreviewFrame(
    SunMoonUiState(place = PlaceState.Locating, moment = ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, previewZone)),
)

@Preview(name = "正在定位 · 月亮", widthDp = 390, heightDp = 844)
@Composable
private fun SunMoonLocatingMoonPreview() = SunMoonPreviewFrame(
    SunMoonUiState(body = SkyBody.MOON, place = PlaceState.Locating, moment = ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, previewZone)),
)

@Preview(name = "没有拿到位置", widthDp = 390, heightDp = 844)
@Composable
private fun SunMoonUnavailablePreview() = SunMoonPreviewFrame(
    SunMoonUiState(place = PlaceState.Unavailable, moment = ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, previewZone)),
)

@Preview(name = "未授权", widthDp = 390, heightDp = 844)
@Composable
private fun SunMoonNoPermissionPreview() = SunMoonPreviewFrame(
    SunMoonUiState(moment = ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, previewZone)),
    PermissionUiState(AppPermission.LOCATION_APPROXIMATE, PermissionStatus.NotRequested),
)
