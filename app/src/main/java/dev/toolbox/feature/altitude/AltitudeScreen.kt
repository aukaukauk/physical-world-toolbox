package dev.toolbox.feature.altitude

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionAction
import dev.toolbox.core.permission.PermissionGate
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.ReadingList
import dev.toolbox.ui.components.ReadingListMore
import dev.toolbox.ui.components.ReadingRow
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLastNonNull
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.Locale
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withTimeoutOrNull

/** 海拔与气压趋势入口。签名固定，导航图直接调用。 */
@Composable
fun AltitudeRoute(nav: AppNavigator) {
    val vm = appViewModel {
        AltitudeViewModel(
            pressure = it.sources.sensor(DataSourceId.PRESSURE),
            location = it.sources.location,
            gnssPresent = it.hardware.has(Hardware.GNSS),
            records = { it.records },
            appScope = it.appScope,
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val trend by vm.trend.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（气压计这时也关了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_altitude_pressure)

    // 精确位置权限只在点「用卫星海拔校准」时才申请，进入页面不申请
    val gate = rememberPermissionGate(AppPermission.LOCATION_PRECISE)
    var awaitingPermission by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // 退到后台、被别的页面盖住：中断正在等的卫星海拔校准（配置变化重建时不算）
    val activity = LocalActivity.current
    DisposableEffect(lifecycle, vm, activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) vm.onPageHidden()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(awaitingPermission) {
        if (!awaitingPermission) return@LaunchedEffect
        if (awaitPermissionOutcome(gate, lifecycle)) vm.calibrateWithGnss() else vm.onGnssPermissionDenied()
        awaitingPermission = false
    }

    AltitudeScreen(
        state = state,
        trend = trend,
        onBack = nav::back,
        onDecreaseReference = vm::decreaseReference,
        onIncreaseReference = vm::increaseReference,
        onResetStandard = vm::resetToStandard,
        onCalibrateAltitude = vm::calibrateWithAltitude,
        onCalibrateGnss = {
            when {
                // 正在等（再点是取消）、已经有权限、或者本机根本用不了（让 ViewModel 给出原因）：直接交给 ViewModel
                state.calibration == CalibrationStatus.WaitingForGnss || gate.state.isReady || !state.gnssCalibrationSupported ->
                    vm.calibrateWithGnss()
                !awaitingPermission -> awaitingPermission = true
            }
        },
        onResetStart = vm::resetStart,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.PRESSURE) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/**
 * 做「申请精确位置权限 / 去设置 / 去打开定位」这一步并等结果：返回最终是否可以用定位。
 * 申请时等系统返回结果；去设置时按页面离开再回到前台算（同指南针的真北）。
 */
private suspend fun awaitPermissionOutcome(gate: PermissionGate, lifecycle: Lifecycle): Boolean =
    when (gate.state.nextAction) {
        PermissionAction.NONE -> gate.state.isReady
        PermissionAction.REQUEST -> gate.requestAndAwait().isReady
        PermissionAction.OPEN_APP_SETTINGS, PermissionAction.OPEN_LOCATION_SETTINGS -> {
            gate.performNextAction()
            awaitReturnFromSettings(gate, lifecycle)
        }
    }

private suspend fun awaitReturnFromSettings(gate: PermissionGate, lifecycle: Lifecycle): Boolean {
    val ready = snapshotFlow { gate.state.isReady }
    val firstEvent = withTimeoutOrNull(SETTINGS_LEAVE_TIMEOUT_MILLIS) {
        merge(
            ready.filter { it }.map { Outcome.READY },
            lifecycle.currentStateFlow.filter { !it.isAtLeast(Lifecycle.State.RESUMED) }.map { Outcome.LEFT },
        ).first()
    }
    return when (firstEvent) {
        Outcome.READY -> true
        null -> gate.state.isReady
        Outcome.LEFT -> {
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            withTimeoutOrNull(SETTINGS_RETURN_GRACE_MILLIS) { ready.first { it } } ?: false
        }
    }
}

private enum class Outcome { READY, LEFT }

private const val SETTINGS_LEAVE_TIMEOUT_MILLIS = 3_000L
private const val SETTINGS_RETURN_GRACE_MILLIS = 500L

/**
 * 海拔与气压趋势页面（无状态；已知海拔的输入框自己记着输入的文字）。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。有气压读数之后才能开始。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun AltitudeScreen(
    state: AltitudeUiState,
    trend: TrendSnapshot,
    onBack: () -> Unit,
    onDecreaseReference: () -> Unit,
    onIncreaseReference: () -> Unit,
    onResetStandard: () -> Unit,
    onCalibrateAltitude: (Double?) -> Unit,
    onCalibrateGnss: () -> Unit,
    onResetStart: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var pressure by rememberSaveable { mutableStateOf(false) }
    val category = Category.POSITION.color
    ToolScaffold(
        title = stringResource(R.string.tool_altitude_pressure),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.altitude_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                // 没有气压计、还没有读数时不能开始（在录时总能停）
                enabled = state.barometerPresent && state.pressureHpa != null,
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onClick = onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.altitude_info_title),
                closeContentDescription = stringResource(R.string.altitude_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(R.string.altitude_info_what)),
                    InfoSheetRow(stringResource(R.string.ui_note_usage), stringResource(R.string.altitude_info_usage)),
                    InfoSheetRow(stringResource(R.string.ui_note_reference), stringResource(R.string.altitude_info_reference)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.altitude_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.altitude_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_note_limit), stringResource(R.string.altitude_info_limit)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.altitude_info_failure)),
                ),
            )
        },
    ) {
        if (!state.barometerPresent) {
            InstrumentPanel(containerColor = category.container) {
                Text(
                    stringResource(R.string.altitude_no_barometer),
                    style = ToolboxTheme.typography.cardTitle,
                    color = ToolboxTheme.colors.ink,
                )
            }
            return@ToolScaffold
        }
        TerrainPanel(state, trend, pressure)
        SegmentedToggle(
            labels = listOf(stringResource(R.string.altitude_mode_altitude), stringResource(R.string.altitude_pressure)),
            selectedIndex = if (pressure) 1 else 0,
            onSelect = { pressure = it == 1 },
        )
        ReadingList {
            val relative = state.relativeMeters?.let(BaroMath::formatSigned)
            ReadingRow(
                label = stringResource(R.string.altitude_relative),
                value = valueOrWait(relative),
                unit = stringResource(R.string.altitude_unit_m).takeIf { relative != null },
                valueKind = relative != null,
                first = true,
                trailing = {
                    SmallPillButton(
                        text = stringResource(R.string.altitude_zero),
                        onClick = onResetStart,
                        enabled = relative != null,
                        containerColor = ToolboxTheme.colors.track,
                    )
                },
            )
            ReadingRow(
                label = stringResource(R.string.altitude_floors),
                value = valueOrWait(state.floors?.let(BaroMath::formatFloors)),
                unit = stringResource(R.string.altitude_unit_floors).takeIf { state.floors != null },
                valueKind = state.floors != null,
            )
            val vertical = state.verticalMps?.let(BaroMath::formatSigned)
            ReadingRow(
                label = stringResource(R.string.altitude_vertical),
                value = valueOrWait(vertical),
                unit = stringResource(R.string.altitude_unit_mps).takeIf { vertical != null },
                valueKind = vertical != null,
            )
            val change = state.trendChangeHpa?.let(BaroMath::formatSigned)
            ReadingRow(
                label = stringResource(R.string.altitude_pressure_change),
                value = valueOrWait(change),
                unit = stringResource(R.string.altitude_unit_hpa).takeIf { change != null },
                valueKind = change != null,
            )
            var calibrating by rememberSaveable { mutableStateOf(false) }
            ReadingListMore(
                label = stringResource(R.string.altitude_calibration),
                stateText = stringResource(if (calibrating) R.string.altitude_open else R.string.altitude_closed),
                expanded = calibrating,
                onToggle = { calibrating = !calibrating },
                value = calibrationText(state),
            ) {
                Calibration(state, onDecreaseReference, onIncreaseReference, onResetStandard, onCalibrateAltitude, onCalibrateGnss)
            }
        }
    }
}

/** 还没有读数时先空着，等久了才写「—」。 */
@Composable
private fun valueOrWait(value: String?): String {
    val long = rememberLongWait(value == null)
    return value ?: if (long) stringResource(R.string.value_missing) else ""
}

/** 主读数区：上面是海拔或气压的大字，下面是这段时间的高度剖面，两头写时间。 */
@Composable
private fun TerrainPanel(state: AltitudeUiState, trend: TrendSnapshot, pressure: Boolean) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val window = stringResource(windowLabel(state.trendWindow))
    InstrumentPanel(
        containerColor = Category.POSITION.color.container,
        contentPadding = PaddingValues(),
        verticalArrangement = Arrangement.Top,
    ) {
        val number = if (pressure) state.pressureHpa?.let(BaroMath::formatPressure) else state.altitudeMeters?.let(BaroMath::formatAltitude)
        val unit = stringResource(if (pressure) R.string.altitude_unit_hpa else R.string.altitude_unit_m)
        val text = valueOrWait(number)
        val swap = rememberValueSwap(pressure to (number != null), text to unit.takeIf { number != null })
        val description = stringResource(
            if (pressure) R.string.altitude_pressure_description else R.string.altitude_hero_description,
            number ?: stringResource(R.string.value_missing),
        )
        HeroReading(
            value = swap.shown.first,
            unit = swap.shown.second,
            style = typography.readingPanel,
            modifier = Modifier
                .padding(start = ToolboxDimens.PanelPadding, end = ToolboxDimens.PanelPadding, top = ToolboxDimens.PanelPadding)
                .semantics(mergeDescendants = true) { contentDescription = description }
                .graphicsLayer { alpha = swap.alpha() },
        )
        Box {
            TerrainChart(
                snapshot = trend,
                window = state.trendWindow,
                pressure = pressure,
                description = stringResource(
                    if (pressure) R.string.altitude_trend_description else R.string.altitude_terrain_description,
                    window,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(TerrainHeight),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(TerrainBaseHeight)
                    .padding(start = 24.dp, end = TerrainNowInset - 14.dp)
                    .clearAndSetSemantics { },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.altitude_trend_ago, window), style = typography.label, color = colors.onInk)
                Text(stringResource(R.string.altitude_trend_now), style = typography.label, color = colors.onInk)
            }
        }
    }
}

