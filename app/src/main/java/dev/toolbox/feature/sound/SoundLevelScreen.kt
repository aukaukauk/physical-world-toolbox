package dev.toolbox.feature.sound

import android.content.res.Resources
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.DataSourceId
import dev.toolbox.core.fixed
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.recordingViewModel
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.ui.color
import dev.toolbox.ui.components.FollowedBy
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.LiveCanvas
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.ShownReading
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.rememberLiveReading
import dev.toolbox.ui.components.rememberPresence
import dev.toolbox.ui.components.rememberReadingSwap
import dev.toolbox.ui.components.rememberStructure
import dev.toolbox.ui.components.rememberValueSwap
import dev.toolbox.ui.components.spoken
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/** 声级计入口。签名固定，导航图直接调用。 */
@Composable
fun SoundLevelRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = recordingViewModel {
        SoundLevelViewModel(
            microphone = it.sources.microphone,
            calibration = SoundCalibration(PreferencesCalibrationStore(appContext)),
            records = { it.records },
            appScope = it.appScope,
        )
    }
    // 转场走完再订阅：麦克风不在页面展开的中途打开
    val state = vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    val toolName = stringResource(R.string.tool_sound_level)
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    SoundLevelScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onRetry = vm::retry,
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/** 决定版式的那部分状态：出错没有，说明卡里写的音源和偏移。读数和频谱每 20 ms 一变，不放进来。 */
private data class SoundFrame(val failure: MicFailure?, val audioSource: MicAudioSource?, val userOffsetDb: Float) {
    constructor(state: SoundLevelUiState) : this(state.failure, state.audioSource, state.userOffsetDb)
}

/**
 * 声级计页面（无状态）。
 *
 * 读数每帧（约 20 ms）一变，页面这一层只取决定版式的几样（[SoundFrame]），变了才重组；
 * 大读数、电平条、三格统计和频谱各自去读 [state]，变了只更新自己那一块。
 *
 * 校准卡（[SoundCalibrationSheet]）暂时没有入口；以前存下的校准偏移照常计入读数。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun SoundLevelScreen(
    state: State<SoundLevelUiState>,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    onRetry: () -> Unit = {},
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.SOUND.color
    val frame by rememberStructure(state) { SoundFrame(state.value) }
    val failure = frame.failure
    val audioSource = frame.audioSource
    val userOffsetDb = frame.userOffsetDb
    val canRecord = permission.isReady && failure == null
    ToolScaffold(
        title = stringResource(R.string.tool_sound_level),
        onBack = onBack,
        backContentDescription = stringResource(R.string.sound_back),
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.sound_show_info),
        bottomBar = {
            RecordingActionRow(
                state = recording,
                onToggle = onRecord,
                onOpenRecord = onOpenRecord,
                onDismiss = onDismissRecording,
                enabled = canRecord,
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
                rows = soundInfoRows(audioSource?.let { stringResource(it.label) }.orEmpty(), userOffsetDb),
            )
        },
    ) {
        val slot = when {
            !permission.isReady -> PanelSlot.Permission(permission)
            failure != null -> PanelSlot.Failure(failure)
            else -> PanelSlot.Level
        }
        // 授权后三格读数和频谱卡片连同上面的间距一起展开（没有权限时只有权限提示）；外层列的固定间距不跳
        FollowedBy(
            value = Unit.takeIf { permission.isReady },
            gap = ToolboxDimens.SectionGap,
            above = {
                // 权限提示、出错面板、读数区之间按种类换（淡出淡入、高度过渡）；读数变化不触发过渡
                PanelSwap(target = slot, key = { it::class }, modifier = Modifier.fillMaxWidth(), label = "sound-panel") { shown ->
                    when (shown) {
                        is PanelSlot.Permission -> PermissionPrompt(
                            state = shown.permission,
                            rationale = stringResource(R.string.sound_rationale),
                            onAction = onPermissionAction,
                            containerColor = category.container,
                        )
                        is PanelSlot.Failure -> FailurePanel(shown.failure, onRetry)
                        PanelSlot.Level -> LevelPanel(state, calibrated = userOffsetDb != 0f)
                    }
                }
            },
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGap)) {
                StatsRow(state)
                SpectrumCard(state)
            }
        }
    }
}

/** 主读数区的位置上放什么。 */
private sealed interface PanelSlot {
    data class Permission(val permission: PermissionUiState) : PanelSlot
    data class Failure(val failure: MicFailure) : PanelSlot
    data object Level : PanelSlot
}

