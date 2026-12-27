package dev.toolbox.feature.checkup

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toolbox.R
import dev.toolbox.core.appViewModel
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.catalog.Hardware
import dev.toolbox.core.catalog.ToolCatalog
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.core.source.HardwareInventory
import dev.toolbox.ui.color
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.OptionGroup
import dev.toolbox.ui.components.PanelSwap
import dev.toolbox.ui.components.PrimaryActionButton
import dev.toolbox.ui.components.SectionTitle
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.icon
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

/** 设备本体里的「硬件体检」入口。签名固定，导航图直接调用。 */
@Composable
fun CheckupRoute(nav: AppNavigator) {
    val vm = appViewModel { CheckupViewModel(it.catalog, it.hardware, it.settings) }
    val show by vm.showUnsupported.collectAsStateWithLifecycle()
    CheckupScreen(
        report = vm.report,
        showUnsupported = show,
        onBack = nav::back,
        onShowUnsupported = vm::setShowUnsupported,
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
 * 硬件体检页：本机可用多少个工具、缺哪些硬件（各自挡住哪些工具）、有哪些硬件。
 * 最下面一张卡切换缺硬件的工具显示不显示；设置页做出来以后这个开关搬过去。
 */
@Composable
fun CheckupScreen(
    report: CheckupReport,
    showUnsupported: Boolean,
    onBack: () -> Unit,
    onShowUnsupported: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    ToolScaffold(
        title = stringResource(R.string.tool_hardware_check),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
    ) {
        CheckupReportBody(report, showUnsupported)
        if (report.unsupported.isNotEmpty()) {
            ControlCard(title = stringResource(R.string.checkup_visibility_label)) {
                OptionGroup(
                    labels = listOf(
                        stringResource(R.string.checkup_visibility_hide),
                        stringResource(R.string.checkup_visibility_show),
                    ),
                    selectedIndex = if (showUnsupported) 1 else 0,
                    onSelect = { onShowUnsupported(it == 1) },
                )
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
        verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGap),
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

/** 体检报告的正文，首次启动的最后一步和工具页共用。放在间距为 `SectionGap` 的列里。 */
@Composable
private fun CheckupReportBody(report: CheckupReport, showUnsupported: Boolean) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val category = Category.DEVICE.color
    InstrumentPanel(containerColor = category.container, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val description = stringResource(R.string.checkup_supported_description, report.supportedTools, report.totalTools)
        HeroReading(
            value = report.supportedTools.toString(),
            unit = stringResource(R.string.checkup_supported_unit),
            style = typography.readingPanel,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
        )
        Text(
            text = when {
                report.unsupported.isEmpty() -> stringResource(R.string.checkup_summary_all)
                showUnsupported -> stringResource(R.string.checkup_summary_shown, report.unsupported.size)
                else -> stringResource(R.string.checkup_summary_hidden, report.unsupported.size)
            },
            style = typography.bodyStrong,
            color = colors.ink,
        )
    }
    val missing = report.missing
    if (missing.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.TileGap)) {
            SectionTitle(stringResource(R.string.checkup_section_missing))
            missing.forEach { item ->
                val name = stringResource(item.hardware.label)
                val tools = item.blocked.map { stringResource(it.name) }
                val description = if (tools.isEmpty()) {
                    stringResource(R.string.checkup_missing_plain_description, name)
                } else {
                    stringResource(R.string.checkup_missing_description, name, tools.joinToString("、"))
                }
                ReportCard(description) {
                    Text(name, style = typography.cardTitle.headingLineBreak(), color = colors.ink)
                    if (tools.isNotEmpty()) TagFlow(tools)
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(ToolboxDimens.TileGap)) {
        SectionTitle(stringResource(R.string.checkup_section_present))
        report.groups.forEach { group ->
            val present = group.items.filter { it.present }.map { stringResource(it.hardware.label) }
            if (present.isNotEmpty()) {
                val name = stringResource(group.group.title)
                ReportCard(name + "：" + present.joinToString("、")) {
                    Text(name, style = typography.label, color = colors.inkSecondary)
                    TagFlow(present)
                }
            }
        }
    }
}

/** 报告里的一张白卡；整张卡给读屏一句话。 */
@Composable
private fun ReportCard(description: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(ToolboxTheme.shapes.tile)
            .background(ToolboxTheme.colors.card)
            .padding(16.dp)
            .clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        content()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagFlow(texts: List<String>) {
    // 纯英文的标签（「NFC」「UWB」）比带汉字的矮一点，按中线对齐
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        texts.forEach { Tag(it) }
    }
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

@Preview(name = "体检 · 工具页", widthDp = 390, heightDp = 1400)
@Composable
private fun CheckupScreenPreview() {
    ToolboxTheme(reducedMotion = true) {
        CheckupScreen(previewReport(), showUnsupported = false, onBack = {}, onShowUnsupported = {})
    }
}

@Preview(name = "体检 · 工具页 · 全部支持", widthDp = 390, heightDp = 1200)
@Composable
private fun CheckupScreenAllPreview() {
    ToolboxTheme(reducedMotion = true) {
        CheckupScreen(
            previewReport(HardwareInventory.EVERYTHING.present),
            showUnsupported = false,
            onBack = {},
            onShowUnsupported = {},
        )
    }
}
