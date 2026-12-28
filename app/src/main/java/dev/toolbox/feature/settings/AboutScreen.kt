package dev.toolbox.feature.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.toolbox.BuildConfig
import dev.toolbox.R
import dev.toolbox.core.nav.AppNavigator
import dev.toolbox.ui.components.LinkRow
import dev.toolbox.ui.components.NumericText
import dev.toolbox.ui.components.SettingGroup
import dev.toolbox.ui.components.ToolScaffold
import dev.toolbox.ui.theme.ToolboxDimens
import dev.toolbox.ui.theme.ToolboxTheme
import dev.toolbox.ui.theme.headingLineBreak

private const val REPOSITORY = "https://github.com/aukaukauk/physical-world-toolbox"
private const val ISSUES = "$REPOSITORY/issues"

/** 设置里的「关于」。网址交给浏览器打开，应用自己不联网。 */
@Composable
fun AboutRoute(nav: AppNavigator) {
    val browser = LocalUriHandler.current
    AboutScreen(
        version = BuildConfig.VERSION_NAME,
        onBack = nav::back,
        onSource = { browser.open(REPOSITORY) },
        onIssues = { browser.open(ISSUES) },
        onLicenses = nav::openLicenses,
    )
}

/** 没有能打开网页的应用时什么也不发生。 */
private fun UriHandler.open(url: String) {
    try {
        openUri(url)
    } catch (_: IllegalArgumentException) {
        // 手机上没装浏览器
    }
}

@Composable
fun AboutScreen(
    version: String,
    onBack: () -> Unit,
    onSource: () -> Unit,
    onIssues: () -> Unit,
    onLicenses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ToolScaffold(
        title = stringResource(R.string.settings_about),
        onBack = onBack,
        backContentDescription = stringResource(R.string.action_back),
        modifier = modifier,
    ) {
        AppMark(version)
        SettingGroup {
            LinkRow(stringResource(R.string.settings_source), onSource, value = stringResource(R.string.settings_source_host))
            LinkRow(stringResource(R.string.settings_issues), onIssues)
            LinkRow(stringResource(R.string.settings_licenses), onLicenses)
        }
        Text(
            stringResource(R.string.settings_offline),
            style = ToolboxTheme.typography.note,
            color = ToolboxTheme.colors.inkSecondary,
            modifier = Modifier.padding(horizontal = ToolboxDimens.ScreenPadding),
        )
    }
}

/** 图标、名字和版本号，居中。 */
@Composable
private fun AppMark(version: String) {
    val colors = ToolboxTheme.colors
    val typography = ToolboxTheme.typography
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp).semantics(mergeDescendants = true) { },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            modifier = Modifier.padding(bottom = 8.dp).size(MarkSize).clip(ToolboxTheme.shapes.tile).background(colors.card),
            contentAlignment = Alignment.Center,
        ) {
            // 前景画布四周各留了六分之一给系统裁，这里放大到裁掉它
            Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.requiredSize(MarkSize * 1.5f))
        }
        Text(stringResource(R.string.app_name), style = typography.sheetTitle.headingLineBreak(), color = colors.ink)
        NumericText(version, style = typography.readingInline, color = colors.inkSecondary)
    }
}

private val MarkSize = 96.dp

// ── 预览 ──

@Preview(name = "关于", widthDp = 412, heightDp = 892, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Preview(name = "关于 · 窄屏大字", widthDp = 360, heightDp = 780, fontScale = 1.3f, backgroundColor = 0xFFF4F2EE, showBackground = true)
@Composable
private fun AboutPreview() = ToolboxTheme(reducedMotion = true) {
    AboutScreen("0.0.1", onBack = {}, onSource = {}, onIssues = {}, onLicenses = {})
}
