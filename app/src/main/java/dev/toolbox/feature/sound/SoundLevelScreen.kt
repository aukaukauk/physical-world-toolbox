package dev.toolbox.feature.sound

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxTheme
import java.util.Locale
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/** 声级计入口。签名固定，导航图直接调用。 */
@Composable
fun SoundLevelRoute(nav: AppNavigator) {
    val vm = appViewModel { SoundLevelViewModel(it.sources.microphone) }
    val state by vm.state.collectAsStateWithLifecycle()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    SoundLevelScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onRecord = vm::onRecord,
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onRetry = vm::retry,
    )
}

/** 声级计页面（无状态）。 */
@Composable
fun SoundLevelScreen(
    state: SoundLevelUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    onRetry: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    ToolScaffold(
        title = stringResource(R.string.tool_sound_level),
        onBack = onBack,
        backContentDescription = stringResource(R.string.sound_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.sound_show_info),
        bottomBar = {
            ToolActionRow(
                primary = {
                    PrimaryActionButton(
                        text = stringResource(if (state.recordHint) R.string.sound_later_version else R.string.sound_record),
                        onClick = onRecord,
                        modifier = Modifier.fillMaxWidth(),
                        recordDot = true,
                    )
                },
                secondary = { SecondaryActionButton(stringResource(R.string.action_raw_data), onRawData) },
            )
        },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.sound_info_title),
                closeContentDescription = stringResource(R.string.sound_close_info),
                rows = soundInfoRows(state.audioSource?.let { stringResource(it.label) }.orEmpty()),
            )
        },
    ) {
        if (!permission.isReady) {
            PermissionPrompt(
                state = permission,
                rationale = stringResource(R.string.sound_rationale),
                onAction = onPermissionAction,
                containerColor = category.container,
            )
        } else {
            val m = state.measurement
            val missing = stringResource(R.string.value_missing)
            val failure = state.failure
            if (failure != null) FailurePanel(failure, onRetry) else LevelPanel(m)
            ReadingCardRow {
                ReadingCard(stringResource(R.string.sound_min), formatDb(m?.minDb) ?: missing, size = ReadingCardSize.Small)
                ReadingCard(stringResource(R.string.sound_avg), formatDb(m?.leqDb) ?: missing, size = ReadingCardSize.Small)
                ReadingCard(stringResource(R.string.sound_max), formatDb(m?.maxDb) ?: missing, size = ReadingCardSize.Small)
            }
            SpectrumCard(m?.spectrum)
        }
    }
}

@Composable
private fun soundInfoRows(audioSourceName: String): List<InfoSheetRow> = listOf(
    InfoSheetRow(stringResource(R.string.sound_info_what_label), stringResource(R.string.sound_info_what)),
    InfoSheetRow(stringResource(R.string.sound_info_range_label), stringResource(R.string.sound_info_range)),
    InfoSheetRow(
        stringResource(R.string.sound_info_error_label),
        stringResource(R.string.sound_info_error, audioSourceName.ifEmpty { stringResource(R.string.value_missing) }),
    ),
    InfoSheetRow(stringResource(R.string.sound_info_fail_label), stringResource(R.string.sound_info_fail)),
)

/** 主读数区：标签、物理参照、大读数、24 段电平条。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LevelPanel(m: SoundMeasurement?) {
    val category = Category.SOUND.color
    InstrumentPanel(category.container) {
        val clipping = m?.clipping == true
        // 削波时读数偏低，物理参照没有意义，换成红色提示；放不下时换行
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (clipping) Arrangement.spacedBy(8.dp) else SpaceBetweenMinGap,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(stringResource(R.string.sound_uncalibrated))
            val level = m?.levelDb
            if (clipping) {
                StatusChip(stringResource(R.string.sound_clipping), tone = ChipTone.Alert)
            } else if (level != null) {
                Text(
                    text = stringResource(R.string.sound_ref_format, stringResource(referenceText(level))),
                    style = ToolboxTheme.typography.sectionLabel,
                    color = category.onContainerSecondary,
                    // 和标签一样的上下留白：换行时，这一行和削波时的红色标签等高，主读数区不跳
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
        }
        val levelText = formatDb(m?.levelDb) ?: stringResource(R.string.value_missing)
        val description = stringResource(R.string.sound_level_description, levelText)
        HeroReading(
            value = levelText,
            unit = stringResource(R.string.sound_unit_db),
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        LevelBar(m?.levelDb)
        if (m?.noSignal == true) {
            // 数字静音：不给假读数，说明一句可能的原因，语气平和
            Text(
                text = stringResource(R.string.sound_no_signal),
                style = ToolboxTheme.typography.bodyStrong,
                color = category.content,
            )
            Text(
                text = stringResource(R.string.sound_no_signal_hint),
                style = ToolboxTheme.typography.label,
                color = category.onContainerSecondary,
            )
        }
    }
}

/**
 * 麦克风打不开或中途断了：占主读数区的位置，说明原因，给「重试」。不显示出错前的读数。
 */
