package dev.toolbox.feature.noiserng

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionPrompt
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.permission.rememberPermissionGate
import dev.toolbox.core.source.SensorStatus
import dev.toolbox.core.source.audio.MicAudioSource
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.core.source.audio.MicStatus
import dev.toolbox.feature.dice.HISTORY_ROWS
import dev.toolbox.feature.dice.HistoryRow
import dev.toolbox.feature.dice.ResultHistoryCard
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ChipTone
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InfoSheetRow
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.components.ScrollingOptionGroup
import dev.toolbox.ui.components.SecondaryActionButton
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.StepperRow
import dev.toolbox.ui.components.ToolActionRow
import dev.toolbox.ui.components.ToolPill
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.haptics.QuietHaptics
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.collectAsStateWhenSettled

/** 噪声随机数入口。签名固定，导航图直接调用。 */
@Composable
fun NoiseRngRoute(nav: AppNavigator) {
    val vm = appViewModel { c ->
        NoiseRngViewModel(
            mic = c.sources.microphone?.let { m -> MicInput(m.readings, m.status, m::retry) },
            sensors = NoiseSource.entries.filter { it != NoiseSource.MIC }.mapNotNull { s ->
                c.sources.sensor(s.dataSource)?.let { source ->
                    s to SensorInput(source.readings(NoiseParams.SAMPLE_PERIOD_MICROS), source.status, source.info.resolution)
                }
            }.toMap(),
            options = c.options.of(ToolId.NOISE_RNG),
        )
    }
    val state by vm.state.collectAsStateWhenSettled()
    val gate = rememberPermissionGate(AppPermission.MICROPHONE)
    // 点了「使用麦克风」而还没有权限时才出权限提示；进页面不出（只靠运动传感器也能用）
    var asked by rememberSaveable { mutableStateOf(false) }
    // 本页读运动传感器和麦克风：马达一振就进了要取噪声的读数，而且是和按键同步、可以预测的信号。整页不出触感
    QuietHaptics(active = true, reason = "noiserng")
    val ready = gate.state.isReady
    LaunchedEffect(ready) {
        // 权限被收回时麦克风一并关掉；刚拿到权限而且是用户点了「使用麦克风」要的：打开
        vm.setMicPermitted(ready)
        if (ready && asked) {
            asked = false
            vm.setMicWanted(true)
        }
    }
    val context = LocalContext.current
    val clipLabel = stringResource(R.string.noiserng_clip_label)
    NoiseRngScreen(
        state = state,
        permission = gate.state,
        showPermission = asked && !ready,
        actions = NoiseRngActions(
            onBack = nav::back,
            onPermissionAction = gate::performNextAction,
            onMic = { button ->
                when (button) {
                    MicButton.USE -> if (ready) vm.setMicWanted(true) else asked = true
                    MicButton.DONT_USE -> asked = false
                    MicButton.STOP -> vm.setMicWanted(false)
                    MicButton.RETRY -> vm.retryMic()
                }
            },
            onPrimary = vm::onPrimary,
            onCopy = {
                state.copyText?.let { text ->
                    val clip = ClipData.newPlainText(clipLabel, text)
                    // 十六进制可能被拿去当钥匙：标成敏感，系统的剪贴板预览就不显示内容（这个标记 Android 13 才有）
                    if (state.copySensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                    }
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                    vm.onCopied()
                }
            },
            onMode = vm::setMode,
            onDiceKind = vm::setDiceKind,
            onDiceCount = vm::changeDiceCount,
            onMinText = vm::setMinText,
            onMaxText = vm::setMaxText,
            onHexSize = vm::setHexSize,
            onListText = vm::setListText,
            onView = vm::setView,
            onViewSource = vm::setViewSource,
            onOpenDice = { nav.openTool(ToolId.DICE) },
        ),
    )
}

/** 页面上的全部操作。默认什么也不做（预览用）。 */
class NoiseRngActions(
    val onBack: () -> Unit = {},
    val onPermissionAction: () -> Unit = {},
    val onMic: (MicButton) -> Unit = {},
    val onPrimary: () -> Unit = {},
    val onCopy: () -> Unit = {},
    val onMode: (Int) -> Unit = {},
    val onDiceKind: (Int) -> Unit = {},
    /** 颗数加一或减一。 */
    val onDiceCount: (Int) -> Unit = {},
    val onMinText: (String) -> Unit = {},
    val onMaxText: (String) -> Unit = {},
    val onHexSize: (Int) -> Unit = {},
    val onListText: (String) -> Unit = {},
    val onView: (Int) -> Unit = {},
    val onViewSource: (NoiseSource) -> Unit = {},
    val onOpenDice: () -> Unit = {},
)

/** 主读数区放什么。 */
private enum class PanelSlot { UNSUPPORTED, PERMISSION, READING }

/**
 * 噪声随机数页面（无状态）。
 *
 * @param showPermission 用户点了「使用麦克风」、还没有权限：主读数区换成权限提示。
 */
