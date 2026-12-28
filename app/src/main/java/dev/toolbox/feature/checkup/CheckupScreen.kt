package dev.toolbox.feature.checkup

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.audio.OutputRoute
import dev.toolbox.core.audio.StopReason
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.catalog.ToolId
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.core.source.audio.MicFailure
import dev.toolbox.feature.audiocheck.AcousticHardware
import dev.toolbox.feature.audiocheck.AudioCheckUiState
import dev.toolbox.feature.audiocheck.CheckMeasure
import dev.toolbox.feature.audiocheck.CheckNote
import dev.toolbox.feature.audiocheck.SoundCheckActions
import dev.toolbox.feature.audiocheck.SoundCheckDetails
import dev.toolbox.feature.audiocheck.SoundCheckPane
import dev.toolbox.feature.audiocheck.SoundCheckUi
import dev.toolbox.feature.audiocheck.previewHardware
import dev.toolbox.feature.audiocheck.previewResult
import dev.toolbox.feature.audiocheck.rememberSoundCheck
import dev.toolbox.feature.audiocheck.soundCheckInfoRows
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InfoSheet
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SegmentedToggle
import dev.toolbox.ui.components.SettingGroupLabel
import dev.toolbox.ui.components.SourceIcons
import dev.toolbox.ui.components.SwapPane
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.whiteTile
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/**
 * 设备本体里的「硬件体检」入口。
 *
 * @param openSound 直接打开「声音」那一栏。
 */
@Composable
fun CheckupRoute(nav: AppNavigator, openSound: Boolean = false) {
    val vm = appViewModel {
        CheckupViewModel(it.catalog, it.hardware, it.settings, it.options.of(ToolId.HARDWARE_CHECK), openSound)
    }
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val tab by vm.tab.collectAsStateWithLifecycle()
    // 本机有没有扬声器和麦克风在页面存在期间不变，这个分支不会来回换
    val sound = if (vm.hasSound) rememberSoundCheck(nav, shown = tab == CheckupTab.SOUND) else null
    CheckupScreen(
        report = vm.report,
        showUnsupported = preferences.showUnsupported,
        onBack = nav::back,
        tab = tab,
        onTab = vm::selectTab,
        sound = sound,
    )
}

/** 首次启动的体检流程。[onDone] 在用户看完报告、点「开始使用」时调用。 */
@Composable
fun OnboardingRoute(onDone: () -> Unit) {
    val vm = appViewModel { OnboardingViewModel(it.catalog, it.hardware, it.settings) }
    val state by vm.state.collectAsStateWithLifecycle()
    OnboardingScreen(
        state = state,
        onStart = vm::start,
        onFinish = {
            vm.finish()
            onDone()
        },
    )
}

/**
 * 硬件体检页，两栏：「硬件」是本机可用多少个工具、有哪些硬件、缺哪些（各自挡住哪些工具）；
 * 「声音」是扬声器和麦克风的频响，点麦克风那一块进下一层看声学参数。
 *
 * @param sound 「声音」那一栏；本机没有扬声器或麦克风时为 null，页面上也没有切换。
 */
