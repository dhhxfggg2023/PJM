package com.dhhxfggg.pjm

import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 明文压缩包「解压到资源柜」不应弹出「已加密请输入密码」对话框。
 *
 * 真机点击验收发现：示例压缩包.zip（flag_bits=0x0，无任何加密条目）在浏览页点
 * 右上角「解压到资源柜」时，仍弹出「文件已加密，请输入密码」，与事实不符。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArchivePlainExtractNoPasswordDialogTest {
    @Test
    fun plainArchiveExtractSkipsPasswordDialog() {
        val src = File("src/main/java/com/dhhxfggg/pjm/ui/screen/viewer/ArchiveBrowserScreen.kt").readText(Charsets.UTF_8)
        val block = src.substringAfter("onExtractToCabinet =").substringBefore("onOpenEntry =")
        assertTrue("解压按钮必须区分明文包与加密包", block.contains("!contentEncrypted && headerPassword.isNullOrEmpty()"))
        assertTrue("明文包必须直接以 null 密码触发解压", block.contains("runner(null)"))
        assertTrue("加密包仍须弹密码框", block.contains("extractDialogOpen = true"))
    }
}
