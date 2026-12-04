package dev.toolbox.feature.sunmoon

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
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
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberPageSettled
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant
import java.time.ZonedDateTime
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
                    SecondaryActionButton(
                        text = stringResource(if (showDate) R.string.sunmoon_hide_date else R.string.sunmoon_change_date),
                        onClick = { showDate = !showDate },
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
                ),
            )
        },
    ) {
        // 已经拿到的位置在权限收回、定位关掉以后照样能算；还没有位置时才用权限提示占住主读数区
        // 权限提示和曲线面板之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，每秒的读数不触发。
        // 带着当时的权限状态，退场的那一份照旧画退场前的样子
        val prompt = state.located == null && !permission.isReady
        PanelSwap(target = prompt to permission, key = { it.first }) { (shownPrompt, shownPermission) ->
            if (shownPrompt) {
                PermissionPrompt(
                    state = shownPermission,
                    rationale = stringResource(R.string.sunmoon_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
            } else {
                SkyPanel(state, onRetry)
            }
        }
        SkyReadings(state, zone)
        // 改日期的卡片跟在天体切换卡下面展开 / 收起，连同间距一起长出来，下面的内容平滑让位
        Column {
            ControlCard(title = stringResource(R.string.sunmoon_body)) {
                SegmentedToggle(
                    labels = listOf(stringResource(R.string.sunmoon_sun), stringResource(R.string.sunmoon_moon)),
                    selectedIndex = state.body.ordinal,
                    onSelect = { onSelectBody(SkyBody.entries[it]) },
                )
            }
            AnimatedVisibility(
                visible = showDate,
                enter = ToolboxTheme.motion.expandEnter(),
                exit = ToolboxTheme.motion.collapseExit(),
            ) {
                Box(Modifier.padding(top = ToolboxDimens.SectionGapCompact)) { DateCard(state, onShiftDate, onToday) }
            }
        }
        val day = state.day
        val now = state.now
        if (day != null && now != null) {
            // 太阳的晨昏卡和月亮卡高度不一样：切换天体时新的盖在旧的上面淡入，高度平滑过渡
            PanelSwap(target = state.body, key = { it }) { body ->
                if (body == SkyBody.SUN) TwilightCard(day.sun, zone) else MoonCard(now, zone)
            }
        }
        NoteBar(text = referenceText(state, zone), label = stringResource(R.string.ui_note_reference))
    }
}

// ── 主读数区 ──

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkyPanel(state: SunMoonUiState, onRetry: () -> Unit) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.moment?.let { StatusChip(chipText(it, state.locked)) }
        val position = position(state)
        val azimuth = position?.let { SunMoonFormat.degrees(it.azimuthDeg) } ?: missing
        val altitude = position?.let { SunMoonFormat.degrees(it.altitudeDeg) } ?: missing
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SkyArc(state, curveDescription(state, azimuth, altitude))
            HourMarks()
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            NumericText(stringResource(R.string.sunmoon_azimuth, azimuth), style = typography.readingCard, color = colors.ink)
            NumericText(stringResource(R.string.sunmoon_altitude, altitude), style = typography.readingCard, color = colors.ink)
        }
        when (state.place) {
            PlaceState.Waiting -> PanelNote(stringResource(R.string.sunmoon_waiting))
            PlaceState.Locating -> PanelNote(stringResource(R.string.sunmoon_locating))
            PlaceState.Unavailable -> {
                PanelNote(stringResource(R.string.sunmoon_unavailable))
                SmallPillButton(stringResource(R.string.sunmoon_retry), onRetry)
            }
            is PlaceState.Located -> Unit
        }
    }
}

@Composable
private fun PanelNote(text: String) {
    Text(text, style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink)
}

private fun position(state: SunMoonUiState): BodyNow? = state.now?.let { if (state.body == SkyBody.SUN) it.sun else it.moon.position }