@Composable
fun CheckupScreen(
    report: CheckupReport,
    showUnsupported: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    tab: CheckupTab = CheckupTab.HARDWARE,
    onTab: (CheckupTab) -> Unit = {},
    sound: SoundCheckUi? = null,
) {
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    val motion = ToolboxTheme.motion
    val onSound = sound != null && tab == CheckupTab.SOUND
    BackHandler(enabled = details) { details = false }
    ToolScaffold(
        title = stringResource(if (details) R.string.audiocheck_details else R.string.tool_hardware_check),
        onBack = { if (details) details = false else onBack() },
        backContentDescription = stringResource(if (details) R.string.audiocheck_details_back else R.string.action_back),
        modifier = modifier,
        onInfo = if (onSound) ({ showInfo = true }) else null,
        infoContentDescription = stringResource(R.string.audiocheck_show_info),
        sectionGap = ToolboxDimens.SectionGapCompact,
        depth = if (details) 1 else 0,
        bottomBar = if (sound != null && onSound && !details) ({ SoundCheckActions(sound) }) else null,
        overlay = {
            InfoSheet(
                visible = showInfo,
                onDismiss = { showInfo = false },
                accentColor = Category.DEVICE.color.container,
                title = stringResource(R.string.audiocheck_info_title),
                closeContentDescription = stringResource(R.string.audiocheck_close_info),
                rows = soundCheckInfoRows(),
            )
        },
    ) {
        AnimatedContent(targetState = details, transitionSpec = { motion.pageSwap() }, label = "checkup-depth") { deeper ->
            SwapPane(ToolboxDimens.SectionGapCompact) {
                if (deeper) {
                    if (sound != null) SoundCheckDetails(sound.state)
                    return@SwapPane
                }
                if (sound != null) {
                    SegmentedToggle(
                        labels = listOf(stringResource(R.string.checkup_tab_hardware), stringResource(R.string.checkup_tab_sound)),
                        selectedIndex = tab.ordinal,
                        onSelect = { onTab(CheckupTab.entries[it]) },
                    )
                }
                AnimatedContent(targetState = tab, transitionSpec = { motion.pageSwap() }, label = "checkup-tab") { shown ->
                    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
                        if (shown == CheckupTab.SOUND && sound != null) {
                            SoundCheckPane(sound, onDetails = { details = true })
                        } else {
                            CheckupReportBody(report, showUnsupported)
                        }
                    }
                }
            }
        }
    }
}

/**
 * 首次启动的三步：说明、体检中、报告。三步在同一个位置切换（只按步骤切，组数变化不触发过渡），
 * 底部一个主按钮：「开始体检」→ 体检中不可点 →「开始使用」。
 */
@Composable
fun OnboardingScreen(
    state: OnboardingUiState,
    onStart: () -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToolboxTheme.colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = ToolboxDimens.ScreenPadding),
    ) {
        PanelSwap(
            target = state,
            key = { it.phase },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            label = "onboarding-phase",
        ) { shown ->
            when (shown.phase) {
                OnboardingPhase.INTRO -> Intro()
                OnboardingPhase.CHECKING -> Checking(shown.report, shown.checkedGroups)
                OnboardingPhase.REPORT -> Report(shown.report)
            }
        }
        val finished = state.phase == OnboardingPhase.REPORT
        val checking = state.phase == OnboardingPhase.CHECKING
        // 体检中没有可按的东西：按钮留着位置但不画、不给读屏，几秒后换成「开始使用」
        PrimaryActionButton(
            text = stringResource(if (finished) R.string.checkup_finish else R.string.checkup_start),
            onClick = if (finished) onFinish else onStart,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = ToolboxDimens.SectionGap)
                .then(if (checking) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier),
            enabled = !checking,
            textKey = finished,
        )
    }
}

@Composable
private fun Intro() {
    val category = Category.DEVICE.color
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(ToolboxTheme.shapes.tile)
                .background(category.container)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Icon(Category.DEVICE.icon, contentDescription = null, tint = ToolboxTheme.colors.ink, modifier = Modifier.size(44.dp))
        }
        Text(
            stringResource(R.string.checkup_intro_heading),
            style = ToolboxTheme.typography.displayTitle.headingLineBreak(),
            color = ToolboxTheme.colors.ink,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(R.string.checkup_intro_body),
            style = ToolboxTheme.typography.body,
            color = ToolboxTheme.colors.inkSecondary,
        )
    }
}

