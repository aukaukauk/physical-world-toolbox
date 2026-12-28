package dev.toolbox.feature.sky

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.fixed
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.core.source.gnss.Constellation
import dev.toolbox.feature.gps.GlobePlace
import dev.toolbox.feature.integrity.IntegrityLevel
import dev.toolbox.feature.integrity.IntegrityUiState
import dev.toolbox.feature.integrity.SignalIntegrityRow
import dev.toolbox.feature.integrity.SignalIntegritySheet
import dev.toolbox.ui.color
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingTile
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlin.math.roundToInt

/** 卫星天空图入口。签名固定，导航图直接调用。 */
@Composable
fun SkyViewRoute(nav: AppNavigator) {
    val vm = recordingViewModel {
        SkyViewViewModel(
            it.sources.gnssStatus,
            it.sources.location,
            records = { it.records },
            appScope = it.appScope,
            measurements = it.sources.gnssMeasurements,
            options = it.options.of(ToolId.SKY_VIEW),
        )
    }
    // 页面展开完才订阅卫星状态：转场里是完整的版式（空天空图、「—」），不在容器变换中间重组
    val state = vm.state.collectAsStateWhenSettled()
    val integrity = vm.integrity.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val toolName = stringResource(R.string.tool_sky_view)
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    SkyViewScreen(
        state = state,
        integrity = integrity,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawMeasurements = { nav.openDataSource(DataSourceId.GNSS_MEASUREMENTS) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
        onResetIntegrity = vm::resetIntegrity,
        initialPerspective = vm.initialPerspective,
        onPerspective = vm::savePerspective,
    )
}

/**
 * 卫星天空图页面（无状态）。
 *
 * 录制的是每秒的摘要（颗数、C/N0、各星座颗数、水平精度），不是 RINEX 观测文件；原始观测量在数据源页看。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。没有卫星定位硬件、没有权限时不能开始。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 * @param integrity 「信号环境」的状态；[onResetIntegrity] 重新记录正常值。
 * @param initialPerspective 打开时是哪种看法，换了以后 [onPerspective] 记下来；[initialFilter] 只看哪个星座。筛选只管显示，录制照样录全部。
 */
@Composable
fun SkyViewScreen(
    state: State<SkyViewUiState>,
    integrity: State<IntegrityUiState>,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawMeasurements: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
    onResetIntegrity: () -> Unit = {},
    initialPerspective: SkyPerspective = SkyPerspective.SKY,
    onPerspective: (SkyPerspective) -> Unit = {},
    initialFilter: Constellation? = null,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showIntegrity by rememberSaveable { mutableStateOf(false) }
    var perspective by rememberSaveable { mutableStateOf(initialPerspective) }
    var only by rememberSaveable { mutableStateOf(initialFilter) }
    val category = Category.POSITION.color
    val gnssPresent by rememberStructure(state) { state.value.gnssPresent }
    ToolScaffold(
        title = stringResource(R.string.tool_sky_view),
        onBack = onBack,
        backContentDescription = stringResource(R.string.sky_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.sky_show_info),
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                enabled = gnssPresent && permission.isReady,
                // 打开「GNSS 原始观测量」数据源页
                secondary = { SecondaryActionButton(stringResource(R.string.sky_raw), onClick = onRawMeasurements) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.sky_info_title),
                closeContentDescription = stringResource(R.string.sky_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.sky_info_what_label), stringResource(R.string.sky_info_what)),
                    InfoSheetRow(stringResource(R.string.sky_info_range_label), stringResource(R.string.sky_info_range)),
                    InfoSheetRow(stringResource(R.string.sky_info_error_label), stringResource(R.string.sky_info_error)),
                    InfoSheetRow(stringResource(R.string.sky_info_fail_label), stringResource(R.string.sky_info_fail)),
                    InfoSheetRow(stringResource(R.string.sky_info_integrity_label), stringResource(R.string.sky_info_integrity)),
                ),
            )
            SignalIntegritySheet(
                visible = showIntegrity,
                state = integrity,
                onReset = onResetIntegrity,
                onDismiss = { showIntegrity = false },
                accentColor = category.container,
            )
        },
    ) {
        // 没有硬件 / 权限提示 / 天空图之间换：旧的淡出、新的淡入，高度平滑过渡；只按种类换，每秒的读数不触发
        val panel = when {
            !gnssPresent -> SkyPanel.NoGnss
            !permission.isReady -> SkyPanel.Prompt(permission)
            else -> SkyPanel.Sky
        }
        PanelSwap(target = panel, key = { it::class }) { shown ->
            when (shown) {
                // 本机没有卫星定位硬件：只说明这一点，不给申请权限的按钮
                SkyPanel.NoGnss -> NoGnssPanel()
                is SkyPanel.Prompt -> PermissionPrompt(
                    state = shown.permission,
                    rationale = stringResource(R.string.sky_rationale),
                    onAction = onPermissionAction,
                    containerColor = category.container,
                )
                SkyPanel.Sky -> SkyContent(
                    state = state,
                    integrity = integrity,
                    onIntegrity = { showIntegrity = true },
                    perspective = perspective,
                    onPerspective = {
                        perspective = it
                        onPerspective(it)
                    },
                    only = only,
                    onFilter = { only = it },
                )
            }
        }
    }
}

