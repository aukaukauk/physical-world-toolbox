package dev.toolbox.feature.light

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.record.isActive
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FadingText
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLongWait
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberReadingSwap
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import dev.toolbox.ui.theme.rememberTrajectoryValue

/** 照度计入口。签名固定，导航图直接调用。 */
@Composable
fun LightMeterRoute(nav: AppNavigator) {
    val vm = appViewModel { container ->
        LightMeterViewModel(
            front = container.sources.sensor(DataSourceId.LIGHT)?.let(::LightInput),
            back = container.hardware.backLight?.let { container.sources.sensor(it.key) }?.let(::LightInput),
            records = { container.records },
            appScope = container.appScope,
            options = container.options.of(ToolId.LIGHT_METER),
        )
    }
    // 转场走完再订阅：光线传感器不在页面展开的中途注册，读数也不在转场里逐帧重组页面。
    // 转场期间是初始状态（读数「—」、没有游标），版式和有读数时一样
    val state by vm.state.collectAsStateWhenSettled()
    // 游标每个显示帧都可能动（平滑轨迹按帧时间求值）：只传 State，在绘制阶段读
    val luxTrajectory = vm.lux.collectAsStateWhenSettled()
    val lux = rememberTrajectoryValue { luxTrajectory.value }
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（传感器这时也注销了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_light_meter)

    ScreenBrightnessOverride(minimum = state.dimmed)
    BackHandler(enabled = state.dimmed) { vm.setDimmed(false) }

    LightMeterScreen(
        state = state,
        liveLux = { lux.value },
        onBack = nav::back,
        onDim = { vm.setDimmed(true) },
        onExitDim = { vm.setDimmed(false) },
        onRecord = { vm.toggleRecording(toolName) },
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
        onSide = vm::selectSide,
    )
}

/**
 * 压暗模式期间把本窗口的亮度压到最低；退出、离开页面（含按返回键、页面被销毁）时恢复进入前的值。
 * 只改本窗口的属性，不改系统亮度设置，所以 app 退到后台后系统亮度不受影响。
 */
@Composable
private fun ScreenBrightnessOverride(minimum: Boolean) {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity, minimum) {
        if (!minimum) return@DisposableEffect onDispose { }
        val window = activity.window
        val previous = window.attributes.screenBrightness
        window.attributes = window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF
        }
        onDispose {
            window.attributes = window.attributes.apply { screenBrightness = previous }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * 照度计页面，只收状态。
 *
 * 底部操作行：主按钮是录制（[RecordingActionRow]），「压暗屏幕」是旁边的次要按钮。
 * 压暗只影响显示，录制照常进行。
 *
 * @param liveLux 平滑后的照度，每个显示帧都可能变；只在绘制阶段调用（刻度条游标）。
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 * @param onSide 换一面的传感器；只有背面也有光线传感器的手机才出这个切换，录制中不能换。
 */
@Composable
fun LightMeterScreen(
    state: LightMeterUiState,
    liveLux: () -> Float?,
    onBack: () -> Unit,
    onDim: () -> Unit,
    onExitDim: () -> Unit,
    onRecord: () -> Unit,
    modifier: Modifier = Modifier,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
    onSide: (LightSide) -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val missing = stringResource(R.string.value_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_light_meter),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.light_show_info),
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                // 没有光线传感器时不能开始（在录时总能停）
                enabled = state.available,
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(R.string.light_dim),
                        onClick = onDim,
                        enabled = state.available,
                    )
                },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.light_info_title),
                closeContentDescription = stringResource(R.string.light_close_info),
                rows = lightInfoRows(state.maxRangeLux, state.hasBack),
            )
            DimOverlay(visible = state.dimmed, lux = state.lux, onExit = onExitDim)
        },
    ) {
        // 「屏幕亮度会影响读数」不在这里标：说明卡「何时失灵」写着，并指向压暗模式
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!state.available) {
                Text(
                    text = stringResource(R.string.light_no_sensor),
                    style = ToolboxTheme.typography.bodyStrong,
                    color = ToolboxTheme.colors.ink,
                )
                return@InstrumentPanel
            }
            val lux = state.lux
            // 和色温计同一种排法：数字上面一行，靠右写「≈ 参照」；数字独占一行，窄屏大字时也不被挤小
            val longWait = rememberLongWait(lux == null)
            FadingText(
                text = when {
                    lux != null -> stringResource(R.string.light_reference, stringResource(referenceText(LightMath.reference(lux))))
                    state.trouble != null -> stringResource(state.trouble.label)
                    // 读数马上就来，久了还没有才说「等待读数」
                    longWait -> stringResource(R.string.light_waiting)
                    else -> null
                },
                style = ToolboxTheme.typography.sectionLabel,
                color = category.onContainerSecondary,
                textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth(),
            )
            HeroReading(
                value = lux?.let(LightMath::formatLux) ?: missing,
                unit = stringResource(R.string.light_unit),
            )
            LogScale(liveLux = liveLux, live = lux != null)
        }
        if (!state.available) return@ToolScaffold
        if (state.hasBack) {
            SegmentedToggle(
                labels = listOf(stringResource(R.string.light_side_front), stringResource(R.string.light_side_back)),
                selectedIndex = state.side.ordinal,
                onSelect = { onSide(LightSide.entries[it]) },
                modifier = Modifier.fillMaxWidth(),
                disabledIndices = if (recording.isActive) LightSide.entries.filter { it != state.side }.map { it.ordinal }.toSet() else emptySet(),
            )
        }
        ReadingCardRow {
            ReadingCard(stringResource(R.string.light_min), state.min?.let(LightMath::formatLux) ?: missing, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.light_avg), state.average?.let(LightMath::formatLux) ?: missing, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.light_max), state.max?.let(LightMath::formatLux) ?: missing, size = ReadingCardSize.Small)
        }
        ExposureCard(lux = state.lux)
    }
}

