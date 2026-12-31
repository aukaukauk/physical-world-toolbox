package dev.toolbox.ui.components

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.toolbox.R

/** Wi-Fi 关着：占主读数区的位置，下面是「打开 Wi-Fi 设置」。用到 Wi-Fi 的几页共用。 */
@Composable
fun WifiOffPanel(containerColor: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    ReasonPanel(stringResource(R.string.ui_wifi_off), containerColor, modifier) {
        PrimaryActionButton(
            text = stringResource(R.string.ui_open_wifi_settings),
            onClick = {
                try {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                } catch (_: ActivityNotFoundException) {
                    context.startActivity(Intent(Settings.ACTION_SETTINGS))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
