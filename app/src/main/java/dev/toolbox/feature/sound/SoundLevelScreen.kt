package dev.toolbox.feature.sound

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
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
import dev.toolbox.core.record.RecorderState
import dev.toolbox.core.record.StopRecordingWhenHidden
import dev.toolbox.core.record.isActive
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
import dev.toolbox.ui.components.RecordingActionRow
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ToolboxIcons
import dev.toolbox.ui.components.pressable
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled
import java.util.Locale
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

/** 声级计入口。签名固定，导航图直接调用。 */
@Composable
fun SoundLevelRoute(nav: AppNavigator) {
    val appContext = LocalContext.current.applicationContext
    val vm = appViewModel {
        SoundLevelViewModel(
            microphone = it.sources.microphone,
            calibration = SoundCalibration(PreferencesCalibrationStore(appContext)),
            records = { it.records },
            appScope = it.appScope,
        )
    }
    // 转场走完再订阅：麦克风不在页面展开的中途打开
    val state by vm.state.collectAsStateWhenSettled()
    val recording by vm.recorder.state.collectAsStateWithLifecycle()
    // 离开页面、切到后台：录制停止并保存（麦克风这时也关了）
    StopRecordingWhenHidden(vm.recorder)
    val toolName = stringResource(R.string.tool_sound_level)
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    LaunchedEffect(gate.state.isReady) { vm.setActive(gate.state.isReady) }
    val calibration = remember(vm) {
        CalibrationActions(
            onCompare = vm::startCompare,
            onCancelCompare = vm::cancelCompare,
            onApplyReference = vm::applyReference,
            onNudge = vm::nudgeOffset,
            onReset = vm::resetOffset,
        )
    }
    SoundLevelScreen(
        state = state,
        permission = gate.state,
        onPermissionAction = gate::performNextAction,
        onBack = nav::back,
        onRecord = { vm.toggleRecording(toolName) },
        onRawData = { nav.openDataSource(DataSourceId.MICROPHONE) },
        onRetry = vm::retry,
        calibration = calibration,
        recording = recording,
        onOpenRecord = nav::openRecord,
        onDismissRecording = vm::dismissRecording,
    )
}

/**
 * 声级计页面（无状态）。
 *
 * 读数每帧（约 20 ms）一变，所以底栏和说明卡的 lambda 只捕获它们自己用到的字段：
 * 读数变化时它们保持同一个实例，跳过重组，只有读数相关的几块跟着重组。
 *
 * 主读数区左上角的标签（「未校准 · 相对值」/「已校准 · −2.5 dB」）可以点，打开校准卡（[SoundCalibrationSheet]）。
 * 录制中这个标签不能点：改校准偏移会让录下的读数前后含义不同（每行也记了当时的偏移）。
 *
 * @param onRecord 录制按钮：没在录就开始，在录就停止。
 * @param recording 录制器的状态（`vm.recorder.state`），画按钮和上面的状态条。
 */
