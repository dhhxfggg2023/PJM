package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.SevenZipUtils
import com.dhhxfggg.pjm.domain.util.TarLikeArchiveExtractor
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * [TarLikeArchiveExtractor] 的**纯 JVM** 单测（不跑 Robolectric，确保 JaCoCo 计入行覆盖）。
 *
 * 覆盖：魔数嗅探、tar / tar.gz / tar.bz2 / tar.xz / 单文件 gz/bz2/xz、非压缩 tar 流、
 * 损坏/非压缩流报错、目录跳过、多文件流 close 安全性。
 */
class TarLikeArchiveExtractorJvmTest {
    private fun buildTar(
        entries: List<Pair<String, String>>,
        dirs: List<String> = emptyList(),
    ): ByteArray {
        val bos = ByteArrayOutputStream()
        TarArchiveOutputStream(bos).use { tar ->
            for (d in dirs) {
                tar.putArchiveEntry(TarArchiveEntry(d.trimEnd('/') + "/"))
                tar.closeArchiveEntry()
            }
            for ((name, text) in entries) {
                val body = text.toByteArray()
                val e = TarArchiveEntry(name)
                e.size = body.size.toLong()
                tar.putArchiveEntry(e)
                tar.write(body)
                tar.closeArchiveEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun gz(raw: ByteArray): ByteArray = ByteArrayOutputStream().also { b -> GzipCompressorOutputStream(b).use { it.write(raw) } }.toByteArray()

    private fun bz2(raw: ByteArray): ByteArray = ByteArrayOutputStream().also { b -> BZip2CompressorOutputStream(b).use { it.write(raw) } }.toByteArray()

    private fun xz(raw: ByteArray): ByteArray = ByteArrayOutputStream().also { b -> XZCompressorOutputStream(b).use { it.write(raw) } }.toByteArray()

    private suspend fun collect(
        bytes: ByteArray,
        format: SevenZipUtils.ArchiveFormat,
        fileName: String,
        closeEachEntryStream: Boolean = true,
    ): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        TarLikeArchiveExtractor.extract(
            context = null,
            format = format,
            fileName = fileName,
            input = ByteArrayInputStream(bytes),
            onStatus = {},
        ) { name, stream ->
            val body = stream.readBytes()
            if (closeEachEntryStream) stream.close()
            out.add(name to String(body, Charsets.UTF_8))
        }
        return out
    }

    @Test
    fun sniffFormatRecognizesAllMagicSignaturesAndRejectsUnknown() {
        val tar = buildTar(listOf("a.txt" to "hi"))
        assertNull(TarLikeArchiveExtractor.sniffFormat(tar, tar.size))
        assertTrue(TarLikeArchiveExtractor.looksLikeTarMagic(tar, tar.size))
        assertFalse(TarLikeArchiveExtractor.looksLikeTarMagic(ByteArray(10), 10))

        assertEquals(SevenZipUtils.ArchiveFormat.TAR_GZ, TarLikeArchiveExtractor.sniffFormat(gz(tar), 4))
        assertEquals(SevenZipUtils.ArchiveFormat.TAR_BZ2, TarLikeArchiveExtractor.sniffFormat(bz2(tar), 4))
        assertEquals(SevenZipUtils.ArchiveFormat.TAR_XZ, TarLikeArchiveExtractor.sniffFormat(xz(tar), 6))
        assertNull(TarLikeArchiveExtractor.sniffFormat(ByteArray(0), 0))
        assertNull(TarLikeArchiveExtractor.sniffFormat("BMxxxx".toByteArray(), 6))
    }

    @Test
    fun nameHelpersClassifyTarVariantsVsSingleCompressedFiles() {
        assertTrue(TarLikeArchiveExtractor.isTarLikeName("pack.tar"))
        assertTrue(TarLikeArchiveExtractor.isTarLikeName("PACK.TAR.GZ"))
        assertTrue(TarLikeArchiveExtractor.isTarLikeName("pack.tgz"))
        assertTrue(TarLikeArchiveExtractor.isTarLikeName("pack.tar.bz2"))
        assertTrue(TarLikeArchiveExtractor.isTarLikeName("pack.tbz2"))
        assertTrue(TarLikeArchiveExtractor.isTarLikeName("pack.tbz"))
        assertTrue(TarLikeArchiveExtractor.isTarLikeName("pack.tar.xz"))
        assertTrue(TarLikeArchiveExtractor.isTarLikeName("pack.txz"))
        assertFalse(TarLikeArchiveExtractor.isTarLikeName("notes.txt.gz"))

        assertTrue(TarLikeArchiveExtractor.isSingleCompressedName("notes.txt.gz"))
        assertTrue(TarLikeArchiveExtractor.isSingleCompressedName("notes.bz2"))
        assertTrue(TarLikeArchiveExtractor.isSingleCompressedName("notes.xz"))
        assertFalse(TarLikeArchiveExtractor.isSingleCompressedName("pack.tar.gz"))
        assertFalse(TarLikeArchiveExtractor.isSingleCompressedName("pack.tgz"))
    }

    @Test
    fun extractTarHandlesMultipleEntriesAndSkipsDirectoriesEvenWhenCallerClosesStream() {
        val tar =
            buildTar(
                entries = listOf("docs/a.txt" to "alpha", "b.txt" to "beta", "c/c.txt" to "gamma"),
                dirs = listOf("docs", "c"),
            )
        val out = kotlinx.coroutines.runBlocking { collect(tar, SevenZipUtils.ArchiveFormat.TAR, "pack.tar") }
        assertEquals(
            listOf("docs/a.txt" to "alpha", "b.txt" to "beta", "c/c.txt" to "gamma"),
            out,
        )
    }

    @Test
    fun extractCompressedTarVariantsAndSingleFilesByInnerContentMagic() {
        val tar = buildTar(listOf("inner/a.txt" to "tar body"))
        kotlinx.coroutines.runBlocking {
            assertEquals(listOf("inner/a.txt" to "tar body"), collect(gz(tar), SevenZipUtils.ArchiveFormat.TAR_GZ, "x.tar.gz"))
            assertEquals(listOf("inner/a.txt" to "tar body"), collect(bz2(tar), SevenZipUtils.ArchiveFormat.TAR_BZ2, "x.tar.bz2"))
            assertEquals(listOf("inner/a.txt" to "tar body"), collect(xz(tar), SevenZipUtils.ArchiveFormat.TAR_XZ, "x.tar.xz"))

            // 改名场景：外层叫 notes.txt.gz，但内容其实是 tar → 依然按 tar 解
            assertEquals(listOf("inner/a.txt" to "tar body"), collect(gz(tar), SevenZipUtils.ArchiveFormat.TAR_GZ, "notes.txt.gz"))

            // 单文件压缩：内容不是 tar，解出来是一个文件，去掉末尾压缩扩展名
            val note = "hello compressed world".toByteArray()
            assertEquals(listOf("notes" to "hello compressed world"), collect(gz(note), SevenZipUtils.ArchiveFormat.TAR_GZ, "notes.gz"))
            assertEquals(listOf("a.txt" to "hello compressed world"), collect(bz2(note), SevenZipUtils.ArchiveFormat.TAR_BZ2, "a.txt.bz2"))
            assertEquals(listOf("b.txt" to "hello compressed world"), collect(xz(note), SevenZipUtils.ArchiveFormat.TAR_XZ, "b.txt.xz"))
            assertEquals(listOf("unnamed" to "hello compressed world"), collect(gz(note), SevenZipUtils.ArchiveFormat.TAR_GZ, ".gz"))
        }
    }

    @Test
    fun extractTarFallsBackToExplicitFormatWhenStreamHasNoUstarMagicAndRejectsJunk() {
        kotlinx.coroutines.runBlocking {
            // 格式显式为 TAR 但内容为空/非法：TarArchiveInputStream 自然产出 0 条目（EOF），不抛异常
            assertEquals(emptyList<Pair<String, String>>(), collect(ByteArray(0), SevenZipUtils.ArchiveFormat.TAR, "empty.tar"))

            // 未知流 + 非 TAR 声明：必须抛 IOException 而不是静默返回空
            try {
                collect("random not archive bytes here padding padding padding".toByteArray(), SevenZipUtils.ArchiveFormat.TAR_GZ, "junk.tar.gz")
                fail("非压缩流必须抛 IOException")
            } catch (_: java.io.IOException) {
                // 预期
            }
        }
    }

    @Test
    fun listEntriesAndExtractToFileSupportArchiveBrowserIntegration() {
        val dir = File(System.getProperty("java.io.tmpdir"), "tar-jvm-test-${System.nanoTime()}").apply { mkdirs() }
        try {
            val tar = buildTar(listOf("sub/hello.txt" to "world", "top.md" to "# title"), dirs = listOf("sub"))
            val tarFile = File(dir, "sample.tar").apply { writeBytes(tar) }
            val list = TarLikeArchiveExtractor.listEntries(tarFile, SevenZipUtils.ArchiveFormat.TAR)
            assertEquals(listOf("sub/hello.txt", "top.md"), list.map { it.path })
            assertTrue(list.none { it.isDirectory })

            val target = File(dir, "out.txt")
            assertTrue(TarLikeArchiveExtractor.extractToFile(tarFile, SevenZipUtils.ArchiveFormat.TAR, "sub/hello.txt", target, 1024))
            assertEquals("world", target.readText())

            assertFalse(TarLikeArchiveExtractor.extractToFile(tarFile, SevenZipUtils.ArchiveFormat.TAR, "missing.txt", target, 1024))
            assertFalse("不存在的目标条目要把已写的临时文件清掉", target.exists())

            // 超过 maxBytes 立即中止并清理
            assertFalse(TarLikeArchiveExtractor.extractToFile(tarFile, SevenZipUtils.ArchiveFormat.TAR, "sub/hello.txt", target, 2))

            val gzFile = File(dir, "notes.txt.gz").apply { writeBytes(gz("single gz content".toByteArray())) }
            val gzList = TarLikeArchiveExtractor.listEntries(gzFile, SevenZipUtils.ArchiveFormat.TAR_GZ)
            assertEquals(listOf("notes.txt"), gzList.map { it.path })
            assertEquals(17L, gzList.single().size)
        } finally {
            dir.deleteRecursively()
        }
    }
}