private val TerrainHeight = 176.dp

private fun windowLabel(window: TrendWindow): Int = when (window) {
    TrendWindow.MIN_1 -> R.string.altitude_window_1m
    TrendWindow.MIN_3 -> R.string.altitude_window_3m
    TrendWindow.MIN_10 -> R.string.altitude_window_10m
    TrendWindow.MIN_30 -> R.string.altitude_window_30m
    TrendWindow.HOUR_1 -> R.string.altitude_window_1h
    TrendWindow.HOUR_3 -> R.string.altitude_window_3h
    TrendWindow.HOUR_6 -> R.string.altitude_window_6h
}

/**
 * 「校准」展开的内容：按已知海拔校准的输入框、用卫星海拔校准（等待时按钮变成「取消等待」）、恢复标准大气，
 * 最下面是参考气压的步进器（每格 0.1 hPa，长按连续）。校准失败的原因在按钮下面展开，成功或重试后收起。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Calibration(
    state: AltitudeUiState,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    onResetStandard: () -> Unit,
    onCalibrateAltitude: (Double?) -> Unit,
    onCalibrateGnss: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val reference = state.reference
    val qnh = reference.qnhHpa
    val field = rememberTextFieldState()
    val focus = LocalFocusManager.current
    val fieldDescription = stringResource(R.string.altitude_known_field)
    val waiting = state.calibration == CalibrationStatus.WaitingForGnss
    val apply = {
        onCalibrateAltitude(AltitudeLogic.parseAltitude(field.text.toString()))
        focus.clearFocus()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .weight(1f)
                    .clip(ToolboxTheme.shapes.card)
                    .background(colors.track)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                if (field.text.isEmpty()) {
                    Text(stringResource(R.string.altitude_known_hint), style = typography.bodyStrong, color = colors.inkSecondary)
                }
                BasicTextField(
                    state = field,
                    inputTransformation = AltitudeInputTransformation,
                    textStyle = typography.bodyStrong.copy(color = colors.ink),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    cursorBrush = SolidColor(colors.ink),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    onKeyboardAction = { apply() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = fieldDescription },
                )
            }
            SmallPillButton(
                text = stringResource(R.string.altitude_known_apply),
                onClick = apply,
                enabled = field.text.isNotEmpty(),
                containerColor = colors.track,
            )
        }
        Column {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.gnssPresent) {
                    SmallPillButton(
                        text = stringResource(if (waiting) R.string.altitude_gnss_cancel else R.string.altitude_gnss_apply),
                        onClick = onCalibrateGnss,
                        enabled = state.gnssCalibrationSupported,
                        containerColor = colors.track,
                    )
                }
                SmallPillButton(
                    text = stringResource(R.string.altitude_reset_standard),
                    onClick = onResetStandard,
                    enabled = reference.kind != ReferenceKind.STANDARD,
                    containerColor = colors.track,
                )
            }
            // 只在校准失败时出现；收起的过程中状态已经不是失败，接着画收起前的那一句
            val failed = state.calibration as? CalibrationStatus.Failed
            val shown = rememberLastNonNull(failed)
            ExpandingBelow(visible = failed != null, gap = 10.dp) {
                if (shown != null) Text(calibrationErrorText(shown), style = typography.label, color = colors.inkSecondary)
            }
        }
        StepperRow(
            value = BaroMath.formatQnh(qnh),
            caption = stringResource(R.string.altitude_reference_caption),
            onDecrement = onDecrease,
            onIncrement = onIncrease,
            canDecrement = qnh > BaroMath.QNH_MIN,
            canIncrement = qnh < BaroMath.QNH_MAX,
            decrementContentDescription = stringResource(R.string.altitude_reference_decrease),
            incrementContentDescription = stringResource(R.string.altitude_reference_increase),
        )
    }
}

/** 「校准」一行右边写的：现在的海拔按什么校准过。 */
@Composable
private fun calibrationText(state: AltitudeUiState): String {
    val reference = state.reference
    return when {
        state.calibration == CalibrationStatus.WaitingForGnss -> stringResource(R.string.altitude_ref_waiting)
        reference.kind == ReferenceKind.MANUAL -> stringResource(R.string.altitude_ref_manual)
        reference.kind == ReferenceKind.KNOWN_ALTITUDE -> stringResource(R.string.altitude_ref_known)
        reference.kind == ReferenceKind.GNSS -> reference.accuracyMeters?.takeIf { it.isFinite() && it > 0f }?.roundToInt()
            ?.let { stringResource(R.string.altitude_ref_gnss, it.toString()) } ?: stringResource(R.string.altitude_ref_gnss_plain)
        else -> stringResource(R.string.altitude_ref_standard)
    }
}