@Composable
fun NoiseRngScreen(
    state: NoiseRngUiState,
    permission: PermissionUiState,
    showPermission: Boolean,
    actions: NoiseRngActions,
    modifier: Modifier = Modifier,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val category = Category.OTHER.color
    val motion = ToolboxTheme.motion
    ToolScaffold(
        title = stringResource(R.string.tool_noise_rng),
        onBack = actions.onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
        onInfo = { showInfo = true },
        infoContentDescription = stringResource(R.string.noiserng_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        bottomBar = if (!state.supported) null else { { ActionBar(state, actions) } },
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = category.container,
                title = stringResource(R.string.noiserng_info_title),
                closeContentDescription = stringResource(R.string.noiserng_close_info),
                rows = listOf(
                    InfoSheetRow(stringResource(R.string.ui_info_does), stringResource(R.string.noiserng_info_does)),
                    InfoSheetRow(stringResource(R.string.ui_info_range), stringResource(R.string.noiserng_info_range)),
                    InfoSheetRow(stringResource(R.string.ui_info_caution), stringResource(R.string.noiserng_info_caution)),
                    InfoSheetRow(stringResource(R.string.ui_info_failure), stringResource(R.string.noiserng_info_failure)),
                ),
            )
        },
    ) {
        val slot = when {
            !state.supported -> PanelSlot.UNSUPPORTED
            showPermission -> PanelSlot.PERMISSION
            else -> PanelSlot.READING
        }
        // 不支持、权限提示、读数区之间按种类换；结果、读数变化不触发这一层的过渡
        AnimatedContent(
            targetState = slot,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            label = "noiserng-panel",
        ) { s ->
            when (s) {
                PanelSlot.UNSUPPORTED -> InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatusChip(stringResource(R.string.noiserng_status_unsupported))
                    Text(stringResource(R.string.noiserng_unsupported_text), style = ToolboxTheme.typography.bodyStrong, color = ToolboxTheme.colors.ink)
                }
                PanelSlot.PERMISSION -> PermissionPrompt(
                    state = permission,
                    rationale = stringResource(R.string.noiserng_mic_rationale),
                    onAction = actions.onPermissionAction,
                    containerColor = category.container,
                )
                PanelSlot.READING -> ReadingPanel(state)
            }
        }
        if (!state.supported) {
            NoteBar(text = stringResource(R.string.noiserng_limit), label = stringResource(R.string.ui_note_limit))
            return@ToolScaffold
        }
        val missing = stringResource(R.string.value_missing)
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.noiserng_card_available),
                value = state.availableBits.toString(),
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.noiserng_unit_bits),
            )
            ReadingCard(
                label = stringResource(R.string.noiserng_card_rate),
                value = state.rate?.let(NoiseFormat::rate) ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.noiserng_unit_rate),
            )
            ReadingCard(
                label = stringResource(R.string.noiserng_card_blocks),
                value = state.blocks.toString(),
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.noiserng_unit_blocks),
            )
        }
        ModeCard(state, actions)
        SourcesCard(state, NoiseRngReducer.micButton(state.mic, asking = showPermission), actions)
        BitsCard(state, actions)
        StatsGrid(state.bitView.stats, missing)
        ChainCard(state.chain)
        HistoryCard(state.history)
        NoteBar(text = stringResource(R.string.noiserng_privacy), label = stringResource(R.string.ui_note_caution))
        NoteBar(text = stringResource(R.string.noiserng_limit), label = stringResource(R.string.ui_note_limit))
    }
}

/** 底部操作行：主按钮按玩法换文字，等位时变「取消」；结果能复制时右边是「复制」。 */
@Composable
private fun ActionBar(state: NoiseRngUiState, actions: NoiseRngActions) {
    val category = Category.OTHER.color
    val text = if (state.pending) {
        stringResource(R.string.noiserng_action_cancel, state.shortfall)
    } else {
        stringResource(
            when (state.settings.mode) {
                NoiseMode.COIN -> R.string.noiserng_action_coin
                NoiseMode.DICE -> R.string.noiserng_action_dice
                NoiseMode.INTEGER -> R.string.noiserng_action_integer
                NoiseMode.HEX -> R.string.noiserng_action_hex
                NoiseMode.PICK -> R.string.noiserng_action_pick
            },
        )
    }
    ToolActionRow(
        primary = {
            PrimaryActionButton(
                text = text,
                onClick = actions.onPrimary,
                modifier = Modifier.fillMaxWidth(),
                active = state.pending,
                activeContainerColor = category.container,
                activeContentColor = ToolboxTheme.colors.ink,
                enabled = state.primaryEnabled,
                textKey = state.pending,
            )
        },
        secondary = if (state.copyText != null) {
            {
                SecondaryActionButton(
                    text = stringResource(if (state.copied) R.string.noiserng_copied else R.string.noiserng_copy),
                    onClick = actions.onCopy,
                )
            }
        } else {
            null
        },
    )
}

/** 主读数区：总状态、结果、一行说明。 */
@Composable
private fun ReadingPanel(state: NoiseRngUiState) {
    val category = Category.OTHER.color
    val typography = ToolboxTheme.typography
    val motion = ToolboxTheme.motion
    InstrumentPanel(category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val (chip, tone) = when (state.overall) {
            OverallStatus.HEALTH_FAILED -> stringResource(R.string.noiserng_row_failed) to ChipTone.Alert
            OverallStatus.BUFFER_FULL -> stringResource(R.string.noiserng_status_buffer_full) to ChipTone.Ink
            OverallStatus.COUNTING -> stringResource(R.string.noiserng_status_counting, state.countingSources) to ChipTone.Ink
            OverallStatus.PREPARING -> stringResource(R.string.noiserng_row_preparing) to ChipTone.Ink
            OverallStatus.LOW_ENTROPY -> stringResource(R.string.noiserng_row_low) to ChipTone.Ink
        }
        StatusChip(chip, tone = tone)
        // 换了一次结果（按抽取序号）或换了玩法才过渡；同一个结果原地不动
        AnimatedContent(
            targetState = state.settings.mode to state.result,
            modifier = Modifier.fillMaxWidth(),
            transitionSpec = { motion.contentSwap() },
            contentKey = { (mode, result) -> mode to result?.number },
            label = "noiserng-result",
        ) { (mode, result) -> ResultView(mode, result) }
        val hint = when (val h = state.hint) {
            is PanelHint.Pending -> stringResource(R.string.noiserng_hint_pending, h.shortfall)
            is PanelHint.Starved -> stringResource(if (h.suggestMic) R.string.noiserng_hint_starved else R.string.noiserng_hint_starved_hold)
            is PanelHint.Last -> if (h.rejections > 0) {
                stringResource(R.string.noiserng_hint_last_rejected, h.number, h.bitsUsed, h.rejections)
            } else {
                stringResource(R.string.noiserng_hint_last, h.number, h.bitsUsed)
            }
            PanelHint.Idle -> stringResource(R.string.noiserng_hint_idle)
        }
        Text(hint, style = typography.bodyStrong, color = category.onContainerSecondary)
    }
}

