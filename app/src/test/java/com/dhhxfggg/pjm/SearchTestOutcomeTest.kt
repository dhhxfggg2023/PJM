package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.ai.tool.SearchTestOutcome
import com.dhhxfggg.pjm.ui.screen.isSearchTestSuccess
import com.dhhxfggg.pjm.ui.screen.searchTestOutcomeResId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 搜索测连类型化 outcome：成功判定、string res 映射与字段透传契约 */
class SearchTestOutcomeTest {
    @Test
    fun isSearchTestSuccessReturnsTrueOnlyForSuccess() {
        assertTrue(isSearchTestSuccess(SearchTestOutcome.Success("Tavily", 3)))
    }

    @Test
    fun isSearchTestSuccessReturnsFalseForNonSuccess() {
        assertFalse(isSearchTestSuccess(SearchTestOutcome.NotConfigured))
        assertFalse(isSearchTestSuccess(SearchTestOutcome.Unavailable))
        assertFalse(isSearchTestSuccess(SearchTestOutcome.Failure("连通正常但其实是失败")))
    }

    @Test
    fun successMapsToOkResId() {
        assertEquals(R.string.ai_search_test_ok, searchTestOutcomeResId(SearchTestOutcome.Success("Brave", 2)))
    }

    @Test
    fun notConfiguredMapsToNotConfiguredResId() {
        assertEquals(R.string.ai_search_test_not_configured, searchTestOutcomeResId(SearchTestOutcome.NotConfigured))
    }

    @Test
    fun unavailableMapsToUnavailableResId() {
        assertEquals(R.string.ai_search_test_unavailable, searchTestOutcomeResId(SearchTestOutcome.Unavailable))
    }

    @Test
    fun failureMapsToFailedResId() {
        assertEquals(R.string.ai_search_test_failed, searchTestOutcomeResId(SearchTestOutcome.Failure("HTTP 401")))
    }

    @Test
    fun outcomeDataClassesCarryFieldsVerbatim() {
        val success = SearchTestOutcome.Success("SearXNG", 7)
        assertEquals("SearXNG", success.providerTitle)
        assertEquals(7, success.hitCount)
        val failure = SearchTestOutcome.Failure("timeout")
        assertEquals("timeout", failure.reason)
    }
}
