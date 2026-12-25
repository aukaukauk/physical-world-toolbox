package dev.toolbox.feature.sunmoon

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingNumber
import dev.toolbox.ui.components.FadingReading
import dev.toolbox.ui.components.FadingText
import dev.toolbox.ui.components.InstrumentStage
import dev.toolbox.ui.components.pointOnDial
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.theme.ToolboxColors
import dev.toolbox.ui.theme.ToolboxTheme
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// ── 太阳 ──

/**
 * 太阳的主图：深色的地面上一道日出到日落的弧，走过的一段是深色，太阳停在现在的位置；中间是离日落（夜里是离日出）
 * 还有多久，地面两头写日出、日落的时刻。
 *
 * - 夜里弧是没走过的样子，不画太阳。
 * - 整天不落：没有弧，画这一天真实的高低起伏，太阳在线上；整天不升：只有地面。中间写这一句话。
 * - 看别的日期：太阳在同一个钟点的位置，中间写那天的白天时长。
 * - 还没有位置：弧和地面照画，太阳和字先空着。
 */
@Composable
internal fun SunStage(state: SunMoonUiState, zone: ZoneId) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val day = state.day
    val moment = state.moment
    val scene = if (day != null && moment != null) {
        SunScene.of(day, moment.toInstant().toEpochMilli(), today = state.dateOffsetDays == 0)
    } else {
        null
    }
    // 淡出的时候画最后一次的位置
    val kind = scene?.kind ?: DayKind.RISES_OR_SETS
    val arc = rememberPresence(kind == DayKind.RISES_OR_SETS)
    val up = rememberPresence(scene?.arcProgress != null)
    val arcProgress = rememberLastNonNull(scene?.arcProgress) ?: 0f
    val curve = rememberLastNonNull(day?.sunCurve?.takeIf { kind == DayKind.ALWAYS_UP && it.size > 1 })
    val around = rememberPresence(kind == DayKind.ALWAYS_UP)
    val fraction = state.dayFraction ?: 0f
    val path = remember { Path() }
    val description = sunDescription(state, scene, zone)
    InstrumentStage(
        containerColor = Category.POSITION.color.container,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val groundY = size.height * (1f - GROUND)
            val center = Offset(size.width / 2, groundY)
            val rx = size.width * ARC_RADIUS_X
            val ry = size.height * ARC_RADIUS_Y
            if (arc.value > 0f) {
                val topLeft = Offset(center.x - rx, center.y - ry)
                val oval = Size(rx * 2, ry * 2)
                drawArc(colors.card, 180f, 180f, false, topLeft, oval, arc.value, Stroke(3.dp.toPx()))
                if (up.value > 0f) {
                    drawArc(colors.ink, 180f, 180f * arcProgress, false, topLeft, oval, arc.value * up.value, Stroke(4.dp.toPx()))
                    // 太阳画在地面前头：日出、日落时有一半藏在地平线下
                    val a = PI * arcProgress
                    drawSun(colors, Offset(center.x - rx * cos(a).toFloat(), center.y - ry * sin(a).toFloat()), arc.value * up.value)
                }
            }
            if (curve != null && around.value > 0f) {
                val low = curve.altitudes.min()
                val high = curve.altitudes.max()
                val left = size.width * CURVE_INSET
                fun at(f: Float, altitude: Float): Offset {
                    val level = if (high > low) (altitude - low) / (high - low) else 0.5f
                    return Offset(left + (size.width - 2 * left) * f, size.height * (CURVE_LOW + (CURVE_HIGH - CURVE_LOW) * level))
                }
                path.rewind()
                for (i in 0 until curve.size) {
                    val p = at(curve.fractions[i], curve.altitudes[i])
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                drawPath(path, colors.card, around.value, Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawSun(colors, at(fraction, curve.altitudeAt(fraction)), around.value)
            }
            drawRect(colors.inkFill, Offset(0f, groundY), Size(size.width, size.height - groundY))
        }
        val headline = scene?.headline
        Column(Modifier.padding(top = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            FadingReading(
                value = headline?.let { headlineNumber(it) },
                unit = null,
                style = typography.readingLarge,
                unitStyle = typography.unitMedium,
                sentence = headline?.let { headlineSentence(it) },
            )
            FadingText(
                text = headline?.let { headlineCaption(it) },
                style = typography.cardTitle,
                color = Category.POSITION.color.onContainerSecondary,
            )
        }
        // 整天不升不落时没有这两个时刻，中间那句话已经说了，不写「—」
        val polar = kind != DayKind.RISES_OR_SETS
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(GROUND)
                .padding(start = 26.dp, end = 26.dp, bottom = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (time in listOf(day?.sun?.rise, day?.sun?.set)) {
                FadingNumber(if (polar) "" else SunMoonFormat.clock(time, zone), style = typography.readingStat, color = colors.card)
            }
        }
    }
}

private fun headlineNumber(headline: SunHeadline): String? = when (headline) {
    is SunHeadline.UntilSunset -> SunMoonFormat.hoursClock(headline.minutes * 60_000)
    is SunHeadline.UntilSunrise -> SunMoonFormat.hoursClock(headline.minutes * 60_000)
    is SunHeadline.Daylight -> SunMoonFormat.hoursClock(headline.millis)
    SunHeadline.AlwaysUp, SunHeadline.AlwaysDown -> null
}

@Composable
private fun headlineSentence(headline: SunHeadline): String? = when (headline) {
    SunHeadline.AlwaysUp -> stringResource(R.string.sunmoon_always_up)
    SunHeadline.AlwaysDown -> stringResource(R.string.sunmoon_always_down)
    else -> null
}

@Composable
private fun headlineCaption(headline: SunHeadline): String? = when (headline) {
    is SunHeadline.UntilSunset -> stringResource(R.string.sunmoon_until_sunset)
    is SunHeadline.UntilSunrise -> stringResource(R.string.sunmoon_until_sunrise)
    is SunHeadline.Daylight -> stringResource(R.string.sunmoon_daylight)
    SunHeadline.AlwaysUp, SunHeadline.AlwaysDown -> null
}

@Composable
private fun sunDescription(state: SunMoonUiState, scene: SunScene?, zone: ZoneId): String {
    val sun = state.day?.sun
    val now = state.now?.sun
    if (scene == null || sun == null || now == null) return stringResource(R.string.sunmoon_waiting_description)
    val headline = when (val h = scene.headline) {
        is SunHeadline.UntilSunset -> stringResource(R.string.sunmoon_until_sunset_spoken, duration(h.minutes * 60_000))
        is SunHeadline.UntilSunrise -> stringResource(R.string.sunmoon_until_sunrise_spoken, duration(h.minutes * 60_000))
        is SunHeadline.Daylight -> stringResource(R.string.sunmoon_daylight_spoken, duration(h.millis))
        SunHeadline.AlwaysUp -> stringResource(R.string.sunmoon_always_up)
        SunHeadline.AlwaysDown -> stringResource(R.string.sunmoon_always_down)
    }
    val azimuth = SunMoonFormat.degrees(now.azimuthDeg)
    val altitude = SunMoonFormat.degrees(now.altitudeDeg)
    return if (scene.kind == DayKind.RISES_OR_SETS) {
        stringResource(
            R.string.sunmoon_sun_description,
            SunMoonFormat.clock(sun.rise, zone),
            SunMoonFormat.clock(sun.set, zone),
            headline,
            azimuth,
            altitude,
        )
    } else {
        stringResource(R.string.sunmoon_sun_polar_description, headline, azimuth, altitude)
    }
}

@Composable
private fun duration(millis: Long): String {
    val (h, m) = SunMoonFormat.hoursMinutes(millis)
    return stringResource(R.string.sunmoon_duration, h, m)
}

/** 带十二道光芒的太阳。 */
private fun DrawScope.drawSun(colors: ToolboxColors, at: Offset, alpha: Float) {
    val r = SUN_RADIUS.toPx()
    drawCircle(colors.card, r, at, alpha)
    drawCircle(colors.ink, r, at, alpha, Stroke(4.dp.toPx()))
    for (i in 0 until SUN_RAYS) {
        val degrees = i * 360f / SUN_RAYS
        drawLine(
            color = colors.ink,
            start = pointOnDial(at, r + 8.dp.toPx(), degrees),
            end = pointOnDial(at, r + 14.dp.toPx(), degrees),
            strokeWidth = 3.5.dp.toPx(),
            cap = StrokeCap.Round,
            alpha = alpha,
        )
    }
}

/** 地面占主图高度的几成。 */
private const val GROUND = 0.24f

/** 弧的半宽、高度占主图边长的几成。 */
private const val ARC_RADIUS_X = 0.385f
private const val ARC_RADIUS_Y = 0.565f

/** 整天不落时的起伏线：左右留边，最低、最高点的位置；让开中间的字。 */
private const val CURVE_INSET = 0.12f
private const val CURVE_LOW = 0.37f
private const val CURVE_HIGH = 0.18f

private val SUN_RADIUS = 17.dp
private const val SUN_RAYS = 12

// ── 月亮 ──

/** 月亮的主图：此刻的月相，下面是照亮的百分比和月相名。还没有位置时只有一个空的圆盘。 */
@Composable
internal fun MoonStage(state: SunMoonUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val now = state.now
    val illumination = rememberLastNonNull(now?.moon?.illumination)
    val presence = rememberPresence(now != null)
    val southern = (state.located?.latitude ?: 0.0) < 0.0
    val lit = remember { Path() }
    val percent = now?.moon?.illumination?.fraction?.let(SunMoonFormat::percent)
    val phase = now?.let { stringResource(phaseName(it.moonPhase)) }
    val description = if (now != null && percent != null && phase != null) {
        stringResource(
            R.string.sunmoon_moon_description,
            percent,
            phase,
            SunMoonFormat.degrees(now.moon.position.azimuthDeg),
            SunMoonFormat.degrees(now.moon.position.altitudeDeg),
        )
    } else {
        stringResource(R.string.sunmoon_waiting_description)
    }
    InstrumentStage(
        containerColor = Category.POSITION.color.container,
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val r = size.width * MOON_RADIUS
            val center = Offset(size.width / 2, size.height * MOON_CENTER_Y)
            drawCircle(colors.card, r, center, EMPTY_MOON_ALPHA)
            if (illumination != null && presence.value > 0f) {
                val litOnRight = MoonFace.litOnRight(illumination.waxing, southern)
                drawMoon(colors, center, r, illumination.fraction.toFloat(), litOnRight, southern, presence.value, lit)
            }
            drawCircle(colors.ink, r, center, style = Stroke(3.dp.toPx()))
        }
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FadingReading(
                value = percent?.toString(),
                unit = stringResource(R.string.sunmoon_unit_percent),
                style = typography.readingHex,
                unitStyle = typography.unitMedium,
            )
            FadingText(phase, typography.cardTitle, color = Category.POSITION.color.onContainerSecondary)
        }
    }
}

