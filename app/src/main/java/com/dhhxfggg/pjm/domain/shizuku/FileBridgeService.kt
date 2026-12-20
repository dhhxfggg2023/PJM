package com.dhhxfggg.pjm.domain.shizuku

import android.util.Log
import com.dhhxfggg.pjm.IFileBridgeService
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Shizuku UserService 文件桥接实现。
 *
 * 本类在 Shizuku 启动的独立进程（shell UID 2000 / root UID 0）中运行，
 * 因此其中所有 java.io.File 操作都拥有 ADB shell 权限。
 *
 * 安全边界：只做「绝对路径 + 两级 + 无 ..」这种弱校验是不够的 ——
 * 那样 listFiles / copyFile / exists / readTextFile 完全没有校验，可读 /data、/system 下任意文件、
 * 把文件写到任意位置，或 deleteRecursively() 删掉整本相册。因此六个方法统一走
 * [PrivilegedPaths]：读写限共享存储，copy 落点限应用 external-files，删除禁止根与一级子目录。
 */
class FileBridgeService : IFileBridgeService.Stub() {
    companion object {
        private const val TAG = "FileBridgeService"
        // 上限与线路格式由 PrivilegedProtocol 唯一持有（F-5）：
        // 两条通道回传同一种数据结构，上限不同会让「换个通道就能炸」。
    }

    override fun listFiles(path: String): Array<String> {
        // 必须跟随符号链接再判一次（与 deletePath / copyFile 同一不变量）：
        // 共享存储里指向 /data 的链接不能被当成普通目录枚举。
        if (!PrivilegedPaths.isSharedStorageFollowingLinks(path)) {
            Log.e(TAG, "listFiles 拒绝非共享存储路径: $path")
            return emptyArray()
        }
        return try {
            val dir = File(path)
            if (!dir.exists() || !dir.isDirectory) return emptyArray()
            // 单目录条目上限：AIDL 一次回传的是一个 Array<String>，几万条目会超过
            // Binder 的 1MB 事务上限，调用方拿到的是 TransactionTooLarge 或半截数组。
            // 超限时明确返回空数组并由调用方改走 walk（walk 有 20000 条上限且带截断标志）。
            val all = dir.listFiles()
            if (all != null && all.size > PrivilegedProtocol.LIST_MAX_ENTRIES) {
                Log.w(TAG, "listFiles 条目过多(${all.size} > ${PrivilegedProtocol.LIST_MAX_ENTRIES})，请改用 walk: $path")
                return emptyArray()
            }
            all
                ?.mapNotNull { f ->
                    try {
                        PrivilegedProtocol.encodeListEntry(f.isDirectory, f.name, f.length())
                    } catch (_: Exception) {
                        null
                    }
                }?.toTypedArray() ?: emptyArray()
        } catch (e: Exception) {
            Log.e(TAG, "listFiles failed: $path", e)
            emptyArray()
        }
    }

    override fun copyFile(
        srcPath: String,
        destPath: String,
        allowedRoot: String,
    ): Long {
        // 本类运行在 shell 进程、不是 Context，拿不到调用方的 external-files；
        // 由主进程传入真实根目录（多用户/双开下会变），再校验落点，避免硬编码路径失效。
        if (
            !PrivilegedPaths.isAllowedCopyRoot(allowedRoot) ||
            !PrivilegedPaths.isSharedStorageFollowingLinks(srcPath) ||
            !PrivilegedPaths.isAllowedCopyDestination(destPath, File(allowedRoot))
        ) {
            Log.e(TAG, "copyFile 拒绝非法根/路径: $allowedRoot / $srcPath -> $destPath")
            return -1
        }
        // 字符串白名单挡不住 symlink；服务端以 shell 身份打开前再用 canonicalPath 校验一次。
        val rootCanonical = runCatching { File(allowedRoot).canonicalPath }.getOrNull() ?: return -1
        val destCanonical = runCatching { File(destPath).canonicalPath }.getOrNull() ?: return -1
        if (!destCanonical.startsWith(rootCanonical + File.separator)) {
            Log.e(TAG, "copyFile 拒绝越界落点: $destPath")
            return -1
        }
        // 源路径也按解析后的真实位置再判一次：字符串检查已在上方做过，这里防符号链接。
        val srcCanonical = runCatching { File(srcPath).canonicalPath }.getOrNull() ?: return -1
        if (!PrivilegedPaths.isSharedStorage(srcCanonical)) {
            Log.e(TAG, "copyFile 拒绝越界源: $srcPath -> $srcCanonical")
            return -1
        }
        var copied = 0L
        try {
            val src = File(srcPath)
            val dest = File(destPath)
            if (!src.exists() || !src.isFile) return -1
            dest.parentFile?.mkdirs()
            FileInputStream(src).use { input ->
                FileOutputStream(dest).use { output ->
                    val buf = ByteArray(1024 * 1024)
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        output.write(buf, 0, n)
                        copied += n
                    }
                    output.fd.sync()
                }
            }
            return copied
        } catch (e: Exception) {
            Log.e(TAG, "copyFile failed: $srcPath -> $destPath", e)
            try {
                File(destPath).delete()
            } catch (_: Exception) {
            }
            return -1
        }
    }

    override fun deletePath(path: String): Boolean {
        // 拒绝共享存储根与其一级子目录（DCIM / Download / Pictures ...）：
        // 仅凭「两级路径」判断不够，/storage/emulated/0/DCIM 会被整体 deleteRecursively()。
        if (!PrivilegedPaths.isSafeDeleteTarget(path)) {
            Log.e(TAG, "deletePath 拒绝可疑路径: $path")
            return false
        }
        // 字符串白名单挡不住 symlink：/storage/emulated/0/DCIM/link 指向 /data 时，
        // 以 shell 身份 deleteRecursively() 会穿过白名单删到共享存储之外。
        // 与 copyFile 对称，打开前用 canonicalPath 再校验一次解析后的真实落点。
        val canonical = runCatching { File(path).canonicalPath }.getOrNull() ?: return false
        if (!PrivilegedPaths.isSafeDeleteTarget(canonical)) {
            Log.e(TAG, "deletePath 拒绝 symlink 越界: $path -> $canonical")
            return false
        }
        return try {
            val f = File(canonical)
            if (!f.exists()) return true
            if (f.isDirectory) f.deleteRecursively() else f.delete()
        } catch (e: Exception) {
            Log.e(TAG, "deletePath failed: $path", e)
            false
        }
    }

    override fun exists(path: String): Boolean =
        if (!PrivilegedPaths.isSharedStorageFollowingLinks(path)) {
            false
        } else {
            try {
                File(path).exists()
            } catch (_: Exception) {
                false
            }
        }

    override fun readTextFile(path: String): String? {
        if (!PrivilegedPaths.isSharedStorageFollowingLinks(path)) {
            Log.e(TAG, "readTextFile 拒绝非共享存储路径: $path")
            return null
        }
        return try {
            val f = File(path)
            if (!f.exists() || !f.isFile) return null
            if (f.length() > 4 * 1024 * 1024) return null
            f.readText(Charsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "readTextFile failed: $path", e)
            null
        }
    }

    override fun destroy() {
        Log.i(TAG, "destroy called, exiting process")
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
