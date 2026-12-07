package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.FileUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FileUtils 纯函数逻辑的 JVM 单元测试。
 * 只覆盖不触碰 Android/磁盘状态的文件名/分类/格式化逻辑，离线可跑。
 */
class FileUtilsTest {
    // ---------- getFileExtension ----------
    @Test
    fun extension_commonCases() {
        assertEquals("jpg", FileUtils.getFileExtension("photo.jpg"))
        assertEquals("mp4", FileUtils.getFileExtension("clip.MP4")) // 统一小写
        assertEquals("", FileUtils.getFileExtension("noext"))
        assertEquals("", FileUtils.getFileExtension("trailing."))
    }

    @Test
    fun extension_pjmMultiVolume() {
        // 多分卷 pjm：Export_20260101_000000.pjm.1 → pjm
        assertEquals("pjm", FileUtils.getFileExtension("Export_20260101_000000.pjm.1"))
        assertEquals("pjm", FileUtils.getFileExtension("Pack_20260101_000000.pjm.3"))
        assertEquals("pjm", FileUtils.getFileExtension("single.pjm"))
    }

    // ---------- 分类判定 ----------
    @Test
    fun imageVideoAudioClassification() {
        assertTrue(FileUtils.isImageFile("a.jpg"))
        assertTrue(FileUtils.isImageFile("b.PNG"))
        assertTrue(FileUtils.isImageFile("c.webp"))
        assertFalse(FileUtils.isImageFile("d.mp4"))

        assertTrue(FileUtils.isVideoFile("d.mp4"))
        assertTrue(FileUtils.isVideoFile("e.mkv"))
        assertTrue(FileUtils.isVideoFile("f.MOV"))
        assertFalse(FileUtils.isVideoFile("a.jpg"))

        assertTrue(FileUtils.isAudioFile("g.mp3"))
        assertTrue(FileUtils.isAudioFile("h.flac"))
        assertFalse(FileUtils.isAudioFile("d.mp4"))
    }

    @Test
    fun archiveDetection() {
        assertTrue(FileUtils.isArchiveFile("x.zip"))
        assertTrue(FileUtils.isArchiveFile("x.rar"))
        assertTrue(FileUtils.isArchiveFile("x.7z"))
        assertTrue(FileUtils.isArchiveFile("x.tar.gz"))
        assertTrue(FileUtils.isArchiveFile("x.xz"))
        assertFalse(FileUtils.isArchiveFile("x.jpg"))
        assertFalse(FileUtils.isArchiveFile("x.pjm")) // pjm 是容器不是可自动解压归档
    }

    @Test
    fun pjmDetection() {
        assertTrue(FileUtils.isPjmFile("a.pjm"))
        assertTrue(FileUtils.isPjmFile("Export_20260101_000000.pjm.2"))
        assertFalse(FileUtils.isPjmFile("a.jpg"))
    }

    // ---------- getCategory ----------
    @Test
    fun category_byExtension() {
        assertEquals("pjm", FileUtils.getCategory("x.pjm"))
        assertEquals("pjm", FileUtils.getCategory("Export_20260101_000000.pjm.1"))
        assertEquals("images", FileUtils.getCategory("a.jpg"))
        assertEquals("videos", FileUtils.getCategory("b.mp4"))
        assertEquals("audios", FileUtils.getCategory("c.mp3"))
        // 文本已从「其他」独立成「文本」分类（配合小说式阅读器）
        assertEquals("texts", FileUtils.getCategory("d.txt"))
        assertEquals("texts", FileUtils.getCategory("e.md"))
        assertEquals("texts", FileUtils.getCategory("f.json"))
        assertEquals("texts", FileUtils.getCategory("g.log"))
        assertEquals("others", FileUtils.getCategory("noext"))
        // Office / 电子书文档已能被阅读器打开，归入「文本」而不是「其他」：
        // 放在「其他」里用户点不到阅读器，等于加了解析器也白加。
        assertEquals("texts", FileUtils.getCategory("h.docx"))
        assertEquals("texts", FileUtils.getCategory("i.odt"))
        assertEquals("texts", FileUtils.getCategory("j.rtf"))
        assertEquals("texts", FileUtils.getCategory("k.mobi"))
    }

    // ---------- shouldCompress ----------
    @Test
    fun shouldCompress_skipsAlreadyCompressed() {
        assertFalse("jpg already compressed", FileUtils.shouldCompress("a.jpg"))
        assertFalse("mp4 already compressed", FileUtils.shouldCompress("b.mp4"))
        assertFalse("zip already compressed", FileUtils.shouldCompress("c.zip"))
        assertFalse("pjm container not re-compressed", FileUtils.shouldCompress("d.pjm"))
        assertTrue("txt should compress", FileUtils.shouldCompress("e.txt"))
        assertTrue("unknown ext should compress", FileUtils.shouldCompress("f.xyz"))
    }

