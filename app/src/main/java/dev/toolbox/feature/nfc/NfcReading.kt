package dev.toolbox.feature.nfc

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import dev.toolbox.core.nfc.NfcAvailability
import dev.toolbox.core.nfc.NfcReader
import dev.toolbox.ui.theme.rememberPageLeaving
import dev.toolbox.ui.theme.rememberPageSettled

/** 读卡页拿到的东西：NFC 现在能不能用，以及打开系统 NFC 设置的办法。 */
class NfcReading(val availability: NfcAvailability, val openSettings: () -> Unit)

/**
 * 读卡页共用的读卡模式启停。
 *
 * 读卡模式只在页面处于前台、转场走完、NFC 已开且 [wanted] 时打开，其余时候关掉。可用性第一帧就是真的
 * （没有 NFC 的机器不会先闪一下「等待」），回到前台和系统 NFC 开关变化时重查。
 * [round] 变了就把读卡模式重开一次：一直贴着没拿开的卡会被重新发现。[onTag] 在系统的读卡线程上被调用。
 */
@Composable
internal fun rememberNfcReading(
    wanted: Boolean,
    techs: Int,
    skipNdefCheck: Boolean,
    round: Int = 0,
    onTag: (Tag) -> Unit,
): NfcReading {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val reader = remember(activity) { activity?.let(::NfcReader) }
    var availability by remember(reader) { mutableStateOf(reader?.availability() ?: NfcAvailability.UNSUPPORTED) }

    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val settled by rememberPageSettled()
    val leaving by rememberPageLeaving()

    LaunchedEffect(reader, resumed) {
        availability = reader?.availability() ?: NfcAvailability.UNSUPPORTED
    }
    // 快捷设置里开关 NFC 不一定让页面暂停，所以也听系统广播。
    DisposableEffect(reader, context) {
        if (reader == null) return@DisposableEffect onDispose { }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                availability = reader.availability()
            }
        }
        // 这个广播由 NFC 服务的进程发出，不是系统进程：不导出的接收器收不到。它是受保护的系统广播，别的应用发不了。
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }

    val currentOnTag by rememberUpdatedState(onTag)
    val readerOn = resumed && settled && !leaving && availability == NfcAvailability.READY && wanted
    DisposableEffect(reader, readerOn, techs, skipNdefCheck, round) {
        if (reader != null && readerOn) reader.start(techs, skipNdefCheck) { tag -> currentOnTag(tag) }
        onDispose { reader?.stop() }
    }

    val openSettings: () -> Unit = remember(reader, context) {
        {
            val intent = reader?.settingsIntent() ?: Intent(Settings.ACTION_WIRELESS_SETTINGS)
            try {
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }
    return NfcReading(availability, openSettings)
}