/** 主读数区放什么。权限提示带着当时的权限状态：淡出的那一份照旧画淡出前的样子。 */
private sealed interface SkyPanel {
    data object NoGnss : SkyPanel
    data class Prompt(val permission: PermissionUiState) : SkyPanel
    data object Sky : SkyPanel
}

/**
 * 有权限时的内容：主图、两种看法的切换、按星座分开的信号、颗数和精度、信号环境。
 * 还没收到卫星时图是空的、读数先空着，不另写「正在搜索」。
 */
@Composable
private fun SkyContent(
    state: State<SkyViewUiState>,
    integrity: State<IntegrityUiState>,
    onIntegrity: () -> Unit,
    perspective: SkyPerspective,
    onPerspective: (SkyPerspective) -> Unit,
    only: Constellation?,
    onFilter: (Constellation?) -> Unit,
) {
    val resources = LocalResources.current
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
        SkyStage(state, perspective, only)
        SegmentedToggle(
            labels = listOf(stringResource(R.string.sky_perspective_sky), stringResource(R.string.sky_perspective_globe)),
            selectedIndex = perspective.ordinal,
            onSelect = { onPerspective(SkyPerspective.entries[it]) },
        )
        // 紧跟着切换：刚打开时不被底部的按钮挡住
        SignalTile(state, only, onFilter)
        val shown by rememberStructure(state, only) { state.value.shown(only).size }
        ReadingCardRow {
            ReadingTile(
                label = stringResource(R.string.sky_used),
                value = { state.value.run { if (received) SkyMath.usedCount(shown(only)).toString() else null } },
                unit = stringResource(R.string.sky_used_of, shown),
            )
            ReadingTile(
                label = stringResource(R.string.sky_accuracy),
                value = { state.value.accuracyMeters?.let { resources.getString(R.string.sky_accuracy_value, formatAccuracy(it)) } },
                unit = stringResource(R.string.sky_accuracy_unit),
            )
        }
        // 这一行只写判定和原因，别的数每秒都变，不带过来
        val judged by rememberStructure(integrity) { integrity.value.run { IntegrityUiState(level = level, reasons = reasons) } }
        SignalIntegrityRow(judged, onClick = onIntegrity)
    }
}