@Composable
private fun calibrationErrorText(failed: CalibrationStatus.Failed): String = when (failed.error) {
    CalibrationError.NO_PRESSURE -> stringResource(R.string.altitude_error_no_pressure)
    CalibrationError.INVALID_ALTITUDE -> stringResource(R.string.altitude_error_input)
    CalibrationError.OUT_OF_RANGE -> failed.qnhHpa?.takeIf { it.isFinite() }
        ?.let { stringResource(R.string.altitude_error_out_of_range, String.format(Locale.ROOT, "%.1f", it)) }
        ?: stringResource(R.string.altitude_error_out_of_range_plain)
    CalibrationError.NO_PERMISSION -> stringResource(R.string.altitude_error_permission)
    CalibrationError.GNSS_TIMEOUT -> stringResource(R.string.altitude_error_timeout)
    CalibrationError.GNSS_INTERRUPTED -> stringResource(R.string.altitude_error_interrupted)
    CalibrationError.NEEDS_ANDROID_14 -> stringResource(R.string.altitude_gnss_needs_android14)
}

/** 输入框只收：开头一个负号、数字、一个小数点。 */
private object AltitudeInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = AltitudeLogic.sanitizeAltitudeInput(original)
        if (clean != original) replace(0, length, clean)
    }
}