/**
 * 1 到 100 k 的对数刻度条和游标。游标位置在绘制阶段读，每帧直接画最新读数，不加过渡动画
 * （读数已经按帧合并，再补 130 ms 的过渡只会让游标落后）。还没有读数时不画游标，[live] 变成 true 时淡入。
 */
@Composable
private fun LogScale(liveLux: () -> Float?, live: Boolean) {
    val cursor = rememberPresence(live)
    val colors = ToolboxTheme.colors
    val category = Category.LIGHT_COLOR.color
    // 最后画过的位置（0..1，NaN 表示还没有读数）；只在绘制阶段读写，不是状态
    val lastPosition = remember { floatArrayOf(Float.NaN) }
    val description = stringResource(R.string.light_scale_description)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(28.dp)
                .semantics { contentDescription = description },
        ) {
            val track = 8.dp.toPx()
            val r = 14.dp.toPx()
            drawRoundRect(
                color = colors.scaleTrack,
                topLeft = Offset(0f, 10.dp.toPx()),
                size = Size(size.width, track),
                cornerRadius = CornerRadius(track / 2),
            )
            val position = liveLux()?.let { LightMath.scalePosition(it) }?.also { lastPosition[0] = it } ?: lastPosition[0]
            if (!position.isNaN()) {
                // 游标中心按位置落在整条宽度上，两端收进半个游标，免得伸出色块
                val x = (position * size.width).coerceIn(r, size.width - r)
                drawCircle(colors.ink, radius = r, center = Offset(x, size.height / 2), alpha = cursor.value)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            stringArrayResource(R.array.light_scale_labels).forEach {
                Text(it, style = ToolboxTheme.typography.numericAxis, color = category.onContainerSecondary)
            }
        }
    }
}

/** 曝光换算卡片：只显示，不可点。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExposureCard(lux: Float?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val ev = lux?.let(LightMath::displayEv)
    val evText = ev?.let(LightMath::formatEv) ?: missing
    val shutterText = when (val d = ev?.let { LightMath.shutterDisplay(LightMath.shutterSeconds(it)) }) {
        is ShutterDisplay.Fraction -> stringResource(R.string.light_shutter_fraction, d.denominator)
        is ShutterDisplay.Seconds -> stringResource(R.string.light_shutter_seconds, d.text)
        null -> missing
    }
    val ready = rememberReadingSwap(ev == null, stringResource(R.string.light_ev, evText) to shutterText, "" to "")
    val (evShown, shutterShown) = ready.shown
    // 大字体时右边的数字换到下一行，不挤压左边的标题
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.card)
            .padding(18.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .padding(end = 12.dp),
        ) {
            Text(stringResource(R.string.light_exposure_title), style = typography.cardTitle, color = colors.ink)
            Text(stringResource(R.string.light_exposure_params), style = typography.label, color = colors.inkSecondary)
        }
        Row(modifier = Modifier.align(Alignment.CenterVertically).graphicsLayer { alpha = ready.alpha() }) {
            NumericText(
                text = evShown,
                style = typography.numericLabel,
                color = colors.inkSecondary,
                modifier = Modifier.alignByBaseline(),
            )
            Spacer(Modifier.width(12.dp))
            NumericText(
                text = shutterShown,
                style = typography.readingCardLarge,
                color = colors.ink,
                modifier = Modifier.alignByBaseline(),
            )
        }
    }
}

/**
 * 压暗模式：整屏纯黑，只留暗金色读数和退出提示。点任意处退出（返回键由页面入口处理）。
 * 铺满整屏，盖住页面上的一切；出现和消失用淡入淡出（减少动态效果时直接切换）。
 */
