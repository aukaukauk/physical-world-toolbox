package dev.toolbox.feature.rtt

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import dev.toolbox.core.permission.AppPermission
import dev.toolbox.core.permission.PermissionStatus
import dev.toolbox.core.permission.PermissionUiState
import dev.toolbox.core.source.wifi.RttFailure
import dev.toolbox.core.source.wifi.RttResult
import dev.toolbox.core.source.wifi.RttResultStatus
import dev.toolbox.core.source.wifi.RttRound
import dev.toolbox.core.source.wifi.WifiAccessPoint
import dev.toolbox.core.source.wifi.WifiApSecurity
import dev.toolbox.core.source.wifi.WifiChannelWidth
import dev.toolbox.core.source.wifi.WifiScanSnapshot
import dev.toolbox.core.source.wifi.WifiScanState
import dev.toolbox.core.source.wifi.WifiScanStatus
import dev.toolbox.ui.theme.ToolboxTheme
import kotlin.math.sin

private const val SEC = 1_000_000_000L

private val previewAps = listOf(
    WifiAccessPoint("a4:2b:b0:00:00:03", "Office-AP-3", -52, 5180, width = WifiChannelWidth.MHZ_80, security = WifiApSecurity.EAP, rtt = true, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("a4:2b:b0:00:00:01", "Office-AP-1", -67, 5745, width = WifiChannelWidth.MHZ_80, security = WifiApSecurity.EAP, rtt = true, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("3c:84:6a:00:00:01", "Home-5G", -60, 5220, security = WifiApSecurity.WPA_PSK, lastSeenNanos = 95 * SEC),
    WifiAccessPoint("3c:84:6a:00:00:02", "Guest-2.4G", -71, 2437, security = WifiApSecurity.OPEN, lastSeenNanos = 95 * SEC),
)

private fun previewScan(aps: List<WifiAccessPoint> = previewAps, state: WifiScanState = WifiScanState.READY) = WifiScanSnapshot(
    state = state,
    accessPoints = if (state == WifiScanState.READY) aps else emptyList(),
    newestResultNanos = 95 * SEC,
    status = WifiScanStatus(lastRequestMillis = 90_000L, nextRequestMillis = 118_000L, throttleEnabled = true),
    timestampNanos = 100 * SEC,
)

/** 40 轮：到 Office-AP-3 约 4.8 m、到 Office-AP-1 约 11.2 m，带一点抖动，偶尔一次没测到。 */
private fun previewSession(): RttSession {
    var s = RttSession()
    for (i in 0 until 40) {
        val t = 60_000L + i * 1_000L
        val near = (4800 + 300 * sin(i * 0.5) + if (i % 7 == 0) 900 else 0).toInt()
        val far = (11_200 + 400 * sin(i * 0.4)).toInt()
        s += RttRound(
            finishedMillis = t,
            durationMillis = 60,
            results = listOf(
                RttResult("a4:2b:b0:00:00:03", RttResultStatus.SUCCESS, near, 1_200, -52, 8, 7),
                if (i % 9 == 4) {
                    RttResult("a4:2b:b0:00:00:01", RttResultStatus.FAIL)
                } else {
                    RttResult("a4:2b:b0:00:00:01", RttResultStatus.SUCCESS, far, 1_600, -67, 8, 6)
                },
            ),
        )
    }
    return s
}

private val granted = PermissionUiState(AppPermission.WIFI_RANGING, PermissionStatus.Granted)

@Composable
private fun RttPreview(state: WifiRttUiState, permission: PermissionUiState = granted) {
    ToolboxTheme(reducedMotion = true) {
        WifiRttScreen(state, permission, {}, {}, {}, {}, {})
    }
}

@Preview(name = "Wi-Fi RTT · 测距中", widthDp = 390, heightDp = 1100)
@Composable
private fun RttRunningPreview() = RttPreview(buildRttState(true, true, previewScan(), true, true, null, previewSession(), 10))

@Preview(name = "Wi-Fi RTT · 未开始", widthDp = 390, heightDp = 1100)
@Composable
private fun RttIdlePreview() = RttPreview(buildRttState(true, true, previewScan(), true, false, null, RttSession(), 10))

@Preview(name = "Wi-Fi RTT · 周围没有支持的路由器", widthDp = 390, heightDp = 1200)
@Composable
private fun RttNoneSupportedPreview() = RttPreview(
    buildRttState(true, true, previewScan(previewAps.map { it.copy(rtt = false) }), true, false, null, RttSession(), 10),
)

@Preview(name = "Wi-Fi RTT · 一轮失败", widthDp = 390, heightDp = 1100)
@Composable
private fun RttFailurePreview() = RttPreview(
    buildRttState(
        true, true, previewScan(), true, true, null,
        RttSession() + RttRound(1_000L, 10_000L, emptyList(), RttFailure.TIMEOUT), 10,
    ),
)

@Preview(name = "Wi-Fi RTT · 未授权", widthDp = 390, heightDp = 844)
@Composable
private fun RttPermissionPreview() = RttPreview(
    buildRttState(true, false, null, null, false, null, RttSession(), 10),
    PermissionUiState(AppPermission.WIFI_RANGING, PermissionStatus.NotRequested, locationEnabled = true),
)

@Preview(name = "Wi-Fi RTT · Wi-Fi 关着", widthDp = 390, heightDp = 844)
@Composable
private fun RttWifiOffPreview() = RttPreview(
    buildRttState(true, true, previewScan(state = WifiScanState.WIFI_OFF), false, false, null, RttSession(), 10),
)

@Preview(name = "Wi-Fi RTT · 开着热点", widthDp = 390, heightDp = 844)
@Composable
private fun RttUnavailablePreview() = RttPreview(buildRttState(true, true, previewScan(), false, false, null, RttSession(), 10))

@Preview(name = "Wi-Fi RTT · 本机不支持", widthDp = 390, heightDp = 844)
@Composable
private fun RttUnsupportedPreview() = RttPreview(WifiRttUiState(block = RttBlock.UNSUPPORTED))

@Preview(name = "Wi-Fi RTT · 窄屏大字", widthDp = 360, heightDp = 1800, fontScale = 1.5f)
@Composable
private fun RttLargeFontPreview() = RttPreview(buildRttState(true, true, previewScan(), true, true, "a4:2b:b0:00:00:01", previewSession(), 10))
