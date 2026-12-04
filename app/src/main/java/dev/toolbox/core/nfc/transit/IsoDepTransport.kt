package dev.toolbox.core.nfc.transit

import android.nfc.tech.IsoDep

/** 适配已连接的 IsoDep。调用方在 IO 线程内 connect，读取结束后在 finally 中 close。 */
fun IsoDep.asApduTransport(): ApduTransport = ApduTransport(::transceive)
