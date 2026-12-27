package dev.toolbox.core.gatt

import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** 空中的调制方式。[code] 同 `BluetoothDevice.PHY_LE_1M / 2M / CODED`，[mask] 是提要求时用的位，[label] 是规范里的叫法。 */
enum class GattPhy(val code: Int, val mask: Int, val label: String) {
    LE_1M(1, 1, "1M"),
    LE_2M(2, 2, "2M"),
    CODED(3, 4, "Coded"),
    ;

    companion object {
        fun of(code: Int): GattPhy? = entries.firstOrNull { it.code == code }
    }
}

/** 这台手机和对方配对到哪一步。 */
enum class GattBond { NONE, PAIRING, PAIRED }

/**
 * 一条连接。真的那一个是 [GattClient]，测试里换假的。一个实例只连一次，断开以后要新建。
 *
 * 读、写、订阅都可以带 [GattCharacteristicInfo.instance]：同一个服务里有几个相同 UUID 的特征时（键盘、手柄的报告）
 * 靠它分清；不带时 UUID 必须唯一。
 */
interface GattLink {
    val state: StateFlow<GattConnectionState>

    /** 当前 MTU；没协商过是 23。 */
    val mtu: Int

    /** 当前的 PHY；系统还没报过为 null。先调 [refreshPhy]。 */
    val phy: StateFlow<GattPhy?>

    /** 本机支持的 PHY，1M 总在里面。 */
    val phyOptions: List<GattPhy>

    suspend fun connect(): List<GattServiceInfo>

    /**
     * [timeoutMs]：读加密特征时系统会先弹配对框，回调要等用户配对完才到；页面可给更长的上限。
     * 超时会释放整条连接（见 [GattQueue]）。
     */
    suspend fun read(service: UUID, characteristic: UUID, timeoutMs: Long = 5000, instance: Int? = null): ByteArray

    suspend fun write(
        service: UUID,
        characteristic: UUID,
        value: ByteArray,
        withResponse: Boolean,
        timeoutMs: Long = 5000,
        instance: Int? = null,
    )

    /** [onActive]：外设确认启用通知 / 指示后调用一次。 */
    fun notifications(service: UUID, characteristic: UUID, instance: Int? = null, onActive: () -> Unit = {}): Flow<ByteArray>

    /** 读一个描述符的值（例如 0x2901 用户描述、0x2904 显示格式）。 */
    suspend fun readDescriptor(service: UUID, characteristic: UUID, descriptor: UUID, timeoutMs: Long = 5000, instance: Int? = null): ByteArray

    /** 读一次当前连接的信号强度（dBm）。走同一个队列，不和其他请求并发。 */
    suspend fun readRssi(): Int

    suspend fun requestMtu(mtu: Int): Int

    /** 请系统报一次现在的 PHY，结果到 [phy]。 */
    fun refreshPhy()

    /** 希望换成 [target]；对方不支持时系统会保持原样，换没换看 [phy]。 */
    fun requestPhy(target: GattPhy)

    fun bond(): GattBond

    /** 开始配对，系统会弹框。返回系统接没接受。 */
    fun pair(): Boolean

    fun close()
}
