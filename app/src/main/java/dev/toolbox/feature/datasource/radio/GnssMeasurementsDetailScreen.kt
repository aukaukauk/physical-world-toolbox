package dev.toolbox.feature.datasource.radio

import android.content.Context
import android.content.pm.PackageManager
import android.location.GnssMeasurement
import android.location.GnssStatus
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import dev.toolbox.core.record.RecordFormat
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.record.isActive
import dev.toolbox.core.source.gnss.AdrState
import dev.toolbox.core.source.gnss.GnssMeasurementSnapshot
import dev.toolbox.core.source.gnss.GnssObservation
import dev.toolbox.core.source.gnss.GnssRawStatus
import dev.toolbox.core.source.gnss.RinexStats
import dev.toolbox.feature.datasource.StatusPanel
import dev.toolbox.feature.datasource.ToolChip
import dev.toolbox.feature.datasource.toolChips
import dev.toolbox.ui.color
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.RecordButton
import dev.toolbox.ui.components.RecordingStatus
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/**
 * 卫星、频段、C/N0、伪距、伪距率、载波相位六列。稿里是五列（52 / 44 px，后三列平分）；
 * 伪距（千米取整，五位数）插在 C/N0 后面，各列按比例收窄一点。
 */
private val GNSS_COLUMNS = listOf(
    TableColumn(0.75f, alignEnd = false),
    TableColumn(0.7f, alignEnd = false),
    TableColumn(0.85f, alignEnd = true),
    TableColumn(1f, alignEnd = true),
    TableColumn(1.05f, alignEnd = true),
    TableColumn(0.85f, alignEnd = true),
)

/** GNSS 原始观测量页入口。 */
@Composable
internal fun GnssMeasurementsDetailRoute(nav: AppNavigator) {
    val context = LocalContext.current
    val appVersion = remember(context) { appVersionName(context) }
    val vm = appViewModel(key = "gnss-measurements") {
        GnssMeasurementsDetailViewModel(
            it.sources.gnssMeasurements, it.catalog, it.hardware, records = { it.records }, appScope = it.appScope,
            appVersion = appVersion,
        )
    }
    // 页面展开完才收集，观测量回调也就那时才注册
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val rinex by vm.rinexStats.collectAsStateWithLifecycle()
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
        rinex = rinex,
    )
}

/** 应用的版本名，写进 RINEX 头部的程序名后面。取不到时为空。 */
private fun appVersionName(context: Context): String = try {
    val pm = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.packageName, 0)
    }
    info.versionName.orEmpty()
} catch (_: PackageManager.NameNotFoundException) {
    ""
}

/**
 * GNSS 原始观测量页（v2 稿 DataGnss）：三格读数（每历元观测量、双频卫星、AGC L1）、按 C/N0 排序的观测量表、
 * 参照、录制和「卫星天空图」。
 *
 * 没有精确位置权限或系统定位关着时读数区换成权限提示；本机不提供原始观测量时说明原因（天空图照样能用，按钮还在）。
 *
 * 录制（按钮「记录 RINEX」）同时写两样：每个历元一行的摘要 CSV（条数、各星座条数、C/N0、载波相位、AGC，
 * 见 [GnssMeasurementsRecording]），和作为记录附件的 RINEX 3.05 观测文件（[GnssMeasurementsRinex]）。
 * 正在收到观测量时才能开始录。表格下面一条写 RINEX 的进度，再下面一条说明 RINEX 里有什么。
 *
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 * @param rinex RINEX 写到现在的统计（`vm.rinexStats`）；还没录过为 null。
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
    rinex: RinexStats? = null,
) {
    val ready = state.present && permission.isReady
    ToolScaffold(
        title = stringResource(DataSourceId.GNSS_MEASUREMENTS.title),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        bottomBar = if (ready) {
            {
                GnssActionBar(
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
                RinexStatus(state, recording, rinex)
            }
        }
        if (ready) {
            NoteBar(
                stringResource(R.string.gnss_raw_rinex_note),
                label = stringResource(R.string.gnss_raw_rinex_note_label),
            )
        }
        NoteBar(
            stringResource(R.string.source_gnss_measurements_reference),
            label = stringResource(R.string.ui_note_reference),
        )
    }
}

/**
 * 底部操作行：和其它数据源页的 [RadioActionBar] 一样（状态条 + 录制按钮 + 「卫星天空图」），
 * 只是空闲时按钮写「记录 RINEX」（稿里的字样），录制中、保存中仍是通用的「停止 01:23」「正在保存…」。
 */
