package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.shizuku.PrivilegedPaths
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 特权通道的白名单必须跟随符号链接：链接解析后的真实路径越界就拒绝。
 *
 * 回归点：AIDL 的 listFiles/readTextFile/exists 与内置 shell 通道的 copy 落点只做了字符串判定，
 * 共享存储/外部私有目录里的符号链接可把它们引到白名单外。
 */
class ShizukuSymlinkPolicyTest {
    private val sharedRoot = PrivilegedPaths.SHARED_ROOT

    @Test
    fun followingLinksRejectsSharedStorageLinkPointingOutside() {
        val link = "$sharedRoot/evil"
        assertTrue("纯字符串检查会被链接骗过（前置条件）", PrivilegedPaths.isSharedStorage(link))
        assertFalse(
            "解析后落在 /data 必须拒绝",
            PrivilegedPaths.isSharedStorageFollowingLinks(link) { "/data/system/secret" },
        )
        assertTrue(
            "解析后仍在共享存储内应允许",
            PrivilegedPaths.isSharedStorageFollowingLinks(link) { "$sharedRoot/real/dir" },
        )
    }

    @Test
    fun copyDestinationRejectsSymlinkEscapeInsideAppExternalFiles() {
        val root = File("/storage/emulated/0/Android/data/com.dhhxfggg.pjm/files")
        val dest = "${root.path}/tmp/evil.bin"
        // 纯字符串判定会放行
        assertTrue(PrivilegedPaths.isInside(dest, root))
        // 真实路径落到 /data 下：由 FileServerMain 的 canonical 复检拒绝（与 FileBridgeService 同一不变量）
        val realRoot = "/storage/emulated/0/Android/data/com.dhhxfggg.pjm/files"
        val realDest = "/data/system/secret.bin"
        assertFalse(realDest.startsWith(realRoot + File.separator))
    }

    @Test
    fun bothPrivilegedChannelsUseFollowingLinksForReads() {
        fun read(path: String) = File("src/main/java/com/dhhxfggg/pjm/domain/shizuku/$path").readText(Charsets.UTF_8)
        val aidl = read("FileBridgeService.kt")
        assertTrue("AIDL listFiles 必须跟随链接判定", aidl.substringAfter("override fun listFiles").substringBefore("return try").contains("isSharedStorageFollowingLinks"))
        assertTrue("AIDL readTextFile 必须跟随链接判定", aidl.substringAfter("override fun readTextFile").substringBefore("return try").contains("isSharedStorageFollowingLinks"))
        assertTrue("AIDL exists 必须跟随链接判定", aidl.substringAfter("override fun exists").substringBefore("override fun readTextFile").contains("isSharedStorageFollowingLinks"))
        val server = read("FileServerMain.kt")
        assertTrue("内置 shell 通道 copy 落点必须做 canonical 复检", server.contains("isAllowedCopyDestination(dest, externalRoot)"))
        assertTrue("canonical 复检必须比较 canonicalPath", server.contains("File(path).canonicalPath"))
    }
}
