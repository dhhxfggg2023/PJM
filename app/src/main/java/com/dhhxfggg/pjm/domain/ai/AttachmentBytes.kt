package com.dhhxfggg.pjm.domain.ai

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/**
 * 聊天附件整块读入内存时的统一上限与有界读取。
 *
 * 以前附件读取对任何文件都直接 `readBytes()`：选一个几百 MB 的附件或文档进聊天，
 * 或者相册挑到一张超大图，都会把整份字节塞进堆里直接 OOM。
 * 这里给整块读入一个统一上限，并在读取过程中边读边计数 —— provider 报的大小可能为 0 或过期，
 * 不能只信元数据。
 */
internal const val MAX_LOCAL_ATTACHMENT_BYTES: Long = 32L * 1024L * 1024L

/**
 * 从流里读完整内容，但超过 [maxBytes] 立即返回 null。
 *
 * 返回 null 表示「太大或读不出来」，调用方按失败/跳过处理；绝不把超限内容整块返回。
 */
internal fun InputStream.readBytesCapped(maxBytes: Long = MAX_LOCAL_ATTACHMENT_BYTES): ByteArray? {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        if (n == 0) {
            val one = read()
            if (one < 0) break
            if (++total > maxBytes) return null
            out.write(one)
            continue
        }
        total += n
        if (total > maxBytes) return null
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

/** 读一个本地文件进内存，但超过上限直接返回 null（不分配多余内存） */
internal fun File.readBytesCapped(maxBytes: Long = MAX_LOCAL_ATTACHMENT_BYTES): ByteArray? {
    if (!isFile || length() > maxBytes) return null
    return inputStream().use { it.readBytesCapped(maxBytes) }
}
