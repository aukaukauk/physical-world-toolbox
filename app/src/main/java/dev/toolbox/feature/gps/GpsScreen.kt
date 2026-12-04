package dev.toolbox.feature.gps

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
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
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxDurations
import dev.toolbox.ui.theme.ToolboxEasing
import dev.toolbox.ui.theme.ToolboxMotion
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
@OptIn(ExperimentalLayoutApi::class)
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
        ReadingCardRow {
            val msl = fix?.mslAltitudeMeters
            val altitude = msl ?: fix?.altitudeMeters
            ReadingCard(
                label = stringResource(R.string.gps_altitude),
                value = altitude?.let(GpsFormat::altitude)?.let { stringResource(R.string.gps_value_meters, it) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
                caption = when {
                    msl != null -> stringResource(R.string.gps_altitude_msl)
                    altitude != null -> stringResource(R.string.gps_altitude_ellipsoid)
                    else -> null
                },
            )
            ReadingCard(
                label = stringResource(R.string.gps_speed),
                value = fix?.speedMetersPerSecond?.let { kmh(it) }?.let { stringResource(R.string.gps_value_kmh, it) } ?: missing,
                size = ReadingCardSize.Small,
            )
            // 航向是运动方向，速度恰为 0 时有的接收机仍给一个 0°，不显示
            val bearing = fix?.bearingDegrees?.takeUnless { fix.speedMetersPerSecond == 0f }
            ReadingCard(
                label = stringResource(R.string.gps_bearing),
                value = bearing?.let(GpsFormat::bearing) ?: missing,
                size = ReadingCardSize.Small,
                caption = if (bearing != null) stringResource(R.string.gps_bearing_caption) else null,
            )
        }
        val copyText = fix?.let { CoordinateMath.clipboardText(it.latitude, it.longitude, state.format) }
        ControlCard(
            title = stringResource(R.string.gps_format),
            trailing = {
                SmallPillButton(
                    text = stringResource(if (state.copied) R.string.gps_copied else R.string.gps_copy),
                    onClick = { copyText?.let(onCopy) },
                    enabled = copyText != null,
                    containerColor = colors.track,
                )
            },
        ) {
            OptionGroup(
                labels = listOf(
                    stringResource(R.string.gps_format_decimal),
                    stringResource(R.string.gps_format_dms),
                    stringResource(R.string.gps_format_utm),
                ),
                selectedIndex = state.format.ordinal,
                onSelect = { onSelectFormat(CoordinateFormat.entries[it]) },
            )
        }
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.gps_time_utc),
                value = fix?.timeMillis?.let(GpsFormat::utcTime) ?: missing,
                size = ReadingCardSize.Compact,
            )
            ReadingCard(
                label = stringResource(R.string.gps_source),
                value = if (fix != null) stringResource(R.string.gps_source_gnss) else missing,
                size = ReadingCardSize.Compact,
            )
            ReadingCard(
                label = stringResource(R.string.gps_ttff),
                value = state.firstFixNanos.takeIf { ready }?.let(GpsFormat::seconds)
                    ?.let { stringResource(R.string.gps_value_seconds, it) } ?: missing,
                size = ReadingCardSize.Compact,
            )
        }
        KeyValueGrid(details(fix, state.visibleSatellites.takeIf { ready }))
        NoteBar(text = stringResource(R.string.gps_reference), label = stringResource(R.string.ui_note_reference))
    }
}

/** 主读数区放什么。 */
private enum class GpsPanel { NO_GNSS, PROMPT, COORDINATES }