// ── 预览 ──

/** 走了 [seconds] 秒的一段：先平走，上两层楼，再下来一点。 */
private fun previewTrend(seconds: Int): TrendSnapshot = TrendSnapshot(
    LongArray(seconds) { it * 1_000L },
    FloatArray(seconds) { i ->
        val climb = 7.5f / (1 + exp(-(i - 60) / 7f)) - 3f / (1 + exp(-(i - 128) / 6f))
        1013.2f - climb * 0.12f + 0.008f * sin(i * 0.7f)
    },
)

@Composable
private fun AltitudePreview(state: AltitudeUiState, seconds: Int = 170, recording: RecorderState = RecorderState.Idle) {
    ToolboxTheme(reducedMotion = true) {
        AltitudeScreen(state, previewTrend(seconds), {}, {}, {}, {}, {}, {}, {}, {}, {}, recording = recording)
    }
}

private val previewState = AltitudeUiState(
    pressureHpa = 1012.7, altitudeMeters = 52.4, relativeMeters = 4.6, floors = 2, verticalMps = 0.0,
    trendWindow = TrendWindow.MIN_3, trendChangeHpa = -0.5,
)

@Preview(name = "海拔 · 标准大气", widthDp = 390, heightDp = 844)
@Composable
private fun AltitudeStandardPreview() = AltitudePreview(previewState)

