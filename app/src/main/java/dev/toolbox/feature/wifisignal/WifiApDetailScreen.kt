package dev.toolbox.feature.wifisignal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.catalog.Category
import dev.toolbox.core.signed
import dev.toolbox.core.tr
import dev.toolbox.ui.color
import dev.toolbox.ui.components.HeroReading
import dev.toolbox.ui.components.InstrumentPanel
import dev.toolbox.ui.components.KeyValue
import dev.toolbox.ui.components.KeyValueGrid
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.wifiGenerationLabel

/*
 * Wi-Fi 信号页的热点详情（页内下一层）和信道图下面的信道建议。
 */

// ── 热点详情 ──

/** 一个热点的详情：读数区和键值格。 */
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
            style = typography.readingHero,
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
            ?.let { KeyValue(stringResource(R.string.wifisignal_ap_fact_siblings), it.joinToString(tr("、", ", ")), wide = true) },
        KeyValue(stringResource(R.string.wifisignal_ap_fact_band), ap.band?.let { stringResource(bandLabel(it)) } ?: missing),
        KeyValue(stringResource(R.string.wifisignal_ap_fact_channel), ap.channel?.toString() ?: missing),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_width),
            ap.width?.let { stringResource(R.string.wifisignal_mhz, it.label) } ?: missing,
        ),
        KeyValue(
            stringResource(R.string.wifisignal_ap_fact_generation),
            ap.generation?.let { stringResource(wifiGenerationLabel(it)) } ?: missing,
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