@Composable
private fun GnssActionBar(
    recording: RecorderState,
    onRecord: () -> Unit,
    onOpenRecord: (String) -> Unit,
    onDismissRecording: () -> Unit,
    enabled: Boolean,
    tool: ToolChip?,
    onTool: (ToolId) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RecordingStatus(recording, onOpenRecord, onDismissRecording)
        ToolActionRow(
            primary = {
                if (recording.isActive) {
                    RecordButton(recording, onRecord, Modifier.fillMaxWidth(), enabled)
                } else {
                    PrimaryActionButton(
                        text = stringResource(R.string.gnss_raw_record_rinex),
                        onClick = onRecord,
                        modifier = Modifier.fillMaxWidth(),
                        recordDot = true,
                        enabled = enabled,
                    )
                }
            },
            secondary = tool?.let { { ToolLinkButton(it, onTool) } },
        )
    }
}

/**
 * RINEX 进度条：还没录过时说这一历元有几条算得出伪距；录制中、录完以后写已经写了几个历元、多大、跳过了几个。
 * 大小用录制器报告的附件大小（写盘协程提交后的），录完以后用保存时的大小。
 */
@Composable
private fun RinexStatus(state: GnssMeasurementsDetailUiState, recording: RecorderState, rinex: RinexStats?) {
    val bytes = when (recording) {
        is RecorderState.Recording -> recording.attachmentBytes
        is RecorderState.Saved -> recording.attachmentBytes
        else -> null
    }
    val text = if (rinex == null || bytes == null) {
        stringResource(R.string.gnss_raw_rinex_idle, state.ranged, state.total)
    } else {
        val head = stringResource(
            R.string.gnss_raw_rinex_progress,
            rinex.epochsWritten,
            RecordFormat.bytes(bytes),
            rinex.lastSatellites,
        )
        val skipped = rinex.skippedNoClock + rinex.skippedEmpty + rinex.skippedOutOfOrder
        if (skipped == 0) head else head + stringResource(R.string.gnss_raw_rinex_skipped, skipped, rinex.skippedNoClock)
    }
    NoteBar(text, label = stringResource(R.string.gnss_raw_rinex_label))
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
    val missing = stringResource(R.string.value_missing)
    val headers = listOf(
        stringResource(R.string.gnss_raw_col_satellite),
        stringResource(R.string.gnss_raw_col_band),
        stringResource(R.string.gnss_raw_col_cn0),
        stringResource(R.string.gnss_raw_col_range),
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
                val range = row.pseudorange ?: missing
                val cells = listOf(row.satellite, row.band, row.cn0, range, row.rate, adr)
                TableRow(GNSS_COLUMNS, rowDescription(headers, cells)) { i ->
                    when (i) {
                        0 -> NumberCell(row.satellite)
                        1 -> TagCell(row.band)
                        2 -> NumberCell(row.cn0)
                        3 -> NumberCell(range)
                        4 -> NumberCell(row.rate)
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
        GnssObservation(gps, 12, 1575.42 * MHZ, 46.1, -312.4, ok, agcDb = -2.1, pseudorangeMeters = 21_345_120.0),
        GnssObservation(gps, 12, 1176.45 * MHZ, 44.8, -312.4, ok, pseudorangeMeters = 21_345_123.0),
        GnssObservation(bds, 23, 1561.098 * MHZ, 44.2, 188.9, ok, pseudorangeMeters = 22_108_400.0),
        GnssObservation(gal, 7, 1575.42 * MHZ, 43.5, 501.2, ok, pseudorangeMeters = 25_870_200.0),
        GnssObservation(gps, 25, 1575.42 * MHZ, 42.9, -64.7, ok, agcDb = -2.1, pseudorangeMeters = 23_002_310.0),
        GnssObservation(bds, 36, 1176.45 * MHZ, 41.6, 277.3, 0),
        GnssObservation(gal, 7, 1176.45 * MHZ, 41.0, 501.2, ok),
        GnssObservation(gps, 5, 1575.42 * MHZ, 38.4, 642.8, ok, pseudorangeMeters = 24_660_980.0),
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
    rinex: RinexStats? = null,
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
            rinex = rinex,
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
    recording = RecorderState.Recording("p", 61_000_000_000, 61, 7_168, attachmentBytes = 118_400),
    rinex = RinexStats(epochsWritten = 58, skippedNoClock = 3, lastSatellites = 7),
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
