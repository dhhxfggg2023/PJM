package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** S27：UI 层不得直接持有 FileDao，文件数据访问统一经 FileRepository 收口 */
class UiFileDaoEncapsulationTest {
    @Test
    fun uiSourcesDoNotImportFileDao() {
        val violations = mutableListOf<String>()
        File("src/main/java/com/dhhxfggg/pjm/ui").walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val text = f.readText(Charsets.UTF_8)
            if (text.contains("import com.dhhxfggg.pjm.data.db.FileDao") || text.contains("com.dhhxfggg.pjm.data.db.FileDao")) {
                violations += f.relativeTo(File("src/main/java/com/dhhxfggg/pjm/ui")).path
            }
        }
        assertTrue("UI 层仍直连 FileDao：${violations.joinToString(", ")}", violations.isEmpty())
        assertFalse(File("src/main/java/com/dhhxfggg/pjm/ui/viewmodel/CabinetHeatmapViewModel.kt").readText(Charsets.UTF_8).contains("fileDao"))
    }
}
