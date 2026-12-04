package dev.toolbox.feature.altitude

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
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
import dev.toolbox.ui.components.ChartLines
import dev.toolbox.ui.components.ChartRange
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.TimeSeriesBuffer
import dev.toolbox.ui.components.TimeSeriesChart
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.StateFlow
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
    val trend = rememberTrendBuffer(vm.trend)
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

/** 趋势快照接到图表缓冲上：页面可见时收集，快照来了只重画图表。 */
@Composable
private fun rememberTrendBuffer(trend: StateFlow<TrendSnapshot>): TimeSeriesBuffer {
    val buffer = remember { TimeSeriesBuffer(TREND_CAPACITY) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(trend, buffer, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            trend.collect { buffer.setTrend(it) }
        }
    }
    return buffer
}

private fun TimeSeriesBuffer.setTrend(s: TrendSnapshot) = replaceAll(s.size, { s.times[it] }, { _, i -> s.values[i] })

private const val TREND_CAPACITY = PressureTrend.DEFAULT_MAX_POINTS + 2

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
    trend: TimeSeriesBuffer,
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
    val category = Category.POSITION.color
    val missing = stringResource(R.string.value_missing)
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
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.altitude_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(R.string.altitude_info_error)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.altitude_info_failure)),
                ),
            )
        },
    ) {
        AltitudePanel(state)
        TrendCard(state, trend)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.altitude_floors),
                value = state.floors?.let { stringResource(R.string.altitude_floors_value, BaroMath.formatFloors(it)) } ?: missing,
                dark = true,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.altitude_floors_caption),
            )
            ReadingCard(
                label = stringResource(R.string.altitude_relative),
                value = state.relativeMeters?.let(BaroMath::formatSigned)?.let { stringResource(R.string.altitude_meters_value, it) }
                    ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.altitude_relative_caption),
                onClick = onResetStart,
            )
            ReadingCard(
                label = stringResource(R.string.altitude_vertical),
                value = state.verticalMps?.let(BaroMath::formatSigned)?.let { stringResource(R.string.altitude_vertical_value, it) }
                    ?: missing,
                size = ReadingCardSize.Small,
            )
        }
        ReferenceCard(state, onDecreaseReference, onIncreaseReference, onResetStandard)
        CalibrationCard(state, onCalibrateAltitude, onCalibrateGnss)
        NoteBar(text = stringResource(R.string.altitude_reference_note), label = stringResource(R.string.ui_note_reference))
    }
}

/** 主读数区：标签、气压高度大字、气压和参考气压。 */
@Composable
private fun AltitudePanel(state: AltitudeUiState) {
    val category = Category.POSITION.color
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    if (!state.barometerPresent) {
        InstrumentPanel(containerColor = category.container) {
            Text(stringResource(R.string.altitude_no_barometer), style = typography.cardTitle, color = colors.ink)
        }
        return
    }
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        StatusChip(stringResource(R.string.altitude_chip))
        val value = state.altitudeMeters?.let(BaroMath::formatAltitude) ?: missing
        val description = stringResource(R.string.altitude_hero_description, value)
        HeroReading(
            value = value,
            unit = stringResource(R.string.altitude_unit_m),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        val pressure = state.pressureHpa?.let(BaroMath::formatPressure)
        Text(
            text = if (pressure == null) {
                stringResource(R.string.altitude_waiting)
            } else {
                stringResource(R.string.altitude_pressure_line, pressure, BaroMath.formatQnh(state.reference.qnhHpa))
            },
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
        )
    }
}

