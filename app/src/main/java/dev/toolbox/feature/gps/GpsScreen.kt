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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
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
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** GPS 入口。签名固定，导航图直接调用。 */
@Composable
fun GpsRoute(nav: AppNavigator) {
    val vm = appViewModel { GpsViewModel(it.sources.gnssStatus, it.sources.location, options = it.options.of(ToolId.GPS)) }
    val state = vm.state.collectAsStateWhenSettled()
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

/** [GpsUiState] 里决定版式的部分。每次定位都变的读数不在里面，由写数字的控件自己读。 */
private data class GpsFrame(
    val gnssPresent: Boolean,
    val format: CoordinateFormat,
    val held: Boolean,
    val copied: Boolean,
    val located: Boolean,
    /** 坐标换算得出来，可以复制。UTM 覆盖不到南北极。 */
    val copyable: Boolean,
    /** Android 14 以前系统换算不出海平面高，只有椭球高。 */
    val onlyEllipsoid: Boolean,
    val lost: Boolean,
) {
    companion object {
        fun of(state: GpsUiState) = GpsFrame(
            gnssPresent = state.gnssPresent,
            format = state.format,
            held = state.held,
            copied = state.copied,
            located = state.fix != null,
            copyable = state.clipboardText() != null,
            onlyEllipsoid = state.fix != null && state.fix.mslAltitudeMeters == null && state.fix.altitudeMeters != null,
            lost = state.lost && !state.held,
        )
    }
}

private fun GpsUiState.clipboardText(): String? = fix?.let { CoordinateMath.clipboardText(it.latitude, it.longitude, format) }

/**
 * GPS 页面（无状态）。
 *
 * 「卫星天空图」和 GPS 要的硬件一样（卫星定位），所以本机没有卫星定位时一起不可用。
 */
@Composable
fun GpsScreen(
    state: State<GpsUiState>,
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
    val frame by rememberStructure(state) { GpsFrame.of(state.value) }
    val ready = frame.gnssPresent && permission.isReady
    ToolScaffold(
        title = stringResource(R.string.tool_gps),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.gps_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        held = frame.held,
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (frame.copied) R.string.gps_copied else R.string.gps_copy),
                        onClick = { state.value.clipboardText()?.let(onCopy) },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = ready && frame.copyable,
                        textKey = frame.copied,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (frame.held) R.string.gps_unlock else R.string.gps_lock),
                        onClick = onToggleHold,
                        enabled = ready && (frame.held || frame.located),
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
            !frame.gnssPresent -> GpsPanel.NO_GNSS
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
                        selectedIndex = frame.format.ordinal,
                        onSelect = { onSelectFormat(CoordinateFormat.entries[it]) },
                    )
                    GpsReadings(state, frame, ready, onSkyView)
                }
            }
        }
    }
}

/**
 * 坐标以外的读数，两格一排，常看的在前。还没定位时先空着，等久了写「—」，定位成功后一起出现。
 */
