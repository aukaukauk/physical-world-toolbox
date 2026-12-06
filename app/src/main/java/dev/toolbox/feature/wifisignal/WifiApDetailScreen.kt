package dev.toolbox.feature.wifisignal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.components.NoteBar
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.StatusChip
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * Wi-Fi 信号页的热点详情（页内下一层）和信道建议卡。
 */

// ── 热点详情 ──

/** 一个热点的详情：读数区、键值格、同一台路由器的其他网络、限制说明。 */
@Composable
internal fun ApDetailContent(detail: ApDetail) {
    DetailPanel(detail)
    KeyValueGrid(detailFacts(detail))
    if (detail.siblings.isNotEmpty()) SiblingsCard(detail)
    val note = stringResource(R.string.wifisignal_ap_note)
    NoteBar(
        text = if (detail.osTooOld) note + stringResource(R.string.wifisignal_ap_note_old) else note,
        label = stringResource(R.string.ui_note_limit),
    )
}

@Composable
private fun DetailPanel(detail: ApDetail) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
    val ap = detail.ap
    val requester = remember { BringIntoViewRequester() }
    // 列表可能已经滚得很远，详情第一次出现时把它滚进视野
    LaunchedEffect(requester) {
        withFrameNanos { }
        requester.bringIntoView()
    }
    InstrumentPanel(
        containerColor = category.container,
        modifier = Modifier.bringIntoViewRequester(requester),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusChip(
            stringResource(
                when (detail.status) {
                    ApDetailStatus.CONNECTED -> R.string.wifisignal_ap_chip_connected
                    ApDetailStatus.NEARBY -> R.string.wifisignal_ap_chip_nearby
                    ApDetailStatus.GONE -> R.string.wifisignal_ap_chip_gone
                },
            ),
        )
        // 当前连接用连接信息里的实时信号；别的热点只有扫描结果，下面写明是多久以前的
        val value = signed(detail.rssiDbm)
        val description = stringResource(R.string.wifisignal_ap_hero_description, value)
        HeroReading(
            value = value,
            unit = stringResource(R.string.unit_dbm),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        val title = listOfNotNull(
            ap.ssid ?: stringResource(R.string.wifisignal_hidden),
            ap.band?.let { stringResource(bandLabel(it)) },
            ap.channel?.let { stringResource(R.string.wifisignal_row_channel, it) },
        ).joinToString(" · ")
        Text(title, style = typography.bodyStrong, color = category.onContainerSecondary)
        val age = detail.ageSeconds?.takeIf { detail.liveRssiDbm == null }
        if (age != null) {
            Text(
                ageText(age, R.string.wifisignal_status_age, R.string.wifisignal_status_age_minutes),
                style = typography.label,
                color = category.onContainerSecondary,
            )
        }
    }
}

/**
 * 键值格：长文字的几项（厂商、型号、设备名、BSSID）和三列格里放不下的芯片方案（英文厂商名）、测距（两项并列）
 * 放最前、各占一行，剩下的九个窄项正好排满三行。
 */
@Composable
private fun detailFacts(detail: ApDetail): List<KeyValue> {
    val ap = detail.ap
    val beacon = ap.beacon
    val wps = beacon?.wps
    val missing = stringResource(R.string.value_missing)
    val vendor = detail.vendor?.let { v ->
        when (v.kind) {
            ApVendorKind.FOUND -> v.name
            ApVendorKind.GUESSED -> v.name?.let { stringResource(R.string.wifisignal_ap_vendor_guessed, it) }
            ApVendorKind.LOCAL -> stringResource(R.string.wifisignal_ap_vendor_local)
            ApVendorKind.NOT_IN_TABLE -> stringResource(R.string.wifisignal_ap_vendor_unknown, v.oui)
        }
    }
    val model = listOfNotNull(wps?.modelName, wps?.modelNumber).joinToString(" ").ifEmpty { null }
    val roaming = listOfNotNull(
        stringResource(R.string.wifisignal_ap_roaming_k).takeIf { beacon?.has11k == true },
        stringResource(R.string.wifisignal_ap_roaming_v).takeIf { beacon?.has11v == true },
        stringResource(R.string.wifisignal_ap_roaming_r).takeIf { beacon?.has11r == true },
    ).joinToString(" / ").ifEmpty { null }
    val ranging = listOfNotNull(
        stringResource(R.string.wifisignal_ap_ranging_mc).takeIf { ap.rtt },
        stringResource(R.string.wifisignal_ap_ranging_az).takeIf { ap.rtt80211az },
    ).joinToString(" · ").ifEmpty { null }
    val multiLink = beacon?.multiLink == true || ap.mldAddress != null
    return listOf(
        KeyValue(stringResource(R.string.wifisignal_ap_fact_vendor), vendor ?: missing, wide = true),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_model), model ?: missing, wide = true),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_device_name), wps?.deviceName ?: missing, wide = true),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_bssid), ap.bssid.uppercase(), wide = true),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_chipset),
            detail.chipset?.let { stringResource(R.string.wifisignal_ap_chipset_guess, it) } ?: missing,
            wide = true,
        ),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_ranging), ranging ?: missing, wide = true),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_country), beacon?.countryCode ?: missing),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_generation),
            ap.generation?.let { stringResource(generationLabel(it)) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_width),
            ap.width?.let { stringResource(R.string.wifisignal_mhz, it.label) } ?: missing,
        ),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_streams), beacon?.streams?.toString() ?: missing),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_security), stringResource(apSecurityLabel(ap.security))),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_stations),
            beacon?.stationCount?.let { stringResource(R.string.wifisignal_ap_stations_value, it) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_utilization),
            beacon?.channelUtilization?.let { stringResource(R.string.wifisignal_ap_utilization_value, utilizationPercent(it)) } ?: missing,
        ),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_roaming), roaming ?: missing),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_multilink),
            if (multiLink) stringResource(R.string.wifisignal_ap_yes) else missing,
        ),
    )
}