/** 一次结果：硬币、骰子、整数是大字；十六进制是会换行的长串；抽签是抽中的那一行。 */
@Composable
private fun ResultView(mode: NoiseMode, result: DrawResult?) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val shown = result?.let { resultText(it) }
    val description = if (shown != null) {
        stringResource(R.string.noiserng_result_description, shown)
    } else {
        stringResource(R.string.noiserng_result_none)
    }
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
        },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when {
            result == null -> HeroReading(missing, unit = null, style = typography.readingPanelCompact)
            mode == NoiseMode.DICE -> {
                HeroReading(result.values.sum().toString(), unit = null)
                if (result.values.size > 1) {
                    Text(NoiseFormat.diceTerms(result.values), style = typography.bodyStrong, color = colors.ink)
                }
            }
            mode == NoiseMode.HEX -> Text(NoiseFormat.hexGroups(result.values), style = typography.readingInline, color = colors.ink)
            mode == NoiseMode.PICK -> Text(
                shown.orEmpty(),
                style = typography.cardTitle,
                color = colors.ink,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            else -> HeroReading(shown.orEmpty(), unit = null, style = typography.readingPanelCompact)
        }
    }
}

/** 结果的文字（主读数区和读屏用）。 */
@Composable
private fun resultText(result: DrawResult): String = when (val r = result.request) {
    DrawRequest.Coin -> stringResource(if (result.values.first() == 1L) R.string.noiserng_heads else R.string.noiserng_tails)
    is DrawRequest.Dice -> NoiseFormat.diceResult(result.values)
    is DrawRequest.Integer -> NoiseFormat.signed(result.values.first())
    is DrawRequest.Hex -> NoiseFormat.hexGroups(result.values)
    is DrawRequest.Pick -> r.items[result.values.first().toInt()]
}

/** 「玩法」卡：选玩法，下面按玩法换内容。 */
@Composable
private fun ModeCard(state: NoiseRngUiState, actions: NoiseRngActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val settings = state.settings
    ControlCard(title = stringResource(R.string.noiserng_mode_title)) {
        ScrollingOptionGroup(
            labels = stringArrayResource(R.array.noiserng_modes).toList(),
            selectedIndex = settings.mode.ordinal,
            onSelect = actions.onMode,
        )
        key(settings.mode) {
            when (settings.mode) {
                NoiseMode.COIN -> Text(stringResource(R.string.noiserng_coin_note), style = typography.note, color = colors.inkSecondary)
                NoiseMode.DICE -> DiceControls(settings, actions)
                NoiseMode.INTEGER -> IntegerControls(state, actions)
                NoiseMode.HEX -> {
                    OptionGroup(
                        labels = stringArrayResource(R.array.noiserng_hex_sizes).toList(),
                        selectedIndex = settings.hexSize,
                        onSelect = actions.onHexSize,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(stringResource(R.string.noiserng_hex_note), style = typography.note, color = colors.inkSecondary)
                }
                NoiseMode.PICK -> PickControls(state, actions)
            }
        }
    }
}

@Composable
private fun DiceControls(settings: NoiseSettings, actions: NoiseRngActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ScrollingOptionGroup(
        labels = stringArrayResource(R.array.noiserng_dice_kinds).toList(),
        selectedIndex = settings.diceKind,
        onSelect = actions.onDiceKind,
        descriptions = stringArrayResource(R.array.noiserng_dice_kind_descriptions).toList(),
    )
    StepperRow(
        value = settings.diceCount.toString(),
        caption = stringResource(R.string.noiserng_dice_count),
        onDecrement = { actions.onDiceCount(-1) },
        onIncrement = { actions.onDiceCount(1) },
        canDecrement = settings.diceCount > 1,
        canIncrement = settings.diceCount < NoiseParams.DICE_MAX,
    )
    val average = NoiseDraws.averageBits(DICE_FACES[settings.diceKind].toLong())
    Text(
        stringResource(R.string.noiserng_dice_average, NoiseFormat.averageBits(average)),
        style = typography.note,
        color = colors.inkSecondary,
    )
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.noiserng_dice_link), style = typography.note, color = colors.inkSecondary)
        ToolPill(stringResource(R.string.tool_dice), Category.OTHER.color.container, onClick = actions.onOpenDice)
    }
}

