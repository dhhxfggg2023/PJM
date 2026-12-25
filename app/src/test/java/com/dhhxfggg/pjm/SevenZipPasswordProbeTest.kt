package com.dhhxfggg.pjm

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.dhhxfggg.pjm.domain.util.SevenZipEntryExtractor
import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 7z 记忆密码快速探针的回归测试。
 *
 * 背景：7z 的 AES 不校验密码，错密码会被解成乱码一路走完解压器/校验和才暴露，
 * 记住的密码最多 12 个时逐个全量试代价极高。探针只解第一个条目开头 8KB：
 * 正确的密码必须放行，错误的/损坏的绝不能放行；多候选先过滤再交给真正的解压。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SevenZipPasswordProbeTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun buildEncrypted7z(
        content: ByteArray,
        password: String,
    ): File {
        val dir = File(context.cacheDir, "probe7z_" + System.nanoTime()).apply { mkdirs() }
        val archive = File(dir, "secret.7z")
        SevenZOutputFile(archive, password.toCharArray()).use { out ->
            out.setContentCompression(SevenZMethod.LZMA2)
            val e =
                SevenZArchiveEntry().apply {
                    name = "payload.bin"
                    setSize(content.size.toLong())
                }
            out.putArchiveEntry(e)
            out.write(content)
            out.closeArchiveEntry()
        }
        return archive
    }

    @Test
    fun correctPasswordPassesProbeWrongPasswordFailsProbe() {
        val content = ByteArray(128 * 1024) { (it % 251).toByte() }
        val archive = buildEncrypted7z(content, "PjmProbeSecret")
        val uri = Uri.fromFile(archive)

        assertTrue("正确密码必须通过探针", SevenZipEntryExtractor.passwordLikelyCorrect(context, uri, "PjmProbeSecret".toCharArray()))
        assertFalse("错误密码不得通过探针", SevenZipEntryExtractor.passwordLikelyCorrect(context, uri, "wrong-secret".toCharArray()))
    }

    @Test
    fun corruptNon7zBytesAreRejectedByProbe() {
        val dir = File(context.cacheDir, "probe7z_bad_" + System.nanoTime()).apply { mkdirs() }
        val notArchive = File(dir, "broken.7z").apply { writeBytes(ByteArray(256) { (it * 7).toByte() }) }
        assertFalse("不是 7z 的内容绝不能被探针放行", SevenZipEntryExtractor.passwordLikelyCorrect(context, Uri.fromFile(notArchive), "whatever".toCharArray()))
    }

    @Test
    fun candidatesArePrefilteredAndAllWrongThrowsEncryptedArchive() {
        val content = ByteArray(128 * 1024) { (it % 251).toByte() }
        val archive = buildEncrypted7z(content, "PjmProbeSecret")
        val uri = Uri.fromFile(archive)
        val filtered =
            SevenZipEntryExtractor.prefilterCandidates(
                context = context,
                uri = uri,
                archiveName = "secret.7z",
                candidates = listOf("wrong-a", "PjmProbeSecret", "wrong-b"),
                openChannel = { java.io.FileInputStream(archive).channel },
            )
        assertEquals("只会留下正确的那一个候选", listOf("PjmProbeSecret"), filtered)

        try {
            SevenZipEntryExtractor.prefilterCandidates(
                context = context,
                uri = uri,
                archiveName = "secret.7z",
                candidates = listOf("wrong-a", "wrong-b"),
                openChannel = { java.io.FileInputStream(archive).channel },
            )
            fail("全部候选都不对时必须抛 EncryptedArchiveException 让界面重新要密码")
        } catch (e: SevenZipUtils.EncryptedArchiveException) {
            assertEquals("secret.7z", e.fileName)
        }
    }

    @Test
    fun nonSevenZOrSingleCandidatePassesThroughUntouched() {
        val candidates = listOf("a", "b", "c")
        assertEquals(
            "非 7z 格式不做探针过滤（zip 等有自己的校验路径）",
            candidates,
            SevenZipEntryExtractor.prefilterCandidates(
                context,
                Uri.parse("file:///nope/x.zip"),
                "x.zip",
                candidates,
                openChannel = { throw AssertionError("非 7z 不应打开探针通道") },
            ),
        )
        assertEquals(
            "只有一个候选时无需过滤，直接走原来的尝试路径",
            listOf("only"),
            SevenZipEntryExtractor.prefilterCandidates(
                context,
                Uri.parse("file:///nope/secret.7z"),
                "secret.7z",
                listOf("only"),
                openChannel = { throw AssertionError("单候选不应打开探针通道") },
            ),
        )
    }

    @Test
    fun headerEncryptedArchiveWithRightPasswordAlsoPassesProbe() {
        val bytes = javaClass.classLoader!!.getResourceAsStream("sevenz-encrypted-header.7z").use { it!!.readBytes() }
        val target = File(context.cacheDir, "probe_hdr_" + System.nanoTime() + ".7z")
        target.writeBytes(bytes)
        val uri = Uri.fromFile(target)
        assertTrue("头部加密的正确密码必须通过", SevenZipEntryExtractor.passwordLikelyCorrect(context, uri, "PjmHeaderSecret".toCharArray()))
        assertFalse("头部加密的错误密码必须在打开阶段就被拒绝", SevenZipEntryExtractor.passwordLikelyCorrect(context, uri, "wrong".toCharArray()))
    }
}
