package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.reader.BookLoadFailure
import com.dhhxfggg.pjm.domain.reader.BookLoadResult
import com.dhhxfggg.pjm.domain.reader.BookLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 加载失败**原因**的判定测试。
 *
 * 为什么钉这个：失败原因决定界面上给什么动作。
 * 全部退化成同一句话时，用户只能自己猜下一步该做什么 ——
 * 「有 DRM」和「文件损坏」都会显示成「打不开」，但前者要换未加密版本，后者要重新下载。
 */
class BookLoadFailureReasonTest {
    private fun tempFile(
        name: String,
        bytes: ByteArray,
    ): File {
        val file = File.createTempFile("pjm-fail-", "-$name")
        file.deleteOnExit()
        file.writeBytes(bytes)
        return file
    }

    /** 造一个最小的 EPUB zip（结构不全无所谓，这里只测失败分类） */
    private fun epubZip(
        name: String,
        extraEntries: Map<String, String> = emptyMap(),
        opfContent: String = "<package/>",
    ): File {
        val file = File.createTempFile("pjm-fail-", "-$name")
        file.deleteOnExit()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/epub+zip".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("META-INF/container.xml"))
            zip.write(
                (
                    "<?xml version=\"1.0\"?>" +
                        "<container><rootfiles>" +
                        "<rootfile full-path=\"content.opf\" media-type=\"application/oebps-package+xml\"/>" +
                        "</rootfiles></container>"
                ).toByteArray(),
            )
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("content.opf"))
            zip.write(opfContent.toByteArray())
            zip.closeEntry()
            for ((entryName, content) in extraEntries) {
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun unknownExtensionIsUnsupportedFormat() {
        val file = tempFile("thing.xyz", byteArrayOf(1, 2, 3))
        val result = BookLoader.loadWithReason(file)
        assertTrue("未知扩展名应是格式不支持，实际: $result", result is BookLoadResult.Failure)
        assertEquals(
            BookLoadFailure.UNSUPPORTED_FORMAT,
            (result as BookLoadResult.Failure).reason,
        )
    }

    @Test
    fun missingFileIsUnreadable() {
        val file = File("/tmp/pjm-definitely-not-here-12345.epub")
        file.delete()
        val result = BookLoader.loadWithReason(file)
        assertEquals(
            BookLoadFailure.FILE_UNREADABLE,
            (result as BookLoadResult.Failure).reason,
        )
    }

    @Test
    fun epubWithEncryptionXmlIsDrmProtected() {
        val encryptionXml =
            "<?xml version=\"1.0\"?>" +
                "<encryption><EncryptedData" +
                " xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"" +
                " CipherAlgorithm=\"http://www.w3.org/2001/04/xmlenc#aes256-cbc\"/>" +
                "</EncryptedData></encryption>"
        val file =
            epubZip(
                "drm.epub",
                extraEntries = mapOf("META-INF/encryption.xml" to encryptionXml),
            )
        val result = BookLoader.loadWithReason(file)
        assertEquals(
            "带 encryption.xml 的 EPUB 必须识别为 DRM，而不是「内容损坏」",
            BookLoadFailure.DRM_PROTECTED,
            (result as BookLoadResult.Failure).reason,
        )
    }

    @Test
    fun fixedLayoutEpubIsReportedAsFixedLayout() {
        val file =
            epubZip(
                "fixed.epub",
                opfContent =
                    "<?xml version=\"1.0\"?>" +
                        "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\">" +
                        "<metadata><rendition:layout>pre-paginated</rendition:layout></metadata>" +
                        "</package>",
            )
        val result = BookLoader.loadWithReason(file)
        assertEquals(
            BookLoadFailure.FIXED_LAYOUT,
            (result as BookLoadResult.Failure).reason,
        )
    }

    @Test
    fun corruptArchiveIsCorrupted() {
        val file = tempFile("broken.epub", byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x01, 0x02))
        val result = BookLoader.loadWithReason(file)
        assertEquals(
            BookLoadFailure.CORRUPTED,
            (result as BookLoadResult.Failure).reason,
        )
    }

    @Test
    fun legacyLoadStillReturnsDocumentOrNull() {
        // 旧签名必须继续可用：领域层与既有单测都依赖它
        val broken = tempFile("broken2.epub", byteArrayOf(0x00, 0x01, 0x02))
        assertEquals(null, BookLoader.load(broken))

        val good = tempFile("good.txt", "第一段\n\n第二段".toByteArray())
        assertTrue(BookLoader.load(good) != null)
    }
}
