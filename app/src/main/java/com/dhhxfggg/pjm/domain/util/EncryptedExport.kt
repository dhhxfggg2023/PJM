package com.dhhxfggg.pjm.domain.util

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.AesVersion
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「导出带密码加密包」的唯一实现：把用户选中的文件写成一个标准 AES-256 加密 ZIP。
 *
 * ### 与 .pjm 容器的区别
 * `.pjm` 是 PJM 自己的混淆容器（XOR 密钥流，格式不可变，见 README《安全模型》），
 * 只能在 PJM 内解开；这里的加密包是**通用标准格式**（WinZip AES-256，AE-2），
 * 任何支持 AES ZIP 的工具（7-Zip、WinRAR、Keka、ZArchiver…）输入同一口令都能解开。
 * 两条通路互不影响，本实现不读写、不修改任何 `.pjm` 文件。
 *
 * ### 安全参数
 * - 加密算法固定 AES-256（`EncryptionMethod.AES` + `AesKeyStrength.KEY_STRENGTH_256`），不提供 ZipCrypto 降级；
 * - AE-2：不把明文的 CRC 写进加密头，避免已知明文校验泄露；
 * - 口令只存在于内存里的 `CharArray`，用完清零，不落盘、不进日志；
 * - 条目名清洗后写入（去路径分隔符与 `..`），同名自动退让为 `_2`、`_3`，大小写不敏感去重；
 * - 先写同目录临时文件，成功后再原子改名；失败/被取消时删除临时文件，绝不留下半成品。
 *
 * ### 存放位置
 * 写到 `cacheDir/encrypted_exports`（已在 `file_paths.xml` 中单独暴露给 FileProvider），
 * 与 `ai_exports` / `audio_exports` 一样保留 24 小时，由 [CacheCleanup] 与下次导出顺手回收。
 */
object EncryptedExport {
    private const val TAG = "EncryptedExport"
    private const val EXPORT_DIR = "encrypted_exports"
    private const val FILE_PREFIX = "pjm-encrypted-"
    const val EXPORT_TTL_MS = 24L * 60 * 60 * 1000
    const val MIN_PASSWORD_LENGTH = 6
    const val MAX_PASSWORD_LENGTH = 128

    /** 一个待加密条目：源文件 + 期望在压缩包内显示的文件名（可含不安全字符，会被清洗） */
    data class Entry(
        val source: File,
        val entryName: String,
    )

    sealed interface PasswordProblem {
        data object TooShort : PasswordProblem

        data object TooLong : PasswordProblem
    }

    /** 口令强度下限校验：空/过短/过长都拒绝；返回 null 表示可用 */
    fun validatePassword(password: String): PasswordProblem? =
        when {
            password.length < MIN_PASSWORD_LENGTH -> PasswordProblem.TooShort
            password.length > MAX_PASSWORD_LENGTH -> PasswordProblem.TooLong
            else -> null
        }

    /**
     * 为一组条目生成清洗、去重后的压缩包内文件名（顺序与输入一一对应）。
     *
     * 纯函数，便于单测钉住「条目名不得逃出解压目录」这条不变量。
     */
    fun uniqueEntryNames(rawNames: List<String>): List<String> {
        val used = HashSet<String>()
        return rawNames.map { raw ->
            val safe = FileUtils.sanitizeFileNameForShare(raw)
            var candidate = safe
            var n = 2
            while (!used.add(candidate.lowercase(Locale.ROOT))) {
                candidate = bumpName(safe, n)
                n++
            }
            candidate
        }
    }

    /** `report.txt` + 2 -> `report_2.txt`；无扩展名的 `notes` -> `notes_2` */
    private fun bumpName(
        safe: String,
        index: Int,
    ): String {
        val dot = safe.lastIndexOf('.')
        return if (dot > 0) safe.substring(0, dot) + "_" + index + safe.substring(dot) else safe + "_" + index
    }

    /** 导出目录：cacheDir/encrypted_exports（FileProvider 已暴露） */
    fun exportDir(cacheDir: File): File = File(cacheDir, EXPORT_DIR)

    /**
     * 把 [entries] 写成 AES-256 加密 ZIP，返回生成的文件。
     *
     * 失败与取消原样上抛（`Result.failure`）；任何失败都不会留下目标文件或临时文件。
     */
    suspend fun export(
        context: Context,
        entries: List<Entry>,
        password: String,
        onProgress: (Float) -> Unit = {},
    ): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(entries.isNotEmpty()) { "没有可导出的文件" }
                validatePassword(password)?.let { problem ->
                    throw IllegalArgumentException(if (problem == PasswordProblem.TooShort) "密码至少 $MIN_PASSWORD_LENGTH 位" else "密码过长")
                }
                val dir = exportDir(context.cacheDir)
                if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("无法创建导出目录")
                pruneExpired(dir)
                val names = uniqueEntryNames(entries.map { it.entryName })
                entries.forEach { entry ->
                    if (!entry.source.isFile || !entry.source.canRead()) throw IOException("无法读取文件：${entry.source.name}")
                }
                val stamp = SimpleDateFormat("yyyyMMdd-HHmmssSSS", Locale.US).format(Date())
                val target = File(dir, "$FILE_PREFIX$stamp.zip")
                val temp = File(dir, target.name + ".tmp")
                val secret = password.toCharArray()
                try {
                    writeZip(temp, entries, names, secret, onProgress)
                    if (target.exists()) target.delete()
                    if (!temp.renameTo(target)) throw IOException("无法完成导出文件写入")
                    onProgress(1f)
                    target
                } catch (e: Throwable) {
                    runCatching { temp.delete() }
                    throw e
                } finally {
                    secret.fill('\u0000')
                }
            }.onFailure { if (it !is kotlinx.coroutines.CancellationException) PjmLogger.w(TAG, "加密导出失败：${it.message}") }
        }

    private fun writeZip(
        temp: File,
        entries: List<Entry>,
        names: List<String>,
        secret: CharArray,
        onProgress: (Float) -> Unit,
    ) {
        if (temp.exists() && !temp.delete()) throw IOException("无法清理旧的临时导出文件")
        val total = entries.sumOf { it.source.length() }.coerceAtLeast(1L)
        var done = 0L
        ZipFile(temp, secret).use { zip ->
            entries.forEachIndexed { index, entry ->
                val compress = FileUtils.shouldCompress(entry.source.name)
                val params =
                    ZipParameters().apply {
                        fileNameInZip = names[index]
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                        aesVersion = AesVersion.TWO
                        compressionMethod = if (compress) CompressionMethod.DEFLATE else CompressionMethod.STORE
                        compressionLevel = net.lingala.zip4j.model.enums.CompressionLevel.FASTEST
                        lastModifiedFileTime = entry.source.lastModified()
                    }
                // 用流式输入而不是 addFile：addFile 会按磁盘文件名写条目名，且不走调用方的进度回调
                entry.source.inputStream().use { input ->
                    zip.addStream(input, params)
                }
                done += entry.source.length()
                onProgress((done.toFloat() / total).coerceIn(0f, 0.99f))
            }
        }
    }

    /** 回收超过 24 小时的旧加密包；新鲜文件可能仍被接收方读取，不动 */
    private fun pruneExpired(dir: File) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && now - f.lastModified() > EXPORT_TTL_MS) runCatching { f.delete() }
        }
    }
}