@Composable
private fun IntegerControls(state: NoiseRngUiState, actions: NoiseRngActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
    // 两个框上下排、各占一行：并排时窄屏大字下「−1000000000」放不下。
    // 框里有字以后占位字不显示，上下排时就分不清哪格是最小，所以框上写小标签；读屏念输入框自己的说明，标签不重复念
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.noiserng_int_min),
                style = typography.label,
                color = colors.inkSecondary,
                modifier = Modifier.clearAndSetSemantics { },
            )
            InputField(
                initial = state.settings.minText,
                hint = null,
                description = stringResource(R.string.noiserng_int_min_description),
                singleLine = true,
                keyboard = numbers,
                onText = actions.onMinText,
                modifier = Modifier.fillMaxWidth(),
                transformation = IntInputTransformation,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.noiserng_int_max),
                style = typography.label,
                color = colors.inkSecondary,
                modifier = Modifier.clearAndSetSemantics { },
            )
            InputField(
                initial = state.settings.maxText,
                hint = null,
                description = stringResource(R.string.noiserng_int_max_description),
                singleLine = true,
                keyboard = numbers,
                onText = actions.onMaxText,
                modifier = Modifier.fillMaxWidth(),
                transformation = IntInputTransformation,
            )
        }
    }
    when (val r = state.range) {
        is RangeInput.Valid -> Text(
            stringResource(R.string.noiserng_int_note, r.size.toString(), NoiseFormat.averageBits(NoiseDraws.averageBits(r.size))),
            style = typography.note,
            color = colors.inkSecondary,
        )
        is RangeInput.Invalid -> Text(
            stringResource(
                when (r.error) {
                    RangeError.NOT_INTEGER -> R.string.noiserng_int_error_not_integer
                    RangeError.OUT_OF_RANGE -> R.string.noiserng_int_error_range
                    RangeError.MIN_GREATER -> R.string.noiserng_int_error_order
                },
            ),
            style = typography.note,
            color = colors.alert,
        )
    }
}

@Composable
private fun PickControls(state: NoiseRngUiState, actions: NoiseRngActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InputField(
        initial = state.settings.listText,
        hint = stringResource(R.string.noiserng_pick_hint),
        description = stringResource(R.string.noiserng_pick_description),
        singleLine = false,
        keyboard = KeyboardOptions.Default,
        onText = actions.onListText,
    )
    val list = state.pickList
    if (list.truncated) {
        Text(stringResource(R.string.noiserng_pick_truncated), style = typography.note, color = colors.alert)
    } else {
        Text(stringResource(R.string.noiserng_pick_count, list.items.size), style = typography.note, color = colors.inkSecondary)
    }
}

/**
 * 输入框：浅灰底、自绘占位字，内容经 snapshotFlow 推给 ViewModel。单行时按完成键收起键盘。
 * 内容随页面状态保存，进程被回收后恢复。[hint] 为 null 时不写占位字（框上另有标签）。
 */
@Composable
private fun InputField(
    initial: String,
    hint: String?,
    description: String,
    singleLine: Boolean,
    keyboard: KeyboardOptions,
    onText: (String) -> Unit,
    modifier: Modifier = Modifier,
    transformation: InputTransformation? = null,
) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val field = rememberTextFieldState(initial)
    val update by rememberUpdatedState(onText)
    val focus = LocalFocusManager.current
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { update(it) }
    }
    Box(
        modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.card)
            .background(colors.track)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        if (hint != null && field.text.isEmpty()) {
            Text(hint, style = typography.cardTitle, color = colors.inkSecondary)
        }
        BasicTextField(
            state = field,
            inputTransformation = transformation,
            textStyle = typography.cardTitle.copy(color = colors.ink),
            lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
            cursorBrush = SolidColor(colors.ink),
            keyboardOptions = keyboard,
            onKeyboardAction = if (singleLine) KeyboardActionHandler { focus.clearFocus() } else null,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = description },
        )
    }
}

/** 整数输入框只留数字（全角转半角）和开头一个负号，最多 11 个字符。 */
private object IntInputTransformation : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        val original = toString()
        val clean = NoiseFormat.sanitizeIntInput(original)
        if (clean != original) replace(0, length, clean)
    }
}

/** 「熵源」卡：五行固定顺序，最后一行说明。 */
@Composable
private fun SourcesCard(state: NoiseRngUiState, micButton: MicButton?, actions: NoiseRngActions) {
    ControlCard(title = stringResource(R.string.noiserng_sources_title)) {
        state.rows.forEach { row ->
            SourceRowView(row, if (row.source == NoiseSource.MIC) micButton else null, actions.onMic)
        }
        Text(
            stringResource(R.string.noiserng_sources_note),
            style = ToolboxTheme.typography.note,
            color = ToolboxTheme.colors.inkSecondary,
        )
    }
}

@Composable
private fun sourceName(source: NoiseSource): String = stringResource(
    when (source) {
        NoiseSource.MIC -> R.string.noiserng_source_mic
        NoiseSource.ACCELEROMETER -> R.string.noiserng_source_accelerometer
        NoiseSource.GYROSCOPE -> R.string.noiserng_source_gyroscope
        NoiseSource.MAGNETOMETER -> R.string.noiserng_source_magnetometer
        NoiseSource.BAROMETER -> R.string.noiserng_source_barometer
    },
)

