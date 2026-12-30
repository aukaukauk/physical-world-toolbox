package dev.toolbox.core.source.bluetooth

/**
 * 调系统的蓝牙接口，接住 `SecurityException`（权限中途被收回）、`IllegalStateException`（蓝牙刚被关）、
 * `IllegalArgumentException`，这时给 [fallback]。
 */
internal inline fun <T> guarded(fallback: T, block: () -> T): T = try {
    block()
} catch (_: SecurityException) {
    fallback
} catch (_: IllegalStateException) {
    fallback
} catch (_: IllegalArgumentException) {
    fallback
}
