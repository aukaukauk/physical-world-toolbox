package dev.toolbox.feature.gps

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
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
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.Locale
import kotlin.math.roundToInt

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
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.held) R.string.gps_locked else R.string.gps_lock),
                        onClick = onToggleHold,
                        modifier = Modifier.fillMaxWidth(),
                        active = state.held,
                        activeContainerColor = category.container,
                        activeContentColor = colors.ink,
                        enabled = ready && (state.held || state.fix != null),
                    )
                },
                secondary = {
                    SecondaryActionButton(stringResource(R.string.gps_sky_view), onClick = onSkyView, enabled = state.gnssPresent)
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
                GpsPanel.COORDINATES -> CoordinatePanel(state)
            }
        }
        val fix = state.fix.takeIf { ready }
        val missing = stringResource(R.string.value_missing)
        // 定位状态：精度一格在信号丢失时换成「信号丢失」；参与 / 可见卫星数说明搜星进度
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.gps_accuracy),
                value = when {
                    fix != null && state.lost && !state.held -> stringResource(R.string.gps_lost)
                    else -> fix?.accuracyMeters?.let(GpsFormat::accuracy)?.let { stringResource(R.string.gps_plus_minus_meters, it) }
                        ?: missing
                },
                size = ReadingCardSize.Small,
                numeric = !(fix != null && state.lost && !state.held),
            )
            // 已经定位了却报告 0 颗参与（模拟器、部分芯片不标记）：不写颗数，免得自相矛盾
            val used = state.usedSatellites?.takeIf { ready && (it > 0 || fix == null) }
            val visible = state.visibleSatellites?.takeIf { ready }
            ReadingCard(
                label = stringResource(R.string.gps_satellites),
                value = if (used == null && visible == null) {
                    missing
                } else {
                    stringResource(R.string.gps_satellites_value, used?.toString() ?: missing, visible?.toString() ?: missing)
                },
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.gps_satellites_caption),
            )
            ReadingCard(
                label = stringResource(R.string.gps_ttff),
                value = state.firstFixNanos.takeIf { ready }?.let(GpsFormat::seconds)
                    ?.let { stringResource(R.string.gps_value_seconds, it) } ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        // 各格下面一行是系统给的精度估计；没有时留一行空白，卡片高度不变
        val blank = "\u00A0"
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.gps_speed),
                value = fix?.speedMetersPerSecond?.let { kmh(it) }?.let { stringResource(R.string.gps_value_kmh, it) } ?: missing,
                size = ReadingCardSize.Small,
                caption = fix?.speedAccuracyMetersPerSecond?.let { kmh(it) }?.let { stringResource(R.string.gps_plus_minus_kmh, it) } ?: blank,
            )
            // 航向是运动方向，速度恰为 0 时有的接收机仍给一个 0°，不显示
            val moving = fix != null && fix.speedMetersPerSecond != 0f
            val bearing = fix?.bearingDegrees?.takeIf { moving }
            ReadingCard(
                label = stringResource(R.string.gps_bearing),
                value = bearing?.let(GpsFormat::bearing) ?: missing,
                size = ReadingCardSize.Small,
                caption = fix?.bearingAccuracyDegrees?.takeIf { it.isFinite() && moving }?.roundToInt()
                    ?.let { stringResource(R.string.gps_plus_minus_degrees, it.toString()) } ?: blank,
            )
            ReadingCard(
                label = stringResource(R.string.gps_time_utc),
                value = fix?.timeMillis?.let(GpsFormat::utcTime) ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ReadingCardRow {
            val msl = fix?.mslAltitudeMeters
            ReadingCard(
                label = stringResource(R.string.gps_altitude_msl),
                value = msl?.let(GpsFormat::altitude)?.let { stringResource(R.string.gps_value_meters, it) } ?: missing,
                size = ReadingCardSize.Small,
                caption = when {
                    // 有椭球高却没有海平面高：老系统换算不了，写明原因
                    msl == null && fix?.altitudeMeters != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                        stringResource(R.string.gps_msl_needs_android14)
                    else -> fix?.mslAltitudeAccuracyMeters?.takeIf { msl != null }?.let(GpsFormat::accuracy)
                        ?.let { stringResource(R.string.gps_plus_minus_meters, it) } ?: blank
                },
            )
            ReadingCard(
                label = stringResource(R.string.gps_altitude_ellipsoid),
                value = fix?.altitudeMeters?.let(GpsFormat::altitude)?.let { stringResource(R.string.gps_value_meters, it) } ?: missing,
                size = ReadingCardSize.Small,
                caption = fix?.verticalAccuracyMeters?.let(GpsFormat::accuracy)
                    ?.let { stringResource(R.string.gps_plus_minus_meters, it) } ?: blank,
            )
        }
        val copyText = fix?.let { CoordinateMath.clipboardText(it.latitude, it.longitude, state.format) }
        ControlCard(description = stringResource(R.string.gps_format)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OptionGroup(
                    labels = listOf(
                        stringResource(R.string.gps_format_decimal),
                        stringResource(R.string.gps_format_dms),
                        stringResource(R.string.gps_format_utm),
                    ),
                    selectedIndex = state.format.ordinal,
                    onSelect = { onSelectFormat(CoordinateFormat.entries[it]) },
                    modifier = Modifier.weight(1f),
                )
                SmallPillButton(
                    text = stringResource(if (state.copied) R.string.gps_copied else R.string.gps_copy),
                    onClick = { copyText?.let(onCopy) },
                    modifier = Modifier.widthIn(min = CopyButtonMinWidth),
                    enabled = copyText != null,
                    containerColor = colors.track,
                )
            }
        }
    }
}

/** 「复制」「已复制」两种文字下按钮一样宽，旁边的格式选项不跟着动。 */
private val CopyButtonMinWidth = 78.dp

/** 主读数区放什么。 */
private enum class GpsPanel { NO_GNSS, PROMPT, COORDINATES }

/** 主读数区：只有两行坐标；还没定位、UTM 覆盖不到时是「—」。精度、卫星数在下面的读数卡里。 */
@Composable
private fun CoordinatePanel(state: GpsUiState) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    InstrumentPanel(containerColor = category.container) {
        val lines = state.fix?.let { CoordinateMath.lines(it.latitude, it.longitude, state.format) }
        val first = lines?.first ?: missing
        val second = lines?.second ?: missing
        val description = stringResource(R.string.gps_coordinates_description, first, second)
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        ) {
            NumericText(first, style = typography.readingCardLarge, color = colors.ink, modifier = Modifier.fillMaxWidth())
            NumericText(second, style = typography.readingCardLarge, color = colors.ink, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** m/s → km/h，一位小数。 */
private fun kmh(mps: Float): String? =
    if (mps.isFinite() && mps >= 0f) String.format(Locale.ROOT, "%.1f", mps * 3.6f) else null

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
