package dev.toolbox.feature.nfc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.toolbox.R
import dev.toolbox.core.nfc.ChipInspection
import dev.toolbox.core.nfc.FelicaInfo
import dev.toolbox.core.nfc.OriginalityKey
import dev.toolbox.core.nfc.PageDump
import dev.toolbox.core.nfc.PageRole
import dev.toolbox.core.nfc.Protection
import dev.toolbox.core.nfc.SignatureCheck
import dev.toolbox.core.nfc.Type2Chip
import dev.toolbox.core.nfc.protectionOf
import dev.toolbox.ui.components.ControlCard
import dev.toolbox.ui.components.SmallPillButton
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme

/** 内存卡片默认显示的页数，多出来的点「显示全部」再展开。 */
private const val MEMORY_PREVIEW_PAGES = 16

/**
 * 芯片体检。Type 2：原厂签名、计数器、密码保护、锁定位各一格读数卡，两格一排；
 * FeliCa：系统码和 PMm 是长串十六进制，放进一张按行排的白卡片。没有可显示的内容时不画。
 */
@Composable
internal fun ChipCheckCards(chip: ChipFacts) {
    if (!chip.hasCheckRows) return
    val missing = stringResource(R.string.value_missing)
    chip.felica?.let { felica ->
        val separator = stringResource(R.string.nfc_chip_list_separator)
        FieldCard(
            title = null,
            rows = listOf(
                stringResource(R.string.nfc_chip_key_system_codes) to felica.systemCodes.joinToString(separator).ifEmpty { missing },
                stringResource(R.string.nfc_chip_key_pmm) to (felica.pmm ?: missing),
            ),
            description = stringResource(R.string.nfc_chip_check_description),
        )
    }
    val cells = buildList {
        chip.signature?.let { add(signatureCell(it, missing)) }
        chip.counter?.let { add(counterCell(it, missing)) }
        chip.protection?.let { add(protectionCell(it)) }
        chip.lockBytes?.let {
            val caption = stringResource(if (chip.locked == true) R.string.nfc_chip_lock_locked else R.string.nfc_chip_lock_open)
            add(ReadingCell(stringResource(R.string.nfc_chip_key_lock), it, caption = caption))
        }
    }
    ReadingCellRows(cells, perRow = 2)
}

@Composable
private fun signatureCell(check: SignatureCheck, missing: String): ReadingCell {
    val label = stringResource(R.string.nfc_chip_key_signature)
    return when (check) {
        is SignatureCheck.Genuine -> ReadingCell(
            label,
            stringResource(R.string.nfc_chip_signature_pass),
            caption = stringResource(
                when (check.key) {
                    OriginalityKey.NTAG21X -> R.string.nfc_chip_signature_ntag
                    OriginalityKey.ULTRALIGHT_EV1 -> R.string.nfc_chip_signature_ev1
                    OriginalityKey.NXP_LEGACY -> R.string.nfc_chip_signature_legacy
                },
            ),
            numeric = false,
        )
        SignatureCheck.Mismatch -> ReadingCell(label, stringResource(R.string.nfc_chip_signature_mismatch), numeric = false)
        SignatureCheck.NoSignature -> ReadingCell(label, stringResource(R.string.nfc_chip_signature_none), numeric = false)
        SignatureCheck.Interrupted -> ReadingCell(label, missing)
    }
}

@Composable
private fun counterCell(counter: CounterFact, missing: String): ReadingCell {
    val label = stringResource(R.string.nfc_chip_key_counter)
    return when (counter) {
        is CounterFact.Reads -> ReadingCell(
            label,
            stringResource(R.string.nfc_chip_counter_reads, counter.count),
            caption = stringResource(R.string.nfc_chip_counter_caption),
        )
        CounterFact.Disabled -> ReadingCell(label, stringResource(R.string.nfc_chip_counter_disabled), numeric = false)
        CounterFact.Unreadable -> ReadingCell(label, stringResource(R.string.nfc_chip_counter_unreadable), numeric = false)
        is CounterFact.Ev1 -> ReadingCell(label, counter.values.joinToString(" · ") { it?.toString() ?: missing })
    }
}