@Composable
private fun GpsReadings(state: State<GpsUiState>, frame: GpsFrame, ready: Boolean, onSkyView: () -> Unit) {
    val resources = LocalResources.current
    val meters = stringResource(R.string.gps_unit_meters)
    val speedUnit = stringResource(R.string.gps_unit_kmh)
    // 只有椭球高时照实写椭球高，下面不再重复
    val onlyEllipsoid = frame.onlyEllipsoid && ready
    val tiles = buildList<@Composable () -> Unit> {
        add {
            ReadingTile(
                label = stringResource(R.string.gps_accuracy),
                value = { state.fix(ready)?.accuracyMeters?.let(GpsFormat::accuracy)?.let { resources.getString(R.string.gps_plus_minus, it) } },
                unit = meters,
                sentence = if (ready && frame.lost) stringResource(R.string.gps_lost) else null,
            )
        }
        add {
            ReadingTile(
                label = stringResource(if (onlyEllipsoid) R.string.gps_altitude_ellipsoid else R.string.gps_altitude),
                value = { state.fix(ready)?.let { it.mslAltitudeMeters ?: it.altitudeMeters }?.let(GpsFormat::altitude) },
                unit = meters,
            )
        }
        add { ReadingTile(stringResource(R.string.gps_speed), { state.fix(ready)?.speedMetersPerSecond?.let(GpsFormat::kmh) }, speedUnit) }
        add {
            ReadingTile(
                label = stringResource(R.string.gps_satellites),
                // 定位以后写参与定位的颗数；报告 0 颗参与（模拟器、部分芯片不标记）或还没定位时写看得见的颗数
                value = {
                    val s = state.value
                    (s.usedSatellites?.takeIf { s.fix != null && it > 0 } ?: s.visibleSatellites)?.takeIf { ready }?.toString()
                },
                unit = null,
                onClick = onSkyView,
            )
        }
        add {
            // 慢到分不清是走动还是误差时，方向没有意义，不写朝哪边
            val octant by rememberStructure(state, ready) {
                state.fix(ready)?.takeIf { (it.speedMetersPerSecond ?: 0f) >= GpsFormat.MOVING_METERS_PER_SECOND }
                    ?.bearingDegrees?.let(GpsFormat::octant)
            }
            ReadingTile(
                label = stringResource(R.string.gps_bearing),
                // 方向是运动方向，速度恰为 0 时有的接收机仍给一个 0°，不显示
                value = { state.fix(ready)?.takeIf { it.speedMetersPerSecond != 0f }?.bearingDegrees?.let(GpsFormat::bearing) },
                unit = octant?.let { stringArrayResource(R.array.gps_headings)[it] },
            )
        }
        if (!onlyEllipsoid) {
            add { ReadingTile(stringResource(R.string.gps_altitude_ellipsoid), { state.fix(ready)?.altitudeMeters?.let(GpsFormat::altitude) }, meters) }
        }
        add {
            ReadingTile(
                label = stringResource(R.string.gps_altitude_accuracy),
                value = {
                    state.fix(ready)
                        ?.let { fix -> fix.mslAltitudeAccuracyMeters?.takeIf { fix.mslAltitudeMeters != null } ?: fix.verticalAccuracyMeters }
                        ?.let(GpsFormat::accuracy)
                        ?.let { resources.getString(R.string.gps_plus_minus, it) }
                },
                unit = meters,
            )
        }
        add {
            ReadingTile(
                label = stringResource(R.string.gps_speed_accuracy),
                value = {
                    state.fix(ready)?.speedAccuracyMetersPerSecond?.let(GpsFormat::kmh)?.let { resources.getString(R.string.gps_plus_minus, it) }
                },
                unit = speedUnit,
            )
        }
        add { ReadingTile(stringResource(R.string.gps_time_utc), { state.fix(ready)?.timeMillis?.let(GpsFormat::utcTime) }, unit = null) }
        add {
            ReadingTile(
                stringResource(R.string.gps_ttff),
                { state.fix(ready)?.let { state.value.firstFixNanos }?.let(GpsFormat::seconds) },
                stringResource(R.string.gps_unit_seconds),
            )
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
        tiles.chunked(2).forEach { row -> ReadingCardRow { row.forEach { it() } } }
    }
}

/** 能定位时最近一次的定位。 */
private fun State<GpsUiState>.fix(ready: Boolean): GnssLocation? = value.fix?.takeIf { ready }

/** 主读数区放什么。 */
private enum class GpsPanel { NO_GNSS, PROMPT, COORDINATES }

/**
 * 主读数区：地球，下面两行坐标。
 */
@Composable
private fun GlobePanel(state: State<GpsUiState>) {
    val container = Category.POSITION.color.container
    InstrumentPanel(containerColor = container) {
        PositionGlobe(
            place = { state.value.fix?.let { GlobePlace(it.latitude, it.longitude) } },
            backdrop = container,
            modifier = Modifier
                .fillMaxWidth()
                .height(GlobeHeight),
        )
        Coordinates(state)
    }
}

/** [Coordinates] 要写的内容。 */
private data class CoordinateText(val located: Boolean, val lines: CoordinateLines?, val format: CoordinateFormat, val visibleSatellites: Int)

/** 两行坐标。还没定位时这个位置写找到几颗卫星，高度不变；UTM 覆盖不到时是「—」。 */
@Composable
private fun Coordinates(state: State<GpsUiState>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val (fixed, lines, format, visible) = rememberStructure(state) {
        val s = state.value
        CoordinateText(s.fix != null, s.fix?.let { CoordinateMath.lines(it.latitude, it.longitude, s.format) }, s.format, s.visibleSatellites ?: 0)
    }.value
    val missing = stringResource(R.string.value_missing)
    val searching = when {
        visible > 0 -> stringResource(R.string.gps_found, visible.toString())
        rememberLongWait(!fixed) -> stringResource(R.string.gps_searching)
        else -> ""
    }
    val text = when {
        !fixed -> searching
        lines == null -> missing
        else -> lines.first + "\n" + lines.second
    }
    val swap = rememberValueSwap(if (fixed) format else searching.isEmpty(), fixed to text, waiting = text.isEmpty())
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
        GpsScreen(rememberUpdatedState(state), permission, {}, {}, {}, {}, {}, {})
    }
}

@Preview(name = "GPS · 已定位", widthDp = 390, heightDp = 1240)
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