@Composable
fun SoundLevelScreen(
    state: SoundLevelUiState,
    permission: PermissionUiState,
    onPermissionAction: () -> Unit,
    onBack: () -> Unit,
    onRecord: () -> Unit,
    onRawData: () -> Unit,
    onRetry: () -> Unit = {},
    calibration: CalibrationActions = CalibrationActions.Noop,
    initiallyShowCalibration: Boolean = false,
    recording: RecorderState = RecorderState.Idle,
    onOpenRecord: (String) -> Unit = {},
    onDismissRecording: () -> Unit = {},
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showCalibration by rememberSaveable { mutableStateOf(initiallyShowCalibration) }
    val category = Category.SOUND.color
    val recordingActive = recording.isActive
    val canRecord = permission.isReady && state.failure == null
    val audioSource = state.audioSource
    val userOffsetDb = state.userOffsetDb
    val sheetState = calibrationSheetState(state)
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
            SoundCalibrationSheet(
                visible = showCalibration,
                onDismiss = {
                    showCalibration = false
                    // 关掉卡片时没测完、没输完的对比作废
                    calibration.onCancelCompare()
                },
                state = sheetState,
                actions = calibration,
            )
        },
    ) {
        val motion = ToolboxTheme.motion
        val m = state.measurement
        val failure = state.failure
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
                AnimatedContent(
                    targetState = slot,
                    modifier = Modifier.fillMaxWidth(),
                    transitionSpec = { motion.contentSwap() },
                    contentKey = { it::class },
                    label = "sound-panel",
                ) { shown ->
                    when (shown) {
                        is PanelSlot.Permission -> PermissionPrompt(
                            state = shown.permission,
                            rationale = stringResource(R.string.sound_rationale),
                            onAction = onPermissionAction,
                            containerColor = category.container,
                        )
                        is PanelSlot.Failure -> FailurePanel(shown.failure, onRetry)
                        PanelSlot.Level -> LevelPanel(
                            level = m?.levelDb,
                            clipping = m?.clipping == true,
                            noSignal = m?.noSignal == true,
                            userOffsetDb = userOffsetDb,
                            onCalibrate = if (recordingActive) null else ({ showCalibration = true }),
                        )
                    }
                }
            },
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGap)) {
                // 传格式化好的文字：最小 / 平均 / 最大多数帧不变，文字相同时这一排跳过重组
                StatsRow(min = formatDb(m?.minDb), avg = formatDb(m?.leqDb), max = formatDb(m?.maxDb))
                SpectrumCard(m?.spectrum)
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

/**
 * [above] 下面跟一块可有可无的内容（[value] 为 null 时没有）：出现、消失时连同间距 [gap] 一起展开、收起，
 * 外层列的固定间距不会跳。收起的过程中画的是最后一次的值。「减少动态效果」时直接出现、消失。
 */
@Composable
private fun <T : Any> FollowedBy(value: T?, gap: Dp, above: @Composable () -> Unit, below: @Composable (T) -> Unit) {
    val motion = ToolboxTheme.motion
    val last = remember { arrayOfNulls<Any>(1) }
    if (value != null) last[0] = value
    Column(Modifier.fillMaxWidth()) {
        above()
        AnimatedVisibility(visible = value != null, enter = motion.expandEnter(), exit = motion.collapseExit()) {
            @Suppress("UNCHECKED_CAST")
            val shown = last[0] as T?
            if (shown != null) {
                Column(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.height(gap))
                    below(shown)
                }
            }
        }
    }
}

