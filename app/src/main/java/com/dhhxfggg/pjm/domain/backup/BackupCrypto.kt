package com.dhhxfggg.pjm.domain.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * `.pjmbak` 密码封包原语（O12 建原语，O13 用于整包导出/恢复）。
 *
 * ### 格式
 * ```
 * [8B magic "PJMBAK01"]
 * [4B headerLen (big-endian)]
 * [headerLen B UTF-8 JSON: kdf / iterations / salt / noncePrefix / plainSize]
 * [逐块 AES-256-GCM 密文（每块 chunkSize 明文 + 16B tag）]
 * ```
 *
 * ### 为什么分块而不是一整块 GCM
 * 备份可能有几百 MB（含数据库与知识库），整段 `Cipher.doFinal` 会把整包明文塞进堆。
 * 这里按 [CHUNK_SIZE] 分块独立 AES-GCM：
 * - 每块 nonce = `noncePrefix(8B)` + `blockIndex(4B big-endian)`，同一 key 下绝不重复；
 * - 每块 AAD = `headerBytes`，所以**改 header 里的迭代次数或 salt（降级攻击）会直接认证失败**；
 * - header 记录 `plainSize`，解密结束时核对总字节数与最后一块块序号，**截断到整块边界也会失败**；
 * - 解密先写 `<target>.part` 临时文件，全部块校验通过并核对 `plainSize` 后才原子改名成目标文件 ——
 *   错误口令或坏包绝不会留下看似正常的半截明文文件。
 *
 * ### 为什么自带纯 JDK PBKDF2 回退
 * `SecretKeyFactory("PBKDF2WithHmacSHA256")` 在 Android 上 **API 26** 才提供，
 * 而本应用 `minSdk = 24`。API 24/25 上回退到 `Mac("HmacSHA256")` 手写 PBKDF2（约 40 行），
 * 与平台实现用同一 RFC 测试向量互验。
 */
object BackupCrypto {
    const val MAGIC_TEXT = "PJMBAK01"
    private val MAGIC = MAGIC_TEXT.toByteArray(Charsets.US_ASCII)
    const val DEFAULT_ITERATIONS = 120_000
    const val MIN_ITERATIONS = 10_000
    const val MAX_ITERATIONS = 1_000_000
    const val CHUNK_SIZE = 256 * 1024
    private const val SALT_BYTES = 16
    private const val NONCE_PREFIX_BYTES = 8
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val GCM_TAG_BYTES = 16
    private const val MAX_HEADER_BYTES = 16 * 1024
    private const val KEY_LEN_BITS = 256

    class BadPasswordOrCorruptedException(
        message: String,
        cause: Throwable? = null,
    ) : IOException(message, cause)

    fun encrypt(
        input: File,
        output: File,
        password: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        chunkSize: Int = CHUNK_SIZE,
    ) {
        require(password.size >= 6) { "备份口令至少 6 位" }
        require(input.isFile) { "待加密文件不存在：$input" }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "迭代次数超出允许范围：$iterations" }
        require(chunkSize in 4 * 1024..CHUNK_SIZE) { "分块大小不合法" }

        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val noncePrefix = ByteArray(NONCE_PREFIX_BYTES).also(random::nextBytes)
        val headerJson =
            buildJsonObject {
                put("kdf", JsonPrimitive("PBKDF2-HMAC-SHA256"))
                put("iterations", JsonPrimitive(iterations))
                put("salt", JsonPrimitive(Base64.getEncoder().encodeToString(salt)))
                put("noncePrefix", JsonPrimitive(Base64.getEncoder().encodeToString(noncePrefix)))
                put("plainSize", JsonPrimitive(input.length()))
                put("chunkSize", JsonPrimitive(chunkSize))
            }.toString().toByteArray(Charsets.UTF_8)

