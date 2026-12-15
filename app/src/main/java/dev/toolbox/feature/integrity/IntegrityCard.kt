package dev.toolbox.feature.integrity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.ui.components.ExpandingBelow
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NoteTone
import dev.toolbox.ui.components.ReadingCard
import dev.toolbox.ui.components.ReadingCardRow
import dev.toolbox.ui.components.ReadingCardSize
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/**
 * 卫星天空图页的「信号环境」一排读数：判定（记录中 / 正常 / 留意 / 可疑）、强星平均 C/N0、接收机增益（AGC）。
 * 「留意」「可疑」时下面展开一条深色提示，列出原因（最多三条）；平时不放任何说明文字，怎么判的写在页面的说明卡里。
 * 状态来自 [IntegrityMonitor]；没有数据时照样画（「—」），版面不跳。
 *
 * @param onReset 清空正常值重新记录：点「信号环境」那一格。记录中、还没有数据时不可点。
 */
@Composable
fun SignalIntegrityReadings(state: IntegrityUiState, onReset: () -> Unit, modifier: Modifier = Modifier) {
    val missing = stringResource(R.string.value_missing)
    val reasons = state.shownReasons.map { reasonText(it) }.joinToString("\n")
    // 收起的过程中原因已经空了：接着显示收起前的那几条（不是状态，原因一变这里本来就会重组）
    val lastReasons = remember { arrayOf("") }
    if (reasons.isNotEmpty()) lastReasons[0] = reasons
    // 有 L1 就显示 L1 的增益，只有 L5 的手机显示 L5
    val l5Only = state.agcL1Db == null && state.agcL5Db != null
    Column(modifier) {
        ReadingCardRow {
            ReadingCard(
                label = stringResource(R.string.integrity_title),
                value = levelLabel(state.level),
                size = ReadingCardSize.Small,
                numeric = false,
                // 倒计时每秒变，放在说明行里，不随判定朗读
                caption = if (state.level == IntegrityLevel.LEARNING && state.learningSecondsLeft > 0) {
                    stringResource(R.string.integrity_learning_left, state.learningSecondsLeft)
                } else {
                    null
                },
                onClick = if (state.canReset) onReset else null,
                onClickLabel = stringResource(R.string.integrity_reset),
            )
            ReadingCard(
                label = stringResource(R.string.integrity_cn0_top),
                value = state.cn0TopDbHz?.let(IntegrityMath::formatCn0) ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.integrity_unit_dbhz),
            )
            ReadingCard(
                label = stringResource(if (l5Only) R.string.integrity_agc_l5 else R.string.integrity_agc_l1),
                value = (state.agcL1Db ?: state.agcL5Db)?.let(IntegrityMath::formatDb) ?: missing,
                size = ReadingCardSize.Small,
                caption = stringResource(R.string.integrity_unit_db),
            )
        }
        // 判定会自己变：原因出现时读屏念出来
        ExpandingBelow(visible = reasons.isNotEmpty(), gap = ToolboxDimens.SectionGapCompact) {
            NoteBar(
                text = lastReasons[0],
                tone = NoteTone.Caution,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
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

// ── 预览 ──

@Composable
private fun IntegrityPreview(state: IntegrityUiState) {
    ToolboxTheme(reducedMotion = true) {
        Box(
            Modifier
                .background(ToolboxTheme.colors.background)
                .padding(16.dp),
        ) {
            SignalIntegrityReadings(state, onReset = {})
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