@Composable
private fun DimOverlay(visible: Boolean, lux: Float?, onExit: () -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    val exitLabel = stringResource(R.string.light_dim_exit)
    AnimatedVisibility(visible = visible, enter = motion.fadeEnter(), exit = motion.fadeExit()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.dimBackground)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = exitLabel,
                    onClick = onExit,
                )
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                NumericText(
                    text = lux?.let(LightMath::formatLux) ?: stringResource(R.string.value_missing),
                    style = typography.readingDim,
                    color = colors.dimReading,
                )
                Text(stringResource(R.string.light_unit), style = typography.pageTitle, color = colors.dimReading)
                Text(
                    text = stringResource(R.string.light_dim_hint),
                    style = typography.sectionLabel,
                    color = colors.dimHint,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 32.dp),
                )
            }
        }
    }
}

private fun referenceText(ref: LightReference): Int = when (ref) {
    LightReference.DARKER_THAN_MOONLIGHT -> R.string.light_ref_darker_than_moonlight
    LightReference.MOON_TO_CANDLE -> R.string.light_ref_moon_to_candle
    LightReference.DIM_CORRIDOR -> R.string.light_ref_dim_corridor
    LightReference.INDOOR -> R.string.light_ref_indoor
    LightReference.OVERCAST -> R.string.light_ref_overcast
    LightReference.SUNLIGHT -> R.string.light_ref_sunlight
}

@Composable
private fun lightInfoRows(maxRangeLux: Float?, hasBack: Boolean): List<InfoSheetRow> {
    val range = if (maxRangeLux != null) {
        stringResource(R.string.light_info_range_value, LightMath.formatLux(maxRangeLux))
    } else {
        stringResource(R.string.light_info_range_unknown)
    }
    return listOf(
        InfoSheetRow(stringResource(R.string.ui_info_measures), stringResource(if (hasBack) R.string.light_info_what_both else R.string.light_info_what)),
        InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.light_info_range, range)),
        InfoSheetRow(stringResource(R.string.ui_info_error), stringResource(if (hasBack) R.string.light_info_error_both else R.string.light_info_error)),
        InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.light_info_failure)),
    )
}

// ── 预览 ──

@Composable
private fun LightPreviewFrame(state: LightMeterUiState, recording: RecorderState = RecorderState.Idle) {
    ToolboxTheme(reducedMotion = true) {
        LightMeterScreen(
            state, liveLux = { state.lux }, onBack = {}, onDim = {}, onExitDim = {}, onRecord = {},
            recording = recording,
        )
    }
}

private val sample = LightMeterUiState(lux = 318f, min = 41f, average = 296f, max = 1_204f, maxRangeLux = 40_000f)

@Preview(name = "室内", widthDp = 390, heightDp = 844)
@Composable
private fun LightIndoorPreview() = LightPreviewFrame(sample)

@Preview(name = "有后置传感器 · 选后置", widthDp = 390, heightDp = 845)
@Composable
private fun LightBackPreview() = LightPreviewFrame(sample.copy(hasBack = true, side = LightSide.BACK))

@Preview(name = "有后置传感器 · 录制中", widthDp = 390, heightDp = 846)
@Composable
private fun LightBackRecordingPreview() = LightPreviewFrame(
    sample.copy(hasBack = true),
    recording = RecorderState.Recording("p", 83_000_000_000, 412, 9_876),
)

@Preview(name = "直射日光 · 360 dp · 录制中", widthDp = 360, heightDp = 740)
@Composable
private fun LightSunPreview() = LightPreviewFrame(
    sample.copy(lux = 98_765f, max = 100_000f),
    recording = RecorderState.Recording("p", 83_000_000_000, 412, 9_876),
)

@Preview(name = "压暗模式", widthDp = 390, heightDp = 844)
@Composable
private fun LightDimPreview() = LightPreviewFrame(sample.copy(dimmed = true))

@Preview(name = "没有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun LightNoSensorPreview() = LightPreviewFrame(LightMeterUiState(available = false))