/**
 * 月相：先画整个暗面，再画亮面，亮面上有几个淡的环形山。亮面一边是半个圆周，另一边是明暗交界线——
 * 半个椭圆（[MoonFace.terminator]）。南半球看到的月面是倒过来的，环形山跟着转半圈。
 */
private fun DrawScope.drawMoon(
    colors: ToolboxColors,
    center: Offset,
    r: Float,
    fraction: Float,
    litOnRight: Boolean,
    southern: Boolean,
    alpha: Float,
    path: Path,
) {
    drawCircle(colors.inkFill, r, center, alpha)
    val side = if (litOnRight) 1f else -1f
    val terminator = MoonFace.terminator(fraction, litOnRight)
    path.rewind()
    for (i in 0..MOON_STEPS) {
        val dy = -r + 2f * r * i / MOON_STEPS
        val half = sqrt((r * r - dy * dy).coerceAtLeast(0f))
        if (i == 0) path.moveTo(center.x + side * half, center.y + dy) else path.lineTo(center.x + side * half, center.y + dy)
    }
    for (i in MOON_STEPS downTo 0) {
        val dy = -r + 2f * r * i / MOON_STEPS
        val half = sqrt((r * r - dy * dy).coerceAtLeast(0f))
        path.lineTo(center.x + terminator * half, center.y + dy)
    }
    path.close()
    drawPath(path, colors.card, alpha)
    val turn = if (southern) -1f else 1f
    clipPath(path) {
        for (i in CRATERS.indices step 3) {
            drawCircle(
                color = colors.inkFill,
                radius = CRATERS[i + 2] * r,
                center = Offset(center.x + turn * CRATERS[i] * r, center.y + turn * CRATERS[i + 1] * r),
                alpha = CRATER_ALPHA * alpha,
            )
        }
    }
}

private const val MOON_RADIUS = 0.288f
private const val MOON_CENTER_Y = 0.378f
private const val EMPTY_MOON_ALPHA = 0.42f
private const val MOON_STEPS = 60
private const val CRATER_ALPHA = 0.16f

/** 环形山：每三个数是一个的横、纵坐标和半径，月面半径为 1，北半球看到的样子。 */
private val CRATERS = floatArrayOf(
    0.10f, -0.45f, 0.26f,
    0.42f, -0.18f, 0.20f,
    -0.18f, -0.12f, 0.30f,
    0.55f, 0.22f, 0.13f,
    0.05f, 0.50f, 0.11f,
    0.35f, 0.55f, 0.07f,
    -0.30f, 0.38f, 0.16f,
)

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
