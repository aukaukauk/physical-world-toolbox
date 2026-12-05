package dev.toolbox.core.nfc.hce

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import dev.toolbox.ToolboxApp

/**
 * 卡模拟服务：只能由系统的 NFC 服务绑定，在有读卡器选中 NDEF 标签应用时被调用，不是自己常驻的后台任务。
 *
 * 应答全部交给 [HceHub]。「标签模拟」页没在前台、没点开始时 hub 里没有应答机，一律回「找不到」：
 * 应用没开着时系统也可能因为别的读卡器选了这个应用标识而拉起进程，这时等于没装。
 */
class TagEmulationService : HostApduService() {
    private val hub: HceHub get() = (application as ToolboxApp).container.hce

    // 系统在主线程上调用、不能阻塞；这里只有内存操作
    override fun processCommandApdu(commandApdu: ByteArray, extras: Bundle?): ByteArray = hub.process(commandApdu)

    override fun onDeactivated(reason: Int) {
        hub.deactivated()
    }
}
