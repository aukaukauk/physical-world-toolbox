package dev.toolbox.core.bleperipheral

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import dev.toolbox.core.permission.PermissionUiState

/*
 * 手机当蓝牙外设的几个页面共用的小件：权限就绪的判断、跳系统蓝牙设置、取蓝牙适配器。
 */

/**
 * 权限到位没有。Android 11 及以下发广播、被连接都没有运行时权限（权限表为空，靠 AndroidManifest 里的 `BLUETOOTH_ADMIN`），
 * 闸门对空表永远判「没授权」，这里直接放行；其余看闸门。
 */
fun peripheralPermissionReady(state: PermissionUiState): Boolean =
    state.permission.manifestPermissions.isEmpty() || state.isReady

/** 打开系统的蓝牙设置页，让用户自己打开蓝牙。不用「请求打开蓝牙」的系统对话框（Android 12 起它要 `BLUETOOTH_CONNECT`）。 */
fun openBluetoothSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS))
    }
}

/** 本机的蓝牙适配器；没有蓝牙时为 null。读开关（`isEnabled`）不需要权限。 */
fun bluetoothAdapter(context: Context): BluetoothAdapter? =
    context.applicationContext.getSystemService(BluetoothManager::class.java)?.adapter