/** 趋势卡：时间窗、窗内的气压变化、曲线、两端的时间。 */
@Composable
private fun TrendCard(state: AltitudeUiState, trend: TimeSeriesBuffer) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val window = stringResource(windowLabel(state.trendWindow))
    val change = state.trendChangeHpa?.let(BaroMath::formatSigned)
    ControlCard(
        title = stringResource(R.string.altitude_trend_title, window),
        trailing = {
            if (change != null) {
                Text(stringResource(R.string.altitude_trend_change, change), style = typography.label, color = colors.inkSecondary)
            }
        },
    ) {
        TimeSeriesChart(
            data = trend,
            lines = listOf(ChartLines.primary),
            contentDescription = stringResource(R.string.altitude_trend_description, window),
            windowMillis = state.trendWindow.millis,
            // 至少 1 hPa（约 8 m）：静止时不把 0.0x hPa 的噪声放大成满屏起伏
            range = ChartRange.Auto(minSpan = 1f),
            yLabels = { String.format(Locale.ROOT, "%.1f", it) },
            emptyText = stringResource(R.string.altitude_trend_empty),
            height = 96.dp,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.altitude_trend_ago, window), style = typography.numericAxis, color = colors.inkSecondary)
            Text(stringResource(R.string.altitude_trend_now), style = typography.numericAxis, color = colors.inkSecondary)
        }
    }
}

private fun windowLabel(window: TrendWindow): Int = when (window) {
    TrendWindow.MIN_10 -> R.string.altitude_window_10m
    TrendWindow.MIN_30 -> R.string.altitude_window_30m
    TrendWindow.HOUR_1 -> R.string.altitude_window_1h
    TrendWindow.HOUR_3 -> R.string.altitude_window_3h
    TrendWindow.HOUR_6 -> R.string.altitude_window_6h
}

/** 参考气压：步进器（每格 0.1 hPa，长按连续）、恢复标准大气、参考气压从哪来。 */
@Composable
private fun ReferenceCard(
    state: AltitudeUiState,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    onResetStandard: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val reference = state.reference
    val qnh = reference.qnhHpa
    ControlCard(
        title = stringResource(R.string.altitude_reference_title),
        trailing = {
            SmallPillButton(
                text = stringResource(R.string.altitude_reset_standard),
                onClick = onResetStandard,
                enabled = reference.kind != ReferenceKind.STANDARD,
                containerColor = colors.track,
            )
        },
    ) {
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
        Text(referenceText(reference), style = ToolboxTheme.typography.label, color = colors.inkSecondary)
    }
}

@Composable
private fun referenceText(reference: Reference): String {
    val altitude = reference.altitudeMeters?.let(BaroMath::formatAltitude)
    return when {
        reference.kind == ReferenceKind.MANUAL -> stringResource(R.string.altitude_ref_manual)
        reference.kind == ReferenceKind.KNOWN_ALTITUDE && altitude != null -> stringResource(R.string.altitude_ref_known, altitude)
        reference.kind == ReferenceKind.GNSS && altitude != null -> {
            val accuracy = reference.accuracyMeters?.takeIf { it.isFinite() && it > 0f }?.roundToInt()
            if (accuracy != null) {
                stringResource(R.string.altitude_ref_gnss, altitude, accuracy.toString())
            } else {
                stringResource(R.string.altitude_ref_gnss_plain, altitude)
            }
        }
        else -> stringResource(R.string.altitude_ref_standard)
    }
}

/** 按海拔校准：输入已知海拔，或者用卫星定位的海拔。 */
@Composable
private fun CalibrationCard(
    state: AltitudeUiState,
    onCalibrateAltitude: (Double?) -> Unit,
    onCalibrateGnss: () -> Unit,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState()
    val focus = LocalFocusManager.current
    val fieldDescription = stringResource(R.string.altitude_known_field)
    val waiting = state.calibration == CalibrationStatus.WaitingForGnss
    val apply = {
        onCalibrateAltitude(AltitudeLogic.parseAltitude(field.text.toString()))
        focus.clearFocus()
    }
    ControlCard(title = stringResource(R.string.altitude_calibrate_title)) {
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
                enabled = state.barometerPresent && field.text.isNotEmpty(),
                containerColor = colors.track,
            )
        }
        if (state.gnssPresent) {
            SmallPillButton(
                text = stringResource(if (waiting) R.string.altitude_gnss_cancel else R.string.altitude_gnss_apply),
                onClick = onCalibrateGnss,
                enabled = state.barometerPresent && state.gnssCalibrationSupported,
                containerColor = colors.track,
            )
        }
        // 校准状态的一句话长短不一（一行 / 两行）：换句时卡片高度平滑过渡，下面的说明条跟着让位
        Text(
            calibrationText(state),
            style = typography.label,
            color = colors.inkSecondary,
            modifier = Modifier.animateContentSize(ToolboxTheme.motion.layoutChange(IntSize.VisibilityThreshold)),
        )
    }
}