/** 熵源的一行：名字和状态、估计和噪声、贡献条；麦克风那一行右下角有开关按钮。 */
@Composable
private fun SourceRowView(row: SourceRow, button: MicButton?, onMic: (MicButton) -> Unit) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val (label, tone) = when (row.status) {
        SourceStatus.COUNTING -> R.string.noiserng_row_counting to ChipTone.Ink
        SourceStatus.HEALTH_FAILED -> R.string.noiserng_row_failed to ChipTone.Alert
        SourceStatus.OFF -> R.string.noiserng_row_off to ChipTone.Track
        SourceStatus.ABSENT -> R.string.noiserng_row_absent to ChipTone.Track
        SourceStatus.UNAVAILABLE -> R.string.noiserng_row_unavailable to ChipTone.Track
        SourceStatus.PREPARING -> R.string.noiserng_row_preparing to ChipTone.Track
        SourceStatus.LOW_ENTROPY -> R.string.noiserng_row_low to ChipTone.Track
        SourceStatus.SILENT -> R.string.noiserng_row_silent to ChipTone.Track
        SourceStatus.FROZEN -> R.string.noiserng_row_frozen to ChipTone.Track
        SourceStatus.OBSERVING -> R.string.noiserng_row_observing to ChipTone.Track
    }
    val base = when (row.status) {
        SourceStatus.SILENT -> stringResource(R.string.noiserng_row_silent_note)
        SourceStatus.UNAVAILABLE -> if (row.source == NoiseSource.MIC) stringResource(R.string.noiserng_row_mic_failed) else null
        SourceStatus.OFF, SourceStatus.ABSENT -> null
        else -> stringResource(
            R.string.noiserng_row_detail,
            row.estimateMilli?.let(NoiseFormat::bitsPerSymbol) ?: missing,
            row.noise?.let(NoiseFormat::noise) ?: missing,
            if (row.estimateMilli == null) missing else row.creditedBits.toString(),
        )
    }
    // 麦克风前面加音源；削波多、有轴读数不变时后面再加一句
    val micSource = row.micSource?.let {
        stringResource(if (it == MicAudioSource.UNPROCESSED) R.string.noiserng_mic_source_unprocessed else R.string.noiserng_mic_source_voice)
    }
    val clipped = row.clipPercent?.let { stringResource(R.string.noiserng_row_clipped, it) }
    val frozen = if (row.frozenLanes > 0 && row.status != SourceStatus.FROZEN) {
        stringResource(R.string.noiserng_row_frozen_lanes, row.frozenLanes)
    } else {
        null
    }
    val detail = base?.let { listOfNotNull(micSource, it, clipped, frozen).reduce { a, b -> stringResource(R.string.noiserng_row_joined, a, b) } }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(sourceName(row.source), style = typography.bodyStrong, color = colors.ink, modifier = Modifier.weight(1f))
                StatusChip(stringResource(label), tone = tone)
            }
            if (detail != null) Text(detail, style = typography.label, color = colors.inkSecondary)
        }
        ContributionBar(row.share)
        if (button != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SmallPillButton(
                    text = stringResource(
                        when (button) {
                            MicButton.USE -> R.string.noiserng_mic_use
                            MicButton.DONT_USE -> R.string.noiserng_mic_dont_use
                            MicButton.STOP -> R.string.noiserng_mic_stop
                            MicButton.RETRY -> R.string.noiserng_mic_retry
                        },
                    ),
                    onClick = { onMic(button) },
                    containerColor = colors.track,
                )
            }
        }
    }
}

/** 贡献条：本源已计入占全部已计入的比例，在绘制阶段读。 */
@Composable
private fun ContributionBar(share: Float) {
    val colors = ToolboxTheme.colors
    val latest = rememberUpdatedState(share)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(ToolboxTheme.shapes.pill)
            .clearAndSetSemantics { },
    ) {
        drawRect(colors.track)
        val w = size.width * latest.value.coerceIn(0f, 1f)
        if (w > 0f) drawRect(colors.ink, size = Size(w, size.height))
    }
}

/** 「随机位」卡：位图、看哪一份、看哪个源、说明。 */
@Composable
private fun BitsCard(state: NoiseRngUiState, actions: NoiseRngActions) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val view = state.settings.view
    val latest = rememberUpdatedState(state.bitView)
    ControlCard(title = stringResource(R.string.noiserng_bits_title)) {
        BitMatrixCanvas(
            view = { latest.value },
            description = if (state.bitView.mapBits == 0) {
                stringResource(R.string.noiserng_map_empty)
            } else {
                stringResource(R.string.noiserng_map_description, state.bitView.mapBits, state.bitView.mapOnes)
            },
        )
        // 「SecureRandom」「SHA-256 后」等宽四格放不下：按文字宽度排，放不下时横滑，和下面「看哪个源」一样
        ScrollingOptionGroup(
            labels = stringArrayResource(R.array.noiserng_views).toList(),
            selectedIndex = view.ordinal,
            onSelect = actions.onView,
            modifier = Modifier.fillMaxWidth(),
        )
        val perSource = view == BitViewKind.RAW || view == BitViewKind.DEBIASED
        if (perSource && state.viewSources.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.noiserng_view_source), style = typography.label, color = colors.inkSecondary)
                val sources = state.viewSources
                ScrollingOptionGroup(
                    labels = sources.map { sourceName(it) },
                    selectedIndex = sources.indexOf(state.viewSource).coerceAtLeast(0),
                    onSelect = { i -> sources.getOrNull(i)?.let(actions.onViewSource) },
                )
            }
        }
        Text(
            stringResource(
                when (view) {
                    BitViewKind.RAW -> R.string.noiserng_view_note_raw
                    BitViewKind.DEBIASED -> R.string.noiserng_view_note_debiased
                    BitViewKind.SHA -> R.string.noiserng_view_note_sha
                    BitViewKind.SECURE -> R.string.noiserng_view_note_secure
                },
            ),
            style = typography.note,
            color = colors.inkSecondary,
        )
    }
}