/** 最小 / 平均 / 最大三格，单位 dB(A) 写在标签里。null 显示「—」。 */
@Composable
private fun StatsRow(min: String?, avg: String?, max: String?) {
    val missing = stringResource(R.string.value_missing)
    ReadingCardRow {
        ReadingCard(stringResource(R.string.sound_min), min ?: missing, size = ReadingCardSize.Small)
        ReadingCard(stringResource(R.string.sound_avg), avg ?: missing, size = ReadingCardSize.Small)
        ReadingCard(stringResource(R.string.sound_max), max ?: missing, size = ReadingCardSize.Small)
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

/**
 * 主读数区：校准标签、物理参照、大读数（LAF，dB(A)）、24 段电平条。
 *
 * @param level 当前 LAF（已含校准）；还没有读数或这一帧是数字静音时为 null，显示「—」。
 * @param noSignal 数字静音持续了一会儿，说明可能的原因。
 * @param userOffsetDb 当前音源的用户校准偏移，0 表示没校准。
 * @param onCalibrate 点校准标签：打开校准卡。录制中为 null，标签不能点。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LevelPanel(level: Float?, clipping: Boolean, noSignal: Boolean, userOffsetDb: Float, onCalibrate: (() -> Unit)?) {
    val category = Category.SOUND.color
    // 只把分档交给下面这一行：读数每帧都变，分档很少变，这一行就不用跟着重组
    val reference = level?.let(::referenceText)
    val calibrated = userOffsetDb != 0f
    InstrumentPanel(category.container) {
        // 削波时读数偏低，物理参照没有意义，换成红色提示；放不下时换行
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (clipping) Arrangement.spacedBy(8.dp) else SpaceBetweenMinGap,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            CalibrationChip(
                text = if (calibrated) {
                    stringResource(R.string.sound_calibrated, formatOffset(userOffsetDb))
                } else {
                    stringResource(R.string.sound_uncalibrated)
                },
                onClick = onCalibrate,
            )
            if (clipping) {
                StatusChip(stringResource(R.string.sound_clipping), tone = ChipTone.Alert)
            } else if (reference != null) {
                Text(
                    text = stringResource(R.string.sound_ref_format, stringResource(reference)),
                    style = ToolboxTheme.typography.sectionLabel,
                    color = category.onContainerSecondary,
                    // 和标签一样的上下留白：换行时，这一行和削波时的红色标签等高，主读数区不跳
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            }
        }
        val levelText = formatDb(level) ?: stringResource(R.string.value_missing)
        val description = stringResource(
            if (calibrated) R.string.sound_level_description_calibrated else R.string.sound_level_description,
            levelText,
        )
        HeroReading(
            value = levelText,
            unit = stringResource(R.string.sound_unit_dba),
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        // 数字静音：不给假读数，说明一句可能的原因，语气平和。进入有延时、退出立刻，不会来回闪，
        // 所以连同上面的间距一起展开、收起
        FollowedBy(value = Unit.takeIf { noSignal }, gap = PanelGap, above = { LevelBar(level) }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(PanelGap)) {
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
}

/** 主读数区（[InstrumentPanel] 默认）各块之间的间距。 */
private val PanelGap = 10.dp

/**
 * 主读数区左上角的校准标签：样子和状态标签（深底白字的胶囊）一样，后面多一个「›」表示能点，点了打开校准卡。
 * 可点区域补到 48 dp 高，按下整块缩放。[onClick] 为 null（录制中）时不能点，也不画「›」。
 */
@Composable
private fun CalibrationChip(text: String, onClick: (() -> Unit)?) {
    val colors = ToolboxTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = ToolboxDimens.MinTouchTarget)
            .pressable(enabled = onClick != null, onClickLabel = stringResource(R.string.sound_calibrate_action), onClick = { onClick?.invoke() }),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier
                .clip(ToolboxTheme.shapes.pill)
                .background(colors.ink)
                .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = text, style = ToolboxTheme.typography.chip, color = colors.onInk)
            // 返回箭头左右翻过来就是「›」
            if (onClick != null) Icon(
                imageVector = ToolboxIcons.Back,
                contentDescription = null,
                tint = colors.onInk,
                modifier = Modifier
                    .size(14.dp)
                    .graphicsLayer { scaleX = -1f },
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
 * 读数每 20 ms 来一个，130 ms 的过渡每次从当前位置重新起步，效果是平滑地追着读数走。
 */
@Composable
private fun LevelBar(levelDb: Float?) {
    val colors = ToolboxTheme.colors
    val motion = ToolboxTheme.motion
    val spec = remember(motion) { motion.readingSettle<Float>() }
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

/** 频谱卡片：28 根柱子，峰值那根用深色，右上角写峰值频率。原始信号的频谱，不做 A 计权，每帧更新。 */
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
 * 每帧（20 ms）来一组新高度，过渡从当前位置接着走，柱子不会逐帧跳。
 */
@Composable
private fun SpectrumBarsCanvas(spectrum: SpectrumBars?, modifier: Modifier) {
    val colors = ToolboxTheme.colors
    val accent = Category.SOUND.color.container
    val motion = ToolboxTheme.motion
    val spec = remember(motion) { motion.readingSettle<Float>() }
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
private fun SoundPreview(
    state: SoundLevelUiState,
    permission: PermissionUiState = granted,
    showCalibration: Boolean = false,
    recording: RecorderState = RecorderState.Idle,
) {
    ToolboxTheme(reducedMotion = true) {
        SoundLevelScreen(state, permission, {}, {}, {}, {}, {}, initiallyShowCalibration = showCalibration, recording = recording)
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

@Preview(name = "声级计 · 校准卡", widthDp = 390, heightDp = 844)
@Composable
private fun SoundCalibrationSheetPreview() = SoundPreview(calibratedState, showCalibration = true)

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
