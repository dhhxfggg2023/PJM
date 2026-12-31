package com.dhhxfggg.pjm.domain.agent

import java.io.File

/**
 * AI 专用沙箱工作区：根目录固定为 filesDir/ai_workspace/<jobOrPluginId>/，
 * 完全独立于 pjm_vault/、databases/、shared_prefs/。
 * 所有路径经 canonicalFile 前缀校验，禁止 .. 穿越与符号链接逃逸。
 */
class AiWorkspace(
    private val rootDir: File,
    private val maxEntryBytes: Long = DEFAULT_MAX_ENTRY_BYTES,
) {
    init {
        require(rootDir.canonicalFile.isDirectory || rootDir.mkdirs()) { "无法创建工作区：$rootDir" }
    }

    fun resolve(relPath: String): File {
        require(relPath.isEmpty() || (!relPath.startsWith('/') && !relPath.startsWith('\\') && !relPath.contains('\u0000'))) { "非法工作区路径：$relPath" }
        val base = rootDir.canonicalFile
        val target = if (relPath.isEmpty()) base else runCatching { File(base, relPath).canonicalFile }.getOrElse { throw IllegalArgumentException("非法工作区路径：$relPath", it) }
        require(target == base || target.path.startsWith(base.path + File.separator)) { "路径越界：$relPath" }
        return target
    }

    fun writeText(
        relPath: String,
        content: String,
    ) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        require(bytes.size <= maxEntryBytes) { "超过单文件配额：${bytes.size} > $maxEntryBytes" }
        val target = resolve(relPath)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        try {
            tmp.outputStream().use { it.write(bytes) }
            if (target.exists()) target.delete()
            require(tmp.renameTo(target)) { "写入工作区失败：$relPath" }
        } finally {
            tmp.delete()
        }
    }

    fun readText(relPath: String): String? = readBytes(relPath)?.toString(Charsets.UTF_8)

    /** 写二进制内容（导出/缓存），与 [writeText] 共用同一份路径边界与配额检查。 */
    fun writeBytes(
        relPath: String,
        data: ByteArray,
    ) {
        require(data.size.toLong() <= maxEntryBytes) { "超过单文件配额：${data.size} > $maxEntryBytes" }
        val target = resolve(relPath)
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
        if (target == rootDir.canonicalFile) return false
        return if (target.isDirectory) target.deleteRecursively() else target.delete()
    }

    companion object {
        const val DEFAULT_MAX_ENTRY_BYTES: Long = 64L * 1024 * 1024

        fun forJob(
            filesDir: File,
            jobOrPluginId: String,
        ): AiWorkspace {
            require(jobOrPluginId.matches(Regex("[A-Za-z0-9._-]+"))) { "非法工作区标识：$jobOrPluginId" }
            return AiWorkspace(File(File(filesDir, "ai_workspace"), jobOrPluginId))
        }
    }
}
