package com.dhhxfggg.pjm.domain.util

/**
 * 本地网络权限（Local Network Protections，Android 17 / API 37 起强制）前置判定。
 *
 * 唯一事实来源（Google 官方文档 developer.android.com/privacy-and-security/local-network-permission）：
 * - targetSdk >= 37：应用在清单声明并在运行时申请 `ACCESS_LOCAL_NETWORK`（属于 NEARBY_DEVICES 分组）；
 * - targetSdk <= 36：由系统通过 `INTERNET` 隐式授予本地网络访问，官方明确要求**不要**
 *   声明或运行时申请 `ACCESS_LOCAL_NETWORK`；
 * - 设备低于 Android 17（API 37）时该权限不存在，无需任何运行时申请。
 *
 * PJM 目前 targetSdk 36，且传输服务只绑定 `127.0.0.1` 回环（PC 端经 adb forward 接入），
 * 其余联网请求都是公网 HTTPS；没有任何真实局域网访问，因此本阶段只需在升到 targetSdk 37 时
 * 再接入声明与运行时申请（见 [requiresRuntimeRequest] / [shouldDeclarePermission] 的返回）。
 */
object LocalNetworkAccessPolicy {
    /** targetSdk 37（Android 17）起才需要声明并申请 ACCESS_LOCAL_NETWORK。 */
    const val FIRST_TARGET_SDK_REQUIRING_PERMISSION: Int = 37

    /** 设备从 Android 17（API 37）起才存在 ACCESS_LOCAL_NETWORK 运行时权限。 */
    const val FIRST_DEVICE_SDK_WITH_PERMISSION: Int = 37

    /** 平台权限字符串的单一所有者；API 37 才存在，targetSdk < 37 时永远不会被返回或申请。 */
    const val PERMISSION_NAME: String = "android.permission.ACCESS_LOCAL_NETWORK"

    /** 应用清单是否应声明 `ACCESS_LOCAL_NETWORK`：仅 targetSdk >= 37 时。 */
    fun shouldDeclarePermission(targetSdk: Int): Boolean = targetSdk >= FIRST_TARGET_SDK_REQUIRING_PERMISSION

    /**
     * 在设备 [deviceSdk] 上是否需要向用户运行时申请 `ACCESS_LOCAL_NETWORK`。
     * targetSdk < 37 一律不需要（隐式授予，官方要求不得申请）；低版本设备权限不存在。
     */
    fun requiresRuntimeRequest(
        targetSdk: Int,
        deviceSdk: Int,
    ): Boolean =
        shouldDeclarePermission(targetSdk) &&
            deviceSdk >= FIRST_DEVICE_SDK_WITH_PERMISSION

    /** targetSdk < 37 的应用通过 `INTERNET` 获得本地网络访问的隐式授予。 */
    fun hasImplicitGrantViaInternet(targetSdk: Int): Boolean = targetSdk < FIRST_TARGET_SDK_REQUIRING_PERMISSION

    /**
     * 运行时权限申请列表（纯函数，便于单测）：仅在 targetSdk >= 37 且设备为 Android 17+ 时
     * 返回 `[ACCESS_LOCAL_NETWORK]`；当前 targetSdk 36 恒为空数组，调用方不得弹出任何权限框。
     */
    fun runtimeRequestPermissions(
        targetSdk: Int,
        deviceSdk: Int,
    ): Array<String> =
        if (requiresRuntimeRequest(targetSdk, deviceSdk)) {
            arrayOf(PERMISSION_NAME)
        } else {
            emptyArray()
        }
}