@Composable
private fun FailurePanel(failure: MicFailure, onRetry: () -> Unit) {
    InstrumentPanel(
        containerColor = Category.SOUND.color.container,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(
            text = stringResource(
                when (failure) {
                    MicFailure.OPEN_FAILED -> R.string.sound_mic_open_failed
                    MicFailure.STREAM_ERROR -> R.string.sound_mic_stream_error
                },
            ),
            style = ToolboxTheme.typography.cardTitle,
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.padding(top = 2.dp),
        )
        PrimaryActionButton(
            text = stringResource(R.string.sound_mic_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 一行放得下时两端对齐、间距至少 8 dp；放不下时换行，换下去的那项靠左。 */
private val SpaceBetweenMinGap = object : Arrangement.Horizontal {
    override val spacing = 8.dp

    override fun Density.arrange(totalSize: Int, sizes: IntArray, layoutDirection: LayoutDirection, outPositions: IntArray) =
        with(Arrangement.SpaceBetween) { arrange(totalSize, sizes, layoutDirection, outPositions) }
}

private fun referenceText(spl: Float): Int = when (SoundMath.referenceBucket(spl)) {
    0 -> R.string.sound_ref_0
    1 -> R.string.sound_ref_1
    2 -> R.string.sound_ref_2
    3 -> R.string.sound_ref_3
    4 -> R.string.sound_ref_4
    else -> R.string.sound_ref_5
}

/**
 * 24 段电平条，如实跟随读数（读数过渡，不回弹）。电平在绘制阶段读取，读数变化只重绘。
 */
@Composable
private fun LevelBar(levelDb: Float?) {
    val colors = ToolboxTheme.colors
    val spec = ToolboxTheme.motion.readingSettle<Float>()
    val level = remember { Animatable(levelDb ?: SoundMath.LEVEL_BAR_LOW_DB) }
    LaunchedEffect(levelDb) {
        // 没有信号时电平条回到全灭
        level.animateTo(levelDb ?: SoundMath.LEVEL_BAR_LOW_DB, spec)
    }
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(28.dp),
    ) {
        val n = SoundMath.LEVEL_SEGMENTS
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val radius = CornerRadius(5.dp.toPx())
        val lit = SoundMath.litSegments(level.value)
        for (i in 0 until n) {
            drawRoundRect(
                color = if (i < lit) colors.ink else colors.meterOff,
                topLeft = Offset(i * (w + gap), 0f),
                size = Size(w, size.height),
                cornerRadius = radius,
            )
        }
    }
}

/** 频谱卡片：28 根柱子，峰值那根用深色，右上角写峰值频率。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpectrumCard(spectrum: SpectrumBars?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val peakText = formatHz(spectrum?.peakHz)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(colors.card)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.sound_spectrum), style = typography.cardTitle, color = colors.ink)
            NumericText(
                text = stringResource(R.string.sound_peak, peakText),
                style = typography.numericCaption,
                color = colors.inkSecondary,
            )
        }
        val description = stringResource(R.string.sound_spectrum_description, peakText)
        SpectrumBarsCanvas(
            spectrum = spectrum,
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .semantics { contentDescription = description },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(R.string.sound_axis_20, R.string.sound_axis_200, R.string.sound_axis_2k, R.string.sound_axis_20k).forEach {
                NumericText(stringResource(it), style = typography.numericAxis, color = colors.inkSecondary)
            }
        }
    }
}

/**
 * 柱子从上一组高度过渡到新的一组（读数过渡 130 ms，不回弹）。过渡进度在绘制阶段读取。
 */
@Composable
private fun SpectrumBarsCanvas(spectrum: SpectrumBars?, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val accent = Category.SOUND.color.container
    val spec = ToolboxTheme.motion.readingSettle<Float>()
    val bands = SoundMath.SPECTRUM_BANDS
    val from = remember { FloatArray(bands) }
    val to = remember { FloatArray(bands) }
    val progress = remember { Animatable(1f) }
    val path = remember { Path() }
    LaunchedEffect(spectrum) {
        val p = progress.value
        for (i in 0 until bands) {
            from[i] = from[i] + (to[i] - from[i]) * p
            to[i] = spectrum?.heights?.getOrNull(i) ?: 0f
        }
        progress.snapTo(0f)
        progress.animateTo(1f, spec)
    }
    val peak = spectrum?.peakIndex ?: -1
    Canvas(modifier) {
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (bands - 1)) / bands
        val minH = 4.dp.toPx()
        val top = CornerRadius(4.dp.toPx())
        val bottom = CornerRadius(2.dp.toPx())
        val p = progress.value
        for (i in 0 until bands) {
            val v = from[i] + (to[i] - from[i]) * p
            val h = (v * size.height).coerceIn(minH, size.height)
            val x = i * (w + gap)
            path.reset()
            path.addRoundRect(
                RoundRect(
                    left = x, top = size.height - h, right = x + w, bottom = size.height,
                    topLeftCornerRadius = top, topRightCornerRadius = top,
                    bottomRightCornerRadius = bottom, bottomLeftCornerRadius = bottom,
                ),
            )
            drawPath(path, if (i == peak) colors.ink else accent)
        }
    }
}

/** 分贝读数，一位小数，负号用 U+2212；没有读数时为 null。 */
internal fun formatDb(value: Float?): String? =
    if (value == null || value.isNaN()) null else String.format(Locale.ROOT, "%.1f", value).replace('-', '−')

@Composable
private fun formatHz(hz: Float?): String = when {
    hz == null -> stringResource(R.string.value_missing)
    hz >= 1000f -> stringResource(R.string.sound_khz, String.format(Locale.ROOT, "%.1f", hz / 1000f))
    else -> stringResource(R.string.sound_hz, hz.roundToInt().toString())
}

// ---- 预览 ----

/** 预览用的频谱：中低频高、往两端下降，峰值在 9 号柱附近（约 200 Hz），和原型的样子一致。 */
internal fun sampleSpectrum(loudness: Float = 0.7f): SpectrumBars {
    val heights = FloatArray(SoundMath.SPECTRUM_BANDS) { i ->
        val shape = exp(-((i - 9) / 7.0).pow(2)).toFloat() * 0.8f + 0.25f - i * 0.004f
        val wobble = 0.85f + 0.3f * ((i * 37) % 11) / 10f
        (loudness * shape * wobble).coerceIn(0f, 1f)
    }
    val peak = heights.indices.maxBy { heights[it] }
    return SpectrumBars(heights, peak, 20f * 1000f.pow(peak / 27f))
}

internal fun sampleMeasurement(level: Float = 46.2f, clipping: Boolean = false) = SoundMeasurement(
    levelDb = level,
    minDb = 38.4f,
    leqDb = 47.9f,
    maxDb = maxOf(level, 73.9f),
    clipping = clipping,
    spectrum = sampleSpectrum(((level - 20f) / 60f).coerceIn(0.1f, 1f)),
)

private val granted = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.Granted)

@Composable
private fun SoundPreview(state: SoundLevelUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        SoundLevelScreen(state, permission, {}, {}, {}, {}, {})
    }
}

