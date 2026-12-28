package com.dhhxfggg.pjm.domain.shizuku

/** 特权通道返回的一条文件记录（public：出现在公开 API 签名里）。 */
data class PrivilegedFileInfo(
    val name: String,
    val size: Long,
    val isDirectory: Boolean,
)

/**
 * 特权文件通道的线路格式：唯一所有者（F-5）。
 *
 * 两条通道（AIDL UserService / app_process 文件队列）回传的是同一种数据，
 * 格式与上限必须在服务端与客户端之间逐字一致。此前 NUL 分隔记录拼了 3 处、
 * 解析了 4 处、4000 上限定义了 2 处，靠注释手工同步 —— 改一处漏一处时，
 * 同一份文件在不同通道上会解析出不同结果，且不报错。
 *
 * 格式：`类型 NUL 名称 NUL 字节数`（类型 `D`=目录 / `F`=文件）。
 * 用 NUL 而不是 `|`：`|` 是合法文件名字符，按它切分会静默截断路径、把大小读成 0。
 */
internal object PrivilegedProtocol {
    /** 单目录 list 的条目上限：超过则改走 walk，避免撑爆 Binder 事务。 */
    const val LIST_MAX_ENTRIES = 4000

    /** walk 单次响应允许返回的最大文件数：超过就返回 ERR，不静默截断。 */
    const val WALK_MAX_ENTRIES = 20000

    /** 编码客户端命令行参数：含分隔符/控制字符、命令未知或参数个数不符时返回 null，绝不截断拼接。 */
    fun encodeCommandLine(args: List<String>): String? = if (isValidCommandParts(args)) args.joinToString("\t") else null

    /** 解析服务端命令行：严格按 tab 切分并要求参数个数与取值合法，非法返回 null。 */
    fun decodeCommandLine(line: String): List<String>? = line.split('\t').takeIf { isValidCommandParts(it) }

    private fun isValidCommandParts(parts: List<String>): Boolean {
        if (parts.isEmpty() || parts.any { seg -> seg.any { it == '\t' || it == '\n' || it == '\r' || it == '\u0000' } }) return false
        return when (parts[0]) {
            "ping" -> parts.size == 1
            "list", "delete", "exists", "read" -> parts.size == 2 && parts[1].isNotEmpty()
            "copy" -> parts.size == 3 && parts[1].isNotEmpty() && parts[2].isNotEmpty()
            "walk" -> {
                val depth = parts.getOrNull(2)?.toIntOrNull()
                parts.size in 2..3 && parts[1].isNotEmpty() && (parts.size == 2 || (depth != null && depth in 1..64))
            }
            else -> false
        }
    }

    fun encodeListEntry(
        isDirectory: Boolean,
        name: String,
        size: Long,
    ): String = "${if (isDirectory) "D" else "F"}\u0000$name\u0000$size"

    fun encodeWalkEntry(
        path: String,
        size: Long,
    ): String = "F\u0000$path\u0000$size"

    /**
     * 解析一条列表记录；格式不符返回 null（调用方跳过该项）。
     * 大小缺失按 0 处理，与旧实现一致。
     */
    fun parseListEntry(line: String): PrivilegedFileInfo? {
        val parts = line.split('\u0000')
        if (parts.size < 2) return null
        return PrivilegedFileInfo(
            name = parts[1],
            size = parts.getOrNull(2)?.toLongOrNull() ?: 0L,
            isDirectory = parts[0] == "D",
        )
    }

    /**
     * 解析一条 walk 记录；只认 `F` 且至少三段，其余（含目录项）返回 null。
     */
    fun parseWalkEntry(line: String): Pair<String, Long>? {
        val parts = line.split('\u0000')
        if (parts.size < 3 || parts[0] != "F") return null
        return parts[1] to (parts[2].toLongOrNull() ?: 0L)
    }
}