/** 三格统计写的字，还没有数的是 null。 */
private data class StatTexts(val min: String?, val avg: String?, val max: String?) {
    constructor(m: SoundMeasurement?) : this(formatDb(m?.minDb), formatDb(m?.leqDb), formatDb(m?.maxDb))
}

/** 最小 / 平均 / 最大三格，单位 dB(A) 写在标签里。没有数时显示「—」。多数帧里这三个数不变，写出来的字一样时三张卡都不用动。 */
@Composable
private fun StatsRow(state: State<SoundLevelUiState>) {
    val missing = stringResource(R.string.value_missing)
    val texts = rememberStructure(state) { StatTexts(state.value.measurement) }
    ReadingCardRow {
        ReadingCard(stringResource(R.string.sound_min), { texts.value.min ?: missing }, size = ReadingCardSize.Small)
        ReadingCard(stringResource(R.string.sound_avg), { texts.value.avg ?: missing }, size = ReadingCardSize.Small)
        ReadingCard(stringResource(R.string.sound_max), { texts.value.max ?: missing }, size = ReadingCardSize.Small)
    }
}

@Composable
private fun soundInfoRows(audioSourceName: String, userOffsetDb: Float): List<InfoSheetRow> = listOf(
    InfoSheetRow(stringResource(R.string.sound_info_what_label), stringResource(R.string.sound_info_what)),
    InfoSheetRow(stringResource(R.string.sound_info_range_label), stringResource(R.string.sound_info_range)),
    InfoSheetRow(
        stringResource(R.string.sound_info_error_label),
        stringResource(
            R.string.sound_info_error,
            audioSourceName.ifEmpty { stringResource(R.string.value_missing) },
            if (userOffsetDb == 0f) {
                stringResource(R.string.sound_info_error_uncalibrated)
            } else {
                stringResource(R.string.sound_info_error_calibrated, formatOffset(userOffsetDb))
            },
        ),
    ),
    InfoSheetRow(stringResource(R.string.sound_info_fail_label), stringResource(R.string.sound_info_fail)),
)

/** 主读数区里跟着读数走、但很少变的两样：是不是削波，物理参照是哪一句（字符串资源）。 */
private data class LevelLook(val clipping: Boolean, val reference: Int?) {
    constructor(m: SoundMeasurement?) : this(m?.clipping == true, m?.levelDb?.let(::referenceText))
}

/**
 * 主读数区：左上角「音量过大」（只在削波时出现）、右上角的物理参照、大读数（LAF，dB(A)）、24 段电平条。
 * 还没有读数、或者这一帧没有信号（数字静音）时读数是「—」，不另外提示。
 *
 * @param calibrated 当前音源校准过（只用于读屏的描述）。
 */
@Composable
private fun LevelPanel(state: State<SoundLevelUiState>, calibrated: Boolean) {
    val category = Category.SOUND.color
    val resources = LocalResources.current
    val missing = stringResource(R.string.value_missing)
    val look by rememberStructure(state) { LevelLook(state.value.measurement) }
    val clipping = look.clipping
    val chip = rememberPresence(clipping)
    val referenceLine = look.reference?.takeUnless { clipping }?.let { stringResource(R.string.sound_ref_format, stringResource(it)) }
    // 只在有没有这句话之间过渡：声音在两档之间来回时一秒能换好几次，换档直接换
    val referenceSwap = rememberValueSwap(referenceLine != null, referenceLine.orEmpty())
    InstrumentPanel(category.container) {
        // 顶上一行：左边「音量过大」（削波时读数偏低，物理参照没有意义，这时右边不写），右边是物理参照。
        // 标签不削波时也占着高度（看不见），所以削波与否主读数区都不跳
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StatusChip(
                stringResource(R.string.sound_clipping),
                modifier = Modifier
                    .graphicsLayer { alpha = chip.value }
                    .then(if (clipping) Modifier else Modifier.clearAndSetSemantics { }),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = referenceSwap.shown,
                style = ToolboxTheme.typography.sectionLabel,
                color = category.onContainerSecondary,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f).graphicsLayer { alpha = referenceSwap.alpha() },
            )
        }
        HeroReading(
            value = { formatDb(state.value.measurement?.levelDb) },
            unit = stringResource(R.string.sound_unit_dba),
            modifier = Modifier.spoken(clear = false) {
                resources.getString(
                    if (calibrated) R.string.sound_level_description_calibrated else R.string.sound_level_description,
                    formatDb(state.value.measurement?.levelDb) ?: missing,
                )
            },
        )
        LevelBar(state)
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