/**
 * 32 列 × 8 行 = 最近 256 位：1 是深色圆点，0 是浅灰圆点，还没有位的格子只画一圈细线。
 * 空格子要是也画成浅灰圆点，位不够时整张图看上去就是一大片 0。位图在绘制阶段读。
 */
@Composable
private fun BitMatrixCanvas(view: () -> BitView, description: String) {
    val colors = ToolboxTheme.colors
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(MAP_COLUMNS / MAP_ROWS.toFloat())
            .clearAndSetSemantics { contentDescription = description },
    ) {
        val v = view()
        val cell = size.width / MAP_COLUMNS
        val radius = cell * DOT_RADIUS
        val ring = Stroke(EMPTY_RING_WIDTH.toPx())
        for (i in 0 until MAP_COLUMNS * MAP_ROWS) {
            val center = Offset((i % MAP_COLUMNS + 0.5f) * cell, (i / MAP_COLUMNS + 0.5f) * cell)
            when (v.slot(i)) {
                MapSlot.ONE -> drawCircle(colors.ink, radius = radius, center = center)
                MapSlot.ZERO -> drawCircle(colors.track, radius = radius, center = center)
                // 细线画在圆点的轮廓以内，外径和圆点一样
                MapSlot.EMPTY -> drawCircle(colors.guide, radius = radius - ring.width / 2, center = center, style = ring)
            }
        }
    }
}

private const val MAP_COLUMNS = 32
private const val MAP_ROWS = 8

/** 圆点半径占格子边长的比例。 */
private const val DOT_RADIUS = 0.34f

/** 还没有位的格子那圈细线的粗细。 */
private val EMPTY_RING_WIDTH = 1.dp

/** 四格统计：1 的比例、卡方、游程、判断。 */
@Composable
private fun StatsGrid(stats: BitStats, missing: String) {
    val items = when (stats) {
        is BitStats.TooFew -> listOf(
            KeyValue(stringResource(R.string.noiserng_stat_ones), missing),
            KeyValue(stringResource(R.string.noiserng_stat_chi), missing),
            KeyValue(stringResource(R.string.noiserng_stat_runs), missing),
            KeyValue(
                stringResource(R.string.noiserng_stat_verdict),
                stringResource(R.string.noiserng_verdict_few, stats.n),
            ),
        )
        is BitStats.Ready -> listOf(
            KeyValue(stringResource(R.string.noiserng_stat_ones), NoiseFormat.percent(stats.ones, stats.n)),
            KeyValue(stringResource(R.string.noiserng_stat_chi), NoiseFormat.chi2(stats.chi2)),
            KeyValue(
                stringResource(R.string.noiserng_stat_runs),
                stringResource(R.string.noiserng_runs_value, stats.runs, stats.zRuns?.let(NoiseFormat::z) ?: missing),
            ),
            KeyValue(
                stringResource(R.string.noiserng_stat_verdict),
                stringResource(if (stats.biased) R.string.noiserng_verdict_biased else R.string.noiserng_verdict_ok),
            ),
        )
    }
    KeyValueGrid(items, columns = 2)
}

/** 「怎么来的」卡：五步，每步右边一个实时数。 */
@Composable
private fun ChainCard(chain: ChainCounts) {
    ControlCard(title = stringResource(R.string.noiserng_chain_title)) {
        ChainStep(
            stringResource(R.string.noiserng_chain_tap),
            stringResource(R.string.noiserng_chain_tap_note),
            stringResource(R.string.noiserng_chain_tap_value, chain.symbols.toString()),
        )
        ChainStep(
            stringResource(R.string.noiserng_chain_health),
            stringResource(R.string.noiserng_chain_health_note),
            if (chain.failedSources == 0) {
                stringResource(R.string.noiserng_chain_health_ok)
            } else {
                stringResource(R.string.noiserng_chain_health_failed, chain.failedSources)
            },
        )
        ChainStep(
            stringResource(R.string.noiserng_chain_estimate),
            stringResource(R.string.noiserng_chain_estimate_note),
            stringResource(R.string.noiserng_chain_estimate_value, chain.creditedBits.toString()),
        )
        ChainStep(
            stringResource(R.string.noiserng_chain_compress),
            stringResource(R.string.noiserng_chain_compress_note),
            stringResource(R.string.noiserng_chain_compress_value, chain.blocks),
        )
        ChainStep(
            stringResource(R.string.noiserng_chain_use),
            stringResource(R.string.noiserng_chain_use_note),
            stringResource(R.string.noiserng_chain_use_value, chain.usedBits.toString()),
        )
    }
}

@Composable
private fun ChainStep(title: String, note: String, value: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = typography.bodyStrong, color = colors.ink, modifier = Modifier.weight(1f))
            NumericText(value, style = typography.numericLabel, color = colors.ink, autoShrink = false)
        }
        Text(note, style = typography.note, color = colors.inkSecondary)
    }
}

/** 「这次的结果」：最多 50 条只在内存里，画前 6 条。 */
@Composable
private fun HistoryCard(history: List<DrawResult>) {
    val kinds = stringArrayResource(R.array.noiserng_dice_kinds)
    ResultHistoryCard(
        title = stringResource(R.string.noiserng_history),
        emptyText = stringResource(R.string.noiserng_history_empty),
        rows = history.take(HISTORY_ROWS).map { r ->
            HistoryRow(key = r.number, label = historyLabel(r, kinds), value = historyValue(r))
        },
        total = history.size,
        moreText = { n -> stringResource(R.string.noiserng_history_more, n) },
    )
}

