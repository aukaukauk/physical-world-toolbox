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
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.Tag
import dev.toolbox.ui.theme.ToolboxTheme

/*
 * Wi-Fi 信号页的热点详情（页内下一层）和信道图下面的信道建议。
 */

// ── 热点详情 ──

/** 一个热点的详情：读数区和键值格。型号从哪来、哪些是猜的写在说明卡里。 */
@Composable
internal fun ApDetailContent(detail: ApDetail) {
    DetailPanel(detail)
    KeyValueGrid(detailFacts(detail))
}

/** 读数区：这个热点的信号强度和网络名。当前连接用连接信息里的实时信号，别的热点是扫描结果里的（多久以前的见键值格）。 */
@Composable
private fun DetailPanel(detail: ApDetail) {
    val category = Category.WIRELESS.color
    val typography = ToolboxTheme.typography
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
        val value = signed(detail.rssiDbm)
        val description = stringResource(R.string.wifisignal_ap_hero_description, value)
        HeroReading(
            value = value,
            unit = stringResource(R.string.unit_dbm),
            style = typography.readingPanel,
            modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        )
        Text(
            detail.ap.ssid ?: stringResource(R.string.wifisignal_hidden),
            style = typography.bodyStrong,
            color = category.onContainerSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 键值格：长文字的几项（厂商、型号、BSSID、测距、同一台路由器的其他网络）放最前、各占一行，
 * 剩下的十二个窄项正好排满（三列四行，大字体下两列六行）。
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
    val hidden = stringResource(R.string.wifisignal_hidden)
    val siblings = detail.siblings.map { other ->
        val name = other.ssid ?: hidden
        other.band?.let { stringResource(R.string.wifisignal_ap_sibling, name, stringResource(bandLabel(it))) } ?: name
    }
    return listOfNotNull(
        KeyValue(stringResource(R.string.wifisignal_ap_fact_vendor), vendor ?: missing, wide = true),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_model), model ?: missing, wide = true),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_bssid), ap.bssid.uppercase(), wide = true),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_ranging), ranging ?: missing, wide = true),
        siblings.takeIf { it.isNotEmpty() }
            ?.let { KeyValue(stringResource(R.string.wifisignal_ap_fact_siblings), it.joinToString("、"), wide = true) },
        KeyValue(stringResource(R.string.wifisignal_ap_fact_band), ap.band?.let { stringResource(bandLabel(it)) } ?: missing),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_channel), ap.channel?.toString() ?: missing),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_width),
            ap.width?.let { stringResource(R.string.wifisignal_mhz, it.label) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_generation),
            ap.generation?.let { stringResource(generationLabel(it)) } ?: missing,
        ),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_security), stringResource(apSecurityLabel(ap.security))),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_streams), beacon?.streams?.toString() ?: missing),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_stations),
            beacon?.stationCount?.let { stringResource(R.string.wifisignal_ap_stations_value, it) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_utilization),
            beacon?.channelUtilization?.let { stringResource(R.string.wifisignal_ap_utilization_value, utilizationPercent(it)) } ?: missing,
        ),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_country), beacon?.countryCode ?: missing),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_roaming), roaming ?: missing),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_multilink),
            if (multiLink) stringResource(R.string.wifisignal_ap_yes) else missing,
        ),
        // 这条扫描结果是多久以前的：当前连接的大数是实时的，别的热点的大数就是这么旧
        KeyValue(stringResource(R.string.wifisignal_ap_fact_age), detail.ageSeconds?.let { elapsedText(it) } ?: missing),
    )
}

// ── 信道建议 ──

/**
 * 信道建议：跟着信道图选的频段走，候选信道按拥挤度从低到高各一行，标出现在用的和最空的。
 * 没有扫描结果时不出现；6 GHz、60 GHz 热点很少，不列候选。换不换由读的人看数字决定，怎么算的写在说明卡里。
 */
@Composable
internal fun ChannelAdviceRows(state: WifiSignalUiState) {
    val advice = state.advice ?: return
    advice.candidates.forEach { AdviceRow(it, advice.isBest(it)) }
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
