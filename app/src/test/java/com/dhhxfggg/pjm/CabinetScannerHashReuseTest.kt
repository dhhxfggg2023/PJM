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
            CabinetScanner.reusableContentHash(e, actualSize = 123L, actualLastModified = 1_700_000_000_000L),
        )
    }

    @Test
    fun replacedFileWithSameSize_mustNotReuseStaleMd5() {
        // 关键回归：大小相同但修改时间变了 —— 文件被替换过，旧 MD5 已失效。
        // 旧实现会返回旧哈希，进而把内容不同的两个文件判成重复。
        val e = entity(hash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", size = 123L, lastModified = 1_700_000_000_000L)
        assertNull(
            "内容被替换（mtime 变化）后绝不能再拿旧 MD5 判重，否则会误删文件",
            CabinetScanner.reusableContentHash(e, actualSize = 123L, actualLastModified = 1_700_000_999_000L),
        )
    }

    @Test
    fun resizedFile_mustNotReuseStaleMd5() {
        val e = entity(hash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", size = 123L, lastModified = 1_700_000_000_000L)
        assertNull(
            "大小变化说明文件被改写，必须重算",
            CabinetScanner.reusableContentHash(e, actualSize = 456L, actualLastModified = 1_700_000_000_000L),
        )
    }

    @Test
    fun missingHash_returnsNull() {
        val e = entity(hash = null, size = 10L, lastModified = 1L)
        assertNull(CabinetScanner.reusableContentHash(e, actualSize = 10L, actualLastModified = 1L))
    }

    /**
     * 历史数据里被挤进 contentHash 的感知指纹（带 `fp:` 前缀）不是 MD5，
     * 绝不能拿去按字节比对，否则视频全都会被判成「已损坏」。
     */
    @Test
    fun perceptualValueInContentHash_mustNotBeReusedAsMd5() {
        val polluted =
            entity(
                hash = CabinetScanner.VIDEO_FP_PREFIX + "12|1920|1080|0101010101010101",
                size = 100L,
                lastModified = 5L,
                name = "clip.mp4",
                category = CabinetCategories.CAT_VIDEOS,
            )
        assertNull(
            "contentHash 里的感知指纹不是 MD5，必须重算",
            CabinetScanner.reusableContentHash(polluted, actualSize = 100L, actualLastModified = 5L),
        )
    }

    /**
     * 感知指纹与 MD5 现在是**两列**，各自独立复用，互不影响。
     *
     * 这正是「永远有文件缺指纹」的总根源：改造前两者共用一列，
     * 查重写感知指纹就把 MD5 抹掉，补建写回 MD5 又被下一轮查重抹掉。
     */
    @Test
    fun perceptualAndMd5AreIndependentColumns() {
        val video =
            entity(hash = null, size = 100L, lastModified = 5L, name = "clip.mp4", category = CabinetCategories.CAT_VIDEOS)
                .copy(perceptualHash = CabinetScanner.VIDEO_FP_PREFIX + "12|1920|1080|0101010101010101")

        // 没有 MD5：完整性校验明确报「未建立指纹」（而不是拿感知指纹去比）
        assertNull(
            "只有感知指纹时没有可比的 MD5",
            CabinetScanner.reusableContentHash(video, actualSize = 100L, actualLastModified = 5L),
        )
        // 感知指纹本身可以复用：未变化的视频不必每轮重新抽帧
        assertEquals(
            "未变化的视频可复用感知指纹",
            CabinetScanner.VIDEO_FP_PREFIX + "12|1920|1080|0101010101010101",
            CabinetScanner.reusablePerceptualHash(video, actualSize = 100L, actualLastModified = 5L),
        )
        // 文件变过：两条都不能复用
        assertNull(CabinetScanner.reusablePerceptualHash(video, actualSize = 999L, actualLastModified = 5L))

        // 反过来：有 MD5 的视频照样能按字节校验（旧规则按文件名排除视频，是第二个 bug）
        val withMd5 = video.copy(contentHash = "cccccccccccccccccccccccccccccccc")
        assertEquals(
            "有 MD5 的视频可以按字节校验与复用",
            "cccccccccccccccccccccccccccccccc",
            CabinetScanner.reusableContentHash(withMd5, actualSize = 100L, actualLastModified = 5L),
        )
    }
}
