package com.dhhxfggg.pjm.domain.agent

import android.annotation.SuppressLint
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * AI 专用沙箱工作区：根目录固定为 filesDir/ai_workspace/<jobOrPluginId>/，
 * 完全独立于 pjm_vault/、databases/、shared_prefs/。
 *
 * 所有路径经真实路径前缀校验：不仅检查 `..` 穿越，也检查符号链接逃逸。
 * Windows 上的 JDK 17 `File.canonicalFile` 不解析符号链接（JDK-8003887 / JDK-8369059），
 * 因此桌面 JVM（含纯 JVM 单测与 CI）改用 NIO `toRealPath` 解析真实路径后再比较边界；
 * Android 运行时（ART/Dalvik）的 `canonicalFile` 本身会解析符号链接，保持原路径。
 */
class AiWorkspace(
    private val rootDir: File,
    private val maxEntryBytes: Long = DEFAULT_MAX_ENTRY_BYTES,
    private val useRealPath: Boolean = canUseRealPath(),
) {
    init {
        require(rootDir.canonicalFile.isDirectory || rootDir.mkdirs()) { "无法创建工作区：$rootDir" }
    }

    fun resolve(relPath: String): File {
        require(relPath.isEmpty() || (!relPath.startsWith('/') && !relPath.startsWith('\\') && !relPath.contains('\u0000'))) { "非法工作区路径：$relPath" }
        // 桌面 JVM 的 canonicalFile 不解析符号链接，并且可能返回 8.3 短名；
        // 此时根与候选路径都统一用 toRealPath 的真实写法比较，避免正常文件被误判越界。
        val base = if (useRealPath) RealPathOps.realDirectory(rootDir) else rootDir.canonicalFile
        if (relPath.isEmpty()) return base
        val target = resolveInside(base, relPath)
        require(target.path == base.path || target.path.startsWith(base.path + File.separator)) { "路径越界：$relPath" }
        return target
    }

    private fun resolveInside(
        base: File,
        relPath: String,
    ): File =
        runCatching {
            if (useRealPath) RealPathOps.resolve(base, relPath) else File(base, relPath).canonicalFile
        }.getOrElse { throw IllegalArgumentException("非法工作区路径：$relPath", it) }

    fun writeText(
        relPath: String,
        content: String,
    ) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        require(bytes.size <= maxEntryBytes) { "超过单文件配额：${bytes.size} > $maxEntryBytes" }
        writeResolved(resolve(relPath), relPath, bytes)
    }

    fun readText(relPath: String): String? = readBytes(relPath)?.toString(Charsets.UTF_8)

    /** 写二进制内容（导出/缓存），与 [writeText] 共用同一份路径边界与配额检查。 */
    fun writeBytes(
        relPath: String,
        data: ByteArray,
    ) {
        require(data.size.toLong() <= maxEntryBytes) { "超过单文件配额：${data.size} > $maxEntryBytes" }
        writeResolved(resolve(relPath), relPath, data)
    }

    private fun writeResolved(
        target: File,
        relPath: String,
        data: ByteArray,
    ) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        try {
            tmp.outputStream().use { it.write(data) }
            if (target.exists()) target.delete()
            require(tmp.renameTo(target)) { "写入工作区失败：$relPath" }
        } finally {
            tmp.delete()
        }
    }

    /** 读二进制内容；不存在返回 null，超过配额或越界直接抛。 */
    fun readBytes(relPath: String): ByteArray? {
        val target = resolve(relPath)
        if (!target.isFile) return null
        require(target.length() <= maxEntryBytes) { "文件超过读取上限：$relPath" }
        return target.readBytes()
    }

    fun list(relDir: String = ""): List<String> {
        val dir = resolve(relDir)
        if (!dir.isDirectory) return emptyList()
        return dir
            .listFiles()
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
    }

    fun delete(relPath: String): Boolean {
        val target = resolve(relPath)
        if (target == resolve("")) return false
        return if (target.isDirectory) target.deleteRecursively() else target.delete()
    }

    companion object {
        const val DEFAULT_MAX_ENTRY_BYTES: Long = 64L * 1024 * 1024

        /** ART/Dalvik 上 `canonicalFile` 已解析符号链接；只有桌面 JVM 需要 NIO 真实路径。 */
        private fun canUseRealPath(): Boolean = System.getProperty("java.vm.name")?.contains("Dalvik", ignoreCase = true) != true

        fun forJob(
            filesDir: File,
            jobOrPluginId: String,
        ): AiWorkspace {
            require(jobOrPluginId.matches(Regex("[A-Za-z0-9._-]+"))) { "非法工作区标识：$jobOrPluginId" }
            return AiWorkspace(File(File(filesDir, "ai_workspace"), jobOrPluginId))
        }
    }

    /** 仅桌面 JVM 可达：`java.nio.file` 在 Android API 24–25 不存在，故用 `@SuppressLint` 守住 lint。 */
    private object RealPathOps {
        @SuppressLint("NewApi")
        fun realDirectory(dir: File): File = dir.toPath().toRealPath().toFile()

        @SuppressLint("NewApi")
        fun resolve(
            base: File,
            relPath: String,
        ): File {
            val baseReal = base.toPath().toRealPath()
            val candidate = baseReal.resolve(relPath).normalize()
            var prefix = candidate
            val missing = ArrayDeque<Path>()
            while (!Files.exists(prefix, LinkOption.NOFOLLOW_LINKS)) {
                val name = prefix.fileName ?: break
                missing.addFirst(name)
                prefix = prefix.parent ?: break
            }
            var real = prefix.toRealPath()
            for (name in missing) real = real.resolve(name.toString())
            return real.toFile()
        }
    }
}