@Composable
private fun chipText(moment: ZonedDateTime, locked: Boolean): String = stringResource(
    if (locked) R.string.sunmoon_chip_locked else R.string.sunmoon_chip_live,
    moment.monthValue,
    moment.dayOfMonth,
    SunMoonFormat.clock(moment.toInstant().toEpochMilli(), moment.zone),
)

@Composable
private fun curveDescription(state: SunMoonUiState, azimuth: String, altitude: String): String {
    val zone = state.moment?.zone ?: ZoneId.systemDefault()
    val day = state.day
    return if (state.body == SkyBody.SUN) {
        stringResource(
            R.string.sunmoon_curve_sun_description,
            SunMoonFormat.clock(day?.sun?.rise, zone),
            SunMoonFormat.clock(day?.sun?.set, zone),
            azimuth,
            altitude,
        )
    } else {
        stringResource(
            R.string.sunmoon_curve_moon_description,
            SunMoonFormat.clock(day?.moon?.rise, zone),
            SunMoonFormat.clock(day?.moon?.set, zone),
            azimuth,
            altitude,
        )
    }
}

/** 曲线图的宽高比和各部分的位置，照原型 306 × 170：地平线在 150，标记半径 16。 */
private const val ARC_WIDTH = 306f
private const val ARC_HEIGHT = 170f
private const val ARC_HORIZON = 150f
private const val ARC_MARKER = 16f

/** 标记在地平线下时的透明度。 */
private const val BELOW_HORIZON_ALPHA = 0.45f

/** 纵轴顶端的高度角：这一天的最高点再留一成余量，不低于 20°、不超过 90°（冬天太阳很低时曲线也看得清）。 */
private const val ARC_MIN_TOP_DEG = 20f
private const val ARC_TOP_HEADROOM = 1.15f

/**
 * 这一天的高度曲线：横轴是当地时间 0–24 时，纵轴是高度角（按这一天的最高点缩放，地平线以下只露出一小段），
 * 点线是一整天的轨迹，实心圆是显示的那一刻；月亮画成当时的月相，北半球盈月右边亮。
 */
@Composable
private fun SkyArc(state: SunMoonUiState, description: String) {
    val colors = ToolboxTheme.colors
    val day = state.day
    val curve = when {
        day == null -> null
        state.body == SkyBody.SUN -> day.sunCurve
        else -> day.moonCurve
    }
    val position = position(state)
    val fraction = state.dayFraction
    val illumination = state.now?.moon?.illumination
    val southern = (state.located?.latitude ?: 0.0) < 0.0
    val highest = maxOf(curve?.altitudes?.maxOrNull() ?: 0f, position?.altitudeDeg?.toFloat() ?: 0f)
    val topDeg = (highest * ARC_TOP_HEADROOM).coerceIn(ARC_MIN_TOP_DEG, 90f)
    // 每次重画都要描一遍曲线和月相：两条 Path 建一次反复用（用前 rewind），画出来一样
    val curvePath = remember { Path() }
    val moonPath = remember { Path() }
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(ARC_WIDTH / ARC_HEIGHT)
            .clipToBounds()
            .clearAndSetSemantics { contentDescription = description },
    ) {
        val s = size.width / ARC_WIDTH
        val r = ARC_MARKER * s
        val horizonY = size.height * ARC_HORIZON / ARC_HEIGHT
        fun x(f: Float) = r + f * (size.width - 2 * r)
        fun y(altitude: Float) = horizonY - altitude / topDeg * (horizonY - r)

        if (curve != null && curve.size > 1) {
            val path = curvePath.apply { rewind() }
            for (i in 0 until curve.size) {
                val px = x(curve.fractions[i])
                val py = y(curve.altitudes[i])
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(
                path,
                colors.ink.copy(alpha = 0.35f),
                style = Stroke(
                    width = 3f * s,
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(2f * s, 8f * s)),
                ),
            )
        }
        drawLine(colors.ink, Offset(0f, horizonY), Offset(size.width, horizonY), strokeWidth = 3f * s)

        if (position != null && fraction != null) {
            val center = Offset(x(fraction), y(position.altitudeDeg.toFloat()).coerceIn(r, size.height - r))
            val alpha = if (position.altitudeDeg < 0) BELOW_HORIZON_ALPHA else 1f
            if (state.body == SkyBody.SUN || illumination == null) {
                drawCircle(colors.ink, r, center, alpha)
            } else {
                drawMoonDisk(center, r, illumination.fraction.toFloat(), litOnRight = illumination.waxing != southern, colors.ink, colors.card, alpha, moonPath)
            }
        }
    }
}

