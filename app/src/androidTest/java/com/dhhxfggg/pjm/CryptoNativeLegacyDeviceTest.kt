package com.dhhxfggg.pjm

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dhhxfggg.pjm.domain.util.CryptoUtils
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.lang.reflect.Method
import java.nio.ByteBuffer

/**
 * 历史容器（LEGACY_MASK）在 **native 路径** 上的真机验证。
 *
 * 背景：这条路径曾经一读就崩。
 *
 * native 的 `transformBytesNative` 里曾有一条「keyLen 必须是 2 的幂」的断言，
 * 而 PJM 的密钥固定 34 字节（34 & 33 = 32 ≠ 0），并且那条断言写在
 * `GetPrimitiveArrayCritical` 临界区**内部** —— 临界区内调用 JNI 是未定义行为，
 * ART 直接 abort：
 *
 *     Abort message: 'JNI DETECTED ERROR IN APPLICATION: ... using JNI after critical get'
 *
 * 崩的是 SIGABRT，不是 Java 异常，所以上层 try/catch 接不住，整个进程被打死。
 * 而 `detectContainerHeader` 会**先试 LEGACY_MASK**，于是任何一次读容器都会踩中。
 *
 * 为什么必须是真机测试：Robolectric 加载不到 `libpjm.so`，
 * `CryptoUtils` 的 `isNativeAvailable` 恒为 false，native 代码路径在单测里从未被执行过 ——
 * 这正是它能一路溜到实机的原因。
 */
@RunWith(AndroidJUnit4::class)
class CryptoNativeLegacyDeviceTest {
    /** native 方法的反射句柄：private external，测试里只能反射调用 */
    private fun transformBytesNative(
        data: ByteArray,
        off: Int,
        len: Int,
        key: ByteArray,
        startPos: Long,
        mode: Int,
    ): Method =
        CryptoUtils::class.java
            .getDeclaredMethod(
                "transformBytesNative",
                ByteArray::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                ByteArray::class.java,
                Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).apply { isAccessible = true }

    /**
     * native 库必须真的能用。
     *
     * 不查这一条，后面的用例可能在 native 挂了之后悄悄走 Kotlin 兜底而「通过」，
     * 变成假绿。
     */
    @Test
    fun nativeLibrary_isLoadedAndUsable() {
        val method = transformBytesNative(ByteArray(0), 0, 0, ByteArray(0), 0L, 0)
        val data = ByteArray(64) { (it and 0xFF).toByte() }
        val key = CryptoUtils.getXorKey()
        assertEquals("PJM 密钥长度应为 34（历史容器就是用这个长度写的）", 34, key.size)

        // LEGACY_MASK 模式跑一次：这就是曾经崩掉的那条路径
        method.invoke(null, data, 0, data.size, key, 0L, 0)

        // 再用同样的模式跑一遍，必须回到原值（异或是自反的）
        method.invoke(null, data, 0, data.size, key, 0L, 0)
        val expected = ByteArray(64) { (it and 0xFF).toByte() }
        assertArrayEquals("native LEGACY_MASK 变换必须自反", expected, data)
    }

    /**
     * 用 34 字节密钥走 LEGACY_MASK，必须与 Kotlin 实现给出完全相同的结果。
     *
     * 这是防回归的核心：断言一旦把「2 的幂」当成 LEGACY_MASK 的前提，
     * 这里会抛 IllegalArgumentException 或直接 abort。
     */
    @Test
    fun nativeLegacyMask_matchesKotlinImplementation_for34ByteKey() {
        val key = CryptoUtils.getXorKey()
        val data = ByteArray(4096) { (it * 37 + 11).toByte() }
        val original = data.copyOf()

        // native
        transformBytesNative(ByteArray(0), 0, 0, ByteArray(0), 0L, 0)
            .invoke(null, data, 0, data.size, key, 0L, 0)

        // Kotlin 侧用同一模式、同一密钥、同一位置变换同一段数据。
        // createXorStream 是流式的，必须读到 EOF 才算变换完 —— 读一次 readBytes() 不保证读满。
        val kotlinResult = original.copyOf()
        val kotlinStream = CryptoUtils.createXorStream(ByteArrayInputStream(kotlinResult), 0L, CryptoUtils.KeyStreamMode.LEGACY_MASK)
        val kotlinOut = ByteArrayOutputStream()
        kotlinStream.use { it.copyTo(kotlinOut) }
        val kotlinTransformed = kotlinOut.toByteArray()

        assertArrayEquals("native 与 Kotlin 的 LEGACY_MASK 结果必须一致", kotlinTransformed, data)
    }