@Preview(name = "海拔 · 刚开始记录", widthDp = 390, heightDp = 844)
@Composable
private fun AltitudeStartingPreview() = AltitudePreview(
    previewState.copy(altitudeMeters = 0.4, relativeMeters = 0.0, floors = 0, trendWindow = TrendWindow.MIN_1, trendChangeHpa = 0.0),
    seconds = 18,
)

@Preview(name = "海拔 · 已校准 · 360 dp 大字", widthDp = 360, heightDp = 1100, fontScale = 1.3f)
@Composable
private fun AltitudeCalibratedPreview() = AltitudePreview(
    previewState.copy(altitudeMeters = 1523.6, floors = -2, relativeMeters = -6.4, verticalMps = -0.4, reference = Reference(1008.42, ReferenceKind.GNSS, 1520.0, 8f)),
    recording = RecorderState.Recording("p", 754_000_000_000, 37_700, 1_234_567),
)

@Preview(name = "校准 · 展开", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun AltitudeCalibrationPreview() = ToolboxTheme(reducedMotion = true) {
    ReadingList {
        val state = previewState.copy(calibration = CalibrationStatus.Failed(CalibrationError.OUT_OF_RANGE, 1182.3))
        ReadingListMore("校准", "已展开", true, {}, value = calibrationText(state)) { Calibration(state, {}, {}, {}, {}, {}) }
    }
}

@Preview(name = "剖面 · 看气压", widthDp = 390, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun AltitudePressurePreview() = ToolboxTheme(reducedMotion = true) { TerrainPanel(previewState, previewTrend(170), pressure = true) }

@Preview(name = "海拔 · 刚打开", widthDp = 390, heightDp = 844)
@Composable
private fun AltitudeEmptyPreview() = AltitudePreview(AltitudeUiState(), seconds = 0)

@Preview(name = "海拔 · 没有气压计", widthDp = 390, heightDp = 844)
@Composable
private fun AltitudeNoBarometerPreview() = AltitudePreview(AltitudeUiState(barometerPresent = false), seconds = 0)
