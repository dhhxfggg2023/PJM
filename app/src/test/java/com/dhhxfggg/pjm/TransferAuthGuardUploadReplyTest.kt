package com.dhhxfggg.pjm.domain.transfer

import com.dhhxfggg.pjm.domain.transfer.TransferAuthClient
import com.dhhxfggg.pjm.domain.transfer.TransferErrorKind
import com.dhhxfggg.pjm.domain.transfer.TransferUploadException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** 上传响应解析必须走结构化 JSON，不能被 error 文案里的伪字段误导。 */
class TransferAuthGuardUploadReplyTest {
    private val guard = TransferAuthClient { "token" }

    @Test
    fun okAndSkippedAreParsedStructurally() {
        assertFalse(guard.parseUploadReply(200, "{\"ok\":true}", null))
        assertTrue(guard.parseUploadReply(200, "{\"ok\":true,\"skipped\":true}", null))
    }

    @Test
    fun errorTextContainingOkTrueDoesNotCountAsSuccess() {
        val text = "{\"ok\":false,\"error\":\"message says \\\"ok\\\": true but failed\"}"
        try {
            guard.parseUploadReply(200, text, null)
            fail("ok:false 必须抛异常")
        } catch (e: TransferUploadException) {
            assertEquals("message says \"ok\": true but failed", e.message)
        }
    }

    @Test
    fun escapedQuotesInErrorAreDecoded() {
        val text = "{\"ok\":false,\"error\":\"bad \\\"date\\\" \\\"ok\\\": true\"}"
        try {
            guard.parseUploadReply(200, text, null)
            fail("ok:false 必须抛异常")
        } catch (e: TransferUploadException) {
            assertEquals("bad \"date\" \"ok\": true", e.message)
        }
    }

    @Test
    fun authErrorIsFatalAuth() {
        try {
            guard.parseUploadReply(200, "{\"ok\":false,\"error\":\"auth\"}", null)
            fail("auth 必须抛异常")
        } catch (e: TransferUploadException) {
            assertEquals(TransferErrorKind.FATAL_AUTH, e.kind)
        }
        try {
            guard.parseUploadReply(401, "{}", null)
            fail("HTTP 401 必须抛异常")
        } catch (e: TransferUploadException) {
            assertEquals(TransferErrorKind.FATAL_AUTH, e.kind)
        }
    }
}
