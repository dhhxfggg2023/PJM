package com.dhhxfggg.pjm

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/**
 * 测试用的 RAR4 构造器（只写头部结构，不做真实压缩）。
 *
 * 为什么需要它：仓库里不能放二进制固件，离线环境也拿不到 WinRAR 生成的样本。
 * 这里按 RAR 4 格式规范逐字节拼头部，产出的文件能被 junrar 真实解析 ——
 * 已用 junrar 7.5.5 实测确认：
 * · [Encryption.FILE]   → isEncrypted=false，isPasswordProtected=true，条目 isEncrypted=true
 * · [Encryption.HEADER] → isEncrypted=true，isPasswordProtected=true
 * · [Encryption.NONE]   → 两者皆 false
 *
 * 第一种正是旧实现漏判的形态：只加密文件内容的 RAR 不是「加密头」，
 * 只看 isEncrypted 会把它当成普通包直接入库。
 *
 * 放在 sharedTest 而不是 test：JVM 单测与真机 instrumented 测试都要用它，
 * 复制两份会立刻漂移。
 */
internal object RarFixtures {
    enum class Encryption { NONE, FILE, HEADER }

    private const val HEAD_TYPE_MAIN = 0x73
    private const val HEAD_TYPE_FILE = 0x74

    private val MARKER = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)

    /** RAR4 头部 CRC：HEAD_TYPE 起算的 CRC32 低 16 位 */
    private fun withCrc(body: ByteArray): ByteArray {
        val crc = CRC32()
        crc.update(body, 0, body.size)
        val low = (crc.value and 0xFFFF).toInt()
        val out = ByteArrayOutputStream()
        out.write(low and 0xFF)
        out.write((low shr 8) and 0xFF)
        out.write(body, 0, body.size)
        return out.toByteArray()
    }

    private fun mainHeader(encrypted: Boolean): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(HEAD_TYPE_MAIN)
        val flags = if (encrypted) 0x0080 else 0x0000 // MHD_PASSWORD
        b.write(flags and 0xFF)
        b.write((flags shr 8) and 0xFF)
        val size = 13
        b.write(size and 0xFF)
        b.write((size shr 8) and 0xFF)
        repeat(6) { b.write(0) } // RESERVED1(2) + RESERVED2(4)
        return withCrc(b.toByteArray())
    }

    private fun fileHeader(
        name: String,
        data: ByteArray,
        encrypted: Boolean,
    ): ByteArray {
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val headSize = 32 + nameBytes.size
        val b = ByteArrayOutputStream()
        b.write(HEAD_TYPE_FILE)
        var flags = 0x8000 // LONG_BLOCK
        if (encrypted) flags = flags or 0x0004 // LHD_PASSWORD
        b.write(flags and 0xFF)
        b.write((flags shr 8) and 0xFF)
        b.write(headSize and 0xFF)
        b.write((headSize shr 8) and 0xFF)
        repeat(2) {
            // PACK_SIZE + UNP_SIZE
            b.write(data.size and 0xFF)
            b.write((data.size shr 8) and 0xFF)
            b.write((data.size shr 16) and 0xFF)
            b.write((data.size shr 24) and 0xFF)
        }
        b.write(3) // HOST_OS = unix
        val fileCrc = CRC32().apply { update(data, 0, data.size) }.value.toInt()
        b.write(fileCrc and 0xFF)
        b.write((fileCrc shr 8) and 0xFF)
        b.write((fileCrc shr 16) and 0xFF)
        b.write((fileCrc shr 24) and 0xFF)
        repeat(4) { b.write(0) } // FTIME
        b.write(20) // UNP_VER = 2.0
        b.write(0x30) // METHOD = storing
        b.write(nameBytes.size and 0xFF)
        b.write((nameBytes.size shr 8) and 0xFF)
        repeat(4) { b.write(0) } // ATTR
        b.write(nameBytes, 0, nameBytes.size)
        return withCrc(b.toByteArray())
    }

    /** 构造一个只含单条目的 RAR4 字节流 */
    fun build(
        content: String,
        encryption: Encryption,
    ): ByteArray {
        val data = content.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(MARKER, 0, MARKER.size)
        out.write(mainHeader(encryption == Encryption.HEADER))
        out.write(fileHeader("payload.txt", data, encryption != Encryption.NONE))
        out.write(data, 0, data.size)
        return out.toByteArray()
    }
}
