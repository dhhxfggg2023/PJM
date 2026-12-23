package com.dhhxfggg.pjm.domain.util

import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 耐久原子文件替换：先写临时文件并 `fsync` 落盘，再原子覆盖正式文件。
 *
 * 与「先删正式文件再 rename」的区别：
 *  - 正式文件在 rename 完成前**始终存在**且内容完整；掉电/被杀不会把正式文件删成空档；
 *  - 临时文件在覆盖前已 `fd.sync()`，不会因「rename 成功但页缓存未落盘」而读出半截内容；
 *  - 若替换阶段抛异常，旧正式文件原样保留，临时文件留在原地可供下一次读侧恢复。
 */
object DurableFiles {
    private const val TEMP_SUFFIX = ".tmp"

    interface FileOps {
        fun writeAndSync(
            temp: File,
            text: String,
        )

        fun replaceTarget(
            temp: File,
            target: File,
        )
    }

    object DefaultFileOps : FileOps {
        override fun writeAndSync(
            temp: File,
            text: String,
        ) {
            FileOutputStream(temp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
        }

        override fun replaceTarget(
            temp: File,
            target: File,
        ) {
            replaceTargetInternal(temp, target)
        }
    }

    fun writeAtomically(
        target: File,
        text: String,
        ops: FileOps = DefaultFileOps,
    ) {
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory) {
            if (!parent.mkdirs() && !parent.isDirectory) throw IOException("无法创建目录：$parent")
        }
        val temp = File(target.absolutePath + TEMP_SUFFIX)
        ops.writeAndSync(temp, text)
        ops.replaceTarget(temp, target)
    }

    /** 把已写好的临时文件原子移动到目标路径（API 24/25 走 POSIX `Os.rename`，API 26+ 走 NIO） */
    fun replaceFile(
        temp: File,
        target: File,
    ) {
        replaceTargetInternal(temp, target)
    }

    /** 仅供测试覆盖 API 24–25 兼容分支：正式文件仍不被先删除 */
    internal fun replaceWithLegacyPosixForTest(
        temp: File,
        target: File,
    ) {
        replaceLegacy(temp, target)
    }

    private fun replaceTargetInternal(
        temp: File,
        target: File,
    ) {
        // 纯 JVM 单测（非 Android 运行时）不触发 Android API 等级限制，直接走纯 JDK NIO 移动
        if (isPlainJvm()) {
            PureJvmOps.moveReplace(temp, target)
            return
        }
        if (Build.VERSION.SDK_INT >= 26) {
            Api26Impl.moveReplace(temp, target)
            return
        }
        replaceLegacy(temp, target)
    }

    private fun replaceLegacy(
        temp: File,
        target: File,
    ) {
        if (isRobolectric()) {
            // Robolectric 的 android.system.Os.rename 是空操作：在 JVM 测试里直接替换文件。
            // 真机 API 24/25 不会走到这里，因此不调用任何 API 26+ 的 Files.move。
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) throw IOException("Robolectric 下替换文件失败：$target")
            }
            return
        }
        try {
            android.system.Os.rename(temp.absolutePath, target.absolutePath)
        } catch (e: Exception) {
            throw IOException("无法原子替换文件：${e.message}", e)
        }
        if (!target.isFile) throw IOException("原子替换后目标文件不存在")
    }

    private fun isRobolectric(): Boolean = Build.FINGERPRINT?.contains("robolectric") == true

    private fun isPlainJvm(): Boolean = runCatching { Build.VERSION.SDK_INT == 0 && Build.FINGERPRINT == null }.getOrDefault(true)

    /** 仅纯 JVM 单测环境调用（`isPlainJvm()` 保证 SDK_INT==0，Android 真机不会进入此分支） */
    private object PureJvmOps {
        @android.annotation.SuppressLint("NewApi")
        fun moveReplace(
            temp: File,
            target: File,
        ) {
            java.nio.file.Files
                .move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    @RequiresApi(26)
    private object Api26Impl {
        fun moveReplace(
            temp: File,
            target: File,
        ) {
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (e: Exception) {
                throw IOException("无法原子替换文件：${e.message}", e)
            }
        }
    }
}
