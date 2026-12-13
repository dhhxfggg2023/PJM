package com.dhhxfggg.pjm.domain.shizuku

import java.io.File

/**
 * 特权文件服务的路径白名单（纯 java.io，可在 Shizuku UserService / app_process 进程复用）。
 *
 * 服务以 shell(UID 2000) 或 root 身份运行，任何路径校验缺失都等于把整个设备暴露给
 * 能构造请求的调用方。此处统一定义边界：
 *  - 读/列/删只允许 /storage/emulated/0 之内；
 *  - 删除额外禁止共享存储根与其一级子目录（/DCIM、/Download 等），避免误删整本相册；
 *  - 复制的落地目录必须位于应用自己的 external-files 目录内。
 */
object PrivilegedPaths {
    const val SHARED_ROOT = "/storage/emulated/0"

    /**
     * 纯字符串归一化：把路径按 '/' 切段，丢弃空段与 '.'，处理 '..' 回退。
     *
     * 关键：不能依赖 [java.io.File.canonicalPath] —— 在 Windows 上跑 JVM 单测时，
     * 它会把 /storage/emulated/0/... 解析成 D:\storage\emulated\0\...，
     * 与本常量的字符串比较必然失败；而在 Android(Linux) 上又是对的。
     * 这套白名单逻辑本身只处理 POSIX 路径，用字符串归一化即可跨平台得到一致结果。
     */
    private fun normalize(path: String): String? {
        if (path.isEmpty()) return null
        // Windows 上跑 JVM 单测时 File.absolutePath 会带盘符（D:\storage\...）；
        // 统一把反斜杠转成正斜杠、去掉盘符前缀，还原成 POSIX 形态再比较。
        var p = path.replace('\\', '/')
        if (p.length >= 2 && p[1] == ':' && p[0].isLetter()) p = p.substring(2)
        if (p.isEmpty() || p[0] != '/') return null
        val parts = ArrayDeque<String>()
        for (seg in p.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> {
                    if (parts.isEmpty()) return null
                    parts.removeLast()
                }
                else -> parts.addLast(seg)
            }
        }
        return "/" + parts.joinToString("/")
    }

    /** 规范化后判断路径是否位于共享存储内（含根本身）。拒绝 .. 逃逸与 /data、/system 等。 */
    fun isSharedStorage(path: String): Boolean {
        val canonical = normalize(path) ?: return false
        return canonical == SHARED_ROOT || canonical.startsWith(SHARED_ROOT + "/")
    }

    /**
     * 解析符号链接后的真实路径；解析不了时返回 null。
     *
     * 单独抽出来是为了能被单测钉住：JVM 里造符号链接需要管理员权限，
     * 但「真实路径落在白名单外就必须拒绝」这条判定不需要真的建链接。
     */
    internal fun realPath(
        path: String,
        resolve: (String) -> String? = { runCatching { File(it).canonicalPath }.getOrNull() },
    ): String? = resolve(path)

    /**
     * 共享存储白名单，**跟随符号链接后再判一次**。
     *
     * 只做字符串归一化挡不住符号链接：以 shell(UID 2000) 身份运行时，
     * `/storage/emulated/0/link` 指向 `/data/...` 也能通过纯字符串检查，
     * read/walk 就会读到共享存储之外。AIDL 通道早就用 `canonicalPath` 复检，
     * shell 通道必须用同一条不变量。
     */
    fun isSharedStorageFollowingLinks(
        path: String,
        resolve: (String) -> String? = { runCatching { File(it).canonicalPath }.getOrNull() },
    ): Boolean {
        if (!isSharedStorage(path)) return false
        val real = realPath(path, resolve) ?: return false
        return isSharedStorage(real)
    }

    /** 是否位于指定根目录内（用于限制 copy 的落点），root 也用同一套归一化。 */
    fun isInside(
        path: String,
        root: File,
    ): Boolean {
        val canonical = normalize(path) ?: return false
        val rootPath = normalize(root.path.replace('\\', '/')) ?: return false
        return canonical == rootPath || canonical.startsWith(rootPath + "/")
    }

    /** 应用自己的 external-files 根：copy 只允许落到它里面（与 ShizukuBridge.copyToCache 一致） */
    private const val APP_EXTERNAL_ROOT = SHARED_ROOT + "/Android/data/com.dhhxfggg.pjm/files"

    /** 复制的落地路径是否安全（必须在应用 external-files 目录内）。 */
    fun isAllowedCopyDestination(path: String): Boolean = isInside(path, File(APP_EXTERNAL_ROOT))

    /**
     * 调用方传入的 external-files 根是否形如本应用在所有用户下的根目录。
     *
     * 不写死 emulated/0：work profile / 多用户下是 emulated/10 等。只校验根的形状，
     * 防止 shell 进程被诱导把文件写到任意目录（如别的 App 的 Android/data）。
     */
    private val APP_EXTERNAL_ROOT_PATTERN =
        Regex("^/storage/emulated/\\d+/Android/data/com\\.dhhxfggg\\.pjm/files$")

    fun isAllowedCopyRoot(root: String): Boolean {
        val canonical = normalize(root) ?: return false
        return APP_EXTERNAL_ROOT_PATTERN.matches(canonical)
    }

    /** 调用方持有真实 Context 时用实际 external-files 根校验，避免多用户/双开下硬编码路径失效。 */
    fun isAllowedCopyDestination(
        path: String,
        externalFilesRoot: File,
    ): Boolean = isInside(path, externalFilesRoot)

    /**
     * 删除是否安全：必须在共享存储内，且不能是根或根的一级子目录。
     * 这只挡住明显的根/一级目录；B 站下载根之外的「整目录删除」含义更窄，
     * 必须由调用方（如 BiliSettingsController）结合业务路径守卫，本函数不越权判断。
     */
    fun isSafeDeleteTarget(path: String): Boolean {
        val canonical = normalize(path) ?: return false
        if (canonical == SHARED_ROOT) return false
        if (!isSharedStorage(canonical)) return false
        val rest = canonical.removePrefix(SHARED_ROOT + "/")
        // 一级子目录（DCIM / Download / Pictures ...）不允许整体删除
        return rest.contains("/")
    }

    /**
     * 删除安全判定，**跟随符号链接后再判一次**。
     *
     * 链接本身能通过路径白名单，但它指向的目标可能是一级目录（如 DCIM）——
     * `deleteRecursively()` 会跟着链接把目标内容删掉，等于绕过了「一级目录不可删」。
     */
    fun isSafeDeleteTargetFollowingLinks(
        path: String,
        resolve: (String) -> String? = { runCatching { File(it).canonicalPath }.getOrNull() },
    ): Boolean {
        if (!isSafeDeleteTarget(path)) return false
        val real = realPath(path, resolve) ?: return false
        return isSafeDeleteTarget(real)
    }
}