    // ---------- formatFileSize ----------
    @Test
    fun formatFileSize_units() {
        assertEquals("0 B", FileUtils.formatFileSize(0))
        assertEquals("999 B", FileUtils.formatFileSize(999))
        // 单位改为 1024 进制并标 GiB/MiB/KiB（#70）：
        // 旧实现用 1000 进制却标 GB/MB，与系统显示的「GiB」对不上，
        // 用户核对剩余空间时会以为差了一截。
        assertEquals("1.00 KiB", FileUtils.formatFileSize(1024))
        assertEquals("1.00 MiB", FileUtils.formatFileSize(1024L * 1024))
        assertEquals("1.00 GiB", FileUtils.formatFileSize(1024L * 1024 * 1024))
    }

    // ---------- getFileFingerprint ----------
    @Test
    fun fingerprint_stableFormat() {
        val e =
            FileEntity(
                relativePath = "images/x.jpg",
                name = "x.jpg",
                size = 1234L,
                category = "images",
                lastModified = 5678L,
                isImage = true,
                extension = "jpg",
                contentHash = null,
            )
        assertEquals("jpg_1234_5678", FileUtils.getFileFingerprint(e))
    }

    // ---------- normalizedDisplayName ----------
    @Test
    fun normalizedDisplayName_pjmKeepsOriginal() {
        val e =
            FileEntity(
                relativePath = "pjm/Export_20260715_183000.pjm.1",
                name = "Export_20260715_183000.pjm.1",
                size = 1,
                category = "pjm",
                lastModified = 0,
                isImage = false,
                extension = "pjm",
                contentHash = null,
            )
        // pjm 容器保持原样
        assertEquals("Export_20260715_183000.pjm.1", FileUtils.normalizedDisplayName(e))
    }

    @Test
    fun normalizedDisplayName_imageUsesImportTimeOnly() {
        val e =
            FileEntity(
                relativePath = "images/photo.jpg",
                name = "photo.jpg",
                size = 1,
                category = "images",
                lastModified = 1784981057941L, // 2026-07-25（示例）
                isImage = true,
                extension = "jpg",
                contentHash = null,
            )
        val name = FileUtils.normalizedDisplayName(e)
        // 毫秒精度时间.扩展名，不带 PJM_ 前缀：同秒入库的图片不能因显示名撞名而互相覆盖
        assertTrue("should be time-only name, got: $name", Regex("^\\d{8}_\\d{9}\\.jpg$").matches(name))
        assertFalse("should not keep a PJM_ prefix: $name", name.startsWith("PJM_"))
    }

    @Test
    fun normalizedDisplayName_prefersImportedAt() {
        fun entityAt(
            importedAt: Long,
            lastModified: Long,
        ) = FileEntity(
            relativePath = "images/time.jpg",
            name = "time.jpg",
            size = 1,
            category = "images",
            lastModified = lastModified,
            importedAt = importedAt,
            isImage = true,
            extension = "jpg",
            contentHash = null,
        )
        // 入库时间优先：文件自身时间变了，显示名不该跟着变
        assertEquals(
            FileUtils.normalizedDisplayName(entityAt(importedAt = 1_784_981_057_941L, lastModified = 1_600_000_000_000L)),
            FileUtils.normalizedDisplayName(entityAt(importedAt = 1_784_981_057_941L, lastModified = 1_700_000_000_000L)),
        )
    }

    @Test
    fun normalizedDisplayName_uuidNameFallsBackToImportTime() {
        val e =
            FileEntity(
                relativePath = "videos/0eb14345-45ad-49cf-b5bb-5b2b9c916a02.mp4",
                name = "0eb14345-45ad-49cf-b5bb-5b2b9c916a02.mp4",
                size = 1,
                category = "videos",
                lastModified = 1784981057941L,
                importedAt = 1784981057941L,
                isImage = false,
                extension = "mp4",
                contentHash = null,
            )
        val name = FileUtils.normalizedDisplayName(e)
        // 磁盘名是 UUID 时不能把 UUID 甩到界面上，退回入库时间
        assertFalse("不该显示 UUID: $name", name.contains("0eb14345"))
        assertTrue("应是 时间.mp4: $name", Regex("^\\d{8}_\\d{9}\\.mp4$").matches(name))
    }

    @Test
    fun normalizedDisplayName_keepsReadableNameForNonImages() {
        val e =
            FileEntity(
                relativePath = "videos/0eb14345-45ad-49cf-b5bb-5b2b9c916a02.mp4",
                name = "旅行.mp4",
                size = 1,
                category = "videos",
                lastModified = 1784981057941L,
                isImage = false,
                extension = "mp4",
                contentHash = null,
            )
        // 有可读原名（导入时的文件名）就用原名，方便辨认
        assertEquals("旅行.mp4", FileUtils.normalizedDisplayName(e))
    }
}
