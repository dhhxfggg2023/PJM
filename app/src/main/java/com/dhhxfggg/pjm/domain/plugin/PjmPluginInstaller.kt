package com.dhhxfggg.pjm.domain.plugin

import com.dhhxfggg.pjm.R
import com.dhhxfggg.pjm.domain.ai.AiFailureMessages
import com.dhhxfggg.pjm.domain.util.PjmLogger
import com.dhhxfggg.pjm.domain.util.UiText
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * 插件包的导入与磁盘布局（通用，不认任何具体插件）。
 *
 * ### 包格式
 * 一个 `.pjmplugin` 是 zip：根目录有 `plugin.json`（[PjmPluginManifest]），
 * 以及 manifest `dexFiles` 列出的 `.dex` 文件。其它条目忽略。
 *
 * ### 存储布局（app 私有目录）
 * ```
 * filesDir/pjm_plugins/<id>/plugin.json
 * filesDir/pjm_plugins/<id>/<name>.dex
 * ```
 * 先解到临时目录、校验通过后再整体替换，避免半个包留在正式目录里。
 */
class PjmPluginInstaller(
    private val rootDir: File,
) {
    /** 全部已安装插件的 manifest（解析失败的条目跳过并记日志） */
    fun installed(): List<PjmPluginManifest> =
        rootDir
            .listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir ->
                val manifestFile = File(dir, PjmPluginProtocol.MANIFEST_FILE)
                if (!manifestFile.isFile) return@mapNotNull null
                val parsed =
                    runCatching { PjmPluginManifestCodec.decode(manifestFile.readText(Charsets.UTF_8)) }
                        .getOrElse { PjmPluginManifestCodec.Parsed.Invalid(AiFailureMessages.raw(it.message ?: "read failed")) }
                when (parsed) {
                    is PjmPluginManifestCodec.Parsed.Ok ->
                        if (parsed.manifest.id == dir.name) {
                            parsed.manifest
                        } else {
                            PjmLogger.w(TAG, "插件目录名与 manifest id 不一致：${dir.name}")
                            null
                        }
                    is PjmPluginManifestCodec.Parsed.Invalid -> {
                        PjmLogger.w(TAG, "插件 ${dir.name} 的 manifest 无法解析")
                        null
                    }
                }
            }.orEmpty()
            .sortedBy { it.name }

    fun find(id: String): PjmPluginManifest? = installed().firstOrNull { it.id == id }

    fun dirOf(id: String): File = File(rootDir, id)

    /** 只读预览插件包：不写盘，只返回包声明与实际会安装的 DEX 总字节数。 */
    fun preview(input: InputStream): Preview {
        val scratch = File(rootDir, ".preview-" + System.nanoTime())
        try {
            if (!scratch.mkdirs() && !scratch.isDirectory) return Preview.Failed(AiFailureMessages.str(R.string.plugin_install_staging_failed))
            return inspect(input, scratch)
        } catch (e: Exception) {
            PjmLogger.w(TAG, "插件预览失败", e)
            return Preview.Failed(AiFailureMessages.template(R.string.plugin_install_exception, AiFailureMessages.lit(e.message ?: e.javaClass.simpleName)))
        } finally {
            scratch.deleteRecursively()
        }
    }

    /** 从输入流导入（或升级）一个插件包。
     *
     * @return 成功时返回 manifest；失败返回可读原因，且不留下半个包。
     */
    fun installFrom(input: InputStream): Result {
        val staging = File(rootDir, ".staging-" + System.nanoTime())
        try {
            if (!staging.mkdirs() && !staging.isDirectory) return Result.Failed(AiFailureMessages.str(R.string.plugin_install_staging_failed))
            val inspected = inspect(input, staging)
            if (inspected is Preview.Failed) return Result.Failed(inspected.reason)
            val manifest = (inspected as Preview.Ok).manifest
            val target = File(rootDir, manifest.id)
            val backup = File(rootDir, ".old-" + manifest.id + "-" + System.nanoTime())
            if (target.exists() && !target.renameTo(backup)) return Result.Failed(AiFailureMessages.str(R.string.plugin_install_replace_failed))
            if (!staging.renameTo(target)) {
                backup.renameTo(target)
                return Result.Failed(AiFailureMessages.str(R.string.plugin_install_write_failed))
            }
            backup.deleteRecursively()
            return Result.Ok(manifest)
        } catch (e: Exception) {
            PjmLogger.w(TAG, "插件导入失败", e)
            return Result.Failed(AiFailureMessages.template(R.string.plugin_install_exception, AiFailureMessages.lit(e.message ?: e.javaClass.simpleName)))
        } finally {
            staging.deleteRecursively()
        }
    }

    /** 解包并校验（manifest、DEX 存在且头部合法），把要保留的文件整理进 scratch；非法包返回失败原因，预览/安装共用同一规则。 */
    private fun inspect(
        input: InputStream,
        scratch: File,
    ): Preview {
        val entries = extractZip(input, scratch) ?: return Preview.Failed(AiFailureMessages.str(R.string.plugin_install_invalid_zip))
        val manifestBytes = entries[PjmPluginProtocol.MANIFEST_FILE] ?: return Preview.Failed(AiFailureMessages.template(R.string.plugin_install_missing_manifest, AiFailureMessages.lit(PjmPluginProtocol.MANIFEST_FILE)))
        if (manifestBytes.size > MAX_MANIFEST_BYTES) return Preview.Failed(AiFailureMessages.str(R.string.plugin_install_manifest_too_large))
        val parsed = PjmPluginManifestCodec.decode(String(manifestBytes, Charsets.UTF_8))
        val manifest =
            when (parsed) {
                is PjmPluginManifestCodec.Parsed.Invalid -> return Preview.Failed(parsed.problem)
                is PjmPluginManifestCodec.Parsed.Ok -> parsed.manifest
            }
        var dexBytes = 0L
        manifest.dexFiles.forEach { dex ->
            val file = File(scratch, dex)
            if (!file.isFile || file.length() <= 0L) return Preview.Failed(AiFailureMessages.template(R.string.plugin_install_missing_dex, AiFailureMessages.lit(dex)))
            // DEX 文件头必须是 dex\n 或 cdex（压缩 DEX），防止把任意文件当代码加载。
            val header = file.inputStream().use { readUpTo(it, 4) }
            if (!isDexHeader(header)) return Preview.Failed(AiFailureMessages.template(R.string.plugin_install_bad_dex_header, AiFailureMessages.lit(dex)))
            dexBytes += file.length()
        }
        // 只保留 manifest 与声明的 dex，其它条目不进正式目录
        entries.keys.filter { it != PjmPluginProtocol.MANIFEST_FILE && it !in manifest.dexFiles }.forEach { name -> File(scratch, name).delete() }
        return Preview.Ok(manifest, dexBytes)
    }

    /** 卸载：删除插件目录 */
    fun uninstall(id: String): Boolean {
        if (!PLUGIN_ID.matches(id)) return false
        val dir = File(rootDir, id)
        return !dir.exists() || dir.deleteRecursively()
    }

    /** 解压白名单条目：只认根目录的普通文件名（无路径分隔符、无 `..`） */
    private fun extractZip(
        input: InputStream,
        targetDir: File,
    ): Map<String, ByteArray>? {
        val out = mutableMapOf<String, ByteArray>()
        var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (entry.isDirectory) continue
                if (name.contains('/') || name.contains('\\') || name.contains("..") || name.startsWith(".")) return null
                if (out.size >= MAX_ENTRIES) return null
                val bytes = readCapped(zip, MAX_ENTRY_BYTES) ?: return null
                total += bytes.size
                if (total > MAX_TOTAL_BYTES) return null
                out[name] = bytes
                val file = File(targetDir, name)
                FileOutputStream(file).use { it.write(bytes) }
            }
        }
        return out
    }

    private fun readCapped(
        input: InputStream,
        limit: Int,
    ): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) return null
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun readUpTo(
        input: InputStream,
        max: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(max)
        var total = 0
        while (total < max) {
            val read = input.read(buffer, 0, max - total)
            if (read < 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun isDexHeader(header: ByteArray): Boolean {
        if (header.size < 4) return false
        val magic = String(header, Charsets.ISO_8859_1)
        return magic.startsWith("dex\n") || magic == "cdex"
    }

    /** 只读预览结果：Ok 含包声明和实际会安装的 DEX 总字节数；Failed 含可读原因。 */
    sealed interface Preview {
        data class Ok(
            val manifest: PjmPluginManifest,
            val dexBytes: Long,
        ) : Preview

        data class Failed(
            val reason: UiText,
        ) : Preview
    }

    sealed interface Result {
        data class Ok(
            val manifest: PjmPluginManifest,
        ) : Result

        data class Failed(
            val reason: UiText,
        ) : Result
    }

    companion object {
        const val PLUGIN_DIR_NAME = "pjm_plugins"

        /** 以 app 的 filesDir 为基准构造：插件放在 `filesDir/pjm_plugins/` 下 */
        fun inFilesDir(filesDir: File): PjmPluginInstaller = PjmPluginInstaller(File(filesDir, PLUGIN_DIR_NAME))

        private const val TAG = "PjmPluginInstaller"
        private const val MAX_MANIFEST_BYTES = 64 * 1024
        private const val MAX_ENTRY_BYTES = 16 * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 64 * 1024 * 1024
        private const val MAX_ENTRIES = 32
        private val PLUGIN_ID = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
    }
}