/**
 * 月相：先画整个暗面，再画亮面。亮面一边是半个圆周（亮的那一侧的边缘），另一边是明暗交界线——
 * 半个椭圆，横向半轴 = r·|1 − 2k|（k 是照亮比例）：k = 0 和边缘重合（没有亮面），k = 0.5 是直线，k = 1 和另一侧边缘重合。
 */
private fun DrawScope.drawMoonDisk(
    center: Offset,
    r: Float,
    k: Float,
    litOnRight: Boolean,
    dark: Color,
    lit: Color,
    alpha: Float,
    path: Path = Path(),
) {
    drawCircle(dark, r, center, alpha)
    val side = if (litOnRight) 1f else -1f
    val terminator = -side * (2f * k.coerceIn(0f, 1f) - 1f)
    path.rewind()
    val n = 32
    for (i in 0..n) {
        val dy = -r + 2f * r * i / n
        val half = sqrt((r * r - dy * dy).coerceAtLeast(0f))
        if (i == 0) path.moveTo(center.x + side * half, center.y + dy) else path.lineTo(center.x + side * half, center.y + dy)
    }
    for (i in n downTo 0) {
        val dy = -r + 2f * r * i / n
        val half = sqrt((r * r - dy * dy).coerceAtLeast(0f))
        path.lineTo(center.x + terminator * half, center.y + dy)
    }
    path.close()
    drawPath(path, lit, alpha)
}

/** 曲线下面的钟点：0、6、12、18、24 时，和曲线的横轴对齐（左右各缩进一个标记半径）。 */
@Composable
private fun HourMarks() {
    val style = ToolboxTheme.typography.numericAxis.copy(fontWeight = FontWeight.Bold)
    val color = Category.POSITION.color.onContainerSecondary
    val labels = listOf(
        stringResource(R.string.sunmoon_hour_0),
        stringResource(R.string.sunmoon_hour_6),
        stringResource(R.string.sunmoon_hour_12),
        stringResource(R.string.sunmoon_hour_18),
        stringResource(R.string.sunmoon_hour_24),
    )
    Layout(
        content = { labels.forEach { Text(it, style = style, color = color) } },
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val inset = width * ARC_MARKER / ARC_WIDTH
        val placeables = measurables.map { it.measure(Constraints()) }
        val height = placeables.maxOfOrNull { it.height } ?: 0
        layout(width, height) {
            placeables.forEachIndexed { i, p ->
                val centerX = inset + (width - 2 * inset) * i / (labels.size - 1)
                val x = (centerX - p.width / 2f).roundToInt().coerceIn(0, (width - p.width).coerceAtLeast(0))
                p.placeRelative(x, 0)
            }
        }
    }
}

// ── 三格读数 ──