/** 主读数区：精度标签、两行坐标、定位状态。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CoordinatePanel(state: GpsUiState) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val fix = state.fix
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            val accuracy = fix?.accuracyMeters?.let(GpsFormat::accuracy)
            StatusChip(
                when {
                    state.held -> stringResource(R.string.gps_chip_held)
                    fix == null -> stringResource(R.string.gps_chip_locating)
                    state.lost -> stringResource(R.string.gps_chip_lost)
                    accuracy != null -> stringResource(R.string.gps_chip_accuracy, accuracy)
                    else -> stringResource(R.string.gps_chip_locating)
                },
            )
        }
        val lines = fix?.let { CoordinateMath.lines(it.latitude, it.longitude, state.format) }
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
        val utmMissing = fix != null && lines == null && state.format == CoordinateFormat.UTM
        Text(
            text = when {
                utmMissing -> stringResource(R.string.gps_utm_out_of_range)
                state.held -> stringResource(R.string.gps_status_held)
                fix == null -> searchingText(state)
                state.lost -> stringResource(R.string.gps_status_lost, state.lostSeconds)
                else -> fixText(state)
            },
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

@Composable
private fun searchingText(state: GpsUiState): String {
    val waited = state.waitedSeconds.roundToInt().toString()
    val visible = state.visibleSatellites
    return if (visible != null) {
        stringResource(R.string.gps_status_searching, waited, visible)
    } else {
        stringResource(R.string.gps_status_searching_plain, waited)
    }
}

@Composable
private fun fixText(state: GpsUiState): String {
    // 已经定位了却报告 0 颗参与（模拟器、部分芯片不标记）：不写颗数，免得自相矛盾
    val used = state.usedSatellites?.takeIf { it > 0 }
    return when {
        state.hasAltitude && used != null -> stringResource(R.string.gps_status_3d, used)
        state.hasAltitude -> stringResource(R.string.gps_status_3d_plain)
        used != null -> stringResource(R.string.gps_status_2d, used)
        else -> stringResource(R.string.gps_status_2d_plain)
    }
}

/** 卡片里放不下的其余读数：两种海拔、各项精度、可见卫星数。 */
@Composable
private fun details(fix: GnssLocation?, visible: Int?): List<KeyValue> {
    val missing = stringResource(R.string.value_missing)
    fun meters(v: Double?) = v?.let(GpsFormat::altitude)
    val msl = fix?.mslAltitudeMeters?.let { meters(it) }
    return listOf(
        KeyValue(
            stringResource(R.string.gps_detail_ellipsoid),
            meters(fix?.altitudeMeters)?.let { stringResource(R.string.gps_value_meters, it) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.gps_detail_msl),
            when {
                msl != null -> stringResource(R.string.gps_value_meters, msl)
                // 有椭球高却没有海平面高：老系统换算不了，写明原因
                fix?.altitudeMeters != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                    stringResource(R.string.gps_msl_needs_android14)
                else -> missing
            },
        ),
        KeyValue(
            stringResource(R.string.gps_detail_vertical_accuracy),
            fix?.verticalAccuracyMeters?.let(GpsFormat::accuracy)?.let { stringResource(R.string.gps_plus_minus_meters, it) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.gps_detail_speed_accuracy),
            fix?.speedAccuracyMetersPerSecond?.let { kmh(it) }?.let { stringResource(R.string.gps_plus_minus_kmh, it) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.gps_detail_bearing_accuracy),
            fix?.bearingAccuracyDegrees?.takeIf { it.isFinite() && fix.speedMetersPerSecond != 0f }?.roundToInt()
                ?.let { stringResource(R.string.gps_plus_minus_degrees, it.toString()) } ?: missing,
        ),
        KeyValue(stringResource(R.string.gps_detail_visible), visible?.toString() ?: missing),
    )
}

/** m/s → km/h，一位小数。 */
private fun kmh(mps: Float): String? =
    if (mps.isFinite() && mps >= 0f) String.format(Locale.ROOT, "%.1f", mps * 3.6f) else null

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
        label = "gps-panel",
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

@Preview(name = "GPS · 已定位", widthDp = 390, heightDp = 1200)
@Composable
private fun GpsFixPreview() = GpsPreview(GpsUiState(fix = previewFix, usedSatellites = 18, visibleSatellites = 26, firstFixNanos = 4_200_000_000L))

@Preview(name = "GPS · 度分秒 · 360 dp 大字", widthDp = 360, heightDp = 1400, fontScale = 1.3f)
@Composable
private fun GpsDmsPreview() = GpsPreview(
    GpsUiState(fix = previewFix.copy(mslAltitudeMeters = null), usedSatellites = 9, format = CoordinateFormat.DMS, copied = true),
)

@Preview(name = "GPS · UTM · 已锁定", widthDp = 390, heightDp = 1200)
@Composable
private fun GpsUtmPreview() = GpsPreview(GpsUiState(fix = previewFix, usedSatellites = 18, format = CoordinateFormat.UTM, held = true))

@Preview(name = "GPS · 搜索中", widthDp = 390, heightDp = 1200)
@Composable
private fun GpsSearchingPreview() = GpsPreview(GpsUiState(waitedSeconds = 12.0, visibleSatellites = 4))

@Preview(name = "GPS · 只有大致位置", widthDp = 390, heightDp = 1200)
@Composable
private fun GpsApproximatePreview() = GpsPreview(
    GpsUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.ApproximateOnly(canUpgrade = true)),
)

@Preview(name = "GPS · 定位关闭", widthDp = 390, heightDp = 1200)
@Composable
private fun GpsLocationOffPreview() = GpsPreview(
    GpsUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted, locationEnabled = false),
)
