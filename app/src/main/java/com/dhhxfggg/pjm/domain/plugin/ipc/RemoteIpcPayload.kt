package com.dhhxfggg.pjm.domain.plugin.ipc

import com.dhhxfggg.pjm.domain.util.DurableFiles
import java.io.File
import java.io.IOException

/**
 * Binder 单次事务缓冲上限约 1 MB：超长 prompt / 超长插件输出若直接放进 AIDL String
 * 会抛 TransactionTooLargeException。超过 [INLINE_LIMIT_BYTES] 的载荷写临时文件，
 * 在 Binder 上只传 `"file:<绝对路径>"` 标记；接收方读完后立即删除临时文件。
 */
object RemoteIpcPayload {
    const val INLINE_LIMIT_BYTES = 512 * 1024
    private const val FILE_PREFIX = "file:"

    fun encode(
        text: String,
        tempDir: File,
    ): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= INLINE_LIMIT_BYTES) return text
        if (!tempDir.isDirectory && !tempDir.mkdirs()) throw IOException("无法创建 IPC 临时目录")
        val file = File.createTempFile("pjm-ipc-", ".txt", tempDir)
        DurableFiles.writeAtomically(file, text)
        return FILE_PREFIX + file.absolutePath
    }

    fun decode(
        payload: String,
        expectedDir: File,
    ): String {
        if (!payload.startsWith(FILE_PREFIX)) return payload
        val path = payload.removePrefix(FILE_PREFIX)
        val file = File(path).canonicalFile
        val dir = expectedDir.canonicalFile
        if (file.parentFile != dir || !file.name.startsWith("pjm-ipc-")) {
            throw SecurityException("IPC 文件路径不在约定临时目录内")
        }
        try {
            return file.readText(Charsets.UTF_8)
        } finally {
            runCatching { file.delete() }
        }
    }
}
