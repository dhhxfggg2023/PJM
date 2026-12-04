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
import java.nio.ByteBuffer

/**
 * 历史容器（LEGACY_MASK 密钥流）的**读路径**门禁。
 *
 * ## 为什么要有这条
 *
 * 这条路径曾经一读就崩，而且**四种测试都测不出来**：
 *
 * - Robolectric 加载不到 `libpjm.so` → `isNativeAvailable = false` → 走 Kotlin 兜底，
 *   而崩溃的断言只在 `.cpp` 里；
 * - 真机走查才发现：分享任何文件进 PJM，进程直接 SIGABRT：
 *
 *       Abort message: 'JNI DETECTED ERROR IN APPLICATION:
 *       ... using JNI after critical get'
 *
 * - 崩的是 SIGABRT 不是 Java 异常，上层 try/catch 接不住，整个进程被打死。
 *
 * 根因：`native-lib.cpp` 的 `transformBytesNative` 曾在
 * `GetPrimitiveArrayCritical` 临界区**内部**调 `FindClass`/`ThrowNew`。
 * 临界区内调用任何 JNI 函数都是未定义行为，ART 直接 abort。
 *
 * 而触发点是 `CryptoUtils.detectContainerHeader`：它按 `KeyStreamMode` 顺序试，
 * **第一个就是 LEGACY_MASK**，于是每一次读容器都会踩中。
 *
 * 修法见提交 a3ff4c6：删掉 native 里那条「keyLen 必须是 2 的幂」的断言
 * （PJM 密钥固定 34 字节，34 & 33 = 32 ≠ 0，而 LEGACY_MASK 正是解开历史容器的
 * 必经路径 —— 那条断言等于把历史容器彻底堵死），
 * 「不许用 legacy 写新容器」的约束改由 Kotlin 的 `encryptUris` 用 check() 断言。
 *
 * `NativeLibraryTest` 守的是「native 库能加载 + XOR 往返」，
 * `CryptoUtils.createXorStream` 的 MODULO 路径也有单测覆盖；
 * **唯独「用 legacy 模式读」这条路径此前没有任何测试** —— 这条用例补的就是它。
 */
@RunWith(AndroidJUnit4::class)
class CryptoNativeLegacyDeviceTest {
    /**
     * 造一个**历史布局**的容器：magic(4) 之后直接是 XOR 后的 ZIP，
     * 密钥流位置从 4 起，取字节方式为 LEGACY_MASK。
     *
     * 用 `createXorStream` 的 LEGACY_MASK 模式来加密 ZIP 部分 ——
     * 它与 native 的 `transformLegacyMask` 是同一套算法（同一个密钥、同一个位置），
     * 因此这份夹具就是「真正的历史容器」。
     */
    private fun buildLegacyContainer(zipBytes: ByteArray): ByteArray {
        val key = CryptoUtils.getXorKey()
        assertTrue("PJM 密钥长度应为 34（历史容器就是用这个长度写的）", key.size == 34)

        // 整个文件（magic + ZIP）都要过同一条 legacy 密钥流，从位置 0 开始。
        //
        // 容易搞错的地方：magic **不是明文**。
        // 写端（CryptoUtils.encryptUris）把 magic 写进 xorWrapper，
        // 于是 magic 本身也是密文；解密端对全部 5 字节一起解密，
        // 只有解出的前 4 字节等于 FILE_MAGIC 才算识别成功。
        //
        // 「历史布局」与「带版本字节」的差别不在于 magic 是否加密，
        // 而在于 magic 之后是 ZIP 的第一个字节（位置 4，密钥流位置也是 4）
        // 还是版本号字节（位置 4，解出来不是 'P'）。
        val plaintext = ByteArrayOutputStream()
        plaintext.write(ByteBuffer.allocate(4).putInt(CryptoUtils.FILE_MAGIC).array())
        plaintext.write(zipBytes)
        val plain = plaintext.toByteArray()

        val legacy =
            ByteArrayOutputStream()
        CryptoUtils
            .createXorStream(ByteArrayInputStream(plain), 0L, CryptoUtils.KeyStreamMode.LEGACY_MASK)
            .use { it.copyTo(legacy) }
        return legacy.toByteArray()
    }