    /**
     * 构造一个**历史布局**的容器（无版本字节，magic 之后直接是 XOR 后的 ZIP），
     * 用 `openPjmContent` 打开它。
     *
     * 这条路径必然先走 LEGACY_MASK（`detectContainerHeader` 的第一个候选模式），
     * 也就是曾经崩掉的地方。原生崩溃是 SIGABRT —— 测试进程直接死，
     * 所以「进程活着且内容正确」就是通过。
     */
    @Test
    fun openPjmContent_readsLegacyLayoutContainer() {
        val payload = "PJM 历史容器读取验证 / legacy container payload".toByteArray()

        // 历史布局的 ZIP：magic(4) 之后直接是 XOR 后的 ZIP，密钥流位置从 4 起
        val zip = buildMinimalZip(payload)
        val key = CryptoUtils.getXorKey()

        // 密钥流位置 4 起，用 LEGACY_MASK 异或
        val encrypted = ByteArray(4 + zip.size)
        ByteBuffer.wrap(encrypted).putInt(CryptoUtils.FILE_MAGIC)
        for (i in zip.indices) {
            val pos = 4L + i
            val keyIndex = (pos and (key.size - 1L)).toInt()
            encrypted[4 + i] = (zip[i].toInt() xor key[keyIndex].toInt()).toByte()
        }

        val opened = CryptoUtils.openPjmContent(ByteArrayInputStream(encrypted))
        assertNotNull("历史布局容器必须能被识别并打开", opened)

        val out = ByteArrayOutputStream()
        opened!!.use { it.copyTo(out) }
        assertTrue(
            "打开后的内容应包含原始条目数据",
            String(out.toByteArray(), Charsets.ISO_8859_1).contains("legacy container payload"),
        )
    }

    /**
     * 造一个最小的、存储（不压缩）的 ZIP。
     *
     * 自己拼而不是用 ZipOutputStream：容器格式要求 ZIP 流紧跟 magic，
     * 这里只需要一个能被 ZipArchiveInputStream 读出的最小合法 ZIP。
     */
    private fun buildMinimalZip(content: ByteArray): ByteArray {
        val name = "legacy.txt".toByteArray()
        val crc =
            java.util.zip
                .CRC32()
                .apply { update(content) }
                .value
        val out = ByteArrayOutputStream()
        val dosTime = 0
        val dosDate = 33

        fun u16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        fun u32(v: Long) {
            out.write((v and 0xFF).toInt())
            out.write(((v ushr 8) and 0xFF).toInt())
            out.write(((v ushr 16) and 0xFF).toInt())
            out.write(((v ushr 24) and 0xFF).toInt())
        }

        val localOffset = 0L
        u32(0x04034B50L) // local file header
        u16(10) // version needed
        u16(0) // flags
        u16(0) // method = stored
        u16(dosTime)
        u16(dosDate)
        u32(crc)
        u32(content.size.toLong())
        u32(content.size.toLong())
        u16(name.size)
        u16(0)
        out.write(name)
        out.write(content)

        val centralOffset = out.size()
        u32(0x02014B50L) // central directory header
        u16(20) // version made by
        u16(10) // version needed
        u16(0)
        u16(0)
        u16(dosTime)
        u16(dosDate)
        u32(crc)
        u32(content.size.toLong())
        u32(content.size.toLong())
        u16(name.size)
        u16(0)
        u16(0)
        u16(0)
        u16(0)
        u32(0)
        u32(localOffset)
        out.write(name)

        val centralSize = out.size() - centralOffset
        val endOffset = out.size()
        u32(0x06054B50L) // end of central directory
        u16(0)
        u16(0)
        u16(1)
        u16(1)
        u32(centralSize.toLong())
        u32(centralOffset.toLong())
        u16(0)

        return out.toByteArray()
    }

    private fun assertEquals(
        message: String,
        expected: Int,
        actual: Int,
    ) = org.junit.Assert.assertEquals(message, expected, actual)
}