/** 本机没有卫星定位硬件时，主读数区的说明。 */
@Composable
private fun NoGnssPanel() {
    InstrumentPanel(containerColor = Category.POSITION.color.container) {
        Text(
            text = stringResource(R.string.sky_no_gnss),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** 水平精度：10 m 以下一位小数，以上取整。 */
internal fun formatAccuracy(meters: Float): String =
    if (meters < 10f) fixed(meters, 1) else meters.roundToInt().toString()

// ---- 预览 ----

private val ready = PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted)

@Composable
private fun SkyPreview(
    state: SkyViewUiState,
    permission: PermissionUiState = ready,
    recording: RecorderState = RecorderState.Idle,
    perspective: SkyPerspective = SkyPerspective.SKY,
    only: Constellation? = null,
) {
    ToolboxTheme(reducedMotion = true) {
        SkyViewScreen(
            rememberUpdatedState(state),
            rememberUpdatedState(IntegrityUiState(level = IntegrityLevel.NORMAL, hasBaseline = true)),
            permission, {}, {}, {}, {},
            recording = recording,
            initialPerspective = perspective,
            initialFilter = only,
        )
    }
}

@Preview(name = "天空图 · 室外 21 颗", widthDp = 390, heightDp = 960)
@Composable
private fun SkyBusyPreview() = SkyPreview(sampleSkyState())

@Preview(name = "天空图 · 只看北斗", widthDp = 390, heightDp = 960)
@Composable
private fun SkyBeidouPreview() = SkyPreview(sampleSkyState(), only = Constellation.BEIDOU)

@Preview(name = "天空图 · 地球", widthDp = 390, heightDp = 960)
@Composable
private fun SkyGlobePreview() = SkyPreview(sampleSkyState(), perspective = SkyPerspective.GLOBE)

@Preview(name = "天空图 · 地球 · 只看北斗", widthDp = 390, heightDp = 960)
@Composable
private fun SkyGlobeBeidouPreview() =
    SkyPreview(sampleSkyState(), perspective = SkyPerspective.GLOBE, only = Constellation.BEIDOU)

@Preview(name = "天空图 · 地球 · 南半球", widthDp = 390, heightDp = 960)
@Composable
private fun SkyGlobeSouthPreview() =
    SkyPreview(sampleSkyState().copy(place = GlobePlace(-36.85, 174.76)), perspective = SkyPerspective.GLOBE)

@Preview(name = "天空图 · 地球 · 不知道位置", widthDp = 390, heightDp = 960)
@Composable
private fun SkyGlobeNoPlacePreview() =
    SkyPreview(sampleSkyState().copy(place = null, accuracyMeters = null), perspective = SkyPerspective.GLOBE)

@Preview(name = "天空图 · 搜索中", widthDp = 390, heightDp = 844)
@Composable
private fun SkySearchingPreview() = SkyPreview(SkyViewUiState(received = true))

@Preview(name = "天空图 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun SkyNotRequestedPreview() = SkyPreview(
    SkyViewUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.NotRequested),
)

@Preview(name = "天空图 · 只有大致位置", widthDp = 390, heightDp = 844)
@Composable
private fun SkyApproximatePreview() = SkyPreview(
    SkyViewUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.ApproximateOnly(canUpgrade = true)),
)

@Preview(name = "天空图 · 定位关闭", widthDp = 390, heightDp = 844)
@Composable
private fun SkyLocationOffPreview() = SkyPreview(
    SkyViewUiState(),
    PermissionUiState(AppPermission.LOCATION_PRECISE, PermissionStatus.Granted, locationEnabled = false),
)

@Preview(name = "天空图 · 本机没有卫星定位", widthDp = 390, heightDp = 844)
@Composable
private fun SkyNoGnssPreview() = SkyPreview(SkyViewUiState(gnssPresent = false))

@Preview(name = "天空图 · 360dp 大字体", widthDp = 360, heightDp = 1160, fontScale = 1.5f)
@Composable
private fun SkyNarrowPreview() =
    SkyPreview(sampleSkyState(), recording = RecorderState.Recording("p", 61_000_000_000, 61, 6_144))
