package dev.toolbox.feature.settings

import android.content.res.Resources
import androidx.annotation.RawRes
import androidx.annotation.StringRes
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.R
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.components.LinkRow
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.components.ValueRow
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.rememberPageSettled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 随应用带着全文的几份许可。ZXing 的单独一份：同样是 Apache 2.0，前后多了它自己的声明。 */
enum class LicenseText(@StringRes val title: Int, @RawRes val text: Int) {
    APACHE(R.string.settings_license_apache, R.raw.license_apache),
    ZXING(R.string.settings_license_zxing, R.raw.license_zxing),
    OFL(R.string.settings_license_ofl, R.raw.license_ofl),
    UNICODE(R.string.settings_license_unicode, R.raw.license_unicode),
}

/** 用到的一个开源项目或数据。[license] 为 null 的没有要附的全文，[terms] 写它按什么条件用。 */
private enum class Component(@StringRes val title: Int, @StringRes val note: Int, val license: LicenseText?, @StringRes val terms: Int) {
    ANDROIDX(R.string.settings_license_androidx, R.string.settings_license_androidx_note, LicenseText.APACHE, R.string.settings_license_apache),
    KOTLIN(R.string.settings_license_kotlin, R.string.settings_license_kotlin_note, LicenseText.APACHE, R.string.settings_license_apache),
    ZXING(R.string.settings_license_zxing, R.string.settings_license_zxing_note, LicenseText.ZXING, R.string.settings_license_apache),
    FONT(R.string.settings_license_font, R.string.settings_license_font_note, LicenseText.OFL, R.string.settings_license_ofl),
    MONO(R.string.settings_license_mono, R.string.settings_license_mono_note, LicenseText.OFL, R.string.settings_license_ofl),
    PINYIN(R.string.settings_license_pinyin, R.string.settings_license_pinyin_note, LicenseText.UNICODE, R.string.settings_license_unicode),
    MAP(R.string.settings_license_map, R.string.settings_license_map_note, null, R.string.settings_license_public_domain),
    VENDORS(R.string.settings_license_vendors, R.string.settings_license_vendors_note, null, R.string.settings_license_public_registry),
}

/** 「关于」里的「开源许可」。 */
@Composable
fun LicensesRoute(nav: AppNavigator) = LicensesScreen(onBack = nav::back, onLicense = { nav.openLicense(it.name) })

@Composable
fun LicensesScreen(onBack: () -> Unit, onLicense: (LicenseText) -> Unit, modifier: Modifier = Modifier) {
    ToolScaffold(
        title = stringResource(R.string.settings_licenses),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
    ) {
        SettingGroup {
            Component.entries.forEach { item ->
                val title = stringResource(item.title)
                val note = stringResource(item.note)
                val terms = stringResource(item.terms)
                val license = item.license
                if (license != null) {
                    LinkRow(title, { onLicense(license) }, note = note, value = terms)
                } else {
                    ValueRow(title, terms, note = note)
                }
            }
        }
    }
}

/** 一份许可的全文。 */
@Composable
fun LicenseTextRoute(license: LicenseText, nav: AppNavigator) {
    val resources = LocalResources.current
    val paragraphs by produceState(emptyList<String>(), license, resources) {
        value = withContext(Dispatchers.IO) { readLicense(resources, license) }
    }
    LicenseTextScreen(stringResource(license.title), paragraphs, onBack = nav::back)
}

private fun readLicense(resources: Resources, license: LicenseText): List<String> =
    LicenseLayout.paragraphs(resources.openRawResource(license.text).use { it.readBytes().toString(Charsets.UTF_8) })

@Composable
fun LicenseTextScreen(title: String, paragraphs: List<String>, onBack: () -> Unit, modifier: Modifier = Modifier) {
    // 上万个字一次排完要几十毫秒，正好卡在页面滑进来的时候：先排铺满一屏的，看不见的等页面停稳了再接在下面
    val settled by rememberPageSettled()
    val shown = if (settled) paragraphs else LicenseLayout.first(paragraphs, charactersPerScreen())
    ToolScaffold(
        title = title,
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
    ) {
        shown.forEach { Text(it, style = ToolboxTheme.typography.note, color = ToolboxTheme.colors.ink) }
    }
}

/** 一屏最多写得下多少个字，往多里算：最小的系统字号下，西文一个字也有 5 dp 宽、一行也有 15 dp 高。 */
@Composable
private fun charactersPerScreen(): Int {
    val window = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { (window.width / 5.dp.toPx() * (window.height / 15.dp.toPx())).toInt() }
}

// ── 预览 ──

@Preview(name = "开源许可", widthDp = 412, heightDp = 892, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "开源许可 · 窄屏大字", widthDp = 360, heightDp = 780, fontScale = 1.3f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun LicensesPreview() = ToolboxTheme(reducedMotion = true) { LicensesScreen(onBack = {}, onLicense = {}) }

@Preview(name = "许可全文", widthDp = 412, heightDp = 892, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun LicenseTextPreview() = ToolboxTheme(reducedMotion = true) {
    val resources = LocalResources.current
    LicenseTextScreen("Apache 2.0", readLicense(resources, LicenseText.APACHE), onBack = {})
}
