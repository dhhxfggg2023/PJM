package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.ui.screen.SettingsPage
import com.dhhxfggg.pjm.ui.screen.settingsPageDepth
import com.dhhxfggg.pjm.ui.screen.settingsPageParent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页层级表的一致性。
 *
 * ### 防的是什么
 * 预测性返回拖到一半时，滑进来的那一层必须是**当前页的父页面**。
 * 层级（[settingsPageDepth]）与父页面（[settingsPageParent]）是同一条事实的两种读法，
 * 两者一旦漂移就会出现：拖返回时下层是错的页、或者上层已经滑到底了还再滑入一次 ——
 * 真机上的表现就是「返回时整页左右来回滑」，而门禁、编译、其它单测全是绿的。
 *
 * 这两个函数是纯函数，所以这里可以直接断言它们，不必驱动手势动画
 * （Robolectric 里无法可靠地驱动 PredictiveBackHandler）。
 */
class SettingsPageDepthTest {
    @Test
    fun listIsDepthZero() {
        assertEquals("设置列表是第 0 层", 0, settingsPageDepth(null))
    }

    @Test
    fun everySubPageIsAtLeastOneLevelDeep() {
        SettingsPage.entries.forEach { page ->
            assertTrue(
                "$page 是从列表点进去的二级页，层级至少是 1（实际 ${settingsPageDepth(page)}）",
                settingsPageDepth(page) >= 1,
            )
        }
    }

    @Test
    fun parentIsExactlyOneLevelUp() {
        SettingsPage.entries.forEach { page ->
            val parent = settingsPageParent(page)
            if (parent == null) {
                assertEquals("$page 没有父页面，就该直接挂在列表下（第 1 层）", 1, settingsPageDepth(page))
            } else {
                assertEquals(
                    "$page 的父页面 $parent 必须恰好比它浅一层",
                    settingsPageDepth(page) - 1,
                    settingsPageDepth(parent),
                )
            }
        }
    }

    @Test
    fun nestedChainsAreDeclared() {
        // AI 助手下挂 7 个二级页，其中「记忆与知识」再挂记忆/资料两个三级页；
        // 音频播放 → 均衡器也是二级。少一条父页面映射，那条链的返回手势
        // 就会滑出设置列表而不是上一页。
        assertEquals(SettingsPage.Ai, settingsPageParent(SettingsPage.AiProviders))
        assertEquals(SettingsPage.Ai, settingsPageParent(SettingsPage.AiPersonas))
        assertEquals(SettingsPage.Ai, settingsPageParent(SettingsPage.AiMemory))
        assertEquals(SettingsPage.Ai, settingsPageParent(SettingsPage.AiEmbedding))
        assertEquals(SettingsPage.Ai, settingsPageParent(SettingsPage.AiTasks))
        assertEquals(SettingsPage.Ai, settingsPageParent(SettingsPage.AiSearch))
        assertEquals(SettingsPage.Ai, settingsPageParent(SettingsPage.AiPermissions))
        assertEquals(SettingsPage.Ai, settingsPageParent(SettingsPage.Plugins))
        assertEquals(SettingsPage.AiMemory, settingsPageParent(SettingsPage.AiMemoryList))
        assertEquals(SettingsPage.AiMemory, settingsPageParent(SettingsPage.AiKnowledgeList))
        assertEquals(SettingsPage.Audio, settingsPageParent(SettingsPage.Equalizer))
        assertEquals(1, settingsPageDepth(SettingsPage.Ai))
        assertEquals(1, settingsPageDepth(SettingsPage.Audio))
        assertEquals(2, settingsPageDepth(SettingsPage.AiProviders))
        assertEquals(2, settingsPageDepth(SettingsPage.AiPersonas))
        assertEquals(2, settingsPageDepth(SettingsPage.AiMemory))
        assertEquals(2, settingsPageDepth(SettingsPage.AiEmbedding))
        assertEquals(2, settingsPageDepth(SettingsPage.AiTasks))
        assertEquals(2, settingsPageDepth(SettingsPage.AiSearch))
        assertEquals(2, settingsPageDepth(SettingsPage.AiPermissions))
        assertEquals(2, settingsPageDepth(SettingsPage.Plugins))
        assertEquals(3, settingsPageDepth(SettingsPage.AiMemoryList))
        assertEquals(3, settingsPageDepth(SettingsPage.AiKnowledgeList))
        assertEquals(2, settingsPageDepth(SettingsPage.Equalizer))
    }

    @Test
    fun topLevelSubPagesHaveNoParent() {
        // 其余二级页都是直接从设置列表点进来的：给它们编一个父页面，
        // 返回手势就会滑出一个用户从没打开过的页面。
        listOf(
            SettingsPage.Appearance,
            SettingsPage.Ingestion,
            SettingsPage.Bilibili,
            SettingsPage.Discovery,
            SettingsPage.BottomTabs,
            SettingsPage.AppsTakeover,
            SettingsPage.Audio,
            SettingsPage.Transfer,
            SettingsPage.Ai,
            SettingsPage.Maintenance,
            SettingsPage.FullBackup,
        ).forEach { page ->
            assertNull("$page 直接挂在设置列表下，不应该有父页面", settingsPageParent(page))
        }
    }
}
