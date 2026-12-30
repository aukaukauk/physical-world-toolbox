package dev.toolbox.core.permission

import android.Manifest

/**
 * 本 app 对某个权限的申请记录，存在 SharedPreferences 里（[PermissionStore]）。
 * 系统不直接告诉 app「是否被永久拒绝」，只能靠记录推断。
 */
data class RequestRecord(
    val requestCount: Int = 0,
    val permanentlyDenied: Boolean = false,
)

/**
 * 权限状态的推断规则。纯函数，单元测试覆盖。
 *
 * 判断「永久拒绝」不能只看 `shouldShowRequestPermissionRationale`：
 * - 原生 Android 第一次拒绝后它是 true，第二次拒绝（系统不再弹窗）后是 false；
 * - 但第一次点对话框外面取消时它也是 false；
 * - 小米 HyperOS / MIUI 上它经常一直是 false。
 * 所以用两条规则：申请后系统根本没弹对话框（结果瞬间返回）→ 永久拒绝；
 * 或者已经拒绝过至少两次且 rationale 为 false → 永久拒绝。宁可多给一次「去设置」，也不让按钮点了没反应。
 */
object PermissionLogic {

    /**
     * @param granted 每个系统权限当前是否已授予。
     * @param shouldShowRationale 系统的 rationale 标志（任一相关权限为 true 即 true）。
     */
    fun resolve(
        permission: AppPermission,
        granted: Map<String, Boolean>,
        shouldShowRationale: Boolean,
        record: RequestRecord,
    ): PermissionStatus {
        val fine = granted[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarse = granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        val permanent = record.permanentlyDenied && !shouldShowRationale
        return when (permission) {
            AppPermission.LOCATION_PRECISE -> when {
                fine -> PermissionStatus.Granted
                coarse -> PermissionStatus.ApproximateOnly(canUpgrade = !permanent)
                else -> denialStatus(record, permanent)
            }
            AppPermission.LOCATION_APPROXIMATE ->
                if (fine || coarse) PermissionStatus.Granted else denialStatus(record, permanent)
            else ->
                if (permission.manifestPermissions.isNotEmpty() &&
                    permission.manifestPermissions.all { granted[it] == true }
                ) {
                    PermissionStatus.Granted
                } else {
                    denialStatus(record, permanent)
                }
        }
    }

    /** 查询当前状态时，只有「已永久拒绝」的记录需要用系统提示标志复核。申请前后仍单独查。 */
    internal inline fun snapshot(
        permission: AppPermission,
        granted: Map<String, Boolean>,
        record: RequestRecord,
        rationale: () -> Boolean,
    ): PermissionStatus = resolve(permission, granted, record.permanentlyDenied && rationale(), record)

    private fun denialStatus(record: RequestRecord, permanent: Boolean): PermissionStatus = when {
        record.requestCount == 0 -> PermissionStatus.NotRequested
        permanent -> PermissionStatus.PermanentlyDenied
        else -> PermissionStatus.Denied
    }

    /**
     * 一次申请返回后，更新申请记录。
     *
     * @param satisfied 申请的目标是否达成（精确位置要 FINE，大致位置 COARSE 或 FINE 均可）。
     * @param shouldShowRationale 申请返回后的 rationale 标志。
     * @param dialogShown 系统是否真的弹了对话框（见 [looksLikeDialogShown]）。
     */
    fun afterRequest(
        previous: RequestRecord,
        satisfied: Boolean,
        shouldShowRationale: Boolean,
        dialogShown: Boolean,
    ): RequestRecord {
        val count = previous.requestCount + 1
        if (satisfied) return RequestRecord(count, permanentlyDenied = false)
        val permanent = !dialogShown || (!shouldShowRationale && count >= 2)
        return RequestRecord(count, permanentlyDenied = permanent)
    }

    /**
     * 判断这次申请系统是否真的弹了对话框。
     *
     * - 结果在 [DIALOG_MIN_MILLIS] 内返回：人点按钮做不到这么快，算没弹。
     * - rationale 由 false 变 true：原生 Android 第一次拒绝的特征，一定弹过。
     * - 申请期间 Activity 进过 paused：系统对话框是盖在上面的 Activity，弹出时会让页面 pause。
     * - 没 pause 但耗时达到 [UNPAUSED_DIALOG_MIN_MILLIS]：有的 ROM 的权限弹窗可能不让 Activity pause，
     *   人读完对话框再点按钮至少要这么久，也算弹过。
     *
     * 判断错的代价不对称：把「弹过」错判成「没弹」会让用户第一次拒绝后就只能去设置；
     * 反过来只是多一次没有反应的点击，第二次拒绝时 [afterRequest] 的「两次且 rationale 为 false」规则照样给「去设置」。
     * 所以拿不准时偏向「弹过」。
     */
    fun looksLikeDialogShown(
        elapsedMillis: Long,
        activityPaused: Boolean,
        rationaleBefore: Boolean = false,
        rationaleAfter: Boolean = false,
    ): Boolean = when {
        elapsedMillis < DIALOG_MIN_MILLIS -> false
        !rationaleBefore && rationaleAfter -> true
        activityPaused -> true
        else -> elapsedMillis >= UNPAUSED_DIALOG_MIN_MILLIS
    }

    const val DIALOG_MIN_MILLIS = 350L

    /** Activity 没 pause 时，耗时至少这么久才算人看过对话框。 */
    const val UNPAUSED_DIALOG_MIN_MILLIS = 1_000L
}
