package com.dhhxfggg.pjm.domain.util

/**
 * 目录选择器「确认选择」的权限判定（纯函数，便于无设备单测）。
 *
 * 背景：旧实现无论当前目录有没有读取权限，点「确认选择」都会返回 `file://` 路径。
 * Android 10+ 在没开「所有文件访问」时根本读不了别人的目录，用户扫完只得到一句「没找到缓存」，
 * 无法分辨是「目录为空」还是「缺权限」。现在由本函数决定是否允许确认，未授权时引导 SAF 或全盘授权。
 */
fun canConfirmFolderSelection(
    isSafGrantedDocument: Boolean,
    coveredBySafTree: Boolean,
    privilegedAvailable: Boolean,
    hasAllFilesAccess: Boolean,
    sdkInt: Int,
    hasLegacyStoragePermission: Boolean,
): Boolean {
    // 用户已通过系统 SAF 弹窗明确授权的目录，一定能读（与全盘访问无关）。
    if (isSafGrantedDocument || coveredBySafTree) return true
    // 特权服务（内置 shell / Shizuku）或「所有文件访问」开启时可直接读。
    if (privilegedAvailable || hasAllFilesAccess) return true
    // 以下只剩裸 File API：Android 9 及以下给运行时读写权限即可读。
    if (sdkInt <= 28) return hasLegacyStoragePermission
    // Android 10+ Scoped Storage 下，没有 SAF/全盘/特权时裸 File 读共享目录恒被拦。
    return false
}

/**
 * 判断某个目录的绝对路径（如 `/storage/emulated/0/Android/data`）是否已被某条 SAF 授权树覆盖。
 * 支持存储根 `primary:`（覆盖整个内部共享存储）与 `primary:Android/data/<pkg>` 子树授权。
 */
fun isCoveredBySafTreeIds(
    absolutePath: String,
    treeDocumentIds: List<String>,
): Boolean {
    // /sdcard 与 /storage/emulated/0 是同一存储的两种写法，子树授权也必须对两者都成立
    val normalized =
        absolutePath
            .replace("\\", "/")
            .trimEnd('/')
            .replaceFirst("/sdcard/", "/storage/emulated/0/")
            .replace("/sdcard", "/storage/emulated/0")
    return treeDocumentIds.any { docId ->
        if (!docId.startsWith("primary:")) return@any false
        val rel = docId.removePrefix("primary:").trimStart('/').trimEnd('/')
        val target = if (rel.isEmpty()) "/storage/emulated/0" else "/storage/emulated/0/" + rel
        normalized == target || normalized.startsWith(target + "/")
    }
}
