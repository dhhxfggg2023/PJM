package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.PcFolder
import com.dhhxfggg.pjm.domain.transfer.PullConfirmationPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * S20c：取回前确认的纯逻辑与接线守卫。
 *
 * 旧行为：ImportSection 的「导入到手机」按钮把 onImport 直接绑到 importSelected()，
 * 点一下立刻开始拉取并写入资源柜，选中了多少文件夹/文件、大约多少字节完全看不到，也没有取消出口。
 */
class TransferPullConfirmPolicyTest {
    private val imagesDay1 = PcFolder(category = "images", date = "2026-01-01", count = 3, size = 1000L)
    private val imagesDay2 = PcFolder(category = "images", date = "2026-01-02", count = 2, size = 500L)
    private val videosDay1 = PcFolder(category = "videos", date = "2026-01-01", count = 1, size = 2048L)
    private val audiosDay1 = PcFolder(category = "audios", date = "2026-01-01", count = 4, size = 4096L)

    @Test
    fun summarizeReturnsNullWhenNothingSelected() {
        val folders = listOf(imagesDay1, videosDay1)
        assertNull("没选任何文件夹时不应弹确认", PullConfirmationPolicy.summarize(folders, emptySet()))
        assertNull("选了已不存在的 key 也不应弹确认", PullConfirmationPolicy.summarize(folders, setOf("images|1999-01-01")))
    }

    @Test
    fun summarizeAggregatesOnlySelectedFolders() {
        val folders = listOf(imagesDay1, imagesDay2, videosDay1, audiosDay1)
        val selected = setOf(imagesDay1.key, imagesDay2.key, videosDay1.key)
        val summary = PullConfirmationPolicy.summarize(folders, selected)
        assertTrue("有选择时必须给出摘要", summary != null)
        summary!!
        assertEquals("选中 3 个文件夹", 3, summary.folderCount)
        assertEquals("文件数 3+2+1=6", 6, summary.fileCount)
        assertEquals("字节数 1000+500+2048=3548", 3548L, summary.totalBytes)
        assertEquals("分类去重且保持 folders 顺序", listOf("images", "videos"), summary.categories)
    }

    @Test
    fun wiringRequiresDialogBeforeImportSelected() {
        fun read(path: String) = File("src/main/java/com/dhhxfggg/pjm/$path").readText(Charsets.UTF_8)
        val screen = read("ui/screen/TransferSettings.kt")
        val dialog = read("ui/screen/TransferPullConfirmDialog.kt")
        assertTrue("取回按钮必须走确认状态而不是直接 importSelected", screen.contains("onImport = { showPullConfirm = true }") && screen.contains("TransferPullConfirmDialog("))
        assertTrue("确认后才调用 importSelected()", screen.contains("transferViewModel.importSelected()"))
        assertTrue("弹窗组件必须提供取消与确认两个出口", dialog.contains("onDismiss") && dialog.contains("onConfirm"))
    }
}
