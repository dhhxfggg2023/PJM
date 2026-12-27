package com.dhhxfggg.pjm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.ArchiveSpacePrecheck
import com.dhhxfggg.pjm.domain.util.SevenZipEntryExtractor
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.tukaani.xz.CorruptedInputException
import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * 固实压缩（solid）7z 必须按顺序流读取，且头部加密包的错误密码必须回到密码框。
 *
 * ### 缺陷背景（真机复现 + 离线实测）
 *
 * 用户从 Telegram 导入 300MB~1.3GB 的「加密文件名」7z（内部 20~120 个图片打包在同一个固实块中），
 * 导入在密码预筛通过后跑 2 分 31 秒仍未解出前几张图。
 * 离线用同一版本 commons-compress 1.28.0 实测：
 * - 旧写法 `s7f.nextEntry` + `s7f.getInputStream(entry)`：getInputStream 走随机访问分支，
 *   判断 `hasCurrentEntryBeenRead()` 时发现刚被 nextEntry 追加的空流「未读过」，每次重开整个固实块
 *   并从头解压跳过前面全部条目（O(N²)）。323MB 真实样本解前 12 个文件底层读取了 1252MB、耗时 77.8 秒，
 *   20 个文件累计超过 291 秒仍未解完。
 * - 改为 `s7f.nextEntry` + 直接 `s7f.read(...)`（顺序流）：同样 20 个文件仅 20.8 秒解完。
 *
 * 测试断言不依赖机器快慢，而断言**底层通道的物理读取行为**：
 * 顺序流读取整个固实块时不应反复向后 seek 回块首重新解压，也不应重复读取超过整包体积数倍的数据。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SevenZipSolidStreamTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class TrackingChannel(
        path: File,
    ) : SeekableByteChannel {
        private val inner: SeekableByteChannel = Files.newByteChannel(path.toPath(), StandardOpenOption.READ)
        private var lastPosition = 0L
        var backwardSeeks = 0
            private set
        var bytesRead = 0L
            private set

        override fun read(dst: ByteBuffer): Int {
            val n = inner.read(dst)
            if (n > 0) {
                lastPosition += n
                bytesRead += n
            }
            return n
        }

        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()

        override fun position(): Long = inner.position()

        override fun position(newPosition: Long): SeekableByteChannel {
            if (newPosition < lastPosition) backwardSeeks++
            lastPosition = newPosition
            return inner.position(newPosition)
        }

        override fun size(): Long = inner.size()

        override fun truncate(newSize: Long): SeekableByteChannel = throw UnsupportedOperationException()

        override fun isOpen(): Boolean = inner.isOpen

        override fun close() = inner.close()
    }

    @Test
    fun solidArchiveExtractsEveryEntryWithoutRewindingFolderStream() =
        runBlocking {
            val bytes = javaClass.classLoader!!.getResourceAsStream("solid-multi-entry.7z").use { it!!.readBytes() }
            val archive = File(context.cacheDir, "solid_${System.nanoTime()}.7z").apply { writeBytes(bytes) }

            val extracted = linkedMapOf<String, ByteArray>()
            TrackingChannel(archive).use { channel ->
                val s7f = SevenZFile.builder().setSeekableByteChannel(channel).get()
                // extract 内部 finally 会关闭 s7f（连带关闭 channel）；外层 use 重复关闭是安全的。
                SevenZipEntryExtractor.extract(context, s7f, null, archive.name, {}, {}) { name, input ->
                    // 模拟真实入库：调用方可能中途关闭包装流（如 processRecursiveStream / digestFileToEntity）
                    val data = input.readBytes()
                    input.close()
                    extracted[name] = data
                }
                assertTrue(
                    "顺序解压整个固实块不应反复 seek 回块首重解压（固实块重复重开时 12 个条目回跳十几次）: backwardSeeks=${channel.backwardSeeks}",
                    channel.backwardSeeks <= 4,
                )
                assertTrue(
                    "顺序解压整个固实块底层读取量应约等于包大小，不应把前面所有条目重复读一遍: bytesRead=${channel.bytesRead}, fileLength=${archive.length()}",
                    channel.bytesRead <= archive.length() * 2,
                )
            }

            assertEquals("12 个文件条目必须全部解出（且各恰好一次）", (1..12).map { "dir/file_%02d.bin".format(it) }.toSet(), extracted.keys.toSet())
            extracted.forEach { (name, data) ->
                val i = name.substringAfterLast('_').substringBefore('.').toInt()
                val expected = ByteArray(4096) { (it * 73 + i * 19).rem(251).toByte() }
                assertTrue("$name 解出的内容必须与打包时完全一致", data.contentEquals(expected))
            }
        }

    @Test
    fun nonSevenZBytesWithSevenZNameFallBackToPlainFile() =
        runBlocking {
            val bogus = File(context.cacheDir, "bogus_${System.nanoTime()}.7z").apply { writeBytes(ByteArray(64) { 0x41 }) }
            val outcome = SevenZipUtils.extractArchiveFile(context, bogus, bogus.name, SevenZipUtils.ArchiveFormat.SEVEN_Z) { _, _ -> }
            assertEquals(SevenZipUtils.ExtractOutcome.NOT_AN_ARCHIVE, outcome)
        }

    @Test
    fun headerOpenWithWrongPasswordThrowingCorruptedInputIsClassifiedAsPasswordError() {
        val channel = java.io.FileInputStream(File(context.cacheDir, "unused.7z").apply { writeBytes(ByteArray(32)) }).channel
        channel.close()
        // 纯函数判据：提供密码后解开头部抛压缩流损坏 / 非 Header / 校验失败，均是密码错误而非「不是压缩包」
        assertTrue(ArchiveSpacePrecheck.isWrongPasswordHeaderFailure("pwd".toCharArray(), CorruptedInputException("Compressed data is corrupt")))
        assertTrue(ArchiveSpacePrecheck.isWrongPasswordHeaderFailure("pwd".toCharArray(), java.io.IOException("Broken or unsupported archive: no Header")))
        assertTrue(ArchiveSpacePrecheck.isWrongPasswordHeaderFailure("pwd".toCharArray(), java.io.IOException("Checksum verification failed.")))
        // 未提供密码时的损坏头不是「密码错误」
        assertFalse(ArchiveSpacePrecheck.isWrongPasswordHeaderFailure(null, CorruptedInputException("Compressed data is corrupt")))
        assertFalse(ArchiveSpacePrecheck.isWrongPasswordHeaderFailure(charArrayOf(), CorruptedInputException("Compressed data is corrupt")))
        // 无关的 IO 故障（如权限/磁盘读取失败）不能吞成密码错误
        assertFalse(ArchiveSpacePrecheck.isWrongPasswordHeaderFailure("pwd".toCharArray(), java.io.IOException("Permission denied")))
    }

    @Test
    fun wrongPasswordOnHeaderEncryptedArchiveThrowsEncryptedArchiveInsteadOfFailedOutcome() =
        runBlocking {
            val bytes = javaClass.classLoader!!.getResourceAsStream("sevenz-lzma1-header-encrypted.7z").use { it!!.readBytes() }
            val archive = File(context.cacheDir, "hdr_wrong_${System.nanoTime()}.7z").apply { writeBytes(bytes) }

            try {
                SevenZipUtils.extractArchiveFile(
                    context = context,
                    file = archive,
                    displayName = archive.name,
                    format = SevenZipUtils.ArchiveFormat.SEVEN_Z,
                    password = "definitely-wrong".toCharArray(),
                ) { _, input -> input.readBytes() }
                fail("显式错误密码必须抛 EncryptedArchiveException（让界面重新弹密码框），不能返回 FAILED")
            } catch (e: SevenZipUtils.EncryptedArchiveException) {
                assertEquals(archive.name, e.fileName)
            }

            // 正确密码依然正常解压全部条目
            val out = mutableMapOf<String, String>()
            val ok =
                SevenZipUtils.extractArchiveFile(
                    context = context,
                    file = archive,
                    displayName = archive.name,
                    format = SevenZipUtils.ArchiveFormat.SEVEN_Z,
                    password = "PjmLzma1Header".toCharArray(),
                ) { name, input -> out[name.substringAfterLast('/')] = input.readBytes().toString(Charsets.UTF_8) }
            assertEquals(SevenZipUtils.ExtractOutcome.EXTRACTED, ok)
            assertEquals(setOf("a.txt", "b.txt"), out.keys)
            assertTrue(out.getValue("a.txt").startsWith("alpha content"))
        }
}