@Composable
private fun SkyReadings(state: SunMoonUiState, zone: ZoneId) {
    val missing = stringResource(R.string.value_missing)
    val day = state.day
    ReadingCardRow {
        if (state.body == SkyBody.SUN) {
            val sun = day?.sun
            val polar = when (sun?.kind) {
                DayKind.ALWAYS_UP -> stringResource(R.string.sunmoon_always_up_sun)
                DayKind.ALWAYS_DOWN -> stringResource(R.string.sunmoon_always_down_sun)
                else -> null
            }
            ReadingCard(stringResource(R.string.sunmoon_sunrise), SunMoonFormat.clock(sun?.rise, zone), dark = true, size = ReadingCardSize.Small, caption = polar)
            ReadingCard(stringResource(R.string.sunmoon_sunset), SunMoonFormat.clock(sun?.set, zone), size = ReadingCardSize.Small)
            ReadingCard(
                stringResource(R.string.sunmoon_daylight),
                sun?.let { duration(it.daylightMillis) } ?: missing,
                size = ReadingCardSize.Small,
            )
        } else {
            val moon = day?.moon
            val (riseCaption, setCaption) = moonCaptions(moon)
            ReadingCard(stringResource(R.string.sunmoon_moonrise), SunMoonFormat.clock(moon?.rise, zone), dark = true, size = ReadingCardSize.Small, caption = riseCaption)
            ReadingCard(stringResource(R.string.sunmoon_moonset), SunMoonFormat.clock(moon?.set, zone), size = ReadingCardSize.Small, caption = setCaption)
            val phase = state.now?.let { now ->
                stringResource(
                    R.string.sunmoon_phase_value,
                    stringResource(phaseShortName(now.moonPhase)),
                    SunMoonFormat.percent(now.moon.illumination.fraction),
                )
            } ?: missing
            ReadingCard(stringResource(R.string.sunmoon_phase), phase, size = ReadingCardSize.Small)
        }
    }
}

/** 月出、月落两格下面的说明：整天在天上 / 地平线下，或者这一天只升不落、只落不升。 */
@Composable
private fun moonCaptions(moon: MoonDay?): Pair<String?, String?> = when {
    moon == null -> null to null
    moon.kind == DayKind.ALWAYS_UP -> stringResource(R.string.sunmoon_always_up_moon) to null
    moon.kind == DayKind.ALWAYS_DOWN -> stringResource(R.string.sunmoon_always_down_moon) to null
    else -> (if (moon.rise == null) stringResource(R.string.sunmoon_no_rise_moon) else null) to
        (if (moon.set == null) stringResource(R.string.sunmoon_no_set_moon) else null)
}

@Composable
private fun duration(millis: Long): String {
    val (h, m) = SunMoonFormat.hoursMinutes(millis)
    return stringResource(R.string.sunmoon_duration, h, m)
}

// ── 日期 ──

@Composable
private fun DateCard(state: SunMoonUiState, onShiftDate: (Int) -> Unit, onToday: () -> Unit) {
    val moment = state.moment ?: return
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
    ControlCard(title = stringResource(R.string.sunmoon_date)) {
        StepperRow(
            value = value,
            caption = stringResource(R.string.sunmoon_date_caption, weekday, relative),
            onDecrement = { onShiftDate(-1) },
            onIncrement = { onShiftDate(1) },
            valueStyle = ToolboxTheme.typography.readingCardLarge,
            decrementContentDescription = stringResource(R.string.sunmoon_earlier_day),
            incrementContentDescription = stringResource(R.string.sunmoon_later_day),
        )
        // 白卡片上用页面底色做胶囊底，不然看不出按钮
        SmallPillButton(
            stringResource(R.string.sunmoon_back_to_today),
            onToday,
            enabled = offset != 0,
            containerColor = ToolboxTheme.colors.background,
        )
    }
}

// ── 晨昏 / 月相详情 ──