/** 体检中：每组一行，查完的写「有几项 / 共几项」，还没查到的写「检查中」。 */
@Composable
private fun Checking(report: CheckupReport, checkedGroups: Int) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = ToolboxDimens.HomeSectionGap),
        verticalArrangement = Arrangement.spacedBy(ToolboxDimens.TileGap),
    ) {
        PhaseHeading(stringResource(R.string.checkup_checking_heading))
        report.groups.forEachIndexed { index, group ->
            val done = index < checkedGroups
            val name = stringResource(group.group.title)
            val description = if (done) {
                stringResource(R.string.checkup_group_description, name, group.items.size, group.presentCount)
            } else {
                name + stringResource(R.string.checkup_checking_wait)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ToolboxTheme.shapes.tile)
                    .background(ToolboxTheme.colors.card)
                    .heightIn(min = 60.dp)
                    .padding(horizontal = 18.dp, vertical = 12.dp)
                    .clearAndSetSemantics { contentDescription = description },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    name,
                    style = ToolboxTheme.typography.cardTitle.headingLineBreak(),
                    color = ToolboxTheme.colors.ink,
                    modifier = Modifier.weight(1f),
                )
                PanelSwap(target = done, key = { it }, label = "checkup-group") { finished ->
                    if (finished) {
                        NumericText(
                            stringResource(R.string.checkup_group_result, group.presentCount, group.items.size),
                            style = ToolboxTheme.typography.readingRow,
                            color = ToolboxTheme.colors.ink,
                        )
                    } else {
                        Text(
                            stringResource(R.string.checkup_checking_wait),
                            style = ToolboxTheme.typography.label,
                            color = ToolboxTheme.colors.inkSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Report(report: CheckupReport) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = ToolboxDimens.HomeSectionGap),
        verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact),
    ) {
        PhaseHeading(stringResource(R.string.checkup_done_heading))
        CheckupReportBody(report, showUnsupported = false)
    }
}

@Composable
private fun PhaseHeading(text: String) {
    Text(
        text,
        style = ToolboxTheme.typography.displayTitle.headingLineBreak(),
        color = ToolboxTheme.colors.ink,
        modifier = Modifier
            .padding(bottom = 6.dp)
            .semantics { heading() },
    )
}