@Composable
private fun SiblingsCard(detail: ApDetail) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    WhiteCard {
        CardHeader(stringResource(R.string.wifisignal_ap_siblings_title), stringResource(R.string.wifisignal_ap_siblings_caption))
        detail.siblings.forEach { ap ->
            val name = listOfNotNull(
                ap.ssid ?: stringResource(R.string.wifisignal_hidden),
                ap.band?.let { stringResource(bandLabel(it)) },
            ).joinToString(" · ")
            // 名称和频段是文字，信号强度是会变的读数：分开画，读屏时合成一句
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    name,
                    style = typography.bodyStrong,
                    color = colors.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                NumericText(
                    stringResource(R.string.wifisignal_ap_sibling_rssi, signed(ap.rssiDbm)),
                    style = typography.numericLabel,
                    color = colors.ink,
                    autoShrink = false,
                )
            }
        }
    }
}

// ── 信道建议 ──

/**
 * 信道建议卡：跟着信道图选的频段走。没有扫描结果时只写一句（卡片照常在，版面不跳）；
 * 6 GHz、60 GHz 热点很少，只写一句不列候选。
 */
@Composable
internal fun ChannelAdviceCard(state: WifiSignalUiState) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val advice = state.advice
    WhiteCard {
        CardHeader(stringResource(R.string.wifisignal_advice_title), stringResource(R.string.wifisignal_advice_caption))
        Text(adviceConclusion(state), style = typography.segment, color = colors.ink)
        advice?.candidates?.forEach { AdviceRow(it, advice.isBest(it)) }
        if (advice != null) {
            Text(stringResource(R.string.wifisignal_advice_note), style = typography.label, color = colors.inkSecondary)
        }
    }
}

/** 卡片上的一句结论。 */
@Composable
private fun adviceConclusion(state: WifiSignalUiState): String =
    when (val verdict = adviceVerdict(state.accessPoints.isNotEmpty(), state.advice)) {
        AdviceVerdict.NoResults -> stringResource(R.string.wifisignal_advice_no_results)
        AdviceVerdict.Sparse -> stringResource(R.string.wifisignal_advice_sparse)
        is AdviceVerdict.Best -> stringResource(R.string.wifisignal_advice_best, verdict.label)
        is AdviceVerdict.Switch -> stringResource(
            R.string.wifisignal_advice_switch,
            verdict.label,
            adviceScoreText(verdict.currentScore),
            adviceScoreText(verdict.bestScore),
        )
        is AdviceVerdict.Stay -> stringResource(R.string.wifisignal_advice_stay, verdict.label)
        is AdviceVerdict.Close -> stringResource(
            R.string.wifisignal_advice_close,
            verdict.label,
            adviceScoreText(verdict.currentScore),
            adviceScoreText(verdict.bestScore),
        )
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AdviceRow(candidate: ChannelCandidate, best: Boolean) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    val tags = listOfNotNull(
        stringResource(R.string.wifisignal_advice_tag_current).takeIf { candidate.current },
        stringResource(R.string.wifisignal_advice_tag_best).takeIf { best },
        stringResource(R.string.wifisignal_advice_tag_dfs).takeIf { candidate.dfs },
    )
    val score = adviceScoreText(candidate.score)
    val description = stringResource(
        R.string.wifisignal_advice_row_description,
        candidate.label,
        score,
        candidate.apCount,
        tags.joinToString("") { "，$it" },
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        FlowRow(
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            // 范围「100–112」连成一个词：放不下时整段折到「信道」下一行，不截掉信道号
            Text(
                stringResource(R.string.wifisignal_advice_channel, candidate.label.replace("–", "\u2060–\u2060")),
                style = typography.bodyStrong,
                color = colors.ink,
                modifier = Modifier.padding(end = 2.dp),
            )
            tags.forEach { Tag(it, compact = true) }
        }
        // 不带 weight 的得分先量，最多占一行的一半（放不下时自己缩小），剩下的宽度全给左边
        NumericText(
            stringResource(R.string.wifisignal_advice_score, score, candidate.apCount),
            style = typography.numericLabel,
            color = colors.ink,
            textAlign = TextAlign.End,
            modifier = Modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = constraints.maxWidth / 2))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                .clearAndSetSemantics {},
        )
    }
}