@Preview(name = "声级计 · 测量中", widthDp = 390, heightDp = 844)
@Composable
private fun SoundMeasuringPreview() =
    SoundPreview(SoundLevelUiState(sampleMeasurement(), audioSource = MicAudioSource.UNPROCESSED))

@Preview(name = "声级计 · 削波", widthDp = 390, heightDp = 844)
@Composable
private fun SoundClippingPreview() =
    SoundPreview(SoundLevelUiState(sampleMeasurement(level = 104.6f, clipping = true)))

@Preview(name = "声级计 · 等待第一段", widthDp = 390, heightDp = 844)
@Composable
private fun SoundWaitingPreview() = SoundPreview(SoundLevelUiState())

@Preview(name = "声级计 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun SoundNoSignalPreview() = SoundPreview(
    SoundLevelUiState(
        SoundMeasurement(
            levelDb = null, minDb = Float.NaN, leqDb = Float.NaN, maxDb = Float.NaN, clipping = false,
            spectrum = SpectrumBars(FloatArray(SoundMath.SPECTRUM_BANDS), -1, null),
        ),
    ),
)

@Preview(name = "声级计 · 麦克风打不开", widthDp = 390, heightDp = 844)
@Composable
private fun SoundFailedPreview() = SoundPreview(SoundLevelUiState(failure = MicFailure.OPEN_FAILED))

@Preview(name = "声级计 · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun SoundPermissionPreview() = SoundPreview(
    SoundLevelUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
)

@Preview(name = "声级计 · 永久拒绝", widthDp = 390, heightDp = 844)
@Composable
private fun SoundDeniedPreview() = SoundPreview(
    SoundLevelUiState(),
    PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.PermanentlyDenied),
)

@Preview(name = "声级计 · 360dp 大字体 · 录制提示", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun SoundNarrowPreview() =
    SoundPreview(SoundLevelUiState(sampleMeasurement(clipping = true), recordHint = true))
