package dev.toolbox.feature.gps

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.location.GnssLocation
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingList
import dev.toolbox.ui.components.ReadingListMore
import dev.toolbox.ui.components.ReadingRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** GPS 入口。签名固定，导航图直接调用。 */
@Composable
fun GpsRoute(nav: AppNavigator) {
    val vm = appViewModel { GpsViewModel(it.sources.gnssStatus, it.sources.location) }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    val context = LocalContext.current
    val clipLabel = stringResource(R.string.gps_copy_label)
    GpsScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onSelectFormat = vm::selectFormat,
        onCopy = { text ->
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(clipLabel, text))
            vm.onCopied()
        },
        onToggleHold = vm::toggleHold,
        onSkyView = { nav.openTool(ToolId.SKY_VIEW) },
    )
}

/**
 * GPS 页面（无状态）。
 *
 * 「卫星天空图」和 GPS 要的硬件一样（卫星定位），所以本机没有卫星定位时一起不可用。
 */
@Composable
fun GpsScreen(
    state: GpsUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onSelectFormat: (CoordinateFormat) -> Unit,
    onCopy: (String) -> Unit,
    onToggleHold: () -> Unit,
    onSkyView: () -> Unit,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val ready = state.gnssPresent && permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_gps),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.gps_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            val copyText = state.fix?.takeIf { ready }?.let { CoordinateMath.clipboardText(it.latitude, it.longitude, state.format) }
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.copied) R.string.gps_copied else R.string.gps_copy),
                        onClick = { copyText?.let(onCopy) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = copyText != null,
                        textKey = state.copied,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (state.held) R.string.gps_unlock else R.string.gps_lock),
                        onClick = onToggleHold,
                        enabled = ready && (state.held || state.fix != null),
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.gps_info_title),
                closeContentDescription = stringResource(R.string.gps_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.gps_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.gps_reference)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.gps_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.gps_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.gps_info_failure)),
                ),
            )
        },
    ) {
        // 没有硬件 / 权限提示 / 坐标之间换：新的盖在旧的上面淡入，高度平滑过渡；只按种类换，每秒的定位不触发。
        // 权限提示带着当时的权限状态，退场的那一份照旧画退场前的样子
        val panel = when {
            !state.gnssPresent -> GpsPanel.NO_GNSS
            !permission.isReady -> GpsPanel.PROMPT
            else -> GpsPanel.COORDINATES
        }
        Column {
            PanelSwap(target = panel to permission, key = { it.first }) { (shown, shownPermission) ->
                when (shown) {
                    GpsPanel.NO_GNSS -> InstrumentPanel(containerColor = category.container) {
                        Text(stringResource(R.string.gps_no_gnss), style = ToolboxTheme.typography.cardTitle, color = colors.ink)
                    }
                    GpsPanel.PROMPT -> PermissionPrompt(
                        state = shownPermission,
                        rationale = stringResource(R.string.gps_rationale),
                        onAction = onPermissionAction,
                        containerColor = category.container,
                    )
                    GpsPanel.COORDINATES -> GlobePanel(state)
                }
            }
            // 不能定位时只留上面的原因，能定位了再展开
            ExpandingBelow(visible = ready, gap = ToolboxDimens.SectionGapCompact) {
                Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                    SegmentedToggle(
                        labels = listOf(
                            stringResource(R.string.gps_format_decimal),
                            stringResource(R.string.gps_format_dms),
                            stringResource(R.string.gps_format_utm),
                        ),
                        selectedIndex = state.format.ordinal,
                        onSelect = { onSelectFormat(CoordinateFormat.entries[it]) },
                    )
                    GpsReadings(state, ready, onSkyView)
                }
            }
        }
    }
}

/**
 * 常看的四项：精度、海拔、速度、卫星；其余收在「更多」里。还没定位时都空着，一起出现；定位成功但系统没给的写「—」。
 */
