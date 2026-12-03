package dev.toolbox.feature.light

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.feature.level.EqualHeightCardRow
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard

import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxTheme
import kotlinx.coroutines.flow.collectLatest

/** 测光表入口。签名固定，导航图直接调用。 */
@Composable
fun LightMeterRoute(nav: AppNavigator) {
    val vm = appViewModel { LightMeterViewModel(it.sources) }
    val state by vm.state.collectAsStateWithLifecycle()
    // 游标每条读数都动：只传 State，在绘制阶段读
    val lux = vm.lux.collectAsStateWithLifecycle()

    ScreenBrightnessOverride(minimum = state.dimmed)
    BackHandler(enabled = state.dimmed) { vm.setDimmed(false) }

    LightMeterScreen(
        state = state,
        liveLux = { lux.value },
        onBack = nav::back,
        onDim = { vm.setDimmed(true) },
        onExitDim = { vm.setDimmed(false) },
        onRecord = vm::onRecord,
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
 * 测光表页面，只收状态。
 *
 * @param liveLux 最新照度，每条读数都可能变；只在绘制阶段调用（刻度条游标）。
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
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.LIGHT_COLOR.color
    val missing = stringResource(R.string.value_missing)
    ToolScaffold(
        title = stringResource(R.string.tool_light_meter),
        onBack = onBack,
        backContentDescription = stringResource(R.string.light_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.light_show_info),
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(R.string.light_dim),
                        onClick = onDim,
                        enabled = state.available,
                    )
                },
                secondary = {
                    SecondaryActionButton(
                        text = stringResource(if (state.recordingNotice) R.string.light_record_later else R.string.light_record),
                        onClick = onRecord,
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
                rows = lightInfoRows(state.maxRangeLux),
            )
            DimOverlay(visible = state.dimmed, lux = state.lux, onExit = onExitDim)
        },
    ) {
        InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StatusChip(stringResource(R.string.light_chip_screen))
            if (!state.available) {
                Text(
                    text = stringResource(R.string.light_no_sensor),
                    style = ToolboxTheme.typography.bodyStrong,
                    color = ToolboxTheme.colors.ink,
                )
                return@InstrumentPanel
            }
            val lux = state.lux
            HeroReading(
                value = lux?.let(LightMath::formatLux) ?: missing,
                unit = stringResource(R.string.light_unit),
            )
            Text(
                text = if (lux == null) {
                    stringResource(R.string.light_waiting)
                } else {
                    stringResource(R.string.light_reference, stringResource(referenceText(LightMath.reference(lux))))
                },
                style = ToolboxTheme.typography.bodyStrong,
                color = category.onContainerSecondary,
            )
            LogScale(liveLux = liveLux)
        }
        if (!state.available) return@ToolScaffold
        EqualHeightCardRow {
            ReadingCard(stringResource(R.string.light_min), state.min?.let(LightMath::formatLux) ?: missing, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.light_avg), state.average?.let(LightMath::formatLux) ?: missing, size = ReadingCardSize.Small)
            ReadingCard(stringResource(R.string.light_max), state.max?.let(LightMath::formatLux) ?: missing, size = ReadingCardSize.Small)
        }
        ExposureCard(lux = state.lux)
    }
}

/** 1 到 100 k 的对数刻度条和游标。游标位置在绘制阶段读，跟随用读数短过渡（130 ms，不回弹）。 */
@Composable
private fun LogScale(liveLux: () -> Float?) {
    val colors = ToolboxTheme.colors
    val category = Category.LIGHT_COLOR.color
    val motion = ToolboxTheme.motion
    val position = remember { Animatable(0f) }
    var seen by remember { mutableStateOf(false) }
    val spec = remember(motion) { motion.readingSettle<Float>() }
    LaunchedEffect(spec) {
        snapshotFlow { liveLux() }.collectLatest { lux ->
            if (lux == null) return@collectLatest
            val target = LightMath.scalePosition(lux)
            // 第一条读数直接就位，不从左端滑过来
            if (!seen) {
                position.snapTo(target)
                seen = true
            } else {
                position.animateTo(target, spec)
            }
        }
    }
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
            if (seen) {
                // 游标中心按位置落在整条宽度上，两端收进半个游标，免得伸出色块
                val x = (position.value * size.width).coerceIn(r, size.width - r)
                drawCircle(colors.ink, radius = r, center = Offset(x, size.height / 2))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            stringArrayResource(R.array.light_scale_labels).forEach {
                Text(it, style = ToolboxTheme.typography.numericAxis, color = category.onContainerSecondary)
            }
        }
    }
}

/** 曝光换算卡片：只显示，不可点（原型是链接，这一版不做曝光工具）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExposureCard(lux: Float?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val ev = lux?.let(LightMath::ev)
    val evText = ev?.let(LightMath::formatEv) ?: missing
    val shutterText = when (val d = ev?.let { LightMath.shutterDisplay(LightMath.shutterSeconds(it)) }) {
        is ShutterDisplay.Fraction -> stringResource(R.string.light_shutter_fraction, d.denominator)
        is ShutterDisplay.Seconds -> stringResource(R.string.light_shutter_seconds, d.text)
        null -> missing
    }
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
        Row(modifier = Modifier.align(Alignment.CenterVertically)) {
            NumericText(
                text = stringResource(R.string.light_ev, evText),
                style = typography.numericLabel,
                color = colors.inkSecondary,
                modifier = Modifier.alignByBaseline(),
            )
            Spacer(Modifier.width(12.dp))
            NumericText(
                text = shutterText,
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
private fun lightInfoRows(maxRangeLux: Float?): List<InfoSheetRow> {
    val range = if (maxRangeLux != null) {
        stringResource(R.string.light_info_range_value, LightMath.formatLux(maxRangeLux))
    } else {
        stringResource(R.string.light_info_range_unknown)
    }
    return listOf(
        InfoSheetRow(stringResource(R.string.light_info_what_label), stringResource(R.string.light_info_what)),
        InfoSheetRow(stringResource(R.string.light_info_range_label), stringResource(R.string.light_info_range, range)),
        InfoSheetRow(stringResource(R.string.light_info_error_label), stringResource(R.string.light_info_error)),
        InfoSheetRow(stringResource(R.string.light_info_failure_label), stringResource(R.string.light_info_failure)),
    )
}

// ── 预览 ──

@Composable
private fun LightPreviewFrame(state: LightMeterUiState) {
    ToolboxTheme(reducedMotion = true) {
        LightMeterScreen(state, liveLux = { state.lux }, onBack = {}, onDim = {}, onExitDim = {}, onRecord = {})
    }
}

private val sample = LightMeterUiState(lux = 318f, min = 41f, average = 296f, max = 1_204f, maxRangeLux = 40_000f)

@Preview(name = "室内", widthDp = 390, heightDp = 844)
@Composable
private fun LightIndoorPreview() = LightPreviewFrame(sample)

@Preview(name = "直射日光 · 360 dp", widthDp = 360, heightDp = 740)
@Composable
private fun LightSunPreview() = LightPreviewFrame(sample.copy(lux = 98_765f, max = 100_000f, recordingNotice = true))

@Preview(name = "压暗模式", widthDp = 390, heightDp = 844)
@Composable
private fun LightDimPreview() = LightPreviewFrame(sample.copy(dimmed = true))

@Preview(name = "没有传感器", widthDp = 390, heightDp = 844)
@Composable
private fun LightNoSensorPreview() = LightPreviewFrame(LightMeterUiState(available = false))