private fun referenceText(spl: Float): Int = when (SoundMath.referenceBucket(spl)) {
    0 -> R.string.sound_ref_0
    1 -> R.string.sound_ref_1
    2 -> R.string.sound_ref_2
    3 -> R.string.sound_ref_3
    4 -> R.string.sound_ref_4
    else -> R.string.sound_ref_5
}

/**
 * 24 段电平条，如实跟随读数（读数过渡，不回弹）。读数变化不重组，亮着的段数变了才重画这一条。
 * 读数每 20 ms 来一个，130 ms 的过渡每次从当前位置重新起步，效果是平滑地追着读数走。
 */
@Composable
private fun LevelBar(state: State<SoundLevelUiState>) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    // 没有信号时电平条回到全灭
    val target = remember(state) { { state.value.measurement?.levelDb ?: SoundMath.LEVEL_BAR_LOW_DB } }
    val level = remember(target) { LevelMotion(Snapshot.withoutReadObservation(target)) }
    val lit = remember(level) { mutableIntStateOf(level.lit) }
    LaunchedEffect(level, motion) {
        val spec = motion.readingSettle<Float>()
        snapshotFlow(target).collectLatest { db ->
            level.aimAt(db)
            animate(0f, 1f, animationSpec = spec) { progress, _ -> lit.intValue = level.moveTo(progress) }
        }
    }
    LiveCanvas(
        Modifier
            .fillMaxWidth()
            .height(28.dp),
    ) {
        val n = SoundMath.LEVEL_SEGMENTS
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (n - 1)) / n
        val radius = CornerRadius(5.dp.toPx())
        val on = lit.intValue
        for (i in 0 until n) {
            drawRoundRect(
                color = if (i < on) colors.ink else colors.meterOff,
                topLeft = Offset(i * (w + gap), 0f),
                size = Size(w, size.height),
                cornerRadius = radius,
            )
        }
    }
}

/** 频谱卡片：28 根柱子，峰值那根用深色，右上角写峰值频率。原始信号的频谱，不做 A 计权，每帧更新。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpectrumCard(state: State<SoundLevelUiState>) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val resources = LocalResources.current
    val missing = stringResource(R.string.value_missing)
    val noPeak = stringResource(R.string.sound_peak, missing)
    val peak = rememberLiveReading(null) {
        state.value.measurement?.spectrum?.peakHz?.let { resources.getString(R.string.sound_peak, formatHz(it, resources)) }
    }
    val absent = peak.absent
    val peakSwap = rememberReadingSwap(absent, if (absent) ({ noPeak }) else peak.text, ShownReading.Blank.text)
    // 峰值的位数一秒能变好几次（「98 Hz」「125 Hz」「1.2 kHz」来回跳）。按最长的写法留好宽度、靠右写，
    // 位数变了只重写这几个字；宽度跟着位数走的话，每变一次整个页面都要重新布局
    val measurer = rememberTextMeasurer()
    val longest = stringResource(R.string.sound_peak, stringResource(R.string.sound_khz, "00.0"))
    val peakStyle = typography.numericCaption
    val peakWidth = remember(measurer, longest, peakStyle) { measurer.measure(longest, peakStyle).size.width }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.card, ToolboxTheme.shapes.tile)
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
                text = peakSwap.shown,
                style = peakStyle,
                color = colors.inkSecondary,
                textAlign = TextAlign.End,
                modifier = Modifier
                    .widthIn(min = with(LocalDensity.current) { peakWidth.toDp() })
                    .graphicsLayer { alpha = peakSwap.alpha() },
            )
        }
        SpectrumBarsCanvas(
            state = state,
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
                .spoken {
                    val hz = state.value.measurement?.spectrum?.peakHz
                    resources.getString(R.string.sound_spectrum_description, if (hz == null) missing else formatHz(hz, resources))
                },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(R.string.sound_axis_20, R.string.sound_axis_200, R.string.sound_axis_2k, R.string.sound_axis_20k).forEach {
                NumericText(stringResource(it), style = typography.numericAxis, color = colors.inkSecondary)
            }
        }
    }
}

/**
 * 柱子从上一组高度过渡到新的一组（读数过渡 130 ms，不回弹）。
 * 每帧（20 ms）来一组新高度，过渡从当前位置接着走，柱子不会逐帧跳。新的一组不重组，有柱子动了才重画这一块。
 */
