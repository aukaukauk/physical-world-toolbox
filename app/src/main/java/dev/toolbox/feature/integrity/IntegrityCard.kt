package dev.toolbox.feature.integrity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import dev.toolbox.R
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 卫星天空图页的「信号环境」卡：判定标签、一句话、原因（最多三条）、AGC 和强星平均 C/N0、脚注、「重新记录正常值」。
 * 状态来自 [IntegrityMonitor]；没有数据时照样画（「—」），版面不跳。
 *
 * @param onReset 清空正常值重新记录。记录中、还没有数据时按钮不可点。
 */
@Composable
fun SignalIntegrityCard(state: IntegrityUiState, onReset: () -> Unit, modifier: Modifier = Modifier) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    ControlCard(
        modifier = modifier,
        title = stringResource(R.string.integrity_title),
        trailing = { Tag(levelLabel(state.level)) },
    ) {
        // 判定会自己变：读屏在变化时念出来
        Text(
            text = headline(state),
            style = typography.bodyStrong,
            color = if (state.level == IntegrityLevel.SUSPICIOUS) colors.alert else colors.ink,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        // 倒计时每秒变，单独一行、不设 liveRegion，不然读屏每秒都把上面那句重念一遍
        if (state.level == IntegrityLevel.LEARNING && state.learningSecondsLeft > 0) {
            Text(
                stringResource(R.string.integrity_learning_left, state.learningSecondsLeft),
                style = typography.note,
                color = colors.inkSecondary,
            )
        }
        for (reason in state.shownReasons) {
            Text(reasonText(reason), style = typography.note, color = colors.inkSecondary)
        }
        if (!state.agcAvailable) {
            Text(stringResource(R.string.integrity_no_agc), style = typography.note, color = colors.inkSecondary)
        }
        IntegrityValues(state)
        Text(stringResource(R.string.integrity_footnote), style = typography.note, color = colors.inkSecondary)
        // 白卡片上用页面底色做胶囊底，不然看不出按钮
        SmallPillButton(
            text = stringResource(R.string.integrity_reset),
            onClick = onReset,
            enabled = state.canReset,
            containerColor = colors.background,
        )
    }
}

@Composable
private fun levelLabel(level: IntegrityLevel): String = when (level) {
    IntegrityLevel.UNKNOWN -> stringResource(R.string.value_missing)
    IntegrityLevel.LEARNING -> stringResource(R.string.integrity_level_learning)
    IntegrityLevel.NORMAL -> stringResource(R.string.integrity_level_normal)
    IntegrityLevel.NOTICE -> stringResource(R.string.integrity_level_notice)
    IntegrityLevel.SUSPICIOUS -> stringResource(R.string.integrity_level_suspicious)
}

@Composable
private fun headline(state: IntegrityUiState): String = when (state.level) {
    IntegrityLevel.UNKNOWN -> stringResource(R.string.integrity_unknown)
    IntegrityLevel.LEARNING -> stringResource(
        if (state.learningSecondsLeft > 0) R.string.integrity_learning else R.string.integrity_learning_no_baseline,
    )
    IntegrityLevel.NORMAL -> state.blocked?.let { reasonText(it) } ?: stringResource(R.string.integrity_normal)
    IntegrityLevel.NOTICE -> stringResource(R.string.integrity_notice)
    IntegrityLevel.SUSPICIOUS -> stringResource(R.string.integrity_suspicious)
}

@Composable
private fun reasonText(reason: IntegrityReason): String = when (reason) {
    is IntegrityReason.Jamming -> stringResource(
        R.string.integrity_reason_jamming,
        IntegrityMath.formatDrop(reason.agcDropDb),
        IntegrityMath.formatDrop(reason.cn0DropDb),
    )
    is IntegrityReason.AgcOnly -> stringResource(R.string.integrity_reason_agc_only, IntegrityMath.formatDrop(reason.agcDropDb))
    is IntegrityReason.Blocked -> stringResource(
        when (reason.agc) {
            BlockedAgc.STEADY -> R.string.integrity_blocked
            BlockedAgc.MISSING -> R.string.integrity_blocked_agc_missing
            BlockedAgc.NOT_REPORTED -> R.string.integrity_blocked_no_agc
        },
        IntegrityMath.formatDrop(reason.cn0DropDb),
    )
    is IntegrityReason.PositionJump -> stringResource(
        R.string.integrity_reason_position_jump,
        IntegrityMath.formatSeconds(reason.seconds),
        IntegrityMath.formatKilometers(reason.kilometers),
    )
    is IntegrityReason.TimeJump -> stringResource(R.string.integrity_reason_time_jump, IntegrityMath.formatSeconds(reason.seconds))
    is IntegrityReason.TimeVsSystem ->
        stringResource(R.string.integrity_reason_time_vs_system, IntegrityMath.formatSeconds(reason.seconds))
    is IntegrityReason.Uniform -> stringResource(R.string.integrity_reason_uniform, reason.satellites)
    IntegrityReason.Mock -> stringResource(R.string.integrity_reason_mock)
}

/**
 * 三格读数：AGC L1、AGC L5、强星平均 C/N0。样子照键值格（项目名小字次要色、值 14 / 700），
 * 但不再套一层白卡片（键值格自带白底和内边距，放进这张卡里会缩进两层）。
 *
 * AGC 的值带括号里的变化量，窄时在「 (」处换行；C/N0 的值是一个数加单位，单行显示，放不下时缩小，
 * 不拆成「41 dB-H / z」。
 *
 * 三格的标签都占折行最多的那格的行数：大字体下「强星平均 / C/N0」折成两行时，AGC 两格的标签下面也空一行，
 * 三个读数从同一高度开始。
 */