@Composable
private fun calibrationText(state: AltitudeUiState): String = when (val c = state.calibration) {
    CalibrationStatus.WaitingForGnss -> stringResource(R.string.altitude_gnss_waiting)
    is CalibrationStatus.Failed -> when (c.error) {
        CalibrationError.NO_PRESSURE -> stringResource(R.string.altitude_error_no_pressure)
        CalibrationError.INVALID_ALTITUDE -> stringResource(R.string.altitude_error_input)
        CalibrationError.OUT_OF_RANGE -> c.qnhHpa?.takeIf { it.isFinite() }
            ?.let { stringResource(R.string.altitude_error_out_of_range, String.format(Locale.ROOT, "%.1f", it)) }
            ?: stringResource(R.string.altitude_error_out_of_range_plain)
        CalibrationError.NO_PERMISSION -> stringResource(R.string.altitude_error_permission)
        CalibrationError.GNSS_TIMEOUT -> stringResource(R.string.altitude_error_timeout)
        CalibrationError.GNSS_INTERRUPTED -> stringResource(R.string.altitude_error_interrupted)
        CalibrationError.NEEDS_ANDROID_14 -> stringResource(R.string.altitude_gnss_needs_android14)
    }
    CalibrationStatus.Idle -> when {
        !state.gnssPresent -> stringResource(R.string.altitude_gnss_unavailable)
        !state.gnssCalibrationSupported -> stringResource(R.string.altitude_gnss_needs_android14)
        else -> stringResource(R.string.altitude_calibrate_hint)
    }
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

@Composable
private fun AltitudePreview(state: AltitudeUiState, points: Int = 60, recording: RecorderState = RecorderState.Idle) {
    val buffer = remember {
        TimeSeriesBuffer(TREND_CAPACITY).apply {
            // 10 秒一个点、缓慢下降的气压，带一点起伏
            replaceAll(points, { it * 10_000L }, { _, i -> (1014.4 - i * 0.02 + 0.15 * sin(i * 0.25)).toFloat() })
        }
    }
    ToolboxTheme(reducedMotion = true) {
        AltitudeScreen(state, buffer, {}, {}, {}, {}, {}, {}, {}, {}, {}, recording = recording)
    }
}

private val previewState = AltitudeUiState(
    pressureHpa = 1013.2, altitudeMeters = 0.4, relativeMeters = 0.3, floors = 0, verticalMps = 0.0,
    trendWindow = TrendWindow.MIN_10, trendChangeHpa = -1.2,
)

@Preview(name = "海拔 · 标准大气", widthDp = 390, heightDp = 1300)
@Composable
private fun AltitudeStandardPreview() = AltitudePreview(previewState)

@Preview(name = "海拔 · 已校准 · 360 dp 大字", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun AltitudeCalibratedPreview() = AltitudePreview(
    previewState.copy(
        altitudeMeters = 1523.6, floors = -2, relativeMeters = -6.4, verticalMps = -0.4,
        reference = Reference(1008.42, ReferenceKind.GNSS, 1520.0, 8f),
        calibration = CalibrationStatus.WaitingForGnss,
    ),
    recording = RecorderState.Recording("p", 754_000_000_000, 37_700, 1_234_567),
)

@Preview(name = "海拔 · 校准失败", widthDp = 390, heightDp = 1300)
@Composable
private fun AltitudeFailedPreview() = AltitudePreview(
    previewState.copy(calibration = CalibrationStatus.Failed(CalibrationError.OUT_OF_RANGE, 1182.3)),
)

@Preview(name = "海拔 · 刚打开", widthDp = 390, heightDp = 1300)
@Composable
private fun AltitudeEmptyPreview() = AltitudePreview(AltitudeUiState(), points = 0)

@Preview(name = "海拔 · 没有气压计", widthDp = 390, heightDp = 1300)
@Composable
private fun AltitudeNoBarometerPreview() = AltitudePreview(AltitudeUiState(barometerPresent = false), points = 0)