@Composable
private fun TwilightCard(sun: SunDay, zone: ZoneId) {
    val missing = stringResource(R.string.value_missing)
    ControlCard(title = stringResource(R.string.sunmoon_twilight_title)) {
        PairGrid(
            listOf(
                stringResource(R.string.sunmoon_noon) to SunMoonFormat.clock(sun.noon, zone),
                stringResource(R.string.sunmoon_noon_altitude) to (sun.noonAltitudeDeg?.let(SunMoonFormat::degrees) ?: missing),
                stringResource(R.string.sunmoon_golden_morning) to SunMoonFormat.window(sun.goldenMorning, zone),
                stringResource(R.string.sunmoon_golden_evening) to SunMoonFormat.window(sun.goldenEvening, zone),
                stringResource(R.string.sunmoon_civil_dawn) to SunMoonFormat.clock(sun.civil.dawn, zone),
                stringResource(R.string.sunmoon_civil_dusk) to SunMoonFormat.clock(sun.civil.dusk, zone),
                stringResource(R.string.sunmoon_nautical_dawn) to SunMoonFormat.clock(sun.nautical.dawn, zone),
                stringResource(R.string.sunmoon_nautical_dusk) to SunMoonFormat.clock(sun.nautical.dusk, zone),
                stringResource(R.string.sunmoon_astronomical_dawn) to SunMoonFormat.clock(sun.astronomical.dawn, zone),
                stringResource(R.string.sunmoon_astronomical_dusk) to SunMoonFormat.clock(sun.astronomical.dusk, zone),
            ),
        )
    }
}

@Composable
private fun MoonCard(now: SkyMoment, zone: ZoneId) {
    ControlCard(title = stringResource(R.string.sunmoon_moon_title)) {
        PairGrid(
            listOf(
                stringResource(R.string.sunmoon_illuminated) to
                    stringResource(R.string.sunmoon_illuminated_value, SunMoonFormat.percent(now.moon.illumination.fraction)),
                stringResource(R.string.sunmoon_age) to stringResource(R.string.sunmoon_age_value, SunMoonFormat.oneDecimal(now.moonAgeDays)),
                stringResource(R.string.sunmoon_next_full) to eventTime(now.nextFullMillis, zone),
                stringResource(R.string.sunmoon_next_new) to eventTime(now.nextNewMillis, zone),
                stringResource(R.string.sunmoon_phase_name) to stringResource(phaseName(now.moonPhase)),
                stringResource(R.string.sunmoon_distance) to
                    stringResource(R.string.sunmoon_distance_value, SunMoonFormat.kilometers(now.moon.distanceKm)),
            ),
        )
    }
}

@Composable
private fun eventTime(epochMillis: Long, zone: ZoneId): String {
    val t = Instant.ofEpochMilli(epochMillis).atZone(zone)
    return stringResource(R.string.sunmoon_event_time, t.monthValue, t.dayOfMonth, SunMoonFormat.clock(epochMillis, zone))
}

