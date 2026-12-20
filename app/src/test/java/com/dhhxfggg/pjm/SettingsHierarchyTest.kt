package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 设置页层级守卫：网格列数是「看起来是什么样」的外观项，不应出现在自动化入库配置页；
 * 入库入口的摘要也不再混入网格列数。
 */
class SettingsHierarchyTest {
    private fun read(path: String) = File("src/main/java/com/dhhxfggg/pjm/ui/screen/$path").readText(Charsets.UTF_8)

    @Test
    fun gridColumnsLivesInAppearanceNotIngestion() {
        val ingestion = read("SettingsIngestionSection.kt")
        val appearance = read("SettingsDisplaySection.kt")
        assertFalse("自动化入库页不应再有网格列数设置", ingestion.contains("KEY_GRID_SPAN_COUNT") || ingestion.contains("settings_label_grid_columns"))
        assertTrue("外观页必须提供网格列数设置", appearance.contains("KEY_GRID_SPAN_COUNT") && appearance.contains("settings_label_grid_columns"))
        // 网格列数仍写在同一个设置键上，老用户已保存的值不丢
        assertTrue(appearance.contains("listOf(1, 2, 3, 4, 6)"))
    }

    @Test
    fun ingestionSummaryNoLongerMentionsGridColumns() {
        val sections = read("SettingsSections.kt")
        assertFalse("入库摘要不得混入网格列数", sections.contains("settings_desc_auto_delete_grid") || sections.contains("settings.gridSpanCount"))
        assertTrue("入库摘要改用只含自动删除原件的文案", sections.contains("settings_desc_auto_delete_summary"))
    }
}