@Composable
private fun historyLabel(result: DrawResult, kinds: Array<String>): String = when (val r = result.request) {
    DrawRequest.Coin -> stringResource(R.string.noiserng_history_coin, result.number)
    is DrawRequest.Dice -> {
        val kind = kinds.getOrElse(DICE_FACES.indexOf(r.faces)) { r.faces.toString() }
        if (r.count == 1) {
            stringResource(R.string.noiserng_history_die, result.number, kind)
        } else {
            stringResource(R.string.noiserng_history_dice, result.number, r.count, kind)
        }
    }
    is DrawRequest.Integer -> stringResource(
        R.string.noiserng_history_integer,
        result.number,
        NoiseFormat.signed(r.min.toLong()),
        NoiseFormat.signed(r.max.toLong()),
    )
    is DrawRequest.Hex -> stringResource(R.string.noiserng_history_hex, result.number, r.bytes)
    is DrawRequest.Pick -> stringResource(R.string.noiserng_history_pick, result.number, r.items.size)
}

@Composable
private fun historyValue(result: DrawResult): String = when (val r = result.request) {
    DrawRequest.Coin -> stringResource(if (result.values.first() == 1L) R.string.noiserng_heads else R.string.noiserng_tails)
    is DrawRequest.Dice -> NoiseFormat.diceHistory(result.values)
    is DrawRequest.Integer -> NoiseFormat.signed(result.values.first())
    is DrawRequest.Hex -> NoiseFormat.hexShort(result.values)
    is DrawRequest.Pick -> NoiseFormat.pickShort(r.items[result.values.first().toInt()])
}

// ---- 预览 ----

/** 预览用的位环：位来自固定输入的 SHA-256，每次都一样。 */
private fun previewRing(seed: Int, bias: Boolean = false): BitRing {
    val ring = BitRing()
    var i = 0L
    while (ring.size < NoiseParams.RING_BITS) {
        val block = NoiseBlocks.derive("preview", byteArrayOf(seed.toByte()), i++)
        if (bias) for (j in block.indices) block[j] = (block[j].toInt() and 0x0F).toByte()
        ring.addBytes(block)
    }
    return ring
}

private fun previewState(
    states: Map<NoiseSource, EngineSourceState>,
    micOn: Boolean = true,
    settings: NoiseSettings = NoiseSettings(mode = NoiseMode.DICE, diceCount = 3),
    history: List<DrawResult> = emptyList(),
    available: Int = 3584,
    blocks: Long = 42,
    rate: Double? = 512.0,
    present: Set<NoiseSource> = NoiseSource.entries.toSet(),
    pending: DrawRequest? = null,
): NoiseRngUiState {
    val sources = present.associateWith { s ->
        val state = states[s] ?: EngineSourceState.PREPARING
        val estimated = state != EngineSourceState.PREPARING
        SourceSnapshot(
            source = s,
            state = state,
            running = true,
            estimateMilli = if (estimated) {
                when (state) {
                    EngineSourceState.LOW_ENTROPY -> 180
                    else -> if (s == NoiseSource.MIC) 1840 else 870
                }
            } else {
                null
            },
            noise = if (estimated) (if (s == NoiseSource.MIC) 3.2 else 2.4) else null,
            creditedMilli = if (state == EngineSourceState.COUNTING) (if (s == NoiseSource.MIC) 9_000_000L else 1_500_000L) else 0,
            clipShare = null,
            frozenLanes = 0,
        )
    }
    val credited = sources.values.sumOf { it.creditedMilli }
    val running = sources.keys.filter { it != NoiseSource.MIC || micOn }
    val viewSource = viewSourceOf(settings.viewSource, running)
    val bitView = when (settings.view) {
        BitViewKind.RAW -> viewSource?.let { previewRing(it.ordinal, bias = it == NoiseSource.GYROSCOPE).view() }
        BitViewKind.DEBIASED -> viewSource?.let { previewRing(it.ordinal + 10).view() }
        BitViewKind.SHA -> previewRing(20).view()
        BitViewKind.SECURE -> previewRing(21).view()
    } ?: BitView.EMPTY
    val snapshot = NoiseSnapshot(
        sources = sources,
        availableBits = available,
        bufferFull = false,
        blocks = blocks,
        rateBitsPerSecond = rate,
        symbols = 1_284_330,
        creditedMilli = credited,
        usedBits = 7_168,
        viewSources = running,
        bitView = bitView,
    )
    val mic = MicControl(
        present = NoiseSource.MIC in present,
        wanted = micOn,
        permitted = micOn,
        status = if (micOn) MicStatus.Running(MicAudioSource.UNPROCESSED, 48_000, "") else MicStatus.Idle,
    )
    val draws = DrawState(history, pending, if (pending != null) 6 else 0)
    val statuses = present.filter { it != NoiseSource.MIC }.associateWith<NoiseSource, SensorStatus> { SensorStatus.Listening }
    return NoiseRngReducer.reduce(snapshot, settings, draws, mic, statuses, copied = false)
}

private val previewCounting = mapOf(
    NoiseSource.MIC to EngineSourceState.COUNTING,
    NoiseSource.ACCELEROMETER to EngineSourceState.COUNTING,
    NoiseSource.GYROSCOPE to EngineSourceState.LOW_ENTROPY,
    NoiseSource.MAGNETOMETER to EngineSourceState.COUNTING,
    NoiseSource.BAROMETER to EngineSourceState.OBSERVING,
)

private val previewDice = DrawResult(3, DrawRequest.Dice(6, 3), listOf(3, 5, 6), 9, 0)