@Composable
private fun SpectrumBarsCanvas(state: State<SoundLevelUiState>, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val accent = Category.SOUND.color.container
    val motion = ToolboxTheme.motion
    val bands = SoundMath.SPECTRUM_BANDS
    val bars = remember { BarMotion(bands) }
    // 柱子的高度不是状态：有哪根动了就加一，画的时候读它
    val moves = remember { mutableIntStateOf(0) }
    val path = remember { Path() }
    LaunchedEffect(state, motion) {
        val spec = motion.readingSettle<Float>()
        snapshotFlow { state.value.measurement?.spectrum }.collectLatest { spectrum ->
            bars.aimAt(spectrum?.heights)
            animate(0f, 1f, animationSpec = spec) { progress, _ -> if (bars.moveTo(progress)) moves.intValue++ }
        }
    }
    // 峰值在哪根，画的时候才读；组合里只看有没有
    val peak = rememberStructure(state) { state.value.measurement?.spectrum?.peakIndex ?: -1 }
    val hasPeak by rememberStructure(state) { (state.value.measurement?.spectrum?.peakIndex ?: -1) >= 0 }
    val peakPresence = rememberPresence(hasPeak)
    // 最后的峰值柱，深色淡出时还画在那里；只在绘制阶段读写，不是状态
    val lastPeak = remember { intArrayOf(-1) }
    LiveCanvas(modifier) {
        moves.intValue
        if (peak.value >= 0) lastPeak[0] = peak.value
        val peakColor = lerp(accent, colors.ink, peakPresence.value)
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (bands - 1)) / bands
        val minH = 4.dp.toPx()
        val top = CornerRadius(4.dp.toPx())
        val bottom = CornerRadius(2.dp.toPx())
        for (i in 0 until bands) {
            val h = (bars[i] * size.height).coerceIn(minH, size.height)
            val x = i * (w + gap)
            path.reset()
            path.addRoundRect(
                RoundRect(
                    left = x, top = size.height - h, right = x + w, bottom = size.height,
                    topLeftCornerRadius = top, topRightCornerRadius = top,
                    bottomRightCornerRadius = bottom, bottomLeftCornerRadius = bottom,
                ),
            )
            drawPath(path, if (i == lastPeak[0]) peakColor else accent)
        }
    }
}

/** 分贝读数，一位小数，负号用 U+2212；没有读数时为 null。 */
internal fun formatDb(value: Float?): String? =
    if (value == null || value.isNaN()) null else fixed(value, 1).replace('-', '−')

private fun formatHz(hz: Float, resources: Resources): String =
    if (hz >= 1000f) {
        resources.getString(R.string.sound_khz, fixed(hz / 1000f, 1))
    } else {
        resources.getString(R.string.sound_hz, hz.roundToInt().toString())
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
private fun SoundPreview(
    state: SoundLevelUiState,
    permission: PermissionUiState = granted,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        SoundLevelScreen(rememberUpdatedState(state), permission, {}, {}, {}, {}, {}, recording = recording)
    }
}

private val calibratedState = SoundLevelUiState(
    sampleMeasurement(),
    audioSource = MicAudioSource.UNPROCESSED,
    calibrationSource = MicAudioSource.UNPROCESSED,
    userOffsets = mapOf(MicAudioSource.UNPROCESSED to -2.5f),
    calibrationReady = true,
)

@Preview(name = "声级计 · 测量中", widthDp = 390, heightDp = 844)
@Composable
private fun SoundMeasuringPreview() =
    SoundPreview(SoundLevelUiState(sampleMeasurement(), audioSource = MicAudioSource.UNPROCESSED))

@Preview(name = "声级计 · 已校准", widthDp = 390, heightDp = 844)
@Composable
private fun SoundCalibratedPreview() = SoundPreview(calibratedState)

@Preview(name = "声级计 · 削波", widthDp = 390, heightDp = 844)
@Composable
private fun SoundClippingPreview() =
    SoundPreview(SoundLevelUiState(sampleMeasurement(level = 104.6f, clipping = true)))

@Preview(name = "声级计 · 等待第一帧", widthDp = 390, heightDp = 844)
@Composable
private fun SoundWaitingPreview() = SoundPreview(SoundLevelUiState())

@Preview(name = "声级计 · 没有信号", widthDp = 390, heightDp = 844)
@Composable
private fun SoundNoSignalPreview() = SoundPreview(
    SoundLevelUiState(
        SoundMeasurement(
            levelDb = null, minDb = Float.NaN, leqDb = Float.NaN, maxDb = Float.NaN, clipping = false,
            spectrum = SpectrumBars.EMPTY, noSignal = true,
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

@Preview(name = "声级计 · 360dp 大字体 · 录制中", widthDp = 360, heightDp = 800, fontScale = 1.5f)
@Composable
private fun SoundNarrowPreview() = SoundPreview(
    SoundLevelUiState(sampleMeasurement(clipping = true)),
    recording = RecorderState.Recording("p", 83_000_000_000, 4_150, 61_234),
)