@Composable
private fun protectionCell(protection: Protection): ReadingCell {
    val label = stringResource(R.string.nfc_chip_key_protection)
    return when (protection) {
        Protection.Off -> ReadingCell(label, stringResource(R.string.nfc_chip_protection_off), numeric = false)
        Protection.Unknown -> ReadingCell(label, stringResource(R.string.nfc_chip_protection_unknown), numeric = false)
        is Protection.From -> ReadingCell(
            label,
            stringResource(if (protection.readToo) R.string.nfc_chip_protection_read_write else R.string.nfc_chip_protection_write),
            caption = stringResource(R.string.nfc_chip_protection_from, pageHex(protection.page)),
            numeric = false,
        )
    }
}

/** 内存：一页一行（页号、四个字节、ASCII、作用），默认只显示前 16 页。 */
@Composable
internal fun MemoryCard(memory: MemoryFacts) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    var showAll by rememberSaveable { mutableStateOf(false) }
    val collapsible = memory.lines.size > MEMORY_PREVIEW_PAGES
    val shown = if (collapsible && !showAll) memory.lines.take(MEMORY_PREVIEW_PAGES) else memory.lines
    val missing = stringResource(R.string.value_missing)
    val unreadable = List(4) { missing + missing }.joinToString(" ")
    val text = shown.map { line -> dumpRowText(line, unreadable, line.role?.let { roleText(it) }) }.joinToString("\n")
    ControlCard {
        // 十六进制大段文本让读屏逐字念没法听，换成一句概括；读不出的页另有说明行
        val description = stringResource(R.string.nfc_chip_memory_description, memory.pages, shown.size)
        // 等宽字体才能让页号、字节、ASCII 三列上下对齐；固定行高让带中文作用说明的行和其他行一样高
        val style = typography.numericCaption.copy(fontFamily = FontFamily.Monospace, fontFeatureSettings = null, lineHeight = 18.sp)
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        BoxWithConstraints {
            val width = constraints.maxWidth
            // 一页放不下折行时，续行悬挂缩进到作用说明那一列（字号更大时退到字节那一列），不落到页号下面。
            // 每页一行正好是一个段落，TextIndent 按段落生效，只有续行缩进。各机型等宽字体的字宽不同，按当前字体实际量；
            // 前缀末尾是空格，接一个字再取位置，行尾空格不一定算进量出的宽度
            val indentEm = remember(style, measurer, density, width) {
                val sample = measurer.measure(DUMP_ROLE_PREFIX + "0", style)
                dumpRestIndentEm(
                    rolePrefix = sample.getHorizontalPosition(DUMP_ROLE_PREFIX.length, usePrimaryDirection = true),
                    pagePrefix = sample.getHorizontalPosition(DUMP_PAGE_PREFIX.length, usePrimaryDirection = true),
                    fontSize = with(density) { style.fontSize.toPx() },
                    width = width.toFloat(),
                )
            }
            Text(
                text,
                style = if (indentEm > 0f) style.copy(textIndent = TextIndent(restLine = indentEm.em)) else style,
                color = colors.ink,
                modifier = Modifier.semantics { contentDescription = description },
            )
        }
        if (collapsible) {
            SmallPillButton(
                text = if (showAll) {
                    stringResource(R.string.nfc_chip_memory_collapse)
                } else {
                    stringResource(R.string.nfc_chip_memory_show_all, memory.pages)
                },
                onClick = { showAll = !showAll },
                containerColor = colors.track,
            )
        }
        memory.firstUnreadable?.let {
            Text(stringResource(R.string.nfc_chip_memory_unreadable_from, it), style = typography.note, color = colors.ink)
        }
    }
}