private val previewHistory = listOf(
    previewDice,
    DrawResult(2, DrawRequest.Integer(-50, 50), listOf(-17), 7, 0),
    DrawResult(1, DrawRequest.Coin, listOf(1), 1, 0),
)

private val previewPermission = PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested)

@Composable
private fun NoiseRngPreview(state: NoiseRngUiState, showPermission: Boolean = false) {
    ToolboxTheme(reducedMotion = true) {
        NoiseRngScreen(state, previewPermission, showPermission, NoiseRngActions())
    }
}

@Preview(name = "噪声随机数 · 三个源计入、骰子结果", widthDp = 390, heightDp = 2600)
@Composable
private fun NoiseRngCountingPreview() = NoiseRngPreview(previewState(previewCounting, history = previewHistory))

@Preview(name = "噪声随机数 · 刚进来", widthDp = 390, heightDp = 2400)
@Composable
private fun NoiseRngInitialPreview() = NoiseRngPreview(
    previewState(emptyMap(), micOn = false, available = 0, blocks = 0, rate = null, settings = NoiseSettings()),
)

@Preview(name = "噪声随机数 · 熵不够（平放、麦克风关）", widthDp = 390, heightDp = 2400)
@Composable
private fun NoiseRngLowEntropyPreview() = NoiseRngPreview(
    previewState(
        NoiseSource.entries.associateWith { EngineSourceState.LOW_ENTROPY },
        micOn = false,
        available = 0,
        rate = 0.0,
        pending = DrawRequest.Dice(6, 3),
    ),
)

@Preview(name = "噪声随机数 · 熵不够（麦克风开着）、原始位只有 40 位", widthDp = 390, heightDp = 2400)
@Composable
private fun NoiseRngStarvedPreview() {
    val few = BitRing().apply { addBytes(NoiseBlocks.derive("preview", byteArrayOf(30), 0).copyOf(5)) }
    NoiseRngPreview(
        previewState(
            NoiseSource.entries.associateWith { EngineSourceState.LOW_ENTROPY },
            settings = NoiseSettings(view = BitViewKind.RAW, viewSource = NoiseSource.GYROSCOPE),
            available = 0,
            blocks = 0,
            rate = null,
        ).copy(bitView = few.view()),
    )
}

@Preview(name = "噪声随机数 · 检测没通过", widthDp = 390, heightDp = 2400)
@Composable
private fun NoiseRngFailedPreview() = NoiseRngPreview(
    previewState(previewCounting + (NoiseSource.ACCELEROMETER to EngineSourceState.HEALTH_FAILED), history = previewHistory),
)

@Preview(name = "噪声随机数 · 麦克风权限", widthDp = 390, heightDp = 2400)
@Composable
private fun NoiseRngPermissionPreview() = NoiseRngPreview(
    previewState(previewCounting - NoiseSource.MIC, micOn = false),
    showPermission = true,
)

@Preview(name = "噪声随机数 · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun NoiseRngUnsupportedPreview() = NoiseRngPreview(
    previewState(emptyMap(), micOn = false, present = setOf(NoiseSource.BAROMETER)),
)

@Preview(name = "噪声随机数 · 十六进制", widthDp = 390, heightDp = 2600)
@Composable
private fun NoiseRngHexPreview() = NoiseRngPreview(
    previewState(
        previewCounting,
        settings = NoiseSettings(mode = NoiseMode.HEX, view = BitViewKind.SHA),
        history = listOf(
            DrawResult(4, DrawRequest.Hex(32), (0 until 32).map { ((it * 73 + 41) and 0xFF).toLong() }, 256, 0),
        ) + previewHistory,
    ),
)

@Preview(name = "噪声随机数 · 抽签", widthDp = 390, heightDp = 2600)
@Composable
private fun NoiseRngPickPreview() {
    val names = listOf("张三", "李四", "王五", "赵六", "孙七")
    NoiseRngPreview(
        previewState(
            previewCounting,
            settings = NoiseSettings(mode = NoiseMode.PICK, listText = names.joinToString("\n"), view = BitViewKind.DEBIASED),
            history = listOf(DrawResult(4, DrawRequest.Pick(names), listOf(2), 6, 1)) + previewHistory,
        ),
    )
}

@Preview(name = "噪声随机数 · 360dp 大字体", widthDp = 360, heightDp = 3400, fontScale = 1.5f)
@Composable
private fun NoiseRngNarrowPreview() = NoiseRngPreview(
    previewState(
        previewCounting,
        settings = NoiseSettings(mode = NoiseMode.INTEGER, minText = "-1000000000", maxText = "1000000000"),
        history = listOf(
            DrawResult(4, DrawRequest.Integer(-1_000_000_000, 1_000_000_000), listOf(-734_120_558), 62, 1),
        ) + previewHistory,
    ),
)

/** 预览里用的麦克风打不开状态（保证这条路径在预览里也能看到）。 */
@Preview(name = "噪声随机数 · 麦克风打不开", widthDp = 390, heightDp = 2400)
@Composable
private fun NoiseRngMicFailedPreview() {
    val base = previewState(previewCounting - NoiseSource.MIC, micOn = true)
    val mic = base.mic.copy(status = MicStatus.Failed(MicFailure.OPEN_FAILED))
    NoiseRngPreview(
        base.copy(
            mic = mic,
            rows = base.rows.map { if (it.source == NoiseSource.MIC) it.copy(status = SourceStatus.UNAVAILABLE, micSource = null) else it },
        ),
    )
}
