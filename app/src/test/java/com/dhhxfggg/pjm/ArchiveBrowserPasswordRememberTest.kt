package com.dhhxfggg.pjm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 浏览压缩包时密码记忆的行为回归测试：
 * 1. 命中后必须走 remember（而非只 touch）；
 * 2. **绝不能**在用户点提交时、验证密码对不对之前就存进密码本。
 */
class ArchiveBrowserPasswordRememberTest {
    private val screenSource: String =
        java.io.File("src/main/java/com/dhhxfggg/pjm/ui/screen/viewer/ArchiveBrowserScreen.kt").readText(Charsets.UTF_8)

    private val memorySource: String =
        java.io.File("src/main/java/com/dhhxfggg/pjm/ui/screen/viewer/ArchivePasswordMemory.kt").readText(Charsets.UTF_8)

    private val previewSource: String =
        java.io.File("src/main/java/com/dhhxfggg/pjm/ui/screen/viewer/ArchiveEntryPreview.kt").readText(Charsets.UTF_8)

    @Test
    fun entryPasswordHitRemembersThePassword() {
        assertTrue(
            "条目级密码命中后必须走 remember（新增到密码本），不能只 touch",
            previewSource.contains("ArchivePasswordMemory.rememberHit(context, hit)"),
        )
    }

    @Test
    fun wholeArchivePasswordIsRememberedOnlyAfterListingSucceeds() {
        assertTrue(
            "整包密码必须在 Listing.Ok 分支里 rememberHit",
            screenSource.contains("ArchivePasswordMemory.rememberHit(context, password)"),
        )
        assertFalse(
            "整包密码不得再调用 rememberTyped 或提前预记密码",
            screenSource.contains("rememberTyped"),
        )
        // onSubmitPassword 里只能触发重试 password = passwordInput，不能直接碰 ArchivePasswordStore / remember
        val submitIdx = screenSource.indexOf("onSubmitPassword = {")
        assertTrue("必须找到提交回调", submitIdx >= 0)
        val submitBlock = screenSource.substring(submitIdx, (submitIdx + 320).coerceAtMost(screenSource.length))
        val endIdx = submitBlock.indexOf("onBack = {")
        val body = if (endIdx > 0) submitBlock.substring(0, endIdx) else submitBlock
        assertFalse("提交密码时尚未验证对错，不能调用密码记忆", body.contains("ArchivePasswordMemory") || body.contains("remember("))
    }

    @Test
    fun passwordMemoryUsesRememberNotTouch() {
        assertTrue(
            "密码记忆必须走 ArchivePasswordStore.remember",
            memorySource.contains("ArchivePasswordStore.remember(context, password)"),
        )
        assertFalse(
            "不得用 touch 代替 remember：touch 不会新增",
            memorySource.contains("ArchivePasswordStore.touch("),
        )
    }
}