    /**
     * 最小合法 ZIP（stored，不压缩）。
     *
     * 自己拼字节：需要 ZIP 流紧跟 magic，中间不能有多余字节。
     */
    private fun buildMinimalZip(content: ByteArray): ByteArray {
        val name = "legacy.txt".toByteArray()
        val crc = java.util.zip.CRC32().apply { update(content) }.value
        val out = ByteArrayOutputStream()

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

        val dosTime = 0
        val dosDate = 33

        u32(0x04034B50L) // local file header
        u16(20) // version needed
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
        u16(20) // version needed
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
        u32(0) // local header offset
        out.write(name)

        val centralSize = (out.size() - centralOffset).toLong()
        val endOffset = out.size()
        u32(0x06054B50L) // end of central directory
        u16(0)
        u16(0)
        u16(1)
        u16(1)
        u32(centralSize)
        u32(endOffset.toLong())
        u16(0)

        return out.toByteArray()
    }

    /**
     * 核心：读历史容器必须成功，且内容逐字节还原。
     *
     * 走的是 `openPjmContent` → `detectContainerHeader` → **LEGACY_MASK**
     * —— 也就是曾经必然 SIGABRT 的那条路。
     * 崩是 SIGABRT（进程直接死），所以「进程活着且内容正确」就是通过。
     */
    @Test
    fun openPjmContent_readsLegacyLayoutContainer() {
        val payload = "PJM legacy container payload 中文内容".toByteArray()
        val container = buildLegacyContainer(buildMinimalZip(payload))

        val opened = CryptoUtils.openPjmContent(ByteArrayInputStream(container))
        assertNotNull("历史布局容器必须能被识别并打开", opened)

        val out = ByteArrayOutputStream()
        opened!!.use { it.copyTo(out) }
        val text = String(out.toByteArray(), Charsets.ISO_8859_1)
        assertTrue(
            "打开后的内容应包含原始条目数据，实际拿到：" + text.take(200),
            text.contains("PJM legacy container payload"),
        )
    }

    /**
     * legacy 模式与 modulo 模式读同一个字节序列，结果必须不同。
     *
     * 这是「模式判定真的生效」的证据：`detectContainerHeader` 靠两种模式
     * 解出的魔数不同来区分容器布局，如果两种模式结果相同，判定就无从谈起。
     */
    @Test
    fun legacyAndModuloStreams_differForSameInput() {
        val data = ByteArray(256) { (it * 31 + 7).toByte() }

        val legacy =
            ByteArrayOutputStream()
                .also { out ->
                    CryptoUtils
                        .createXorStream(ByteArrayInputStream(data), 0L, CryptoUtils.KeyStreamMode.LEGACY_MASK)
                        .use { it.copyTo(out) }
                }
                .toByteArray()

        val modulo =
            ByteArrayOutputStream()
                .also { out ->
                    CryptoUtils
                        .createXorStream(ByteArrayInputStream(data), 0L, CryptoUtils.KeyStreamMode.MODULO)
                        .use { it.copyTo(out) }
                }
                .toByteArray()

        assertTrue(
            "34 字节密钥下 legacy 与 modulo 必须给出不同结果（否则模式判定失效）",
            !legacy.contentEquals(modulo),
        )
    }

    /**
     * legacy 模式往返必须自反（异或是自反的）。
     *
     * 走 native 时，任何越界/非法参数都会在 `.cpp` 里抛 Java 异常；
     * 曾经那条 2 的幂断言就是在这里把 34 字节密钥的合法调用拒掉的。
     */
    @Test
    fun legacyMode_roundTrip_restoresOriginalBytes() {
        val data = ByteArray(8192 * 2 + 37) { (it * 17 + 3).toByte() }
        val original = data.copyOf()

        val enc =
            ByteArrayOutputStream()
                .also { out ->
                    CryptoUtils
                        .createXorStream(ByteArrayInputStream(data), 0L, CryptoUtils.KeyStreamMode.LEGACY_MASK)
                        .use { it.copyTo(out) }
                }
                .toByteArray()

        val dec =
            ByteArrayOutputStream()
                .also { out ->
                    CryptoUtils
                        .createXorStream(ByteArrayInputStream(enc), 0L, CryptoUtils.KeyStreamMode.LEGACY_MASK)
                        .use { it.copyTo(out) }
                }
                .toByteArray()

        assertArrayEquals("legacy 模式往返必须还原原始字节", original, dec)
    }
}