@Composable
private fun GpsReadings(state: GpsUiState, ready: Boolean, onSkyView: () -> Unit) {
    val fix = state.fix.takeIf { ready }
    val missing = stringResource(R.string.value_missing)
    val absent = if (fix == null) "" else missing
    val meters = stringResource(R.string.gps_unit_meters)
    val speedUnit = stringResource(R.string.gps_unit_kmh)
    val plusMinus: @Composable (String?) -> String = { it?.let { v -> stringResource(R.string.gps_plus_minus, v) } ?: absent }
    ReadingList {
        val lost = fix != null && state.lost && !state.held
        val accuracy = fix?.accuracyMeters?.let(GpsFormat::accuracy)
        ReadingRow(
            label = stringResource(R.string.gps_accuracy),
            value = if (lost) stringResource(R.string.gps_lost) else plusMinus(accuracy),
            unit = meters.takeIf { accuracy != null },
            numeric = !lost,
            valueKind = if (lost) null else accuracy != null,
            first = true,
        )
        // Android 14 以前系统换算不出海平面高，只有椭球高：照实写椭球高
        val onlyEllipsoid = fix != null && fix.mslAltitudeMeters == null && fix.altitudeMeters != null
        val altitude = (fix?.mslAltitudeMeters ?: fix?.altitudeMeters)?.let(GpsFormat::altitude)
        ReadingRow(
            label = stringResource(if (onlyEllipsoid) R.string.gps_altitude_ellipsoid else R.string.gps_altitude),
            value = altitude ?: absent,
            unit = meters.takeIf { altitude != null },
            valueKind = if (fix == null) null else altitude != null,
        )
        val speed = fix?.speedMetersPerSecond?.let(GpsFormat::kmh)
        // 慢到分不清是走动还是误差时，方向没有意义
        val heading = fix?.bearingDegrees?.takeIf { (fix.speedMetersPerSecond ?: 0f) >= GpsFormat.MOVING_METERS_PER_SECOND }
            ?.let(GpsFormat::octant)?.let { stringArrayResource(R.array.gps_headings)[it] }
        ReadingRow(
            label = stringResource(R.string.gps_speed),
            value = speed ?: absent,
            unit = if (speed == null) null else listOfNotNull(speedUnit, heading).joinToString(" "),
            valueKind = if (fix == null) null else speed != null,
        )
        // 定位以后写参与定位的颗数；报告 0 颗参与（模拟器、部分芯片不标记）或还没定位时写看得见的颗数
        val satellites = (state.usedSatellites?.takeIf { fix != null && it > 0 } ?: state.visibleSatellites)?.takeIf { ready }
        ReadingRow(
            label = stringResource(R.string.gps_satellites),
            value = satellites?.toString() ?: absent,
            unit = stringResource(R.string.gps_unit_satellites).takeIf { satellites != null },
            valueKind = satellites != null,
            onClick = onSkyView,
        )
        var more by rememberSaveable { mutableStateOf(false) }
        ReadingListMore(
            label = stringResource(R.string.gps_more),
            stateText = stringResource(if (more) R.string.gps_more_open else R.string.gps_more_closed),
            expanded = more,
            onToggle = { more = !more },
        ) {
            // 方向是运动方向，速度恰为 0 时有的接收机仍给一个 0°，不显示
            val bearing = fix?.bearingDegrees?.takeIf { fix.speedMetersPerSecond != 0f }?.let(GpsFormat::bearing)
            ReadingRow(stringResource(R.string.gps_bearing), bearing ?: absent, valueKind = if (fix == null) null else bearing != null)
            if (!onlyEllipsoid) {
                val ellipsoid = fix?.altitudeMeters?.let(GpsFormat::altitude)
                ReadingRow(
                    stringResource(R.string.gps_altitude_ellipsoid),
                    ellipsoid ?: absent,
                    unit = meters.takeIf { ellipsoid != null },
                    valueKind = if (fix == null) null else ellipsoid != null,
                )
            }
            val vertical = (fix?.mslAltitudeAccuracyMeters?.takeIf { fix.mslAltitudeMeters != null } ?: fix?.verticalAccuracyMeters)
                ?.let(GpsFormat::accuracy)
            ReadingRow(
                stringResource(R.string.gps_altitude_accuracy),
                plusMinus(vertical),
                unit = meters.takeIf { vertical != null },
                valueKind = if (fix == null) null else vertical != null,
            )
            val speedAccuracy = fix?.speedAccuracyMetersPerSecond?.let(GpsFormat::kmh)
            ReadingRow(
                stringResource(R.string.gps_speed_accuracy),
                plusMinus(speedAccuracy),
                unit = speedUnit.takeIf { speedAccuracy != null },
                valueKind = if (fix == null) null else speedAccuracy != null,
            )
            val time = fix?.timeMillis?.let(GpsFormat::utcTime)
            ReadingRow(stringResource(R.string.gps_time_utc), time ?: absent, valueKind = if (fix == null) null else time != null)
            val first = state.firstFixNanos?.takeIf { fix != null }?.let(GpsFormat::seconds)
            ReadingRow(
                stringResource(R.string.gps_ttff),
                first ?: absent,
                unit = stringResource(R.string.gps_unit_seconds).takeIf { first != null },
                valueKind = if (fix == null) null else first != null,
            )
        }
    }
}

/** 主读数区放什么。 */
private enum class GpsPanel { NO_GNSS, PROMPT, COORDINATES }

/**
 * 主读数区：地球，下面两行坐标。还没定位时坐标的位置写找到几颗卫星，高度不变；UTM 覆盖不到时是「—」。
 */
