package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.BiliFolderGuard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B 站已合并视频整目录删除守卫。
 *
 * 回归点：同一缓存目录里有两部已合并视频、用户只勾选其中一部时，
 * 旧口径只判断「全是媒体文件」就整目录递归删除，未勾选的另一部被一起删掉。
 */
class BiliFolderGuardTest {
    @Test
    fun allListedEntriesImportedOrFragments_allowsWholeFolder() {
        assertTrue(
            BiliFolderGuard.canDeleteWholeFolder(
                listedNames = listOf("合集_01.mp4", "video.m4s", "audio.m4s"),
                importedNames = setOf("合集_01.mp4"),
            ),
        )
    }

    @Test
    fun unselectedSiblingVideo_blocksWholeFolderDeletion() {
        assertFalse(
            "未勾选的另一部已合并视频不是合并残留，整目录删除会把它一起删掉",
            BiliFolderGuard.canDeleteWholeFolder(
                listedNames = listOf("合集_01.mp4", "合集_02.mp4", "video.m4s"),
                importedNames = setOf("合集_01.mp4"),
            ),
        )
    }

    @Test
    fun unknownFileOrEmptyListing_isFailClosed() {
        assertFalse(
            BiliFolderGuard.canDeleteWholeFolder(listOf("a.mp4", "notes.txt"), setOf("a.mp4")),
        )
        assertFalse(
            "空目录/列目录失败不能当作可整删",
            BiliFolderGuard.canDeleteWholeFolder(emptyList(), setOf("a.mp4")),
        )
        assertFalse(
            "没有任何已导入条目时不得整删",
            BiliFolderGuard.canDeleteWholeFolder(listOf("a.mp4", "video.m4s"), emptySet()),
        )
    }
}
