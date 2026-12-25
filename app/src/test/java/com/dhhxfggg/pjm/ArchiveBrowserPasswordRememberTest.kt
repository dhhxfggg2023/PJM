package com.dhhxfggg.pjm

import com.dhhxfggg.pjm.domain.util.ArchiveBrowser
import com.dhhxfggg.pjm.ui.screen.viewer.shouldRememberHeaderPassword
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 浏览压缩包时密码记忆的行为回归测试：
 * 1. 只有**真的解开内容**的密码或**已验证的加密头密码**才进密码本；
 * 2. 内容加密的包无密码列目录就返回 Ok（encrypted=true），绝不能因为给了把错密码 list 也 Ok 就记进密码本；
 *    只有无密码列目录明确返回「需要密码」后，再用非空密码成功列出目录，才说明这把密码真的解开了加密头；
 * 3. 用户点提交时（尚未验证对错）不得写密码本。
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
            "条目提取真的解开内容后必须走 remember（新增到密码本）",
            previewSource.contains("ArchivePasswordMemory.rememberHit(context, hit)"),
        )
    }

    @Test
    fun listingNeverRemembersPasswordWhenHeaderWasNotProvenLocked() {
        // 内容加密的 zip / 7z：无密码 list 也能返回 Ok(encrypted=true)，headerLocked=false，
        // 之后用户输入一把错密码 list 依然 Ok —— 这种情形绝不许记密码。
        val contentEncryptedOk = ArchiveBrowser.Listing.Ok(listOf(ArchiveBrowser.ArchiveEntry("a.txt", 10L, false)), encrypted = true)
        assertFalse(
            "无密码就能列目录的内容加密包，给错密码 list 也 Ok，绝不能记密码",
            shouldRememberHeaderPassword(contentEncryptedOk, headerLocked = false, headerPassword = "totallyWrongPassword"),
        )
        // 真正的加密头包：无密码 list 返回 Failed(需要密码)（headerLocked=true），随后正确密码 list 返回 Ok —— 应当记住
        assertTrue(
            "已证实加密头被无密码拒绝后，验证通过的目录头密码应当记入密码本",
            shouldRememberHeaderPassword(contentEncryptedOk, headerLocked = true, headerPassword = "realHeaderPw"),
        )
        assertFalse(
            "空密码绝不进密码本",
            shouldRememberHeaderPassword(contentEncryptedOk, headerLocked = true, headerPassword = null),
        )
        // 源码侧同时确认：列目录路径的 rememberHit 必须经过 shouldRememberHeaderPassword 把关，提交回调本身不得记密码
        assertTrue(screenSource.contains("if (shouldRememberHeaderPassword(listing, headerLockedWithoutPassword, headerPassword))"))
        assertFalse("不得再使用 rememberTyped 提前预记", screenSource.contains("rememberTyped"))
    }

    @Test
    fun submitHandlerDoesNotTouchPasswordBook() {
        val submitIdx = screenSource.indexOf("onSubmitPassword = {")
        assertTrue("必须找到目录头密码提交回调", submitIdx >= 0)
        val block = screenSource.substring(submitIdx, (submitIdx + 240).coerceAtMost(screenSource.length))
        val endIdx = block.indexOf("onBack = {")
        val body = if (endIdx > 0) block.substring(0, endIdx) else block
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
