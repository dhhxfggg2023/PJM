package com.dhhxfggg.pjm.domain.util

import com.dhhxfggg.pjm.data.model.FileEntity
import java.security.MessageDigest

/**
 * 派生缓存（缩略图 / 感知指纹）的文件名键。
 *
 * 键取 `SHA-256(relativePath|size|lastModified)` 的前 16 字节十六进制（128 位）。
 *
 * 不能用 `relativePath.hashCode()`：32 位在万级规模下按生日问题约有 2% 的碰撞概率，
 * 碰撞会让两个文件共用同一张缩略图（泄露内容），或让感知指纹取到别的图而误判重复。
 * 键里必须含 size 与 lastModified，同一路径的内容被替换时才不会命中陈旧缓存。
 *
 * lastModified 的语义只有一个主人：**磁盘上文件的真实 mtime**。
 * 入库路径（CabinetManager）与全量同步路径必须写同一个含义，否则重建索引时该列整体漂移，
 * 全库缓存键一次性作废、孤儿清扫把旧缓存删光，缩略图与感知指纹都要重算一遍 ——
 * 缓存本该跨索引重建存活。
 *
 * 键变化会让旧缓存文件成为孤儿，缩略图与指纹目录都配有孤儿清扫，会自动回收。
 */
internal object CacheKeys {
    private const val DIGEST_BYTES = 16

    /** 每线程复用一个 MessageDigest：实例非线程安全，但重复创建的开销更大。 */
    private val digest =
        object : ThreadLocal<MessageDigest>() {
            override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-256")
        }

    /**
     * 计算实体对应的稳定缓存键（32 位小写十六进制）。
     *
     * 包含 size 与 lastModified，使「同路径内容被替换」自然失效。
     */
    fun of(entity: FileEntity): String {
        val md = digest.get() ?: MessageDigest.getInstance("SHA-256")
        md.reset()
        md.update(entity.relativePath.toByteArray(Charsets.UTF_8))
        md.update('|'.code.toByte())
        md.update(entity.size.toString().toByteArray(Charsets.UTF_8))
        md.update('|'.code.toByte())
        md.update(entity.lastModified.toString().toByteArray(Charsets.UTF_8))
        val bytes = md.digest()
        val sb = StringBuilder(DIGEST_BYTES * 2)
        for (i in 0 until DIGEST_BYTES) {
            val v = bytes[i].toInt() and 0xFF
            sb.append(HEX[v ushr 4])
            sb.append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
