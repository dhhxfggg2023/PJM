package com.dhhxfggg.pjm.domain.util

/**
 * 修复「UTF-8 字节被按单字节编码（ISO-8859-1 / Windows-1252）解读」产生的乱码文件名。
 *
 * Telegram 等分享 provider 在不同保存方式下，`OpenableColumns.DISPLAY_NAME` 有时返回
 * 拉丁-1 误解码的中文名（如 `ä¸­æ–‡.mp3`），而文件标签/播放器里仍是真名。
 * 将名字按原单字节编码还原为字节，再按 UTF-8 解码即可无损复原；
 * 名字本身是正常中文/ASCII 时保持原样，不做任何修改。
 */
internal object MojibakeNameRepair {
    fun repair(raw: String): String {
        if (raw.isEmpty()) return raw
        val dot = raw.lastIndexOf('.')
        val base = if (dot > 0) raw.substring(0, dot) else raw
        val ext = if (dot > 0) raw.substring(dot) else ""
        return repairSegment(base) + ext
    }

    /** 名字是否看起来像这类乱码（供 AudioLabeler 判断是否需要用标签真名替换） */
    fun looksMojibake(raw: String): Boolean {
        val dot = raw.lastIndexOf('.')
        val base = if (dot > 0) raw.substring(0, dot) else raw
        if (base.isEmpty() || base.any { it.code > 0xFF }) return false
        return hasMojibakeMarker(base) && decodeLatin1AsUtf8(base) != base
    }

    private fun repairSegment(segment: String): String {
        if (segment.any { it.code > 0xFF }) return segment
        val decoded = decodeLatin1AsUtf8(segment) ?: return segment
        if (decoded == segment) return segment
        val hasCjk = decoded.any { it.code in 0x4E00..0x9FFF || it.code in 0x3040..0x30FF || it.code in 0xAC00..0xD7A3 }
        return if (hasCjk && hasMojibakeMarker(segment)) decoded else segment
    }

    private fun decodeLatin1AsUtf8(segment: String): String? = runCatching { String(segment.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8) }.getOrNull()

    private fun hasMojibakeMarker(segment: String): Boolean = segment.any { it == 'Ã' || it == 'Â' || it == 'â' || it == 'æ' || it == 'ç' || it == 'è' || it == 'é' || it == 'å' }
}
