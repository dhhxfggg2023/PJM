package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.transfer.PushResumeFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.StringReader

/** 预筛续传流式解析：电脑几十万条已传键也不能撑爆手机内存。 */
class PushResumeStreamTest {
    @Test
    fun streamingFilterOnlyKeepsIntersectionWithSmallCandidateSet() {
        val huge =
            buildString {
                append('[')
                for (i in 0 until 100_000) {
                    if (i > 0) append(',')
                    append('"').append(if (i == 3 || i == 99999) "images|hit$i" else "videos|other$i").append('"')
                }
                append(']')
            }
        val candidates = setOf("images|hit3", "images|miss", "images|hit99999")
        val matched = PushResumeFilter.intersectStream(StringReader(huge), candidates)
        assertEquals(setOf("images|hit3", "images|hit99999"), matched)
    }

    @Test
    fun pendingSkipsFetchWhenCandidateListIsEmptyAndFallsBackOnError() {
        var fetched = 0
        val none =
            PushResumeFilter.fetchPushedSubset(candidates = emptySet(), fetch = {
                fetched++
                "[]"
            })
        assertEquals(emptySet<String>(), none)
        assertEquals("候选为空时不应向电脑发起请求", 0, fetched)
        val failed = PushResumeFilter.fetchPushedSubset(candidates = setOf("images|a"), fetch = { throw java.io.IOException("timeout") })
        assertNull("网络失败时返回 null 回退由电脑端裁决，绝不误判为已传", failed)
    }

    @Test
    fun scopeKeysUrlEncodesCategoryAndDate() {
        assertEquals("/api/pc/pushed?cat=images&date=2026-03-01", PushResumeFilter.scopeQuery("images", "2026-03-01"))
        assertEquals("/api/pc/pushed?cat=images", PushResumeFilter.scopeQuery("images", ""))
    }
}
