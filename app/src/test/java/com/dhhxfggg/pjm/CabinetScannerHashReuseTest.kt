package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.data.model.FileEntity
import com.dhhxfggg.pjm.domain.util.CabinetCategories
import com.dhhxfggg.pjm.domain.util.CabinetScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 精确查重的「能否复用旧哈希」判定测试。
 *
 * 回归目标（真实数据丢失路径）：非视频分支曾经无条件复用 entity.contentHash，
 * 只要索引行存在就绝不重算。磁盘文件被外部替换后（迁移恢复、别的工具写入、
 * 全量同步没覆盖到的路径），两个内容不同的文件会被同一份过期 MD5 判成
 * 「字节级完全一致」，而 DuplicateGroup.recommendedDelete 默认勾选除最大文件外的
 * 全部成员 —— 用户点一次「清理重复」就真的删掉了本不重复的文件。
 */
class CabinetScannerHashReuseTest {
    private fun entity(
        hash: String?,
        size: Long,
        lastModified: Long,
        name: String = "note.txt",
        category: String = CabinetCategories.CAT_TEXTS,
    ) = FileEntity(
        relativePath = "texts/" + name,
        name = name,
        size = size,
        category = category,
        lastModified = lastModified,
        isImage = false,
        extension = name.substringAfterLast('.', ""),
        contentHash = hash,
        importedAt = lastModified,
        importedDay = 0,
    )

    @Test
    fun unchangedFile_reusesStoredMd5() {
        val e = entity(hash = "d41d8cd98f00b204e9800998ecf8427e", size = 123L, lastModified = 1_700_000_000_000L)
        assertEquals(
            "文件大小与修改时间都没变，可以复用旧 MD5",
            "d41d8cd98f00b204e9800998ecf8427e",
            CabinetScanner.reusableContentHash(e, actualSize = 123L, actualLastModified = 1_700_000_000_000L, requirePerceptual = false),
        )
    }

    @Test
    fun replacedFileWithSameSize_mustNotReuseStaleMd5() {
        // 关键回归：大小相同但修改时间变了 —— 文件被替换过，旧 MD5 已失效。
        // 旧实现会返回旧哈希，进而把内容不同的两个文件判成重复。
        val e = entity(hash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", size = 123L, lastModified = 1_700_000_000_000L)
        assertNull(
            "内容被替换（mtime 变化）后绝不能再拿旧 MD5 判重，否则会误删文件",
            CabinetScanner.reusableContentHash(e, actualSize = 123L, actualLastModified = 1_700_000_999_000L, requirePerceptual = false),
        )
    }

    @Test
    fun resizedFile_mustNotReuseStaleMd5() {
        val e = entity(hash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", size = 123L, lastModified = 1_700_000_000_000L)
        assertNull(
            "大小变化说明文件被改写，必须重算",
            CabinetScanner.reusableContentHash(e, actualSize = 456L, actualLastModified = 1_700_000_000_000L, requirePerceptual = false),
        )
    }

    @Test
    fun missingHash_returnsNull() {
        val e = entity(hash = null, size = 10L, lastModified = 1L)
        assertNull(CabinetScanner.reusableContentHash(e, actualSize = 10L, actualLastModified = 1L, requirePerceptual = false))
    }

    @Test
    fun perceptualAndMd5AreNotInterchangeable() {
        val videoFp =
            entity(
                hash = CabinetScanner.VIDEO_FP_PREFIX + "12|1920|1080|0101010101010101",
                size = 100L,
                lastModified = 5L,
                name = "clip.mp4",
                category = CabinetCategories.CAT_VIDEOS,
            )
        // 感知指纹不能被当成 MD5 复用
        assertNull(
            "视频感知指纹与 MD5 语义不同，不能混用",
            CabinetScanner.reusableContentHash(videoFp, actualSize = 100L, actualLastModified = 5L, requirePerceptual = false),
        )
        // 反过来，MD5 也不能被当成视频指纹复用
        val md5OnVideo = entity(hash = "cccccccccccccccccccccccccccccccc", size = 100L, lastModified = 5L, name = "clip.mp4", category = CabinetCategories.CAT_VIDEOS)
        assertNull(
            "无前缀的历史值在视频通道里必须重算",
            CabinetScanner.reusableContentHash(md5OnVideo, actualSize = 100L, actualLastModified = 5L, requirePerceptual = true),
        )
        // 正确类型的感知指纹可以复用
        assertEquals(
            "未变化的视频可复用感知指纹",
            CabinetScanner.VIDEO_FP_PREFIX + "12|1920|1080|0101010101010101",
            CabinetScanner.reusableContentHash(videoFp, actualSize = 100L, actualLastModified = 5L, requirePerceptual = true),
        )
    }
}
