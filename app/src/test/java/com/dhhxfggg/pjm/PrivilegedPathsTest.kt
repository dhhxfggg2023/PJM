package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.shizuku.PrivilegedPaths
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 特权文件路径白名单回归测试（纯 JVM）。 */
class PrivilegedPathsTest {
    @Test
    fun sharedStorage_isAccepted() {
        assertTrue(PrivilegedPaths.isSharedStorage("/storage/emulated/0/DCIM/Camera/a.jpg"))
        assertTrue(PrivilegedPaths.isSharedStorage("/storage/emulated/0/Android/data/tv.danmaku.bili/x"))
    }

    @Test
    fun dataAndTraversal_areRejected() {
        assertFalse(PrivilegedPaths.isSharedStorage("/data/data/com.x/databases/x"))
        assertFalse(PrivilegedPaths.isSharedStorage("/system/etc/hosts"))
        assertFalse(PrivilegedPaths.isSharedStorage("/storage/emulated/0/../../data/x"))
    }

    @Test
    fun deleteRejectsRootAndTopLevelDirs() {
        assertFalse("共享存储根不可删", PrivilegedPaths.isSafeDeleteTarget("/storage/emulated/0"))
        assertFalse("DCIM 整目录不可删", PrivilegedPaths.isSafeDeleteTarget("/storage/emulated/0/DCIM"))
        assertFalse("Download 整目录不可删", PrivilegedPaths.isSafeDeleteTarget("/storage/emulated/0/Download"))
        assertTrue("应用缓存子目录可删", PrivilegedPaths.isSafeDeleteTarget("/storage/emulated/0/Android/data/tv.danmaku.bili/download/123"))
        // 纯路径白名单不认识业务语义：B 站下载根之外的整目录删除由 BiliSettingsController 守卫。
        assertTrue(
            "路径守卫只判层级，业务边界由调用方负责",
            PrivilegedPaths.isSafeDeleteTarget("/storage/emulated/0/Documents/project/sub"),
        )
    }

    /**
     * 符号链接逃逸：字符串上完全合法的共享存储路径，真实路径却指向 /data。
     *
     * 用注入的 resolver 模拟「建了一个软链」——在 JVM 里真建符号链接需要管理员权限，
     * 而这条判定本身不需要真的链接才能验证。
     */
    @Test
    fun symlinkEscapeOutOfSharedStorageIsRejected() {
        val link = "/storage/emulated/0/Downloads/link"
        assertTrue("字符串白名单本来就放行它", PrivilegedPaths.isSharedStorage(link))
        assertFalse(
            "真实路径落在 /data 下必须拒绝",
            PrivilegedPaths.isSharedStorageFollowingLinks(link) { "/data/data/com.x/files/secret" },
        )
        assertTrue(
            "普通路径不受影响",
            PrivilegedPaths.isSharedStorageFollowingLinks(link) { link },
        )
        assertFalse(
            "解析不出真实路径时不能放行",
            PrivilegedPaths.isSharedStorageFollowingLinks(link) { null },
        )
    }

    /** 软链指向一级目录（DCIM）时，deleteRecursively 会跟着删掉整本相册 */
    @Test
    fun deleteThroughSymlinkToTopLevelDirIsRejected() {
        val link = "/storage/emulated/0/Downloads/link"
        assertTrue(PrivilegedPaths.isSafeDeleteTarget(link))
        assertFalse(
            PrivilegedPaths.isSafeDeleteTargetFollowingLinks(link) { "/storage/emulated/0/DCIM" },
        )
        assertTrue(
            PrivilegedPaths.isSafeDeleteTargetFollowingLinks(link) { "/storage/emulated/0/Download/sub/a.txt" },
        )
    }

    @Test
    fun copyDestinationMustBeInsideAppExternalFiles() {
        val root = File("/storage/emulated/0/Android/data/com.dhhxfggg.pjm/files")
        assertTrue(PrivilegedPaths.isInside(root.absolutePath + "/cache/a.m4s", root))
        assertFalse(PrivilegedPaths.isInside("/storage/emulated/0/DCIM/a.m4s", root))
        assertFalse(PrivilegedPaths.isInside("/data/local/tmp/a.m4s", root))
    }
}