/** 两列的小项（名称 11 / 600 次要文字，值 14 / 700 等宽数字），和数据源页的键值格同一种排法；放在控件卡里。 */
@Composable
private fun PairGrid(items: List<Pair<String, String>>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { (label, value) ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) { },
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Text(label, style = typography.labelSmall, color = colors.inkSecondary)
                        Text(value, style = typography.numericLabel, color = colors.ink)
                    }
                }
                if (row.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

private fun phaseName(phase: MoonPhase): Int = when (phase) {
    MoonPhase.NEW -> R.string.sunmoon_phase_new
    MoonPhase.WAXING_CRESCENT -> R.string.sunmoon_phase_waxing_crescent
    MoonPhase.FIRST_QUARTER -> R.string.sunmoon_phase_first_quarter
    MoonPhase.WAXING_GIBBOUS -> R.string.sunmoon_phase_waxing_gibbous
    MoonPhase.FULL -> R.string.sunmoon_phase_full
    MoonPhase.WANING_GIBBOUS -> R.string.sunmoon_phase_waning_gibbous
    MoonPhase.LAST_QUARTER -> R.string.sunmoon_phase_last_quarter
    MoonPhase.WANING_CRESCENT -> R.string.sunmoon_phase_waning_crescent
}

private fun phaseShortName(phase: MoonPhase): Int = when (phase) {
    MoonPhase.NEW -> R.string.sunmoon_phase_short_new
    MoonPhase.WAXING_CRESCENT -> R.string.sunmoon_phase_short_waxing_crescent
    MoonPhase.FIRST_QUARTER -> R.string.sunmoon_phase_short_first_quarter
    MoonPhase.WAXING_GIBBOUS -> R.string.sunmoon_phase_short_waxing_gibbous
    MoonPhase.FULL -> R.string.sunmoon_phase_short_full
    MoonPhase.WANING_GIBBOUS -> R.string.sunmoon_phase_short_waning_gibbous
    MoonPhase.LAST_QUARTER -> R.string.sunmoon_phase_short_last_quarter
    MoonPhase.WANING_CRESCENT -> R.string.sunmoon_phase_short_waning_crescent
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

/**
 * 主读数区换一种内容（权限提示、说明、读数区）：新的盖在旧的上面淡入，高度平滑过渡（[swapOver]）。
 * 只在 [key] 变了时过渡，读数变化不触发；正在退场的旧内容不给读屏，免得旧的、新的都念一遍。
 */
@Composable
private fun <S> PanelSwap(target: S, key: (S) -> Any?, content: @Composable (S) -> Unit) {
    val motion = ToolboxTheme.motion
    AnimatedContent(
        targetState = target,
        transitionSpec = { motion.swapOver() },
        contentKey = key,
        label = "sunmoon-panel",
    ) { shown ->
        val leaving = transition.targetState == EnterExitState.PostExit
        Box(if (leaving) Modifier.clearAndSetSemantics { } else Modifier) { content(shown) }
    }
}

/**
 * 同一个位置换两块底色相同的内容（权限提示和读数区都是分类色底）：新的盖在旧的上面淡入，旧的等新的完全不透明再拿掉，
 * 尺寸用 layoutChange 过渡、过渡中按当前尺寸裁切。[ToolboxMotion.contentSwap] 是先淡出再淡入，同色的大色块中间会闪一下页面底色。
 * 「减少动态效果」时和 contentSwap 一样瞬间换。私有规格，建议收进 Motion.kt。
 */
private fun ToolboxMotion.swapOver(): ContentTransform =
    if (reduced) {
        contentSwap()
    } else {
        ContentTransform(
            targetContentEnter = fadeIn(tween(ToolboxDurations.ContentFadeIn, easing = ToolboxEasing.EaseOut)),
            initialContentExit = fadeOut(snap(ToolboxDurations.ContentFadeIn)),
            sizeTransform = SizeTransform(clip = true) { _, _ -> layoutChange(IntSize.VisibilityThreshold) },
        )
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

@Preview(name = "太阳 · 北京夏至下午", widthDp = 390, heightDp = 1200)
@Composable
private fun SunMoonSunPreview() = SunMoonPreviewFrame(previewState())

@Preview(name = "月亮 · 北京夏至夜里 · 已锁定", widthDp = 390, heightDp = 1200)
@Composable
private fun SunMoonMoonPreview() = SunMoonPreviewFrame(
    previewState(body = SkyBody.MOON, moment = ZonedDateTime.of(2024, 6, 21, 22, 0, 0, 0, previewZone), locked = true),
)

@Preview(name = "月亮 · 悉尼下弦前", widthDp = 390, heightDp = 1200)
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

@Preview(name = "正在定位", widthDp = 390, heightDp = 900)
@Composable
private fun SunMoonLocatingPreview() = SunMoonPreviewFrame(
    SunMoonUiState(place = PlaceState.Locating, moment = ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, previewZone)),
)

@Preview(name = "没有拿到位置", widthDp = 390, heightDp = 900)
@Composable
private fun SunMoonUnavailablePreview() = SunMoonPreviewFrame(
    SunMoonUiState(place = PlaceState.Unavailable, moment = ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, previewZone)),
)

@Preview(name = "未授权", widthDp = 390, heightDp = 900)
@Composable
private fun SunMoonNoPermissionPreview() = SunMoonPreviewFrame(
    SunMoonUiState(moment = ZonedDateTime.of(2024, 6, 21, 15, 30, 0, 0, previewZone)),
    PermissionUiState(AppPermission.LOCATION_APPROXIMATE, PermissionStatus.NotRequested),
)
