package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * content URI 必须先物化到私有文件再解压的守卫。
 * 直读第三方 provider 的 fd 会被 provider 死亡连带杀进程，且可能是不可 seek 的 pipe。
 */
class ContentUriMaterializationGuardTest {
    @Test
    fun contentUriIsMaterializedBeforeExtraction() {
        val utils = File("src/main/java/com/dhhxfggg/pjm/domain/util/SevenZipUtils.kt").readText(Charsets.UTF_8)
        assertTrue("解压入口必须走物化包装", utils.contains("ArchiveUriMaterializer.materializeAndExtract"))
        assertTrue("物化必须只对 content scheme 生效", utils.contains("uri.scheme == \"content\""))
        val helper = File("src/main/java/com/dhhxfggg/pjm/domain/util/ArchiveUriMaterializer.kt").readText(Charsets.UTF_8)
        assertTrue("物化后必须按本地文件递归解压", helper.contains("Uri.fromFile(temp)"))
        assertTrue("物化必须走 filesDir 临时文件", helper.contains("materializeToTempFile"))
    }
}