@Composable
private fun IntegrityValues(state: IntegrityUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val missing = stringResource(R.string.value_missing)
    val cn0 = state.cn0TopDbHz?.let { stringResource(R.string.integrity_cn0_value, IntegrityMath.formatCn0(it)) } ?: missing
    val items = listOf(
        Triple(stringResource(R.string.integrity_agc_l1), agcText(state.agcL1Db, state.agcL1DeltaDb, missing), false),
        Triple(stringResource(R.string.integrity_agc_l5), agcText(state.agcL5Db, state.agcL5DeltaDb, missing), false),
        Triple(stringResource(R.string.integrity_cn0_top), cn0, true),
    )
    // 标签用固定行高（和读数卡的标签一样）：中英文混排的行字体自带行距不同，不固定时第三格比前两格低几 dp
    val labelStyle = typography.labelSmall.copy(
        lineHeight = 1.5.em,
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Proportional, LineHeightStyle.Trim.None),
    )
    val labels = items.map { it.first }
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.padding(vertical = 2.dp)) {
        // 按格宽量：三格等分，和下面 Row 的 weight 一样扣掉两道列距
        val gapPx = with(LocalDensity.current) { VALUES_GAP.roundToPx() }
        val columnPx = ((constraints.maxWidth - gapPx * (items.size - 1)) / items.size).coerceAtLeast(0)
        val labelLines = remember(labels, labelStyle, columnPx, measurer) {
            labels.maxOf { measurer.measure(it, labelStyle, constraints = Constraints(maxWidth = columnPx)).lineCount }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(VALUES_GAP)) {
            for ((label, value, singleLine) in items) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) { },
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(label, style = labelStyle, color = colors.inkSecondary, minLines = labelLines)
                    if (singleLine) {
                        NumericText(value, style = typography.numericLabel, color = colors.ink)
                    } else {
                        Text(value, style = typography.numericLabel, color = colors.ink)
                    }
                }
            }
        }
    }
}

/** 三格读数之间的列距。 */
private val VALUES_GAP = 10.dp

@Composable
private fun agcText(value: Double?, delta: Double?, missing: String): String = when {
    value == null -> missing
    delta == null -> stringResource(R.string.integrity_agc_value, IntegrityMath.formatDb(value))
    else -> stringResource(R.string.integrity_agc_value_delta, IntegrityMath.formatDb(value), IntegrityMath.formatDelta(delta))
}

// ── 预览 ──

@Composable
private fun IntegrityPreview(state: IntegrityUiState) {
    ToolboxTheme(reducedMotion = true) {
        Box(
            Modifier
                .background(ToolboxTheme.colors.background)
                .padding(16.dp),
        ) {
            SignalIntegrityCard(state, onReset = {})
        }
    }
}

private val normalState = IntegrityUiState(
    level = IntegrityLevel.NORMAL,
    hasBaseline = true,
    agcL1Db = -2.1,
    agcL1DeltaDb = -0.3,
    agcL5Db = 1.4,
    agcL5DeltaDb = 0.2,
    cn0TopDbHz = 41.2,
    cn0DeltaDb = -0.6,
)

@Preview(name = "信号环境 · 正常", widthDp = 390)
@Composable
private fun IntegrityNormalPreview() = IntegrityPreview(normalState)

@Preview(name = "信号环境 · 记录中", widthDp = 390)
@Composable
private fun IntegrityLearningPreview() = IntegrityPreview(
    IntegrityUiState(level = IntegrityLevel.LEARNING, learningSecondsLeft = 18, agcL1Db = -2.1, cn0TopDbHz = 41.0),
)

@Preview(name = "信号环境 · 留意", widthDp = 390)
@Composable
private fun IntegrityNoticePreview() = IntegrityPreview(
    normalState.copy(
        level = IntegrityLevel.NOTICE,
        reasons = listOf(IntegrityReason.AgcOnly(4.2)),
        agcL1Db = -6.3,
        agcL1DeltaDb = -4.2,
    ),
)

@Preview(name = "信号环境 · 可疑，三条原因", widthDp = 390)
@Composable
private fun IntegritySuspiciousPreview() = IntegrityPreview(
    normalState.copy(
        level = IntegrityLevel.SUSPICIOUS,
        reasons = listOf(
            IntegrityReason.Jamming(5.0, 12.0),
            IntegrityReason.PositionJump(1.0, 1.5),
            IntegrityReason.TimeVsSystem(37.0),
            IntegrityReason.Mock,
        ),
        agcL1Db = -7.1,
        agcL1DeltaDb = -5.0,
        cn0TopDbHz = 30.0,
        cn0DeltaDb = -12.0,
    ),
)

@Preview(name = "信号环境 · 没有 AGC，被遮挡", widthDp = 390)
@Composable
private fun IntegrityNoAgcPreview() = IntegrityPreview(
    IntegrityUiState(
        level = IntegrityLevel.NORMAL,
        hasBaseline = true,
        reasons = listOf(IntegrityReason.Blocked(9.4, BlockedAgc.NOT_REPORTED)),
        agcAvailable = false,
        cn0TopDbHz = 31.6,
        cn0DeltaDb = -9.4,
    ),
)

@Preview(name = "信号环境 · 还没有数据", widthDp = 390)
@Composable
private fun IntegrityUnknownPreview() = IntegrityPreview(IntegrityUiState())

@Preview(name = "信号环境 · 360 dp 大字", widthDp = 360, fontScale = 1.5f)
@Composable
private fun IntegrityLargeFontPreview() = IntegrityPreview(
    normalState.copy(
        level = IntegrityLevel.SUSPICIOUS,
        reasons = listOf(IntegrityReason.Jamming(5.0, 12.0), IntegrityReason.Uniform(10, withAgcDrop = true)),
    ),
)
