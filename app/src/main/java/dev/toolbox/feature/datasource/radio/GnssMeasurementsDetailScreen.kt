package dev.toolbox.feature.datasource.radio

import android.location.GnssMeasurement
import android.location.GnssStatus
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.source.gnss.AdrState
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.feature.datasource.StatusPanel
import dev.toolbox.feature.datasource.toolChips
import dev.toolbox.ui.color
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 卫星、频段、C/N0、伪距率、载波相位五列（稿里 52 / 44 px，后三列平分）。 */
private val GNSS_COLUMNS = listOf(
    TableColumn(0.8f, alignEnd = false),
    TableColumn(0.75f, alignEnd = false),
    TableColumn(1f, alignEnd = true),
    TableColumn(1.1f, alignEnd = true),
    TableColumn(0.95f, alignEnd = true),
)

/** GNSS 原始观测量页入口。 */
@Composable
internal fun GnssMeasurementsDetailRoute(nav: AppNavigator) {
    val vm = appViewModel(key = "gnss-measurements") {
        GnssMeasurementsDetailViewModel(
            it.sources.gnssMeasurements, it.catalog, it.hardware, records = { it.records }, appScope = it.appScope,
        )
    }
    // 页面展开完才收集，观测量回调也就那时才注册
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（观测量回调这时也注销了）
    StopRecordingWhenHidden(vm.recorder)
    val title = stringResource(DataSourceId.GNSS_MEASUREMENTS.title)
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    GnssMeasurementsDetailScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onTool = nav::openTool,
        onRecord = { vm.toggleRecording(title) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/**
 * GNSS 原始观测量页（v2 稿 DataGnss）：三格读数（每历元观测量、双频卫星、AGC L1）、按 C/N0 排序的观测量表、
 * 参照、录制和「卫星天空图」。
 *
 * 没有精确位置权限或系统定位关着时读数区换成权限提示；本机不提供原始观测量时说明原因（天空图照样能用，按钮还在）。
 *
 * 录制的是每个历元一行的摘要（条数、各星座条数、C/N0、载波相位、AGC，见 [GnssMeasurementsRecording]），
 * 不是 RINEX 观测文件。正在收到观测量时才能开始录。
 *
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun GnssMeasurementsDetailScreen(
    state: GnssMeasurementsDetailUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onTool: (ToolId) -> Unit,
    onRecord: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    val ready = state.present && permission.isReady
    ToolScaffold(
        title = stringResource(DataSourceId.GNSS_MEASUREMENTS.title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        bottomBar = if (ready) {
            {
                RadioActionBar(
                    recording = recording,
                    onRecord = onRecord,
                    onOpenRecord = onOpenRecord,
                    onDismissRecording = onDismissRecording,
                    enabled = state.status == GnssRawStatus.RUNNING,
                    tool = state.tool,
                    onTool = onTool,
                )
            }
        } else {
            null
        },
        sectionGap = ToolboxDimens.SectionGapCompact,
    ) {
        val blocked = stringResource(R.string.datasource_blocked_title)
        when {
            !state.present -> StatusPanel(blocked, stringResource(R.string.gnss_raw_absent))
            !permission.isReady -> PermissionPrompt(
                state = permission,
                rationale = stringResource(R.string.gnss_raw_rationale),
                onAction = onPermissionAction,
                containerColor = Category.POSITION.color.container,
            )
            state.status == GnssRawStatus.NOT_SUPPORTED -> StatusPanel(blocked, stringResource(R.string.gnss_raw_not_supported))
            state.status == GnssRawStatus.LOCATION_DISABLED ->
                StatusPanel(blocked, stringResource(R.string.permission_location_off))
            state.status == GnssRawStatus.NOT_ALLOWED -> StatusPanel(blocked, stringResource(R.string.gnss_raw_not_allowed))
            else -> {
                GnssTiles(state)
                GnssTable(state)
            }
        }
        NoteBar(
            stringResource(R.string.source_gnss_measurements_reference),
            label = stringResource(R.string.ui_note_reference),
        )
    }
}

@Composable
private fun GnssTiles(state: GnssMeasurementsDetailUiState) {
    val missing = stringResource(R.string.value_missing)
    val running = state.status == GnssRawStatus.RUNNING
    ReadingCardRow {
        ReadingCard(
            label = stringResource(R.string.gnss_raw_per_epoch),
            value = if (running) state.total.toString() else missing,
            dark = true,
        )
        ReadingCard(
            label = stringResource(R.string.gnss_raw_dual_frequency),
            value = if (running) state.dualFrequency.toString() else missing,
        )
        ReadingCard(
            label = stringResource(R.string.gnss_raw_agc),
            value = state.agcDb?.takeIf { running }?.let(::agcText) ?: missing,
        )
    }
}

@Composable
private fun adrText(adr: AdrState): String = stringResource(
    when (adr) {
        AdrState.VALID -> R.string.gnss_raw_adr_valid
        AdrState.RESET -> R.string.gnss_raw_adr_reset
        AdrState.CYCLE_SLIP -> R.string.gnss_raw_adr_cycle_slip
        AdrState.INVALID -> R.string.gnss_raw_adr_invalid
    },
)

/** 有效深字；重置、周跳是警示红（载波相位断了）；没有是次要色。 */
@Composable
private fun adrColor(adr: AdrState): Color = when (adr) {
    AdrState.VALID -> ToolboxTheme.colors.ink
    AdrState.RESET, AdrState.CYCLE_SLIP -> ToolboxTheme.colors.alert
    AdrState.INVALID -> ToolboxTheme.colors.inkSecondary
}

@Composable
private fun constellationName(type: Int): String = stringResource(
    when (type) {
        GnssStatus.CONSTELLATION_GPS -> R.string.gnss_raw_legend_gps
        GnssStatus.CONSTELLATION_BEIDOU -> R.string.gnss_raw_legend_beidou
        GnssStatus.CONSTELLATION_GALILEO -> R.string.gnss_raw_legend_galileo
        GnssStatus.CONSTELLATION_GLONASS -> R.string.gnss_raw_legend_glonass
        GnssStatus.CONSTELLATION_QZSS -> R.string.gnss_raw_legend_qzss
        GnssStatus.CONSTELLATION_IRNSS -> R.string.gnss_raw_legend_irnss
        else -> R.string.gnss_raw_legend_sbas
    },
)

@Composable
private fun GnssTable(state: GnssMeasurementsDetailUiState) {
    val headers = listOf(
        stringResource(R.string.gnss_raw_col_satellite),
        stringResource(R.string.gnss_raw_col_band),
        stringResource(R.string.gnss_raw_col_cn0),
        stringResource(R.string.gnss_raw_col_rate),
        stringResource(R.string.gnss_raw_col_phase),
    )
    val emptyText = when {
        state.rows.isNotEmpty() -> null
        state.status == GnssRawStatus.RUNNING -> stringResource(R.string.gnss_raw_empty)
        else -> stringResource(R.string.gnss_raw_starting)
    }
    val footer = if (state.rows.isEmpty()) {
        null
    } else {
        val head = stringResource(R.string.gnss_raw_footer, state.rows.size, state.total)
        if (state.constellations.isEmpty()) {
            head
        } else {
            val legend = state.constellations.map { constellationName(it) }
                .joinToString(stringResource(R.string.gnss_raw_legend_separator))
            stringResource(R.string.gnss_raw_footer_legend, head, legend)
        }
    }
    SignalTable(GNSS_COLUMNS, headers, footer, emptyText) {
        state.rows.forEach { row ->
            // 键是星座 + 编号 + 频段：重新排序时行跟着这一条观测量走
            key(row.key) {
                val adr = adrText(row.adr)
                TableRow(GNSS_COLUMNS, rowDescription(headers, listOf(row.satellite, row.band, row.cn0, row.rate, adr))) { i ->
                    when (i) {
                        0 -> NumberCell(row.satellite)
                        1 -> TagCell(row.band)
                        2 -> NumberCell(row.cn0)
                        3 -> NumberCell(row.rate)
                        else -> SmallCell(adr, color = adrColor(row.adr))
                    }
                }
            }
        }
    }
}

// ── 预览 ──

private val previewTool = toolChips(listOf(ToolCatalog[ToolId.SKY_VIEW])) { true }.first()

private const val MHZ = 1e6

private fun previewSnapshot(): GnssMeasurementSnapshot {
    val gps = GnssStatus.CONSTELLATION_GPS
    val bds = GnssStatus.CONSTELLATION_BEIDOU
    val gal = GnssStatus.CONSTELLATION_GALILEO
    val glo = GnssStatus.CONSTELLATION_GLONASS
    val ok = GnssMeasurement.ADR_STATE_VALID
    val slip = GnssMeasurement.ADR_STATE_VALID or GnssMeasurement.ADR_STATE_CYCLE_SLIP
    val observations = listOf(
        GnssObservation(gps, 12, 1575.42 * MHZ, 46.1, -312.4, ok, agcDb = -2.1),
        GnssObservation(gps, 12, 1176.45 * MHZ, 44.8, -312.4, ok),
        GnssObservation(bds, 23, 1561.098 * MHZ, 44.2, 188.9, ok),
        GnssObservation(gal, 7, 1575.42 * MHZ, 43.5, 501.2, ok),
        GnssObservation(gps, 25, 1575.42 * MHZ, 42.9, -64.7, ok, agcDb = -2.1),
        GnssObservation(bds, 36, 1176.45 * MHZ, 41.6, 277.3, 0),
        GnssObservation(gal, 7, 1176.45 * MHZ, 41.0, 501.2, ok),
        GnssObservation(gps, 5, 1575.42 * MHZ, 38.4, 642.8, ok),
        GnssObservation(glo, 9, 1602.5625 * MHZ, 35.7, -420.6, 0),
        GnssObservation(bds, 11, 1561.098 * MHZ, 29.3, 95.1, slip),
        GnssObservation(gps, 29, 1575.42 * MHZ, 24.0, 12.0, 0),
    )
    return GnssMeasurementSnapshot(GnssRawStatus.RUNNING, observations, emptyList(), 0L)
}

@Composable
private fun GnssPreview(
    state: GnssMeasurementsDetailUiState,
    status: PermissionStatus = PermissionStatus.Granted,
    locationEnabled: Boolean = true,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        GnssMeasurementsDetailScreen(
            state = state.copy(tool = previewTool),
            permission = PermissionUiState(AppPermission.LOCATION_PRECISE, status, locationEnabled),
            onPermissionAction = {},
            onBack = {},
            onTool = {},
            onRecord = {},
            recording = recording,
        )
    }
}

@Preview(name = "数据源 · GNSS 原始观测量", widthDp = 390, heightDp = 950)
@Composable
private fun GnssRunningPreview() =
    GnssPreview(gnssMeasurementsDetailState(GnssMeasurementsDetailUiState(), previewSnapshot()))

@Preview(name = "数据源 · GNSS 原始观测量（窄屏大字、录制中）", widthDp = 360, heightDp = 1400, fontScale = 1.3f)
@Composable
private fun GnssLargeFontPreview() = GnssPreview(
    gnssMeasurementsDetailState(GnssMeasurementsDetailUiState(), previewSnapshot()),
    recording = RecorderState.Recording("p", 61_000_000_000, 61, 7_168),
)

@Preview(name = "数据源 · GNSS 原始观测量（等待历元）", widthDp = 390, heightDp = 800)
@Composable
private fun GnssStartingPreview() = GnssPreview(GnssMeasurementsDetailUiState(status = GnssRawStatus.STARTING))

@Preview(name = "数据源 · GNSS 原始观测量（本机不支持）", widthDp = 390, heightDp = 800)
@Composable
private fun GnssUnsupportedPreview() = GnssPreview(GnssMeasurementsDetailUiState(status = GnssRawStatus.NOT_SUPPORTED))

@Preview(name = "数据源 · GNSS 原始观测量（定位关着）", widthDp = 390, heightDp = 800)
@Composable
private fun GnssLocationOffPreview() = GnssPreview(GnssMeasurementsDetailUiState(), locationEnabled = false)
