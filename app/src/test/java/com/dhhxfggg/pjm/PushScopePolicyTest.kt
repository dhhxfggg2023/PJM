package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.PushScopePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 上传选择范围纯逻辑：分类多选 + 显式「全部日期 / 按日期选」，杜绝空日期集合暗含全传。 */
class PushScopePolicyTest {
    @Test
    fun selectedModeWithEmptyDatesIsNotAllowedToStart() {
        assertFalse("按日期选但一个都没勾时绝不能开始（更不能暗含传全部）", PushScopePolicy.canStart(PushScopePolicy.DateMode.SELECTED, setOf("images"), emptySet()))
        assertTrue(PushScopePolicy.canStart(PushScopePolicy.DateMode.ALL, setOf("images"), emptySet()))
        assertFalse("一个分类都没选不能开始", PushScopePolicy.canStart(PushScopePolicy.DateMode.ALL, emptySet(), emptySet()))
        assertFalse("传输进行中不能重复开始", PushScopePolicy.canStart(PushScopePolicy.DateMode.ALL, setOf("images"), emptySet(), busy = true))
    }

    @Test
    fun effectiveDatesOnlyNonEmptyInSelectedMode() {
        val days = setOf("2026-03-02", "2026-03-01")
        assertEquals(emptyList<String>(), PushScopePolicy.effectiveDates(PushScopePolicy.DateMode.ALL, days))
        assertEquals(listOf("2026-03-01", "2026-03-02"), PushScopePolicy.effectiveDates(PushScopePolicy.DateMode.SELECTED, days))
    }

    @Test
    fun categoriesAreNormalizedToCabinetOrderAndToggled() {
        val all = listOf("images", "videos", "bili_videos", "audios", "texts", "pjm", "others")
        assertEquals(listOf("images", "videos"), PushScopePolicy.normalizeCategories(setOf("videos", "images", "bogus")))
        assertEquals(all, PushScopePolicy.normalizeCategories(emptySet(), fallbackAll = true))
        val two = setOf("images", "videos")
        assertEquals("达到 maxSelect 上限时不能再加第三个分类", two, PushScopePolicy.toggleCategory(two, "audios", maxSelect = 2))
        assertEquals(setOf("images", "videos", "audios"), PushScopePolicy.toggleCategory(two, "audios", maxSelect = 3))
    }

    @Test
    fun monthAndRecentDaysBatchSelectionWorks() {
        val all = listOf("2026-03-03", "2026-03-02", "2026-03-01", "2026-02-28")
        val monthDays = PushScopePolicy.daysInMonth(all, "2026-03")
        assertEquals(listOf("2026-03-03", "2026-03-02", "2026-03-01"), monthDays)
        val toggled = PushScopePolicy.toggleGroup(emptySet(), monthDays)
        assertEquals(monthDays.toSet(), toggled)
        assertEquals(emptySet<String>(), PushScopePolicy.toggleGroup(toggled, monthDays))
        assertEquals(listOf("2026-03-03", "2026-03-02"), PushScopePolicy.recentDays(all, 2))
    }
}