/** 体检报告的正文，首次启动的最后一步和工具页共用：可用几个工具、硬件格子、缺哪些。放在一列里用。 */
@Composable
private fun CheckupReportBody(report: CheckupReport, showUnsupported: Boolean) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    InstrumentPanel(containerColor = Category.DEVICE.color.container, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val description = stringResource(R.string.checkup_supported_description, report.supportedTools, report.totalTools)
        HeroReading(
            value = report.supportedTools.toString(),
            unit = stringResource(R.string.checkup_of_total, report.totalTools),
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        Text(
            text = stringResource(
                when {
                    report.unsupported.isEmpty() -> R.string.checkup_summary_all
                    showUnsupported -> R.string.checkup_summary_shown
                    else -> R.string.checkup_summary_hidden
                },
            ),
            style = typography.bodyStrong,
            color = colors.ink,
        )
        HardwareGrid(remember(report) { report.cells() }, Modifier.padding(top = 12.dp))
    }
    val missing = report.missing
    if (missing.isNotEmpty()) {
        SettingGroupLabel(stringResource(R.string.checkup_missing))
        Column(
            Modifier
                .whiteTile()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            missing.forEach { item ->
                Column(Modifier.semantics(mergeDescendants = true) { }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(item.hardware.label),
                        style = typography.cardTitle.headingLineBreak(),
                        color = colors.ink,
                    )
                    if (item.blocked.isNotEmpty()) {
                        Text(
                            stringResource(R.string.checkup_blocked, item.blocked.map { stringResource(it.name) }.joinToString("、")),
                            style = typography.label,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }
        }
    }
}

/** 硬件格子：有的是浅色圆底，没有的去掉圆底、变淡。整块给读屏一句话。 */
@Composable
private fun HardwareGrid(cells: List<Pair<HardwareCell, Boolean>>, modifier: Modifier = Modifier) {
    val ink = ToolboxTheme.colors.ink
    // 大字体下五格一行放不下四个字
    val columns = if (LocalDensity.current.fontScale > 1.15f) 4 else 5
    val names = cells.map { (cell, present) -> stringResource(cell.label) to present }
    val separator = "、"
    val description = listOfNotNull(
        names.filter { it.second }.takeIf { it.isNotEmpty() }
            ?.let { have -> stringResource(R.string.checkup_grid_present, have.joinToString(separator) { it.first }) },
        names.filterNot { it.second }.takeIf { it.isNotEmpty() }
            ?.let { lack -> stringResource(R.string.checkup_grid_missing, lack.joinToString(separator) { it.first }) },
    ).joinToString("")
    Column(modifier.clearAndSetSemantics { contentDescription = description }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        cells.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                row.forEach { (cell, present) ->
                    Column(
                        Modifier
                            .weight(1f)
                            .alpha(if (present) 1f else ABSENT_ALPHA),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            Modifier
                                .size(44.dp)
                                .clip(ToolboxTheme.shapes.pill)
                                .then(if (present) Modifier.background(ToolboxTheme.colors.card.copy(alpha = 0.55f)) else Modifier),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(cell.icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = ink)
                        }
                        Text(
                            stringResource(cell.label),
                            style = ToolboxTheme.typography.labelSmall.headingLineBreak(),
                            color = ink,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 没有的硬件淡成这样；名字在下面的白卡里还有一份全的。 */
private const val ABSENT_ALPHA = 0.4f

private val HardwareCell.icon: ImageVector
    get() = when (this) {
        HardwareCell.ACCELEROMETER -> SourceIcons.Accelerometer
        HardwareCell.GYROSCOPE -> SourceIcons.Gyroscope
        HardwareCell.MAGNETOMETER -> SourceIcons.MagneticField
        HardwareCell.LIGHT -> SourceIcons.Light
        HardwareCell.BAROMETER -> SourceIcons.Pressure
        HardwareCell.STEP_COUNTER -> SourceIcons.StepCounter
        HardwareCell.TOF -> HardwareIcons.LaserRange
        HardwareCell.MICROPHONE -> SourceIcons.Microphone
        HardwareCell.SPEAKER -> HardwareIcons.Speaker
        HardwareCell.VIBRATOR -> HardwareIcons.Vibrator
        HardwareCell.CAMERA -> HardwareIcons.Camera
        HardwareCell.GNSS -> SourceIcons.Gnss
        HardwareCell.TELEPHONY -> SourceIcons.Cellular
        HardwareCell.WIFI -> SourceIcons.Wifi
        HardwareCell.WIFI_RTT -> HardwareIcons.WifiRange
        HardwareCell.BLUETOOTH -> SourceIcons.Bluetooth
        HardwareCell.NFC -> HardwareIcons.Nfc
        HardwareCell.CONSUMER_IR -> HardwareIcons.Infrared
        HardwareCell.USB_HOST -> HardwareIcons.Usb
        HardwareCell.BATTERY -> SourceIcons.Battery
    }

// ── 预览 ──

/** 一台常见的手机：没有红外、UWB、蓝牙信道探测、Wi-Fi 测距、激光测距。 */
private val typicalPhone = HardwareInventory.EVERYTHING.present -
    setOf(Hardware.CONSUMER_IR, Hardware.UWB, Hardware.BLUETOOTH_CS, Hardware.WIFI_RTT, Hardware.TOF)

private fun previewReport(present: Set<Hardware> = typicalPhone) = buildCheckupReport(ToolCatalog, present)

@Preview(name = "体检 · 首次启动 · 说明", widthDp = 390, heightDp = 844)
@Composable
private fun OnboardingIntroPreview() {
    ToolboxTheme(reducedMotion = true) {
        OnboardingScreen(OnboardingUiState(OnboardingPhase.INTRO, previewReport()), onStart = {}, onFinish = {})
    }
}

@Preview(name = "体检 · 首次启动 · 体检中", widthDp = 390, heightDp = 844)
@Composable
private fun OnboardingCheckingPreview() {
    ToolboxTheme(reducedMotion = true) {
        OnboardingScreen(
            OnboardingUiState(OnboardingPhase.CHECKING, previewReport(), checkedGroups = 3),
            onStart = {},
            onFinish = {},
        )
    }
}

@Preview(name = "体检 · 首次启动 · 报告", widthDp = 390, heightDp = 1300)
@Composable
private fun OnboardingReportPreview() {
    ToolboxTheme(reducedMotion = true) {
        OnboardingScreen(OnboardingUiState(OnboardingPhase.REPORT, previewReport()), onStart = {}, onFinish = {})
    }
}

@Preview(name = "体检 · 首次启动 · 报告（窄屏大字）", widthDp = 360, heightDp = 1500, fontScale = 1.3f)
@Composable
private fun OnboardingReportNarrowPreview() {
    ToolboxTheme(reducedMotion = true) {
        OnboardingScreen(OnboardingUiState(OnboardingPhase.REPORT, previewReport()), onStart = {}, onFinish = {})
    }
}

@Composable
private fun CheckupPreview(
    tab: CheckupTab = CheckupTab.HARDWARE,
    present: Set<Hardware> = typicalPhone,
    sound: SoundCheckUi? = SoundCheckUi(AudioCheckUiState(hardware = previewHardware)),
) {
    ToolboxTheme(reducedMotion = true) {
        CheckupScreen(previewReport(present), showUnsupported = false, onBack = {}, tab = tab, sound = sound)
    }
}

private fun previewSound(measure: CheckMeasure, route: OutputRoute = OutputRoute.SPEAKER, hardware: AcousticHardware = previewHardware) =
    SoundCheckUi(AudioCheckUiState(hardware = hardware, recordSource = "未处理", measure = measure, route = route))

@Preview(name = "体检 · 硬件", widthDp = 373, heightDp = 1000)
@Composable
private fun CheckupHardwarePreview() = CheckupPreview()

@Preview(name = "体检 · 硬件 · 全都有 · 不带切换", widthDp = 390, heightDp = 900)
@Composable
private fun CheckupAllPreview() = CheckupPreview(present = HardwareInventory.EVERYTHING.present, sound = null)

@Preview(name = "体检 · 硬件 · 360 dp 大字", widthDp = 360, heightDp = 1400, fontScale = 1.3f)
@Composable
private fun CheckupNarrowPreview() = CheckupPreview()

@Preview(name = "体检 · 声音 · 没测过", widthDp = 390, heightDp = 900)
@Composable
private fun SoundIdlePreview() = CheckupPreview(CheckupTab.SOUND)

@Preview(name = "体检 · 声音 · 测完", widthDp = 373, heightDp = 812)
@Composable
private fun SoundDonePreview() = CheckupPreview(CheckupTab.SOUND, sound = previewSound(CheckMeasure(result = previewResult())))

@Preview(name = "体检 · 声音 · 没录到", widthDp = 390, heightDp = 900)
@Composable
private fun SoundNotHeardPreview() = CheckupPreview(CheckupTab.SOUND, sound = previewSound(CheckMeasure(note = CheckNote.NotHeard)))

@Preview(name = "体检 · 声音 · 未授权", widthDp = 390, heightDp = 900)
@Composable
private fun SoundPermissionPreview() = CheckupPreview(
    CheckupTab.SOUND,
    sound = SoundCheckUi(
        AudioCheckUiState(hardware = previewHardware),
        PermissionUiState(AppPermission.MICROPHONE, PermissionStatus.NotRequested),
        showPermission = true,
    ),
)

@Preview(name = "体检 · 声音 · 麦克风打不开", widthDp = 390, heightDp = 900)
@Composable
private fun SoundFailurePreview() =
    CheckupPreview(CheckupTab.SOUND, sound = previewSound(CheckMeasure(failure = MicFailure.OPEN_FAILED)))

@Preview(name = "体检 · 声音 · 接着耳机 · 清单读不到", widthDp = 390, heightDp = 1000)
@Composable
private fun SoundWiredPreview() = CheckupPreview(
    CheckupTab.SOUND,
    sound = previewSound(
        CheckMeasure(result = previewResult(), note = CheckNote.RouteChanged(OutputRoute.WIRED)),
        OutputRoute.WIRED,
        previewHardware.copy(microphones = null),
    ),
)

@Preview(name = "体检 · 声音 · 被抢焦点 · 360 dp 大字", widthDp = 360, heightDp = 1300, fontScale = 1.3f)
@Composable
private fun SoundNarrowPreview() = CheckupPreview(
    CheckupTab.SOUND,
    sound = previewSound(CheckMeasure(result = previewResult(gated = false), stopReason = StopReason.FOCUS_LOST)),
)

@Preview(name = "体检 · 声学参数", widthDp = 390, heightDp = 1100)
@Composable
private fun SoundDetailsPreview() {
    ToolboxTheme(reducedMotion = true) {
        Column(
            Modifier
                .background(ToolboxTheme.colors.background)
                .padding(ToolboxDimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact),
        ) {
            SoundCheckDetails(AudioCheckUiState(hardware = previewHardware, recordSource = "未处理", measure = CheckMeasure(result = previewResult())))
        }
    }
}