@Composable
private fun GlobePanel(state: GpsUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val fix = state.fix
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(containerColor = Category.POSITION.color.container) {
        PositionGlobe(
            place = remember(fix?.latitude, fix?.longitude) { fix?.let { GlobePlace(it.latitude, it.longitude) } },
            modifier = Modifier
                .fillMaxWidth()
                .height(GlobeHeight),
        )
        val visible = state.visibleSatellites ?: 0
        val searching = when {
            visible > 0 -> stringResource(R.string.gps_found, visible.toString())
            rememberLongWait(fix == null) -> stringResource(R.string.gps_searching)
            else -> ""
        }
        val lines = fix?.let { CoordinateMath.lines(it.latitude, it.longitude, state.format) }
        val text = when {
            fix == null -> searching
            lines == null -> missing
            else -> lines.first + "\n" + lines.second
        }
        val swap = rememberValueSwap(if (fix == null) searching.isEmpty() else state.format, (fix != null) to text)
        val (located, shown) = swap.shown
        val style = typography.readingStepper.copy(fontSize = CoordinateSize)
        val spoken = if (lines != null) stringResource(R.string.gps_coordinates_description, lines.first, lines.second) else text
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(with(LocalDensity.current) { (CoordinateSize * COORDINATE_LINES).toDp() })
                .clearAndSetSemantics { contentDescription = spoken }
                .graphicsLayer { alpha = swap.alpha() },
        ) {
            if (located) {
                // 两行一起缩放，字号总是一样
                Text(
                    shown,
                    style = style,
                    color = colors.ink,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    softWrap = false,
                    autoSize = remember { TextAutoSize.StepBased(CoordinateMinSize, CoordinateSize, 1.sp) },
                )
            } else {
                Text(shown, style = typography.cardTitle, color = colors.ink, textAlign = TextAlign.Center)
            }
        }
    }
}

private val GlobeHeight = 220.dp
private val CoordinateSize = 34.sp
private val CoordinateMinSize = 14.sp

/** 坐标区的高度是字号的几倍：正好两行。 */
private const val COORDINATE_LINES = 2.3f

// ── 预览 ──

private val previewFix = GnssLocation(
    latitude = 39.909187, longitude = 116.397451, accuracyMeters = 3.2f,
    altitudeMeters = 52.4, verticalAccuracyMeters = 4.8f, mslAltitudeMeters = 44.1, mslAltitudeAccuracyMeters = 5.6f,
    speedMetersPerSecond = 1.3f, speedAccuracyMetersPerSecond = 0.4f, bearingDegrees = 87f, bearingAccuracyDegrees = 12f,
    provider = "gps", timeMillis = 1_764_770_040_000L, timestampNanos = 0L,
)

private val granted = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

@Composable
private fun GpsPreview(state: GpsUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        GpsScreen(state, permission, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "GPS · 已定位", widthDp = 390, heightDp = 844)
@Composable
private fun GpsFixPreview() = GpsPreview(GpsUiState(fix = previewFix, usedSatellites = 18, visibleSatellites = 26, firstFixNanos = 4_200_000_000L))

@Preview(name = "GPS · 度分秒 · 360 dp 大字", widthDp = 360, heightDp = 1100, fontScale = 1.3f)
@Composable
private fun GpsDmsPreview() = GpsPreview(
    GpsUiState(fix = previewFix.copy(mslAltitudeMeters = null), usedSatellites = 9, format = CoordinateFormat.DMS, copied = true),
)

@Preview(name = "GPS · 南半球 · 度分秒", widthDp = 390, heightDp = 844)
@Composable
private fun GpsSouthPreview() = GpsPreview(
    GpsUiState(
        fix = previewFix.copy(latitude = -33.856784, longitude = 151.215297, speedMetersPerSecond = 0.1f),
        usedSatellites = 11,
        format = CoordinateFormat.DMS,
    ),
)

@Preview(name = "GPS · 美洲", widthDp = 390, heightDp = 844)
@Composable
private fun GpsAmericasPreview() = GpsPreview(
    GpsUiState(fix = previewFix.copy(latitude = 40.689249, longitude = -74.0445), usedSatellites = 14),
)

@Preview(name = "GPS · 欧洲", widthDp = 390, heightDp = 844)
@Composable
private fun GpsEuropePreview() = GpsPreview(
    GpsUiState(fix = previewFix.copy(latitude = 48.85837, longitude = 2.294481), usedSatellites = 14),
)

@Preview(name = "GPS · UTM · 已锁定", widthDp = 390, heightDp = 844)
@Composable
private fun GpsUtmPreview() = GpsPreview(GpsUiState(fix = previewFix, usedSatellites = 18, format = CoordinateFormat.UTM, held = true))

@Preview(name = "GPS · 搜索中", widthDp = 390, heightDp = 844)
@Composable
private fun GpsSearchingPreview() = GpsPreview(GpsUiState(usedSatellites = 0, visibleSatellites = 4))

@Preview(name = "GPS · 信号丢失", widthDp = 390, heightDp = 844)
@Composable
private fun GpsLostPreview() = GpsPreview(GpsUiState(fix = previewFix, lostSeconds = 14, usedSatellites = 0, visibleSatellites = 3))

@Preview(name = "GPS · 没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun GpsNoGnssPreview() = GpsPreview(GpsUiState(gnssPresent = false))

@Preview(name = "GPS · 只有大致位置", widthDp = 390, heightDp = 844)
@Composable
private fun GpsApproximatePreview() = GpsPreview(
    GpsUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.ApproximateOnly(canUpgrade = true)),
)

@Preview(name = "GPS · 定位关闭", widthDp = 390, heightDp = 844)
@Composable
private fun GpsLocationOffPreview() = GpsPreview(
    GpsUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted, locationEnabled = false),
)