@Composable
private fun roleText(role: PageRole): String = stringResource(
    when (role) {
        PageRole.UID -> R.string.nfc_chip_role_uid
        PageRole.INTERNAL_LOCK -> R.string.nfc_chip_role_internal_lock
        PageRole.CAPABILITY -> R.string.nfc_chip_role_capability
        PageRole.DYNAMIC_LOCK -> R.string.nfc_chip_role_dynamic_lock
        PageRole.CONFIG -> R.string.nfc_chip_role_config
        PageRole.PASSWORD -> R.string.nfc_chip_role_password
        PageRole.PASSWORD_ACK -> R.string.nfc_chip_role_password_ack
        PageRole.KEY -> R.string.nfc_chip_role_key
    },
)

/** 体检的读数卡和内存按顺序排，块间距和页面一样。 */
@Composable
internal fun ChipCards(chip: ChipFacts, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(ToolboxDimens.SectionGapCompact)) {
        ChipCheckCards(chip)
        chip.memory?.let { MemoryCard(it) }
    }
}

// ── 预览 ──

/** 预览用的 NTAG213：UID、出厂的 CC、一条网址，读计数开着，没设密码。 */
internal fun previewNtag213Inspection(protectedFrom: Int? = null): ChipInspection {
    val pages = MutableList<ByteArray?>(Type2Chip.NTAG213.pages) { ByteArray(4) }
    pages[0] = byteArrayOf(0x04, 0xA2.toByte(), 0x3F, 0x11)
    pages[1] = byteArrayOf(0x1A, 0x6C, 0x80.toByte(), 0x00)
    pages[2] = byteArrayOf(0x52, 0x48, 0x00, 0x00)
    pages[3] = byteArrayOf(0xE1.toByte(), 0x10, 0x12, 0x00)
    pages[4] = byteArrayOf(0x03, 0x10, 0xD1.toByte(), 0x01)
    pages[5] = byteArrayOf(0x0C, 0x55, 0x04, 0x65)
    pages[6] = "xamp".toByteArray()
    pages[7] = "le.c".toByteArray()
    pages[8] = byteArrayOf(0x6F, 0x6D, 0xFE.toByte(), 0x00)
    pages[0x28] = byteArrayOf(0x00, 0x00, 0x00, 0xBD.toByte())
    pages[0x29] = byteArrayOf(0x04, 0x00, 0x00, (protectedFrom ?: 0xFF).toByte())
    pages[0x2A] = byteArrayOf(if (protectedFrom != null) 0x80.toByte() else 0x10, 0x05, 0x00, 0x00)
    val firstUnreadable = protectedFrom
    if (firstUnreadable != null) for (i in firstUnreadable until pages.size) pages[i] = null
    val dump = PageDump(pages, firstUnreadable)
    return ChipInspection(
        chip = Type2Chip.NTAG213,
        signature = if (protectedFrom == null) SignatureCheck.Genuine(OriginalityKey.NTAG21X) else SignatureCheck.Mismatch,
        counters = if (protectedFrom == null) listOf(37) else listOf(null),
        counterDisabled = false,
        protection = protectionOf(Type2Chip.NTAG213, dump),
        dump = dump,
        felica = null,
    )
}

@Preview(name = "芯片体检 · NTAG213 验签通过", widthDp = 390, heightDp = 1000, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ChipCardsGenuinePreview() = ToolboxTheme(reducedMotion = true) {
    chipFacts(previewNtag213Inspection())?.let { ChipCards(it, Modifier.padding(ToolboxDimens.SectionGapCompact)) }
}

@Preview(name = "芯片体检 · FeliCa", widthDp = 390, heightDp = 400, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun ChipCardsFelicaPreview() = ToolboxTheme(reducedMotion = true) {
    val felica = ChipInspection(
        chip = null, signature = null, counters = null, counterDisabled = false, protection = null, dump = null,
        felica = FelicaInfo(listOf(0x0003, 0xFE00), byteArrayOf(0x01, 0x20, 0x22, 0x04, 0x27, 0x67, 0x4E, 0xFF.toByte())),
    )
    chipFacts(felica)?.let { ChipCards(it, Modifier.padding(ToolboxDimens.SectionGapCompact)) }
}