        val key = deriveKey(password, salt, iterations)
        val part = File(output.absolutePath + ".part")
        output.parentFile?.mkdirs()
        try {
            BufferedOutputStream(part.outputStream()).use { out ->
                out.write(MAGIC)
                out.write(intToBytes(headerJson.size))
                out.write(headerJson)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                var blockIndex = 0
                BufferedInputStream(input.inputStream()).use { src ->
                    val buffer = ByteArray(chunkSize)
                    while (true) {
                        val read = readFully(src, buffer)
                        if (read == 0) break
                        val iv = nonceFor(noncePrefix, blockIndex)
                        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
                        cipher.updateAAD(headerJson)
                        val enc = cipher.doFinal(buffer, 0, read)
                        out.write(intToBytes(read))
                        out.write(intToBytes(enc.size))
                        out.write(enc)
                        blockIndex++
                    }
                }
                out.flush()
            }
            replaceFile(part, output)
        } catch (t: Throwable) {
            part.delete()
            throw t
        } finally {
            key.fill(0)
        }
    }

    fun decrypt(
        input: File,
        output: File,
        password: CharArray,
    ) {
        require(input.isFile) { "备份文件不存在：$input" }
        val part = File(output.absolutePath + ".part")
        output.parentFile?.mkdirs()
        var key: ByteArray? = null
        try {
            BufferedInputStream(input.inputStream()).use { src ->
                val magic = ByteArray(MAGIC.size)
                if (!readExact(src, magic)) throw BadPasswordOrCorruptedException("文件太短，不是有效的 .pjmbak")
                if (!MessageDigest.isEqual(magic, MAGIC)) throw BadPasswordOrCorruptedException("不是 PJM 加密备份文件（文件头不匹配）")
                val lenBytes = ByteArray(4)
                if (!readExact(src, lenBytes)) throw BadPasswordOrCorruptedException("备份文件头不完整")
                val headerLen = bytesToInt(lenBytes)
                if (headerLen !in 1..MAX_HEADER_BYTES) throw BadPasswordOrCorruptedException("备份文件头长度非法：$headerLen")
                val headerJson = ByteArray(headerLen)
                if (!readExact(src, headerJson)) throw BadPasswordOrCorruptedException("备份文件头不完整")

                val (salt, noncePrefix, iterations, plainSize, chunkSize) = parseHeader(headerJson)
                key = deriveKey(password, salt, iterations)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                var written = 0L
                var blockIndex = 0
                BufferedOutputStream(part.outputStream()).use { out ->
                    while (true) {
                        val firstByte = src.read()
                        if (firstByte < 0) break
                        val rest = ByteArray(3)
                        if (!readExact(src, rest)) throw BadPasswordOrCorruptedException("密文块长度字段被截断")
                        val first4 = byteArrayOf(firstByte.toByte(), rest[0], rest[1], rest[2])
                        val plainLen = bytesToInt(first4)
                        val lenSecond = ByteArray(4)
                        if (!readExact(src, lenSecond)) throw BadPasswordOrCorruptedException("密文块长度字段被截断")
                        val encLen = bytesToInt(lenSecond)
                        if (plainLen !in 1..chunkSize || encLen != plainLen + GCM_TAG_BYTES) {
                            throw BadPasswordOrCorruptedException("密文块长度不合法")
                        }
                        val enc = ByteArray(encLen)
                        if (!readExact(src, enc)) throw BadPasswordOrCorruptedException("密文块数据被截断")
                        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, nonceFor(noncePrefix, blockIndex)))
                        cipher.updateAAD(headerJson)
                        val plain =
                            try {
                                cipher.doFinal(enc)
                            } catch (e: Exception) {
                                throw BadPasswordOrCorruptedException("口令错误或备份已损坏", e)
                            }
                        written += plain.size
                        if (written > plainSize) throw BadPasswordOrCorruptedException("明文总长度超出清单记录（疑似被篡改）")
                        out.write(plain)
                        blockIndex++
                    }
                    out.flush()
                }
                if (written != plainSize) {
                    throw BadPasswordOrCorruptedException("备份数据不完整（期望 $plainSize 字节，实际 $written 字节）")
                }
            }
            replaceFile(part, output)
        } catch (t: Throwable) {
            part.delete()
            if (t is BadPasswordOrCorruptedException) throw t
            throw BadPasswordOrCorruptedException("备份解封失败：${t.javaClass.simpleName}", t)
        } finally {
            key?.fill(0)
        }
    }

    /** 只读文件头校验（不解密正文）并返回展示的参数 */
    fun inspectHeader(input: File): Pair<Int, Long>? {
        if (!input.isFile) return null
        BufferedInputStream(input.inputStream()).use { src ->
            val magic = ByteArray(MAGIC.size)
            if (!readExact(src, magic) || !MessageDigest.isEqual(magic, MAGIC)) return null
            val lenB = ByteArray(4)
            if (!readExact(src, lenB)) return null
            val len = bytesToInt(lenB)
            if (len !in 1..MAX_HEADER_BYTES) return null
            val header = ByteArray(len)
            if (!readExact(src, header)) return null
            val parsed = runCatching { parseHeader(header) }.getOrNull() ?: return null
            return parsed.iterations to parsed.plainSize
        }
    }

    private data class HeaderInfo(
        val salt: ByteArray,
        val noncePrefix: ByteArray,
        val iterations: Int,
        val plainSize: Long,
        val chunkSize: Int,
    )

    private fun parseHeader(headerJson: ByteArray): HeaderInfo {
        val obj =
            try {
                Json.parseToJsonElement(headerJson.toString(Charsets.UTF_8)) as? JsonObject
            } catch (e: Exception) {
                throw BadPasswordOrCorruptedException("备份文件头 JSON 损坏", e)
            } ?: throw BadPasswordOrCorruptedException("备份文件头不是 JSON 对象")
        val kdf = (obj["kdf"] as? JsonPrimitive)?.contentOrNull
        if (kdf != "PBKDF2-HMAC-SHA256") throw BadPasswordOrCorruptedException("不支持的密钥派生算法：$kdf")
        val iterations = (obj["iterations"] as? JsonPrimitive)?.intOrNull ?: 0
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) throw BadPasswordOrCorruptedException("KDF 迭代次数非法：$iterations")
        val plainSize = (obj["plainSize"] as? JsonPrimitive)?.longOrNull ?: -1L
        if (plainSize < 0) throw BadPasswordOrCorruptedException("明文大小非法")
        val chunkSize = (obj["chunkSize"] as? JsonPrimitive)?.intOrNull ?: 0
        if (chunkSize !in 4 * 1024..CHUNK_SIZE) throw BadPasswordOrCorruptedException("分块大小非法")
        val salt = decodeBase64Field(obj, "salt", SALT_BYTES)
        val noncePrefix = decodeBase64Field(obj, "noncePrefix", NONCE_PREFIX_BYTES)
        return HeaderInfo(salt, noncePrefix, iterations, plainSize, chunkSize)
    }

    private fun decodeBase64Field(
        obj: JsonObject,
        key: String,
        expectedSize: Int,
    ): ByteArray {
        val s = (obj[key] as? JsonPrimitive)?.contentOrNull ?: throw BadPasswordOrCorruptedException("缺少 $key 字段")
        val bytes = runCatching { Base64.getDecoder().decode(s) }.getOrElse { throw BadPasswordOrCorruptedException("$key base64 非法") }
        if (bytes.size != expectedSize) throw BadPasswordOrCorruptedException("$key 长度非法")
        return bytes
    }

    /** 派生 256 位密钥：优先平台 PBKDF2WithHmacSHA256（API 26+），API 24/25 走纯 JDK 实现 */
    internal fun deriveKey(
        password: CharArray,
        salt: ByteArray,
        iterations: Int,
        forceJdkPbkdf2: Boolean = false,
    ): ByteArray {
        val passBytes = String(password).toByteArray(Charsets.UTF_8)
        try {
            if (!forceJdkPbkdf2 && android.os.Build.VERSION.SDK_INT >= 26) {
                val f = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                val spec = javax.crypto.spec.PBEKeySpec(password, salt, iterations, KEY_LEN_BITS)
                return f.generateSecret(spec).encoded
            }
            return pbkdf2Sha256(passBytes, salt, iterations, KEY_LEN_BITS / 8)
        } finally {
            passBytes.fill(0)
        }
    }

    /** 标准 PKCS#5 PBKDF2-HMAC-SHA256（纯 JDK，供 API 24/25 与测试向量验证使用） */
    internal fun pbkdf2Sha256(
        passwordBytes: ByteArray,
        salt: ByteArray,
        iterations: Int,
        dkLen: Int,
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(passwordBytes, "HmacSHA256"))
        val hLen = mac.macLength
        val out = ByteArray(dkLen)
        val blocks = (dkLen + hLen - 1) / hLen
        var offset = 0
        for (block in 1..blocks) {
            mac.update(salt)
            mac.update(intToBytes(block))
            val u1 = mac.doFinal()
            val t = u1.copyOf()
            var u = u1
            repeat(iterations - 1) {
                u = mac.doFinal(u)
                for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
            val copyLen = minOf(t.size, dkLen - offset)
            System.arraycopy(t, 0, out, offset, copyLen)
            offset += copyLen
        }
        return out
    }

    private fun nonceFor(
        prefix: ByteArray,
        blockIndex: Int,
    ): ByteArray = prefix + intToBytes(blockIndex)

    private fun intToBytes(v: Int): ByteArray = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    private fun bytesToInt(b: ByteArray): Int =
        ((b[0].toInt() and 0xFF) shl 24) or
            ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or
            (b[3].toInt() and 0xFF)

    private fun readFully(
        input: java.io.InputStream,
        buffer: ByteArray,
    ): Int {
        var total = 0
        while (total < buffer.size) {
            val r = input.read(buffer, total, buffer.size - total)
            if (r < 0) break
            total += r
        }
        return total
    }

    private fun readExact(
        input: java.io.InputStream,
        buffer: ByteArray,
    ): Boolean {
        val n = readFully(input, buffer)
        return n == buffer.size
    }

    private fun replaceFile(
        from: File,
        to: File,
    ) {
        if (from.absolutePath == to.absolutePath) return
        java.nio.file.Files
            .move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        if (!to.isFile) throw IOException("替换目标文件失败：$to")
    }
}
