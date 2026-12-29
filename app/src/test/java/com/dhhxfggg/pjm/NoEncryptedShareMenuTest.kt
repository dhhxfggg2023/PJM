package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** S30：PJM 风格是「外部分享 = 原文件」「混淆打包 = 分享到 PJM」，不提供独立的加密分享菜单。 */
class NoEncryptedShareMenuTest {
    @Test
    fun externalShareMenusHaveNoEncryptedExportOption() {
        val viewer = File("src/main/java/com/dhhxfggg/pjm/ui/screen/viewer/FileViewerScreen.kt").readText(Charsets.UTF_8)
        val discovery = File("src/main/java/com/dhhxfggg/pjm/ui/screen/discovery/DiscoveryScreen.kt").readText(Charsets.UTF_8)
        val strings = File("src/main/res/values/strings.xml").readText(Charsets.UTF_8)
        val stringsEn = File("src/main/res/values-en/strings.xml").readText(Charsets.UTF_8)
        assertFalse("文件库分享不得弹出加密分享选择", viewer.contains("EncryptedExportDialogs") || viewer.contains("shareChoiceVisible"))
        assertFalse("发现页分享菜单不得出现加密分享项", discovery.contains("encrypted_export_action") || discovery.contains("EncryptedExportDialogs"))
        assertFalse("中文资源不得再保留加密分享文案", strings.contains("name=\"share_choice_title\"") || strings.contains("name=\"encrypted_export_action\""))
        assertFalse("英文资源不得再保留加密分享文案", stringsEn.contains("name=\"share_choice_title\"") || stringsEn.contains("name=\"encrypted_export_action\""))
        assertFalse("不得保留加密分享实现文件", File("src/main/java/com/dhhxfggg/pjm/ui/share/EncryptedExportShare.kt").exists())
        assertFalse("不得保留加密分享引擎", File("src/main/java/com/dhhxfggg/pjm/domain/util/EncryptedExport.kt").exists())
        assertTrue("分享到 PJM 的混淆打包入口必须保留", strings.contains("name=\"share_to_pjm\""))
    }
}
